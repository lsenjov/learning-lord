(ns learning-lord.town.production
  (:require [learning-lord.town.industry :as industry]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]))

(def recipes
  (merge
    industry/recipes
    {:potatoes {:inputs {}, :quantity 3000, :hours 7/2, :profession :farmer},
     :onions {:inputs {}, :quantity 6000, :hours 7/2, :profession :farmer},
     :flax {:inputs {}, :quantity 1000, :hours 7/2, :profession :farmer},
     :clay {:inputs {},
            :quantity 5000,
            :hours 1,
            :profession :potter,
            :workstation :clay-deposit},
     :bowl {:inputs {:clay 2000, :firewood 1},
            :quantity 4,
            :hours 2,
            :profession :potter,
            :workstation :kiln},
     :water-jug {:inputs {:clay 3000, :firewood 1},
                 :quantity 2,
                 :hours 2,
                 :profession :potter,
                 :workstation :kiln},
     :thread {:inputs {:flax 200}, :quantity 5, :hours 1, :profession :weaver},
     :gather-firewood {:inputs {},
                       :output :firewood,
                       :quantity 1,
                       :hours 1/3,
                       :profession :domestic,
                       :workstation :forest,
                       :tradable? false},
     :firewood
       {:inputs {:logs 1}, :quantity 10, :hours 1, :profession :woodcutter},
     :logs {:inputs {},
            :quantity 1,
            :hours 1/4,
            :profession :woodcutter,
            :workstation :forest,
            :tradable? false},
     :planks {:inputs {:logs 1},
              :quantity 2,
              :hours 1/4,
              :profession :woodcutter,
              :workstation :sawbench},
     :cloth {:inputs {:thread 6},
             :quantity 2,
             :hours 1,
             :profession :weaver,
             :workstation :loom},
     :clothing-block {:inputs {:cloth 1, :thread 1},
                      :quantity 1,
                      :hours 1,
                      :profession :tailor},
     :garment {:inputs {:clothing-block 6, :thread 1},
               :quantity 1,
               :hours 1,
               :profession :tailor}}))

(defn output [recipe] (:output (recipes recipe) recipe))

(def methods-by-good (group-by output (sort (keys recipes))))
(def workstation-recipes
  (vec (for [[id {:keys [workstation]}] recipes
             :when (and workstation
                        (not (#{:forest :clay-deposit :mine :quarry
                                :fishing-spot}
                              workstation)))]
         id)))

(def minimum-hourly-return 20)


(defn good-hours
  [citizen good]
  (/ (skills/hours-ms (skills/good-hours citizen good (:hours (recipes good))))
     3600000))

(defn stock-hours
  [good quantity]
  (if-let [recipe (recipes good)]
    (* quantity (/ (:hours recipe) (:quantity recipe)))
    0))

(defn workshop-good?
  [good]
  (not (#{:farmer :woodcutter :domestic} (:profession (recipes good)))))

(defn- owned-cost
  [inventory costs buy-prices good quantity]
  (if (contains? costs good)
    (goods/stock-cost inventory costs good quantity)
    (* quantity (get buy-prices good 0))))

(defn- input-cost
  [inventory costs buy-prices good quantity]
  (let [held (min quantity (get inventory good 0))]
    (+ (owned-cost inventory costs buy-prices good held)
       (* (- quantity held) (get buy-prices good 0)))))

(defn hourly-return
  [citizen good inventory costs buy-prices sell-prices extra-hours]
  (let [{:keys [inputs quantity]} (recipes good)
        input-value
          (reduce-kv (fn [total input amount]
                       (+ total
                          (input-cost inventory costs buy-prices input amount)))
                     0
                     inputs)]
    (/ (- (* quantity (get sell-prices (output good) 0)) input-value)
       (+ (good-hours citizen good) extra-hours))))

(defn- demand-priority
  [{:keys [needs committed materials sales started ingredients]} good held]
  (let [inputs (get ingredients good)
        home (+ (get inputs 0 0) (get inputs 1 0))
        ;; Material promises restate an existing input target. Independent
        ;; uses of the same stock, including sales, are additive.
        own ((if (contains? materials good) max +) (get needs good 0) home)
        desired (+ own (get-in sales [good :sales] 0) (get inputs 2 0))
        trial (+ desired (get inputs 3 0))]
    (cond (< held (get inputs 0 0)) [0 own]
          (< held own) [(if (contains? committed good) 0 1) own]
          (< held desired) [2 desired]
          (< held trial) [3 trial]
          (and (zero? held)
               (not (contains? started good))
               (get-in sales [good :trial?] true))
            [3 0])))

(defn score
  "Order by purpose, then coverage per coin earned per active hour."
  [{:keys [share], :as context, :or {share (constantly 1)}} good held earnings]
  (let [[priority desired] (demand-priority context good held)]
    (when (and priority
               (pos? (share good))
               (or (< priority 2) (>= earnings minimum-hourly-return)))
      [priority (if (= 2 priority) (/ held desired earnings) 0) (- earnings)
       good])))

(defn options
  [worker inventory costs buy-prices sell-prices extra-hours context]
  (let [known (knowledge/known worker)]
    (sort
      (for [[good {:keys [profession quantity], :as recipe}] recipes
            :when (and (known good)
                       (:tradable? recipe true)
                       (not= :woodcutter profession))
            :let [crop? (= :farmer profession)
                  extra (if crop? extra-hours 0)
                  held (get (if crop? (:expected context inventory) inventory)
                            (output good)
                            0)
                  home-food? (and crop?
                                  (< held (get-in context [:needs good] 0))
                                  (pos? (food/kcal-per-unit good)))
                  rate (if home-food?
                         (/ (* quantity
                               (food/kcal-per-unit good)
                               ((:share context) good))
                            (+ (good-hours worker good) extra))
                         (hourly-return worker
                                        good
                                        inventory
                                        costs
                                        buy-prices
                                        sell-prices
                                        extra))
                  result (some-> (score context (output good) held rate)
                                 (assoc 3 good))]
            :when result]
        result))))

(defn ranked-jobs
  ([worker inventory prices] (ranked-jobs worker inventory prices 0))
  ([worker inventory prices extra-hours]
   (ranked-jobs worker inventory {} prices prices extra-hours))
  ([worker inventory costs buy-prices sell-prices extra-hours]
   (ranked-jobs worker inventory costs buy-prices sell-prices extra-hours {}))
  ([worker inventory costs buy-prices sell-prices extra-hours context]
   (mapv last
     (options worker
              inventory
              costs
              buy-prices
              sell-prices
              extra-hours
              context))))

(defn missing-inputs
  [good inventory]
  (into {}
        (keep (fn [[input quantity]]
                (let [shortfall (- quantity (get inventory input 0))]
                  (when (pos? shortfall) [input shortfall]))))
        (:inputs (recipes good))))

(defn input-stock
  "Set aside higher-priority needs before allocating inputs to a recipe."
  [{:keys [needs sales materials ingredients], :as context} target inventory]
  (let [priority
          (or (first (demand-priority context target (get inventory target 0)))
              3)]
    (reduce-kv
      (fn [stock good n]
        (let [direct (+ (if (contains? materials good) 0 (get needs good 0))
                        (if (< priority 2) 0 (get-in sales [good :sales] 0)))
              reserved (reduce-kv
                         (fn [held purpose required]
                           (if (< purpose priority) (+ held required) held))
                         direct
                         (get ingredients good {}))]
          (if (pos? reserved)
            (assoc stock
              good (max 0 (- n (long (Math/ceil (double reserved))))))
            stock)))
      inventory
      inventory)))

(defn next-job
  ([good inventory] (next-job (:profession (recipes good)) good inventory))
  ([worker good inventory]
   (let [missing (missing-inputs good inventory)
         intermediate (first (sort (filter
                                     #(and (knowledge/known? worker %)
                                           (or (= (:profession (recipes good))
                                                  (:profession (recipes %)))
                                               (and (workshop-good? %)
                                                    (workshop-good? good))))
                                     (keys missing))))]
     (if intermediate
       (next-job worker intermediate inventory)
       {:good good, :missing missing}))))

(defn- remove-inputs
  [inventory costs buy-prices quantities]
  (reduce-kv (fn [[inventory costs removed] input quantity]
               (let [cost (owned-cost inventory costs buy-prices input quantity)
                     [stock basis]
                       (if (pos? quantity)
                         (goods/remove-stock inventory costs input quantity)
                         [inventory costs])]
                 [stock basis (assoc removed input cost)]))
             [inventory costs {}]
             quantities))

(defn commit-inputs
  ([inventory costs good] (commit-inputs inventory costs {} good))
  ([inventory costs buy-prices good]
   (let [[stock basis removed]
           (remove-inputs inventory costs buy-prices (:inputs (recipes good)))]
     [stock basis (reduce + (vals removed))])))

(defn complete-job
  ([inventory costs good input-cost]
   (complete-job inventory costs {} good input-cost))
  ([inventory costs buy-prices good input-cost]
   (complete-job inventory
                 costs
                 buy-prices
                 good
                 input-cost
                 (:quantity (recipes good))))
  ([inventory costs buy-prices good input-cost quantity]
   (complete-job inventory costs buy-prices good input-cost quantity nil))
  ([inventory costs buy-prices good input-cost quantity citizen]
   (complete-job inventory
                 costs
                 buy-prices
                 good
                 input-cost
                 quantity
                 citizen
                 minimum-hourly-return))
  ([inventory costs buy-prices good input-cost quantity citizen hourly-rate]
   (let [hours (good-hours citizen good)
         good (output good)
         costs (if (and (not (contains? costs good))
                        (pos? (get inventory good 0)))
                 (assoc costs
                   good (owned-cost inventory
                                    costs
                                    buy-prices
                                    good
                                    (get inventory good)))
                 costs)]
     (goods/add-stock inventory
                      costs
                      good
                      quantity
                      (+ input-cost (* hourly-rate hours))))))

(defn material-plan
  ([worker inventory prices] (material-plan worker inventory prices nil))
  ([worker inventory prices first-target]
   (material-plan worker inventory {} prices prices first-target))
  ([worker inventory costs buy-prices sell-prices first-target]
   (material-plan worker
                  inventory
                  costs
                  buy-prices
                  sell-prices
                  first-target
                  (fn [carry _ n] [carry n])))
  ([worker inventory costs buy-prices sell-prices first-target forecast]
   (material-plan worker
                  inventory
                  costs
                  buy-prices
                  sell-prices
                  first-target
                  forecast
                  {}))
  ([worker inventory costs buy-prices sell-prices first-target forecast context]
   (loop [inventory inventory
          carry (:carry context {})
          started (set (keys (filter (comp pos? val) inventory)))
          costs costs
          hours 0
          plan []]
     (let [ranked (filter #(workshop-good? (last %))
                    (options worker
                             inventory
                             costs
                             buy-prices
                             sell-prices
                             0
                             (assoc context :started started)))
           score (or (when (and (empty? plan) first-target)
                       (some #(when (= first-target (last %)) %) ranked))
                     (first ranked))
           target (last score)]
       (if target
         (let [{:keys [good missing]}
                 (next-job worker target (input-stock context target inventory))
               recipe (recipes good)
               labour (good-hours worker good)
               hours (+ hours labour)]
           (if (> hours 12)
             plan
             (let [owned (merge-with - (:inputs recipe) missing)
                   [stock basis owned-costs]
                     (remove-inputs inventory costs buy-prices owned)
                   expected-purchases
                     (reduce-kv (fn [total input quantity]
                                  (+ total
                                     (* quantity (get buy-prices input 0))))
                                0
                                missing)
                   [carry kept]
                     (forecast carry (output good) (:quantity recipe))
                   [stock basis] (if (pos? kept)
                                   (complete-job stock
                                                 basis
                                                 buy-prices
                                                 good
                                                 (+ (reduce +
                                                      (vals owned-costs))
                                                    expected-purchases)
                                                 kept
                                                 worker)
                                   [stock basis])]
               (recur stock
                      carry
                      (conj started (output good))
                      basis
                      hours
                      (conj plan
                            (cond-> {:good good,
                                     :missing missing,
                                     :owned-costs owned-costs}
                              (:track-purpose? context) (assoc :priority
                                                          (first score))
                              (not= labour (:hours recipe)) (assoc :labour-hours
                                                              labour)))))))
         plan)))))
