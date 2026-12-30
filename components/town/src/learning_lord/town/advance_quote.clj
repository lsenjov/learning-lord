(ns learning-lord.town.advance-quote
  (:require [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as home]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.production :as production]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.supply :as supply]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.tax :as tax]))

(def ^:private workday 8)
(defn- ceiling [n] (long (Math/ceil (double n))))

(defn- source-hours
  [town seller input quantity time]
  (let [[pack stops] (home/unloading-plan town seller)
        load (goods/pack-space {:citizen/inventory pack} input)
        trips (when (pos? load) (ceiling (/ quantity load)))
        from (:citizen/position seller)
        route (when (< (goods/pack-space seller input) (min quantity load))
                stops)
        destination (or (peek route) (home/home-point town seller))
        layout (home/room-geometry town)
        unloading (reduce +
                    (map #(navigation/path-distance layout %1 %2)
                      (cons from route)
                      route))]
    (first
      (sort
        (for [[id {:keys [position]}] (get-in seller
                                              [:citizen/trade-memory :people])
              :when (and trips
                         destination
                         position
                         (trade/known-supplier? seller
                                                (d/entity town [:citizen/id id])
                                                input
                                                time))
              :let [delay (availability/sourcing-delay seller id input time)
                    first-leg (+ unloading
                                 (navigation/path-distance layout
                                                           (or (peek route)
                                                               from)
                                                           position))
                    returning
                      (navigation/path-distance layout position destination)
                    distance (+ first-leg (* (dec (* 2 trips)) returning))]
              :when (and (< delay (* 7 calendar/day-ms)) (< distance ##Inf))]
          (+ (* workday (/ delay calendar/day-ms)) trips (/ distance 5040)))))))

(defn- pen-wait
  [pen good n time]
  (when (:flock/state pen)
    (let [{:keys [sheep wool-g reproduction-ms], :as state}
            (:flock/state (flock/project pen time))]
      (case good
        :sheep
          (let [births (max 0 (- n (flock/surplus state)))]
            (when (<= (+ sheep births) (flock/capacity pen))
              (max 0 (- (* births flock/breeding-cycle-ms) reproduction-ms))))
        :wool (when (pos? sheep)
                (* calendar/day-ms (/ (max 0 (- n wool-g)) (* 100 sheep))))))))

(defn- waiting-ms
  [town seller recipe batches time previous]
  (let [{:keys [quantity passive-hours]} (production/recipes recipe)]
    (cond (#{:sheep :wool} recipe)
            (let [pen (home/known-pen town seller)
                  projected #(pen-wait pen recipe (* % quantity) time)]
              (when-let [total (projected (+ previous batches))]
                (- total (projected previous))))
          (farming/yields recipe)
            (when (and (<= (+ previous batches)
                           (count (for [[section {:keys [state]}]
                                          (:citizen/fields seller)
                                        :when (and (nil? (:crop state))
                                                   (not= section
                                                         (get-in
                                                           seller
                                                           [:citizen/action
                                                            :section])))]
                                    section)))
                       (some #(= :well (:kind %))
                             (vals (:citizen/discovered-places seller))))
              farming/maturity-ms)
          :else (* batches (or passive-hours 0) 3600000))))

(defn- consume
  [plan good n]
  (let [held (get-in plan [:on-hand good] 0)]
    (cond-> (-> plan
                (update-in [:stock good] (fnil - 0) n)
                (assoc-in [:on-hand good] (max 0 (- held n))))
      (> n held) (update :wait max (get-in plan [:delays good] 0)))))

(declare make-good)

(defn- supply-input
  [{:keys [town seller time], :as env} plan input amount]
  (when plan
    (let [held (min amount (get-in plan [:stock input] 0))
          missing (- amount held)
          price (trade/expected-price seller :buy input)
          plan (-> plan
                   (consume input held)
                   (update :cost + (* held price)))]
      (if (zero? missing)
        plan
        (or (make-good env plan input missing)
            (when-let [hours (source-hours town seller input missing time)]
              (let [cost (* missing price)]
                (-> plan
                    (update :hours + hours)
                    (update :cost + cost)
                    (update :cash + cost)))))))))

(defn- make-good
  [{:keys [town seller time context], :as env} plan good amount]
  (let [share ((:share context) good)]
    (when (pos? share)
      (some
        (fn [recipe]
          (let [{:keys [inputs tradable? workstation requires water-ml]}
                  (production/recipes recipe)
                yield (get (production/outputs recipe) good)
                batches (ceiling (/ amount share yield))
                work (* batches (production/good-hours seller recipe))]
            (when (and
                    (knowledge/known? seller recipe)
                    (or (not= false tradable?) (= recipe :logs))
                    (<= (+ work (:hours plan)) (* 7 workday))
                    (or (not requires)
                        (<= (+ (get-in plan [:wear requires] 0) batches)
                            (:remaining
                              (home/known-equipment town seller requires)
                              0)))
                    (or (not water-ml)
                        (<= water-ml
                            (home/production-water-capacity town seller false)))
                    (or (not workstation)
                        (= :sheep-pen workstation)
                        (economy/workstation-job town
                                                 seller
                                                 recipe
                                                 :crafting
                                                 false
                                                 time)))
              (when-let [wait (waiting-ms town
                                          seller
                                          recipe
                                          batches
                                          time
                                          (get-in plan [:batches recipe] 0))]
                (when-let [result (reduce-kv
                                    (fn [p input n]
                                      (supply-input env p input (* batches n)))
                                    plan
                                    inputs)]
                  (-> result
                      (update-in [:batches recipe] (fnil + 0) batches)
                      (cond-> requires
                                (update-in [:wear requires] (fnil + 0) batches))
                      (update :hours + work)
                      (update :wait + wait)
                      (update :cost + (* work production/minimum-hourly-return))
                      (update-in [:stock good]
                                 (fnil + 0)
                                 (- (long (* yield share batches))
                                    amount))))))))
        (production/methods-by-good good)))))

(defn- allocate
  [env plan good quantity]
  (when plan
    (let [available (get-in plan [:stock good] 0)
          used (min quantity available)
          plan (cond-> (consume plan good used)
                 (pos? used) (update :cost
                                     +
                                     (pricing/seller-floor
                                       (home/stock (:town env) (:seller env))
                                       (:costs (:context env))
                                       good
                                       used)))]
      (if (= used quantity) plan (make-good env plan good (- quantity used))))))

(defn- pickup-place
  [town seller good quantity]
  (if (= :sheep good)
    (home/known-pen town seller)
    (let [orders (advance/active town seller)]
      (some #(when (and (advance/room-for? % orders good quantity)
                        (home/workstation-position town seller %))
               %)
            (home/known-stores town seller)))))

(defn estimate
  [town seller good quantity time]
  (when (and (integer? quantity)
             (pos? quantity)
             (advance/eligible? good)
             (pos? (tax/revenue-share town seller)))
    (when-let [store (pickup-place town seller good quantity)]
      (let [context (economy/production-context town seller time)
            env {:town town, :seller seller, :time time, :context context}
            action (:citizen/action seller)
            arriving
              (concat
                (supply/passive-output town seller)
                (farming/expected-harvests town [seller] time)
                (for [o (advance/pending town seller)
                      :when (and (pos? (advance/anticipated o))
                                 (not (:final? o)))]
                  [(:deadline-ms o) seller (:good o)])
                (when (and (= :craft (:kind action)) (:complete-ms action))
                  (for [output (keys (production/outputs (:good action)))]
                    [(+ (:complete-ms action)
                        (* 3600000
                           (:passive-hours (production/recipes (:good action))
                                           0))) seller output])))
            delays (reduce (fn [m [at _ item]]
                             (update m item (fnil max 0) (- at time)))
                     {}
                     arriving)
            available
              (fn [stock]
                (reduce-kv
                  (fn [m item n]
                    (assoc m
                      item (max 0
                                (- n
                                   (get-in context [:ingredients item 3/2] 0)
                                   (advance/essential-reserve stock
                                                              seller
                                                              time
                                                              context
                                                              item)))))
                  {}
                  stock))
            stock (available (:expected context))
            old (reduce (fn [p o]
                          (allocate env p (:good o) (advance/outstanding o)))
                  {:stock stock,
                   :hours 0,
                   :wait (max 0 (- (or (:complete-ms action) time) time)),
                   :on-hand (available (home/stock town seller)),
                   :delays delays,
                   :cash 0,
                   :cost 0}
                  (advance/active town seller))
            result (allocate env old good quantity)]
        (when (and result (<= (:cash result) (home/known-balance town seller)))
          (let [duration (max calendar/day-ms
                              (ceiling (* 3/2
                                          (+ (:wait result)
                                             (* calendar/day-ms
                                                (/ (:hours result) workday))))))
                cost (- (:cost result) (:cost old))
                minimum (max 1
                             (ceiling (tax/gross-price
                                        cost
                                        (tax/revenue-share town seller))))]
            (when (<= duration (* 7 calendar/day-ms))
              {:chest (:place/id store),
               :position (:place/position store),
               :duration-ms duration,
               :minimum minimum})))))))
