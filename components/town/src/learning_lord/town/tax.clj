(ns learning-lord.town.tax
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.lots :as lots]
            [learning-lord.town.household :as household]
            [learning-lord.town.report :as report]
            [learning-lord.town.treasury :as treasury]))

(def taxable-goods (vec (sort (keys goods/grams))))

(defn- policies [town] (:v (first (d/datoms town :aevt :town/policies))))

(defn policy [town scope kind] (get (policies town) [scope kind]))

(defn set-policy
  [town scope kind rule]
  (when (and (#{:import-tariff :export-tariff} kind) (not= scope :domain))
    (throw (ex-info "Tariffs are set at the domain level" {})))
  (when-not (and (#{:wealth :revenue :socage :import-tariff :export-tariff}
                  kind)
                 (or (= scope :domain)
                     (and (vector? scope)
                          (= 2 (count scope))
                          (#{:profession :household} (first scope))
                          (keyword? (second scope)))))
    (throw (ex-info "Invalid tax scope or kind" {})))
  (when rule
    (when-not (and (number? (:rate rule)) (<= 0 (:rate rule) 100))
      (throw (ex-info "Enter a percentage between 0 and 100" {})))
    (when (and (= kind :socage)
               (not= :all (:goods rule))
               (not (and (set? (:goods rule))
                         (every? goods/grams (:goods rule)))))
      (throw (ex-info "Choose the goods subject to socage" {}))))
  (let [rules (or (policies town) {})
        key [scope kind]]
    (d/db-with town
               [{:town/id :town,
                 :town/policies
                   (if rule (assoc rules key rule) (dissoc rules key))}])))

(defn- owner [payer] (or (:household/id payer) (:citizen/household payer)))

(defn- profession
  [town payer]
  (or (:household/profession payer)
      (:citizen/profession payer)
      (when-let [id (:household/id payer)]
        (:citizen/profession (first (household/members town id))))))

(defn policy-keys
  [id trade kind]
  [[[:household id] kind] [[:profession trade] kind] [:domain kind]])

(defn effective
  [town payer kind]
  (let [id (owner payer)]
    (or (when (not= household/estate-id id)
          (when-let [rules (policies town)]
            (some rules (policy-keys id (profession town payer) kind))))
        {:rate 0})))

(def ^:private levy-period 14)

(defn register
  [town]
  (let [day (calendar/calendar-day
              (:town/time-ms (d/entity town [:town/id :town]) 0))]
    {:next-levy (* levy-period (inc (quot (dec day) levy-period))),
     :rules (or (policies town) {}),
     :household-names (into {}
                            (for [{:keys [e v]}
                                    (d/datoms town :aevt :household/name)]
                              [(:household/id (d/entity town e)) v])),
     :households (into (sorted-map)
                       (for [{:keys [e v]} (d/datoms town :aevt :household/id)
                             :when (not= v household/estate-id)]
                         [v (profession town (d/entity town e))]))}))

(defn- share [{:keys [rate]}] (- 1 (/ (rationalize rate) 100)))

(defn revenue-share [town citizen] (share (effective town citizen :revenue)))

(defn output-share
  [{:keys [goods], :as rule} good]
  (if (or (= goods :all) (contains? goods good)) (share rule) 1))

(defn gross-price
  [net retained]
  (when (pos? retained)
    (let [gross (/ net retained)]
      (if (ratio? gross)
        (inc (quot (numerator gross) (denominator gross)))
        gross))))

(defn- split-tax
  [amount retained carry]
  (let [due (+ carry (* amount (- 1 retained)))
        tax (min amount (long due))]
    [tax (- due tax)]))

(defn forecast-output
  [town citizen]
  (let [rule (effective town citizen :socage)
        pending (household/known-socage town citizen)]
    (fn [carry good quantity]
      (let [[tax remainder] (split-tax quantity
                                       (output-share rule good)
                                       (get carry good (get pending good 0)))]
        [(assoc carry good remainder) (- quantity tax)]))))

(defn- collect
  ([town payer kind good amount retained]
   (collect town payer kind good amount retained nil))
  ([town payer kind good amount retained physical-lots]
   (when (neg? amount) (throw (ex-info "Negative taxable amount" {})))
   (if (or (zero? amount) (= retained 1))
     [town amount]
     (let [lord (d/entity town [:town/id :town])
           path (cond-> [(owner payer) kind] good (conj good))
           carries (:town/tax-carry lord {})
           ;; Carry fractional coins and units across batches and household
           ;; members.
           [tax remainder] (split-tax amount retained (get-in carries path 0))
           tx (cond-> [{:db/id (:db/id lord),
                        :town/tax-carry (assoc-in carries path remainder)}]
                (and (pos? tax) (nil? good)) (conj (treasury/coin-change town
                                                                         tax)))]
       [(cond-> (d/db-with town tx)
          (and (pos? tax) good) (treasury/receive
                                  (owner payer)
                                  good
                                  tax
                                  (when (seq physical-lots)
                                    (first (lots/split physical-lots tax)))))
        (- amount tax)]))))

(defn collect-revenue
  [town citizen gross]
  (collect town citizen :revenue nil gross (revenue-share town citizen)))

(defn quote
  [town citizen kind gross rate]
  (let [carry (get-in (d/entity town [:town/id :town])
                      [:town/tax-carry (owner citizen) kind]
                      0)]
    (first (split-tax gross (share {:rate rate}) carry))))

(defn collect-tariff
  [town citizen kind gross rate]
  (let [[town net] (collect town citizen kind nil gross (share {:rate rate}))]
    [town (- gross net)]))

(defn collect-output
  ([town citizen good quantity] (collect-output town citizen good quantity nil))
  ([town citizen good quantity physical-lots]
   (let [share (output-share (effective town citizen :socage) good)
         [after kept]
           (collect town citizen :socage good quantity share physical-lots)
         tax-quantity (- quantity kept)
         taxed (when (seq physical-lots)
                 (first (lots/split physical-lots tax-quantity)))
         after (if (identical? town after)
                 after
                 (household/observe-socage after citizen good))]
     (if (seq physical-lots) [after kept taxed] [after kept]))))

(defn- levy
  [town {:keys [e]}]
  (let [purse (d/entity town e)
        coins (:household/coins purse 0)
        [town left] (collect town
                             purse
                             :wealth
                             nil
                             coins
                             (share (effective town purse :wealth)))]
    (if (= coins left)
      town
      (d/db-with town [(report/payment purse {:wealth-tax (- left coins)})]))))

(defn finish-day
  [town day]
  (if (and (pos? day)
           (zero? (mod day levy-period))
           (> day (:town/last-tax-day (d/entity town [:town/id :town]) 0)))
    (-> (reduce levy town (d/datoms town :aevt :household/id))
        (d/db-with [{:town/id :town, :town/last-tax-day day}]))
    town))
