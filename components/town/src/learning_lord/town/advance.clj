(ns learning-lord.town.advance
  "The order records ownership. A buyer learns fulfilment only by visiting
  the agreed location or hearing from the producer."
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.food :as food]
            [learning-lord.town.household :as home]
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
             (and (integer? coins) (pos? coins))
             (<= coins (:household/coins purse 0))
             (integer? deadline-ms)
             (<= calendar/day-ms (- deadline-ms time) (* 7 calendar/day-ms)))
      (let [o (merge (select-keys terms
                                  [:buyer :seller :quantity :good :coins
                                   :deadline-ms :chest :position])
                     {:accepted-ms time,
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
                                         :revenue-tax (- net gross)})])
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
