(ns learning-lord.town.advance
  "The order records ownership. A buyer learns fulfilment only by visiting
  the agreed location or hearing from the producer."
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.food :as food]
            [learning-lord.town.household :as home]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.production :as production]
            [learning-lord.town.report :as report]
            [learning-lord.town.tax :as tax]))

(defn order
  [town id]
  (when-let [o (:advance/order (d/entity town id))] (assoc o :id id)))

(defn orders
  [town]
  (map #(assoc (:v %) :id (:e %)) (d/datoms town :aevt :advance/order)))

(defn active
  [town seller]
  (sort-by (juxt :accepted-ms :id)
           (for [{:keys [e]} (d/datoms town :aevt :advance/due)
                 :let [o (order town e)]
                 :when (= (:seller o) (:citizen/id seller))]
             o)))

(defn pending
  [town buyer]
  (for [{:keys [e v]} (d/datoms town :aevt :advance/waiting)
        :when (= v (:citizen/id buyer))]
    (select-keys (order town e)
                 [:id :buyer :seller :good :quantity :coins :deadline-ms
                  :accepted-ms :chest :position :seen :collected :final?
                  :unreachable? :checked-ms])))

(defn outstanding [{:keys [quantity fulfilled]}] (- quantity fulfilled))

(defn reserved
  [{:keys [status coins paid]}]
  (if (= :active status) (- coins paid) 0))

(defn anticipated
  [{:keys [quantity collected seen final? unreachable?]}]
  (if unreachable? 0 (- (if final? seen quantity) collected)))

(defn expected
  [town buyer good]
  (reduce +
    (for [o (pending town buyer) :when (= good (:good o))] (anticipated o))))

(defn eligible?
  [good]
  (and (zero? (food/kcal-per-unit good))
       (some #(get (production/recipes %) :tradable? true)
             (production/methods-by-good good))))

(defn room-for?
  [store orders good quantity]
  (let [committed (reduce
                    (fn [totals o]
                      (if (= (:chest o) (:place/id store))
                        (update totals (:good o) (fnil + 0) (outstanding o))
                        totals))
                    {good quantity}
                    orders)
        ;; Stock already in this chest changes ownership without taking
        ;; more space.
        required (merge-with max (:chest/inventory store {}) committed)]
    (<= (+ (goods/weight required) (:chest/reserved-grams store 0))
        (goods/capacity (:place/kind store)))))

(defn accept
  [town {:keys [buyer seller quantity good coins deadline-ms chest], :as terms}
   time]
  (let [customer (d/entity town [:citizen/id buyer])
        vendor (d/entity town [:citizen/id seller])
        purse (home/purse town customer)
        store (d/entity town [:place/id chest])]
    (if (and purse
             (home/purse town vendor)
             (not= (:citizen/household customer) (:citizen/household vendor))
             (eligible? good)
             (= (:citizen/household vendor) (:place/owner store))
             (if (= :sheep good)
               (= :sheep-pen (:place/kind store))
               (home/storage? (:place/kind store)))
             (and (integer? quantity) (pos? quantity))
             (or (= :sheep good)
                 (room-for? store
                            (map #(order town (:e %))
                              (d/datoms town :aevt :advance/due))
                            good
                            quantity))
             (and (integer? coins) (pos? coins))
             (<= coins (:household/coins purse 0))
             (integer? deadline-ms)
             (<= calendar/day-ms (- deadline-ms time) (* 7 calendar/day-ms)))
      (let [o (merge (select-keys terms
                                  [:buyer :seller :quantity :good :coins
                                   :deadline-ms :chest :position])
                     {:position (or (:position terms) (:place/position store)),
                      :accepted-ms time,
                      :status :active,
                      :fulfilled 0,
                      :collected 0,
                      :seen 0,
                      :paid 0})]
        (-> town
            (d/db-with [(report/payment purse
                                        {(report/purchase-kind good) (- coins)})
                        {:advance/order o,
                         :advance/due deadline-ms,
                         :advance/waiting buyer}])
            (home/record-payment customer (- coins))))
      town)))

(defn- revise
  [town {:keys [id status], :as o}]
  (d/db-with town
             (cond-> [[:db/add id :advance/order (dissoc o :id)]]
               (not= status :active) (conj [:db/retract id :advance/due])
               (and (:final? o) (= (:collected o) (:seen o)))
                 (conj [:db/retract id :advance/waiting]))))

(defn portion [{:keys [coins quantity]} n] (quot (*' coins n) quantity))

(defn- sale
  [order quantity coins time]
  {:buyer (:buyer order),
   :seller (:seller order),
   :good (:good order),
   :quantity quantity,
   :coins coins,
   :time-ms time,
   :outcome :accepted,
   :agreement (select-keys order
                           [:id :quantity :coins :accepted-ms :deadline-ms])})

(defn settle
  "Settle newly allocated units. Cumulative rounding keeps the final price exact."
  [town id amount time]
  (let [{:keys [seller quantity fulfilled paid deadline-ms status], :as o}
          (order town id)]
    (if (and (= :active status)
             (<= (:accepted-ms o) time)
             (< time deadline-ms)
             (integer? amount)
             (pos? amount))
      (let [n (min quantity (+ fulfilled amount))
            total (portion o n)
            gross (- total paid)
            vendor (d/entity town [:citizen/id seller])
            [db net] (tax/collect-revenue town vendor gross)]
        (-> db
            (d/db-with [(report/payment (home/purse db vendor)
                                        {:sales gross,
                                         :revenue-tax (- net gross)})
                        {:trade/entry (sale o (- n fulfilled) gross time)}])
            (home/record-payment vendor net)
            (revise (cond-> (assoc o
                              :fulfilled n
                              :paid total)
                      (= n quantity) (assoc :status
                                       :fulfilled :ended-ms
                                       time)))))
      town)))

(defn deadline
  [town end]
  (reduce #(min %1 (:v %2)) end (d/datoms town :aevt :advance/due)))

(defn expire
  [town time]
  (reduce (fn [db {:keys [e v]}]
            (if (> v time)
              db
              (let [{:keys [buyer good], :as o} (order db e)
                    purse (home/purse db (d/entity db [:citizen/id buyer]))]
                (-> db
                    (d/db-with [(report/payment purse
                                                {(report/purchase-kind good)
                                                   (reserved o)})])
                    (revise (assoc o
                              :status :expired
                              :ended-ms v))))))
    town
    (d/datoms town :aevt :advance/due)))

(defn promised
  [town seller good]
  (reduce +
    (for [o (active town seller) :when (= good (:good o))] (outstanding o))))

(defn essential-reserve
  [stock seller time context good]
  (let [n (get stock good 0)
        replacement? (and (some #{good} goods/garments)
                          (= n (goods/clothing-count stock))
                          (goods/clothing-due? (:citizen/clothing-until-ms
                                                 seller)
                                               (+ time calendar/day-ms)))]
    (max (production/own-target context good) (if replacement? 1 0))))

(defn- free-stock
  [town seller time context good]
  (let [stock (home/stock town seller)]
    (max 0
         (- (get stock good 0)
            (essential-reserve stock seller time context good)))))

(defn- waiting-for-delivery
  [town seller time context {:keys [chest good id deadline-ms], :as o}]
  (when (< time deadline-ms)
    (let [animal? (= :sheep good)
          fixture (if animal?
                    (home/known-pen town seller)
                    (some #(when (= chest (:place/id %)) %)
                          (home/known-stores town seller)))
          ready (if animal?
                  (when (and (:flock/state fixture)
                             (flock/ready? fixture time :sheep))
                    1)
                  (min (outstanding o)
                       (free-stock town seller time context good)))
          in-store (get (:chest/inventory fixture) good 0)]
      (when (and fixture
                 (= chest (:place/id fixture))
                 (pos? (or ready 0))
                 (or animal?
                     (pos? in-store)
                     (pos? (home/storage-space fixture good))))
        (if (or animal?
                (pos? in-store)
                (pos? (get (:citizen/inventory seller) good 0)))
          (when-let [position (home/workstation-position town seller fixture)]
            {:kind :fulfil,
             :activity :stocking-home,
             :position position,
             :order id,
             :good good})
          (home/fetch town seller good ready))))))

(defn delivery
  [town seller time context]
  (some #(waiting-for-delivery town seller time context %)
        (sort-by (juxt :accepted-ms :id)
                 (map first (vals (group-by :good (active town seller)))))))

(defn- pack-delivery
  [town seller fixture good quantity]
  (let [stored (get (:chest/inventory fixture) good 0)
        from-store (min stored quantity)
        carried (min (- quantity from-store)
                     (home/storage-space fixture good)
                     (get (:citizen/inventory seller) good 0))
        n (+ from-store carried)
        [stock costs] (goods/remove-stock (:chest/inventory fixture {})
                                          (:chest/costs fixture {})
                                          good
                                          from-store)
        [pack basis] (goods/remove-stock (:citizen/inventory seller {})
                                         (:citizen/costs seller {})
                                         good
                                         carried)]
    [(d/db-with
       town
       (cond-> [{:db/id (:db/id fixture),
                 :chest/inventory stock,
                 :chest/costs costs,
                 :chest/reserved-grams (+ (:chest/reserved-grams fixture 0)
                                          (* n (goods/grams good)))}
                {:db/id (:db/id seller),
                 :citizen/inventory pack,
                 :citizen/costs basis}]
         (and (= good (:citizen/deposit seller)) (zero? (get pack good 0)))
           (home/clear-deposit seller))) n]))

(defn fulfil
  [town seller action time context]
  (let [{:keys [id chest good deadline-ms status], :as o}
          (order town (:order action))
        fixture (d/entity town [:place/id chest])
        db (d/db-with town [[:db/retract (:db/id seller) :citizen/action]])]
    (if (and (= :active status)
             (< time deadline-ms)
             (= (:seller o) (:citizen/id seller))
             (= (:place/owner fixture) (:citizen/household seller))
             (= (:citizen/position seller)
                (home/workstation-position town seller fixture)))
      (let [[db n] (if (= good :sheep)
                     (flock/reserve db fixture time (outstanding o))
                     (pack-delivery
                       db
                       seller
                       fixture
                       good
                       (min (outstanding o)
                            (free-stock town seller time context good))))]
        (settle db id n time))
      db)))

(defn observe
  [town id time]
  (let [o (order town id)]
    (revise town
            (assoc o
              :seen (:fulfilled o)
              :checked-ms time
              :final? (not= :active (:status o))
              :unreachable? false))))

(defn- pickup
  [town buyer fixture {:keys [id good collected fulfilled], :as o}]
  (let [n (min (- fulfilled collected) (goods/pack-space buyer good))
        total (+ collected n)
        coins (- (portion o total) (portion o collected))
        sheep? (= :sheep good)
        destination (when sheep? (home/home-point town buyer))]
    (if (and (pos? n) (or (not sheep?) destination))
      (let [db (if sheep?
                 (d/db-with (flock/collect town fixture (:checked-ms o))
                            [{:db/id (:db/id buyer),
                              :citizen/activity :leading-sheep,
                              :citizen/action {:kind :collect,
                                               :good good,
                                               :quantity n,
                                               :coins coins,
                                               :chest (:chest o),
                                               :leading? true,
                                               :position destination}}])
                 (let [[stock costs] (goods/add-stock (:citizen/inventory buyer)
                                                      (:citizen/costs buyer)
                                                      good
                                                      n
                                                      coins)]
                   (d/db-with town
                              [{:db/id (:db/id fixture),
                                :chest/reserved-grams
                                  (- (:chest/reserved-grams fixture)
                                     (* n (goods/grams good)))}
                               {:db/id (:db/id buyer),
                                :citizen/inventory stock,
                                :citizen/costs costs,
                                :citizen/deposit good}])))]
        (revise db (assoc o :collected total)))
      town)))

(defn visit
  [town buyer {id :order} time end move-towards]
  (let [o (order town id)
        fixture (d/entity town [:place/id (:chest o)])
        approach (home/collection-position town buyer fixture)
        clear #(d/db-with town [[:db/retract (:db/id buyer) :citizen/action]])]
    (cond (not= (:buyer o) (:citizen/id buyer)) [(clear) time]
          (or (nil? approach)
              (and (= :sheep (:good o)) (nil? (home/home-point town buyer))))
            [(revise (clear)
                     (assoc o
                       :unreachable? true
                       :checked-ms time)) time]
          (= approach (:citizen/position buyer))
            (let [db (observe (clear) id time)]
              [(pickup db buyer fixture (order db id)) time])
          :else (move-towards town buyer approach time end))))

(defn collection
  [town buyer time]
  (some (fn [{:keys [id good seen collected checked-ms accepted-ms deadline-ms
                     position final? unreachable?]}]
          (let [due? (and (not final?) (>= time deadline-ms))
                near? (and position
                           (< (navigation/distance position
                                                   (:citizen/position buyer))
                              12))
                retry? (or (not unreachable?)
                           (>= (- time checked-ms) calendar/day-ms))
                check? (and near?
                            (not final?)
                            (>= (- time (or checked-ms accepted-ms)) 3600000))]
            (when
              (and retry?
                   (or due? (> seen collected) check? (and unreachable? near?)))
              (if (or due? (pos? (goods/pack-space buyer good)))
                {:kind :check-order,
                 :activity :collecting,
                 :order id,
                 :good good,
                 :position position}
                (home/unload-food town buyer)))))
        (sort-by (juxt :deadline-ms :id) (pending town buyer))))
