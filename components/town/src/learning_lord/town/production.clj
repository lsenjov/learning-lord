(ns learning-lord.town.production
  (:require [learning-lord.town.kitchen :as kitchen]
            [learning-lord.town.industry :as industry]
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
     :firewood {:inputs {:logs 1},
                :quantity 10,
                :hours 1,
                :profession :woodcutter,
                :joint {:bark 1000}},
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
              :workstation :sawbench,
              :joint {:bark 1000}},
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

(declare good-hours)

(defn outputs
  [recipe-id]
  (let [{:keys [quantity joint]} (recipes recipe-id)]
    (merge {(output recipe-id) quantity} joint)))

(defn finishing-outputs
  "Only the final stage produces stock at its current deadline."
  [citizen]
  (let [{:keys [kind good complete-ms lot]} (:citizen/action citizen)
        project (or (:citizen/cold-project citizen) (:citizen/project citizen))]
    (when (and (= :craft kind)
               complete-ms
               (or (nil? project)
                   (and (= (inc (:index project)) (count (:stages project)))
                        (not (:experiment? project)))))
      (if lot {(:good lot) (:kcal lot)} (outputs good)))))

(defn proceeds
  [recipe-id sell-prices]
  (reduce-kv (fn [total good quantity]
               (+ total (* quantity (get sell-prices good 0))))
             0
             (outputs recipe-id)))

(def baseline-output-weights
  {:meat 1/100, :hide 30, :tallow 1/100, :firewood 5, :planks 10, :bark 1/500})

(defn- output-weights
  [retained]
  (let [weighted (into {}
                       (map (fn [[good quantity]]
                              [good
                               (* quantity
                                  (get baseline-output-weights good 1))]))
                       retained)
        total (reduce + (vals weighted))]
    (if (pos? total)
      (into {} (map (fn [[good weight]] [good (/ weight total)]) weighted))
      {})))

(def unit-shares
  (into {}
        (for [[recipe _] recipes
              :let [batch (outputs recipe)]
              [good share] (output-weights batch)]
          [[recipe good] (/ share (batch good))])))

(defn complete-batch
  [inventory costs buy-prices recipe-id total-input-cost retained citizen
   hourly-rate]
  (let [labour-cost (* hourly-rate (good-hours citizen recipe-id))
        total-cost (+ total-input-cost labour-cost)]
    (reduce-kv
      (fn [[stock basis] good quantity]
        (if (pos? quantity)
          (let [basis (if (or (contains? basis good) (zero? (get stock good 0)))
                        basis
                        (assoc basis
                          good (* (get stock good) (get buy-prices good 0))))]
            (goods/add-stock stock
                             basis
                             good
                             quantity
                             (* total-cost
                                (get (output-weights retained) good 0))))
          [stock basis]))
      [inventory costs]
      retained)))

(def methods-by-good
  (reduce (fn [methods id]
            (reduce #(update %1 %2 (fnil conj []) id)
              methods
              (keys (outputs id))))
    {}
    (sort (keys recipes))))
(def workstation-recipes
  (vec (for [[id {:keys [workstation]}] recipes
             :when (and workstation
                        (not (#{:forest :clay-deposit :mine :quarry
                                :fishing-spot}
                              workstation)))]
         id)))

(def minimum-hourly-return 20)


(defn batch-hours
  [citizen good batch]
  (if-let [stages (:stages batch)]
    (skills/staged-hours citizen good stages)
    (/ (skills/hours-ms (skills/good-hours citizen good (:hours batch)))
       3600000)))

(defn good-hours [citizen good] (batch-hours citizen good (recipes good)))

(defn stock-hours
  [good quantity]
  (if-let [recipe (recipes good)]
    (* quantity (/ (:hours recipe) (:quantity recipe)))
    0))

(defn workshop-good?
  [good]
  (and (not (:practice-only? (recipes good)))
       (not (#{:farmer :woodcutter :domestic} (:profession (recipes good))))))

(defn- owned-cost
  [inventory costs buy-prices good quantity]
  (if (contains? costs good)
    (goods/stock-cost inventory costs good quantity)
    (* quantity (get buy-prices good 0))))

(defn own-target
  [{:keys [needs materials ingredients]} good]
  (let [inputs (get ingredients good)
        home (+ (get inputs 0 0) (get inputs 1 0))]
    ;; A promise of material for a household job restates its input target.
    ((if (contains? materials good) max +) (get needs good 0) home)))

(defn- demand-priority
  [{:keys [committed sales started ingredients advance], :as context} good held]
  (let [inputs (get ingredients good)
        own (own-target context good)
        advance-target (+ own (get advance good 0) (get inputs 3/2 0))
        desired
          (+ advance-target (get-in sales [good :sales] 0) (get inputs 2 0))
        trial (+ desired (get inputs 3 0))]
    (cond (< held (get inputs 0 0)) [0 own]
          (< held own) [(if (contains? committed good) 0 1) own]
          (< held advance-target) [3/2 advance-target]
          (< held desired) [2 desired]
          (< held trial) [3 trial]
          (and (zero? held)
               (not (contains? started good))
               (get-in sales [good :trial?] true))
            [3 0])))

(defn- input-priority
  [context target inventory]
  (reduce min
    3
    (keep #(first (demand-priority context % (get inventory % 0)))
          (keys (outputs target)))))

(defn- reserved-input
  [{:keys [needs materials ingredients advance]} good priority]
  (+ (if (contains? materials good) 0 (get needs good 0))
     (if (>= priority 3/2) (get advance good 0) 0)
     (reduce-kv (fn [held purpose required]
                  (if (< purpose priority) (+ held required) held))
                0
                (get ingredients good))))

(defn- usable-input
  [context priority good n]
  (max 0
       (- n
          (long (Math/ceil (double (reserved-input context good priority)))))))

(defn- input-costs
  [{:keys [sales resale sale-floor-kcal], :as context} target inventory costs
   buy-prices inputs]
  (let [priority (input-priority context target inventory)
        ;; Food inputs share one saleable surplus. Value the best sales
        ;; first.
        rate (fn [good]
               (let [kcal (food/kcal-per-unit good)]
                 (if (pos? kcal) (/ (get resale good 0) kcal) 0)))
        limited? (and sale-floor-kcal
                      (some #(and (contains? resale %)
                                  (pos? (food/kcal-per-unit %)))
                            (keys inputs)))
        surplus (when limited?
                  (max 0 (- (food/carried-kcal inventory) sale-floor-kcal)))
        goods (cond->> (keys inputs) limited? (sort-by rate >))]
    (first
      (reduce
        (fn [[values surplus] good]
          (let [quantity (get inputs good)
                available
                  (usable-input context priority good (get inventory good 0))
                held (min quantity available)
                kcal (food/kcal-per-unit good)
                saleable (if (and surplus (pos? kcal))
                           (min available (quot surplus kcal))
                           available)
                expected
                  (if (contains? resale good) (get-in sales [good :sales] 0) 0)
                displaced (- (min expected saleable)
                             (min expected (max 0 (- saleable held))))
                value (+ (owned-cost inventory
                                     costs
                                     buy-prices
                                     good
                                     (- held displaced))
                         (* displaced (get resale good 0))
                         (* (- quantity held) (get buy-prices good 0)))]
            [(assoc values good value)
             (when surplus (- surplus (* kcal displaced)))]))
        [{} surplus]
        goods))))

(declare input-stock)

(defn- projected-meal
  [worker method stock]
  (when-let [plan (and (:stages (recipes method)) (:ingredient-plan worker))]
    (plan method stock)))

(defn hourly-return
  ([citizen good inventory costs buy-prices sell-prices extra-hours]
   (hourly-return citizen
                  good
                  inventory
                  costs
                  buy-prices
                  sell-prices
                  extra-hours
                  {}))
  ([citizen good inventory costs buy-prices sell-prices extra-hours context]
   (let [recipe (recipes good)
         batch (when (:stages recipe)
                 (or (projected-meal citizen
                                     good
                                     (input-stock context good inventory))
                     (kitchen/resolve-batch
                       recipe
                       (merge-with max
                                   inventory
                                   (select-keys (:inputs recipe)
                                                [:firewood :charcoal]))
                       #(get buy-prices % 0))))
         buy-prices (merge buy-prices (:quotes batch))
         values (input-costs context
                             good
                             inventory
                             costs
                             buy-prices
                             (:inputs (or batch recipe)))
         input-value (reduce + (vals values))]
     (/ (- (if batch
             (* (:quantity batch) (get sell-prices (output good) 0))
             (proceeds good sell-prices))
           input-value)
        (+ (batch-hours citizen good (if (:stages batch) batch recipe))
           extra-hours)))))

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
                       (not (:practice-only? recipe))
                       (not= :woodcutter profession)
                       (not= good :sheep))
            :let [crop? (= :farmer profession)
                  extra (if crop? extra-hours 0)
                  output-goods (keys (outputs good))
                  held-map (if crop? (:expected context inventory) inventory)
                  home-food? (and crop?
                                  (< (get held-map (output good) 0)
                                     (get-in context [:needs good] 0))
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
                                        extra
                                        context))
                  candidate-scores
                    (keep (fn [target-output]
                            (some-> (score context
                                           target-output
                                           (get held-map target-output 0)
                                           rate)
                                    (assoc 3 good)))
                          output-goods)
                  result (first (sort candidate-scores))]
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
  [context target inventory]
  (let [priority (input-priority context target inventory)]
    (reduce-kv (fn [stock good n]
                 (let [usable (usable-input context priority good n)]
                   (if (= n usable) stock (assoc stock good usable))))
               inventory
               inventory)))

(defn next-job
  ([good inventory] (next-job (:profession (recipes good)) good inventory))
  ([worker good inventory]
   (let [batch (projected-meal worker good inventory)
         missing (or (:missing batch) (missing-inputs good inventory))
         intermediate (first (sort (filter
                                     #(and (knowledge/known? worker %)
                                           (or (= (:profession (recipes good))
                                                  (:profession (recipes %)))
                                               (and (workshop-good? %)
                                                    (workshop-good? good))))
                                     (keys missing))))]
     (if intermediate
       (next-job worker intermediate inventory)
       (assoc batch
         :good good
         :missing missing)))))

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
   (let [goods-map {(output good) quantity}]
     (complete-batch inventory
                     costs
                     buy-prices
                     good
                     input-cost
                     goods-map
                     citizen
                     hourly-rate))))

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
         (let [{:keys [good missing inputs quantity], :as job}
                 (next-job worker target (input-stock context target inventory))
               recipe (recipes good)
               labour (good-hours worker good)
               hours (+ hours labour)]
           (if (> hours 12)
             plan
             (let [buy-prices (merge buy-prices (:quotes job))
                   owned (merge-with - (or inputs (:inputs recipe)) missing)
                   [stock basis actual-owned-costs]
                     (remove-inputs inventory costs buy-prices owned)
                   owned-costs (input-costs context
                                            target
                                            inventory
                                            costs
                                            buy-prices
                                            owned)
                   expected-purchases
                     (reduce-kv (fn [total input quantity]
                                  (+ total
                                     (* quantity (get buy-prices input 0))))
                                0
                                missing)
                   [carry retained]
                     (reduce-kv
                       (fn [[carry retained] output quantity]
                         (let [[carry kept] (forecast carry output quantity)]
                           [carry (assoc retained output kept)]))
                       [carry {}]
                       (if quantity {(output good) quantity} (outputs good)))
                   [stock basis] (if (some pos? (vals retained))
                                   (complete-batch
                                     stock
                                     basis
                                     buy-prices
                                     good
                                     (+ (reduce + (vals actual-owned-costs))
                                        expected-purchases)
                                     retained
                                     worker
                                     minimum-hourly-return)
                                   [stock basis])]
               (recur stock
                      carry
                      (conj started (output good))
                      basis
                      hours
                      (conj plan
                            (cond-> (assoc job :owned-costs owned-costs)
                              (:track-purpose? context) (assoc :priority
                                                          (first score))
                              (not= labour (:hours recipe)) (assoc :labour-hours
                                                              labour)))))))
         plan)))))
