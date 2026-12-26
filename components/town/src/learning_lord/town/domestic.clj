(ns learning-lord.town.domestic
  (:require [datascript.core :as d]
            [learning-lord.town.household :as household]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.production :as production]
            [learning-lord.town.report :as report]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.trade :as trade]))

(defn hourly-value
  [town citizen]
  (max 0
       (or (get-in (report/household-economy town (:citizen/household citizen))
                   [:rolling :effective-rate])
           0)))

(defn- batches
  [{:keys [town citizen forecast]} {:keys [carry]} good amount size]
  (let [net (* size
               (tax/output-share (tax/effective town citizen :socage) good))]
    (when (pos? net)
      ;; A fractional tax is carried to the next batch. Forecasting zero
      ;; exposes the current remainder without spending it.
      (let [[prior] (forecast carry good 0)
            n (inc (quot (+ (dec amount) (prior good)) net))
            [carry output] (forecast prior good (* size n))]
        [n carry output]))))

(declare choices)

(defn- manufacture
  [{:keys [citizen available? rate], :as context} state good amount]
  (when-let [{:keys [inputs quantity]} (production/recipes good)]
    (when (and (not= good :sheep)
               (not= :farmer (:profession (production/recipes good)))
               (knowledge/known? citizen good)
               (available? good))
      (when-let [[n carry output] (batches context
                                           state
                                           (production/output good)
                                           amount
                                           quantity)]
        (let [hours (* n (production/good-hours citizen good))
              plans (reduce (fn [options [input size]]
                              (mapcat #(choices context % input (* n size))
                                options))
                      [(assoc state :carry carry)]
                      (sort inputs))]
          (for [plan plans]
            (-> plan
                (update :hours + hours)
                (update :cost + (* hours rate))
                (assoc-in [:stock (production/output good)] (- output amount))
                (update :step #(or % {:kind :make, :good good})))))))))

(defn purchase-cost
  [citizen action good n]
  ;; A scarce seller rounds up to whole coins. Budget the same amount.
  (long (Math/ceil (double (* n
                              (or (:quote action)
                                  (trade/expected-price citizen :buy good)))))))

(defn- buy
  [{:keys [offer citizen coins]} state good n]
  (when-let [action (when (< (:cash state) coins) (offer good n))]
    (let [bill (purchase-cost citizen action good n)]
      (when (<= (+ (:cash state) bill) coins)
        (-> state
            (update :cash + bill)
            (update :cost + bill)
            (update
              :step
              #(or %
                   {:kind :buy, :good good, :quantity n, :action action})))))))

(defn- partial-purchases
  [{:keys [forecast], :as context} state good missing]
  ;; Large tax-adjusted orders can otherwise multiply the search at every
  ;; stage. Always consider dropping the last batch, or exhausting stock.
  (if (<= missing 8)
    (range 1 missing)
    (let [{:keys [quantity inputs]} (production/recipes good)
          [total] (batches context state good missing quantity)
          batches (when (seq inputs)
                    (apply min
                      (for [[item n] inputs]
                        (quot (get-in state [:stock item] 0) n))))
          retained (when batches
                     (second
                       (forecast (:carry state) good (* quantity batches))))]
      (->> [retained
            (when total
              (second (forecast (:carry state) good (* quantity (dec total)))))]
           (keep #(when (and % (< 0 % missing)) (- missing %)))
           distinct))))

(defn- choices
  [{:keys [unit-cost citizen], :as context} state good amount]
  (let [held (get-in state [:stock good] 0)
        used (min held amount)
        missing (- amount used)
        ;; Surplus from a planned batch has already been paid for.
        paid (min used (get-in state [:owned good] 0))
        next (-> state
                 (assoc-in [:stock good] (- held used))
                 (update-in [:owned good] (fnil - 0) paid)
                 (update :cost + (* paid (get unit-cost good 0))))]
    (if (zero? missing)
      [next]
      (concat (when-let [purchase (buy context next good missing)] [purchase])
              (mapcat #(manufacture context next % missing)
                (filter #(= good (production/output %))
                  (production/methods-by-good good)))
              ;; A shortage of one input need not force purchase of the
              ;; whole lot.
              (when (and (> missing 1)
                         (knowledge/known? citizen good)
                         (production/workshop-good? good))
                (for [n (partial-purchases context next good missing)
                      :let [purchase (buy context next good n)]
                      :when purchase
                      option (manufacture context purchase good (- missing n))]
                  option))))))

(defn plan
  "Compare feasible batches and purchases, returning the first action to take."
  ([town citizen good quantity available? offer]
   (plan town citizen good quantity available? offer {}))
  ([town citizen good quantity available? offer context]
   (let [stock (or (:tomorrow context) (household/stock town citizen))
         costs (or (:costs context) (household/stock-costs town citizen))
         unit-cost (into {}
                         (for [[item n] stock
                               :when (pos? n)]
                           [item
                            (if-let [cost (costs item)]
                              (/ cost n)
                              (trade/expected-price citizen :buy item))]))
         ctx {:town town,
              :citizen citizen,
              :rate (hourly-value town citizen),
              :forecast (tax/forecast-output town citizen),
              :unit-cost unit-cost,
              :coins (:household/coins (d/entity town
                                                 [:household/id
                                                  (:citizen/household citizen)])
                                       0),
              :available? (memoize available?),
              :offer (memoize offer)}
         start {:stock stock,
                :owned stock,
                :cost 0,
                :cash 0,
                :hours 0,
                :carry (:carry context {})}]
     (some-> (first (sort-by (juxt :cost :cash :hours)
                             (choices ctx start good quantity)))
             (select-keys [:step :cost :cash :hours])))))
