(ns learning-lord.town.economy
  (:require
    [learning-lord.town.kitchen :as kitchen]
    [learning-lord.town.study :as study]
    [learning-lord.town.lots :as lots]
    [learning-lord.town.project :as project]
    [learning-lord.town.needs :as needs]
    [learning-lord.town.requirement :as requirement]
    [learning-lord.town.calendar :as calendar]
    [learning-lord.town.tools :as tools]
    [learning-lord.town.benefits :as benefits]
    [learning-lord.town.flock :as flock]
    [learning-lord.town.supply :as supply]
    [learning-lord.town.industry :as industry]
    [learning-lord.town.equipment :as equipment]
    [learning-lord.town.resources :as resources]
    [learning-lord.town.availability :as availability]
    [learning-lord.town.demand :as demand]
    [learning-lord.town.decision :as decision]
    [learning-lord.town.water :as water]
    [learning-lord.town.trade-experience :as experience]
    [learning-lord.town.demand-sales :as sales]
    [learning-lord.town.farming :as farming]
    [learning-lord.town.workload :as workload]
    [learning-lord.town.domestic :as domestic]
    [learning-lord.town.commitments :as plans]
    [learning-lord.town.knowledge :as knowledge]
    [learning-lord.town.tax :as tax]
    [datascript.core :as d]
    [learning-lord.town.woodland :as woodland]
    [learning-lord.town.construction :as construction]
    [learning-lord.town.food :as food]
    [learning-lord.town.goods :as goods]
    [learning-lord.town.household :as household]
    [learning-lord.town.navigation :as navigation]
    [learning-lord.town.pricing :as pricing]
    [learning-lord.town.production :as production]
    [learning-lord.town.speech :as speech]
    [learning-lord.town.skills :as skills]
    [learning-lord.town.trade :as trade]))

(defn- prices
  ([citizen side] (prices citizen side (keys pricing/starting-prices)))
  ([citizen side goods]
   (into {}
         (map (fn [good] [good (trade/expected-price citizen side good)]))
         goods)))

(def ^:private crops
  (into []
        (keep (fn [[good recipe]] (when (= :farmer (:profession recipe)) good)))
        production/recipes))

(defn- sale-prices
  [town citizen goods]
  (let [net (tax/revenue-share town citizen)
        sales (get-in citizen [:citizen/trade-memory :prices :sell])]
    (into {}
          (for [good goods
                :let [price (trade/expected-price citizen :sell good)
                      {:keys [clearance? coins quantity]} (get sales good)]]
            ;; Do not count on earning more than the last clearance sale.
            [good
             (* net (if clearance? (min price (/ coins quantity)) price))]))))

;; Socage applies to new output. It was already paid on held ingredients.
(defn- proceeds
  ([town citizen] (proceeds town citizen (keys pricing/starting-prices)))
  ([town citizen goods]
   (let [sales (sale-prices town citizen goods)
         socage (tax/effective town citizen :socage)]
     (if (zero? (:rate socage))
       sales
       (reduce-kv (fn [net good price]
                    (assoc net good (* price (tax/output-share socage good))))
                  {}
                  sales)))))

(defn- now [town] (:town/time-ms (d/entity town [:town/id :town]) 0))

(defn- balance [town citizen] (household/known-balance town citizen))

(defn- equipped
  [town citizen]
  (into {}
        (for [item (concat (filter #(equipment/shared-goods (:good %))
                             (vals (:household/items
                                     (household/known-purse town citizen))))
                           (remove #(equipment/shared-goods (:good %))
                             (vals (:household/items
                                     (household/purse town citizen)))))
              :when (and (pos? (:remaining item))
                         (equipment/assigned? citizen item))]
          [(:good item) (:remaining item)])))

(defn- personal-limit [citizen good] (trade/expected-price citizen :buy good))

(defn- can-shop?
  [town citizen time good]
  (and (plans/available? citizen good time) (pos? (balance town citizen))))

(defn- purchase
  [town citizen time good quantity]
  (when (can-shop? town citizen time good)
    (trade/decision town citizen time good quantity)))

(defn- supplier-question
  [good purpose quantity time]
  {:type :supplier,
   :good good,
   :cause {:kind :no-supplier,
           :purpose purpose,
           :wanted quantity,
           :time-ms time,
           :text (str "Could not find anyone who can supply "
                      (speech/goods good nil)
                      ".")}})

(declare workstation-job blocked-station opportunity-rate)

(defn- forage-rate
  [town citizen]
  (when (knowledge/known? citizen :forage)
    (let [room (household/room-geometry town)
          distances
            (for [place (vals (:citizen/discovered-places citizen))
                  :when (= :forest (:kind place))
                  :let [forest (d/entity town [:place/id (:id place)])
                        spot
                          (if (:woodland/bounds forest)
                            (woodland/work-spot town citizen forest :forage nil)
                            (:position place))]
                  :when spot]
              (navigation/path-distance room (:citizen/position citizen) spot))
          rule (tax/effective town citizen :socage)]
      (when (seq distances)
        (/ (* 4
              (food/carried-kcal
                (into {}
                      (for [[good n] food/harvest]
                        [good (* n (tax/output-share rule good))]))))
           (+ 1 (/ (apply min distances) (* 1.4 3600))))))))

(defn- buying-rate
  [town citizen time]
  (let [wage (domestic/hourly-value town citizen)]
    (when (pos? wage)
      (reduce max
        0
        (for [good food/edible
              :let [price (trade/remembered-price citizen :buy good)
                    kcal (food/kcal-per-unit good)
                    n (long (Math/ceil (double (/ food/provision-kcal kcal))))]
              :when (and price
                         (pos? price)
                         (<= (* n price) (balance town citizen)))
              :let [action (purchase town citizen time good n)
                    seller (:seller action)]
              :when (and seller
                         (get-in citizen [:citizen/trade-memory :people seller])
                         (not= :out-of-stock
                               (get
                                 (experience/supplier-reports citizen time good)
                                 seller)))
              :let [distance (navigation/path-distance
                               (household/room-geometry town)
                               (:citizen/position citizen)
                               (:position action))
                    hours (+ (/ distance (* 1.4 3600))
                             (/ (* 6 trade/turn-ms) 3600000)
                             (/ (* n (or (:quote action) price)) wage))]]
          (/ (* n kcal) hours))))))

(defn hauling-hours
  [town citizen well]
  (let [sections (vals (:citizen/fields citizen))]
    (if (and well (seq sections))
      (let [room (household/room-geometry town)
            travel
              (fn [section]
                (let [distance (navigation/path-distance room
                                                         (:position section)
                                                         (:position well))]
                  (long (Math/ceil (* 1000.0 (/ (- distance 1e-9) 1.4))))))]
        (/ (* 6 (transduce (map travel) + sections))
           (* 3600000 (count sections))))
      0)))

(declare workshop-options shortages)

(defn- compute-production-context
  [town citizen time]
  (let [context (demand/context town citizen time)
        members (household/member-count town citizen)
        resale (for [[good {:keys [sales]}] (:sales context)
                     :when (and (pos? sales)
                                (availability/seller-knows-good? citizen good))]
                 good)]
    (assoc context
      :decision-ms time
      :resale (sale-prices town citizen resale)
      :sale-floor-kcal (* members availability/stock-floor-kcal)
      :ingredients (plans/announced-inputs citizen time))))

(defn production-context
  [town citizen time]
  (decision/reuse town citizen time compute-production-context))

(defn crop-options
  [town citizen time extra-hours]
  (let [context (production-context town citizen time)
        prices (proceeds town citizen crops)
        alternative (delay (max (or (forage-rate town citizen) 0)
                                (or (buying-rate town citizen time) 0)))]
    (filter (fn [[priority _ cost good]]
              (and (farming/yields good)
                   (or (not= 1 priority)
                       (zero? (food/kcal-per-unit good))
                       (>= (- cost) @alternative))))
      (production/options citizen
                          (:tomorrow context)
                          {}
                          prices
                          prices
                          extra-hours
                          context))))

(defn crop-order
  [town citizen time extra-hours]
  (mapv last (crop-options town citizen time extra-hours)))

(defn- known-foods
  [citizen]
  (let [contacts (vals (get-in citizen [:citizen/trade-memory :people]))
        trades (set (map :profession
                      (concat contacts
                              (vals (:citizen/discovered-places citizen)))))]
    (filter #(or (some #{%} food/staples)
                 (trades (availability/supplier-profession %))
                 (knowledge/known? citizen %)
                 (some (fn [person] (contains? (:goods person) %)) contacts))
      food/edible)))

(declare meal-value)
(defn food-purchase
  [town citizen time]
  (let [needed (supply/food-to-buy town citizen time)
        position (:citizen/position citizen)
        room (household/room-geometry town)
        choices
          (for [good (known-foods citizen)
                :let [kcal (food/kcal-per-unit good)
                      wanted (requirement/food-units needed good)
                      action (purchase town citizen time good wanted)]
                :when action]
            [[(boolean (:warned? action))
              (* (if (and (industry/meals good)
                          (>= (food/carried-kcal (:citizen/inventory citizen))
                              food/provision-kcal)
                          (> (balance town citizen)
                             (* 4 wanted (personal-limit citizen good))))
                   (meal-value citizen time {:good good})
                   1)
                 (/ (or (:quote action) (personal-limit citizen good)) kcal))
              (navigation/path-distance room position (:position action)) good]
             action])]
    (or (when-let [[[_ cost] action] (first (sort-by first choices))]
          (let [rate (max (domestic/hourly-value town citizen)
                          (opportunity-rate town citizen time))]
            (if (and (pos? rate)
                     (pos? cost)
                     (> (or (forage-rate town citizen) 0) (/ rate cost)))
              {:activity :forage}
              (cond-> action
                (= :trade (:kind action)) (assoc :purpose :food)))))
        (when (and (pos? needed) (pos? (balance town citizen)))
          {:activity :explore-commerce,
           :fallback :forage,
           :questions [(supplier-question :potatoes
                                          :food
                                          (requirement/food-units needed
                                                                  :potatoes)
                                          time)]}))))

(defn- batch-fits?
  [citizen good]
  (let [{:keys [inputs quantity]} (production/recipes good)]
    (<= (+ (goods/weight (:citizen/inventory citizen {}))
           (goods/weight (production/outputs good)))
        (+ (goods/capacity :pack) (goods/weight inputs)))))

(defn- craft-site
  [town citizen good]
  (if (:workstation (production/recipes good))
    (workstation-job town
                     citizen
                     good
                     (case good
                       :cloth :weaving-cloth
                       :clay :digging-clay
                       :bowl :making-bowls
                       :water-jug :making-water-jugs
                       :gather-firewood :gathering-firewood
                       :crafting))
    (let [home (:citizen/home citizen)
          place (get (:citizen/discovered-places citizen) home)
          room (household/room-geometry town home)]
      (when-let [position (household/workshop-position room place)]
        (when (navigation/route (household/room-geometry town)
                                (:citizen/position citizen)
                                position)
          {:kind :craft,
           :activity :crafting,
           :good good,
           :position position})))))

(defn craft-location
  [town citizen good]
  (when (batch-fits? citizen good) (craft-site town citizen good)))

(defn- water-short?
  [town citizen good]
  (> (get-in production/recipes [good :water-ml] 0)
     (+ (:citizen/work-water citizen 0)
        (:household/production-water (household/known-purse town citizen) 0))))

(defn- collect-water
  [town citizen good]
  (let [load (min (goods/pack-space citizen :roots)
                  (- (household/production-water-capacity town citizen false)
                     (:household/production-water
                       (household/known-purse town citizen)
                       0)))]
    (when-let [well (water/target town citizen (:citizen/position citizen))]
      (when-let [home (household/home-point town citizen)]
        (if (pos? load)
          {:kind :work-water,
           :activity :fetching-water,
           :stage :fill,
           :load load,
           :position (:position well),
           :well well,
           :home home}
          (household/unload town
                            citizen
                            (:inputs (production/recipes good))))))))

(defn- craft-action
  [town citizen good]
  (when-let [site (craft-site town citizen good)]
    (cond (not (batch-fits? citizen good))
            (household/unload town citizen (:inputs (production/recipes good)))
          (water-short? town citizen good) (some->
                                             (collect-water town citizen good)
                                             (assoc :recipe good))
          (> (:water-ml (production/recipes good) 0)
             (:citizen/work-water citizen 0))
            {:kind :take-water,
             :activity :fetching-water,
             :recipe good,
             :load (- (:water-ml (production/recipes good))
                      (:citizen/work-water citizen 0)),
             :position (household/home-point town citizen)}
          :else site)))

(defn- fetch
  [town citizen good quantity]
  (if (pos? (goods/pack-space citizen good))
    (household/fetch town citizen good quantity)
    (when (pos? (get
                  (household/known-storage-total town citizen :chest/inventory)
                  good
                  0))
      (household/unload town citizen))))

(defn- ingredient-price
  [town citizen stock]
  (let [costs (household/stock-costs town citizen)]
    (fn [good]
      (if (and (pos? (stock good 0)) (contains? costs good))
        (goods/stock-cost stock costs good 1)
        (trade/expected-price citizen :buy good)))))

(defn- missing
  [inputs stock]
  (into {}
        (keep (fn [[g n]]
                (when (> n (get stock g 0)) [g (- n (get stock g 0))])))
        inputs))

(defn- stage-site
  [town citizen method stage]
  (cond (:workstation stage) (craft-site town citizen method)
        (= method :salad) {:kind :craft,
                           :good method,
                           :activity :crafting,
                           :position (:citizen/position citizen)}
        :else (when-let [position (household/home-point town citizen)]
                {:kind :craft,
                 :good method,
                 :activity :crafting,
                 :position position})))

(defn- stage-action
  [town citizen method batch current]
  (let [stage (get (:stages batch) (:index current 0))
        inputs (:inputs stage {})
        pack (:citizen/inventory citizen {})
        needed (missing inputs pack)
        ml (if (:committed? current) 0 (:water-ml stage 0))
        held (:household/production-water (household/known-purse town citizen)
                                          0)
        carried (:citizen/work-water citizen 0)
        required (if current ml (:water-ml batch 0))
        capacity (goods/capacity :pack)
        loaded
          (+ (goods/weight pack) (goods/weight needed) (:grams current 0) ml)
        site (stage-site town citizen method stage)]
    (when site
      (cond (or (> loaded capacity)
                (and (not current)
                     (:grams batch)
                     (> (+ (- loaded (goods/weight inputs) ml) (:grams batch))
                        capacity)))
              (household/unload town citizen inputs)
            (seq needed) (some (fn [[g n]] (household/fetch town citizen g n))
                               (sort needed))
            (> required (+ held carried)) (collect-water town citizen method)
            (> ml carried) (when-let [home (household/home-point town citizen)]
                             {:kind :take-water,
                              :activity :fetching-water,
                              :position home,
                              :load (- ml carried)})
            :else (cond-> site (not current) (assoc :batch batch))))))

(defn- meal-plan
  [town citizen method batch]
  (when (and batch
             (or (= :salad method) (not (:citizen/project citizen)))
             (or (not (:workstation batch)) (craft-site town citizen method)))
    (when-let [action (stage-action town citizen method batch nil)]
      {:inputs (:inputs batch),
       :action (assoc action
                 :recipe method
                 :keep-inputs (:inputs batch))})))

(defn- meal-batch
  ([town citizen method] (meal-batch town citizen method nil))
  ([town citizen method available]
   (let [stock (household/stock town citizen)
         ;; Tomorrow's forecast can include goods that have not arrived.
         usable (if available
                  (reduce-kv (fn [held good n]
                               (assoc held good (min n (get available good 0))))
                             {}
                             stock)
                  stock)]
     (kitchen/resolve-batch (production/recipes method)
                            usable
                            (ingredient-price town citizen stock)))))

(defn- ordinary-plan
  [town citizen good]
  (let [pack (:citizen/inventory citizen {})
        needed (production/missing-inputs good pack)]
    (when (or (empty? needed)
              (empty? (production/missing-inputs good
                                                 (household/stock town
                                                                  citizen))))
      (if (and (seq needed)
               (or (> (+ (goods/weight pack) (goods/weight needed))
                      (goods/capacity :pack))
                   (not (batch-fits? {:citizen/inventory
                                        (merge-with + pack needed)}
                                     good))))
        {:action
           (household/unload town citizen (:inputs (production/recipes good)))}
        {:inputs (:inputs (production/recipes good)),
         :action (if (seq needed)
                   (some-> (some (fn [[input n]]
                                   (household/fetch town citizen input n))
                                 needed)
                           (assoc :recipe good))
                   (craft-action town citizen good))}))))

(defn- craft-plan
  [town citizen good]
  (if (:stages (production/recipes good))
    (meal-plan town citizen good (meal-batch town citizen good))
    (when-not (:citizen/project citizen) (ordinary-plan town citizen good))))

(defn- domestic-step
  [town citizen time target quantity offer context]
  (when (or (not (goods/garment? target))
            (supply/clothing-needed? citizen time (:tomorrow context)))
    (domestic/plan town
                   citizen
                   target
                   (+ quantity
                      (requirement/meal-reserve target
                                                (:citizen/inventory citizen)))
                   #(craft-action town citizen %)
                   offer
                   context)))

(defn- input-action
  [town citizen recipe action]
  (cond (not recipe) action
        (= :trade (:kind action)) (assoc action :recipe recipe)
        (and (= :household-stock (:kind action)) (not (:fetch action)))
          (household/unload town citizen (:inputs (production/recipes recipe)))
        :else action))

(defn- choose-domestic
  [town citizen time target quantity offer]
  (let [{:keys [step cost hours]} (domestic-step
                                    town
                                    citizen
                                    time
                                    target
                                    quantity
                                    offer
                                    (demand/context town citizen time))
        {:keys [kind action good]} step]
    (when-let [choice (case kind
                        :buy (input-action town citizen (:recipe step) action)
                        :make (:action (craft-plan town citizen good))
                        nil)]
      {:action (assoc choice
                 :domestic target
                 :domestic-quantity quantity),
       :hours hours,
       :expenses (- cost (* hours (domestic/hourly-value town citizen)))})))

(defn domestic-choice
  [town citizen time target quantity]
  (choose-domestic town
                   citizen
                   time
                   target
                   quantity
                   #(purchase town citizen time %1 %2)))

(defn domestic-action
  [town citizen time target quantity]
  (:action (domestic-choice town citizen time target quantity)))

(defn- workshop-routes
  [worker inventory target try-buying?]
  (loop [capable worker
         routes []]
    (let [{:keys [good], :as job} (production/next-job capable target inventory)
          options (conj routes [target capable job])]
      (if (and (not= good target) (try-buying? job))
        (recur (update capable :citizen/knowledge dissoc good) options)
        options))))

(defn- ingredient-planner
  "Resolve the next batch against available stock and known suppliers."
  [town citizen time]
  (let [price (ingredient-price town citizen (household/stock town citizen))
        supplier (memoize
                   (fn [g]
                     (when (can-shop? town citizen time g)
                       (trade/shopping-target town citizen time g 1 false))))
        buy-price #(or (:quote (supplier %))
                       (trade/expected-price citizen :buy %))]
    (memoize
      (fn [method stock]
        (let [recipe (production/recipes method)
              groups (for [stage (:stages recipe)
                           [category n] (:inputs stage)]
                       [(kitchen/category-foods category) n])
              purchases
                (into
                  {}
                  (for [[options n] groups
                        :let [short
                                (- n
                                   (reduce + 0 (map #(get stock % 0) options)))]
                        :when (pos? short)
                        :let [preferred (when (next options)
                                          (first (filter supplier
                                                   (sort-by
                                                     #(kitchen/price-per-calorie
                                                        buy-price
                                                        %
                                                        true)
                                                     options))))]]
                    [(or preferred (some (set options) (keys (:inputs recipe))))
                     short]))
              batch (kitchen/resolve-batch recipe
                                           (merge-with + stock purchases)
                                           price)]
          (when batch
            {:inputs (:inputs batch),
             :quantity (:quantity batch),
             :quotes (into {}
                           (for [g (keys purchases)
                                 :let [quote (:quote (supplier g))]
                                 :when quote]
                             [g quote])),
             :missing purchases}))))))

(defn- workshop-options
  [town citizen context]
  (let [inventory (:tomorrow context)
        costs (:costs context)
        worker {:tools (equipped town citizen),
                :citizen/skills (:citizen/skills citizen),
                :citizen/knowledge
                  (into {}
                        (remove (fn [[good record]]
                                  (and (= :known (:state record))
                                       (or (zero? ((:share context) good))
                                           (and (:workstation
                                                  (production/recipes good))
                                                (not (workstation-job
                                                       town
                                                       citizen
                                                       good
                                                       :crafting
                                                       false)))))))
                        (knowledge/records citizen))}
        recipes (filter production/recipes (knowledge/known worker))
        worker (cond-> worker
                 (some #(and (production/workshop-good? %)
                             (:stages (production/recipes %)))
                       recipes)
                   (assoc :ingredient-plan
                     (ingredient-planner town
                                         citizen
                                         (:decision-ms context (now town)))))
        sell-goods (into #{}
                         (comp (mapcat (comp keys production/outputs))
                               (filter pricing/starting-prices))
                         recipes)
        buy-goods (into sell-goods
                        (comp (mapcat (comp keys :inputs production/recipes))
                              (filter pricing/starting-prices))
                        recipes)
        buy-goods (into buy-goods
                        (for [method recipes
                              :when (production/workshop-good? method)
                              stage (:stages (production/recipes method))
                              category (keys (:inputs stage))
                              g (kitchen/category-foods category)]
                          g))
        buy-prices (prices citizen :buy buy-goods)
        sell-prices (proceeds town citizen sell-goods)
        options (filter #(production/workshop-good? (last %))
                  (production/options worker
                                      inventory
                                      costs
                                      buy-prices
                                      sell-prices
                                      0
                                      context))
        ranked (map last options)
        forecast (fn [worker target]
                   (production/material-plan worker
                                             inventory
                                             costs
                                             buy-prices
                                             sell-prices
                                             target
                                             (:forecast context)
                                             context))]
    {:worker worker,
     :ranked ranked,
     :scores (into {} (map (juxt last identity)) options),
     :forecast forecast}))

(defn production-intention
  [town citizen time]
  (let [{:keys [worker ranked forecast]}
          (workshop-options town
                            citizen
                            (assoc (production-context town citizen time)
                              :track-purpose? true))]
    (when-let [target (first ranked)]
      (let [plan (forecast worker target)
            recipe
              (if (some #(= target (:good %)) plan) target (:good (first plan)))
            batches (filter #(= recipe (:good %)) plan)
            {:keys [quantity inputs]} (production/recipes recipe)]
        (when (seq batches)
          {:good (production/output recipe),
           :quantity (reduce + (map #(:quantity % quantity) batches)),
           :inputs
             (reduce (fn [all {:keys [priority], :as job}]
                       (reduce-kv
                         (fn [all input amount]
                           (update-in all [input priority] (fnil + 0) amount))
                         all
                         (:inputs job inputs)))
               {}
               batches)})))))

(defn- shortages
  [plan]
  (reduce (fn [totals step] (merge-with + totals (:missing step))) {} plan))

(defn- fallback-needs
  [town citizen time inventory worker target]
  (let [blocked?
          (fn [{:keys [good missing]}]
            (or (some (fn [[input n]]
                        (not (and
                               (can-shop? town citizen time input)
                               (trade/can-source? town citizen time input n))))
                      missing)
                (and (:workstation (production/recipes good))
                     (not (workstation-job town citizen good :crafting)))))
        jobs (map last (workshop-routes worker inventory target blocked?))
        ;; Each fallback replaces a blocked step. Only its next consumer's
        ;; shortfall matters, not the entire shift's consumption.
        needs (map :missing jobs)]
    (into {}
          (for [{:keys [good]} (butlast jobs)
                :let [n (some good needs)]
                :when n]
            [good n]))))

(defn material-needs
  "Forecast preferred work before considering today's available sellers."
  [town citizen time]
  (let [context (production-context town citizen time)
        inventory (:tomorrow context)
        {:keys [ranked worker forecast]} (workshop-options town citizen context)
        target (first ranked)
        work (when target (forecast worker target))
        inputs (map #(or (:inputs %) (:inputs (production/recipes (:good %))))
                 work)]
    {:stock inventory,
     :inputs (reduce (partial merge-with +) {} inputs),
     :missing (shortages work),
     :fallback (when (seq work)
                 (fallback-needs
                   town
                   citizen
                   time
                   (production/input-stock context target inventory)
                   worker
                   target))}))

(defn- order-input
  [action quantity]
  (when (pos? quantity)
    (cond-> action (= :trade (:kind action)) (assoc :wanted quantity))))

(defn- shop-for-inputs
  [missing plan supplier fuel]
  (if-let [action (when (:firewood missing) @fuel)]
    (cond-> (dissoc action :domestic)
      (= :trade (:kind action)) (assoc :plan @plan))
    (let [quantities (delay (shortages @plan))]
      (some (fn [material]
              (when-let [action (supplier material)]
                (when-let [order (order-input action
                                              (get @quantities material 0))]
                  (assoc order :plan @plan))))
            (sort (keys missing))))))

(defn- craft-or-shop
  [town citizen time context]
  (let [inventory (:tomorrow context)
        {:keys [worker ranked forecast scores]}
          (workshop-options town citizen context)
        ;; Positive quantities share a supplier. Only a potential order
        ;; needs the whole shift's forecast to determine the amount.
        supplier (memoize #(purchase town citizen time % 1))
        offer #(order-input (supplier %1) %2)
        fuel (delay (:action
                      (choose-domestic town citizen time :firewood 1 offer)))
        routes (mapcat #(workshop-routes
                          worker
                          (production/input-stock context % inventory)
                          %
                          (comp seq :missing))
                 ranked)
        confirmed?
          (fn [{:keys [kind seller workshop]}]
            (or (#{:craft :household-stock :work-water :take-water} kind)
                workshop
                (get-in (:citizen/trade-memory citizen) [:people seller])))
        choose
          (fn [best [target worker {:keys [good missing], :as job}]]
            (let [recipe (production/recipes target)
                  usable (when (:stages recipe)
                           (production/input-stock context target inventory))
                  meal (when usable (meal-batch town citizen target usable))
                  {:keys [action inputs]}
                    (cond meal (meal-plan town citizen target meal)
                          (seq missing) {:action (input-action
                                                   town
                                                   citizen
                                                   good
                                                   (shop-for-inputs
                                                     missing
                                                     (delay (forecast worker
                                                                      target))
                                                     supplier
                                                     fuel))}
                          (and usable (= good target)) nil
                          :else (craft-plan town citizen good))
                  ;; Earlier blocked jobs would fetch these inputs
                  ;; back. Alternatives can use the same units.
                  best (if inputs
                         (update best :inputs #(merge-with max % inputs))
                         best)]
              (if action
                (let [choice (cond-> (assoc action
                                       :score (scores target)
                                       :production-target target)
                               (and (:inputs job) (= :trade (:kind action)))
                                 (assoc :keep-inputs (:inputs job))
                               (and (= :household-stock (:kind action))
                                    (not (:recipe action)))
                                 (assoc :recipe good))]
                  (cond (confirmed? choice) (reduced (assoc best
                                                       :action choice))
                        (:action best) best
                        :else (assoc best :action choice)))
                best)))
        selected (reduce choose {:inputs {}} routes)]
    {:inputs (:inputs selected),
     :action
       (or (:action selected)
           (when (and (seq ranked) (not (blocked-station town citizen time)))
             (let [[good n] (some
                              (fn [target]
                                (let [stock (production/input-stock context
                                                                    target
                                                                    inventory)]
                                  (first (sort (:missing (production/next-job
                                                           worker
                                                           target
                                                           stock))))))
                              ranked)]
               (when good
                 (cond-> {:activity :explore-commerce, :purpose :work-travel}
                   (and good (pos? (balance town citizen)))
                     (assoc :questions
                       [(supplier-question good :production n time)]))))))}))

(defn- matches?
  [required actual]
  (or (= required actual) (= actual (industry/upgrades required))))

(defn- usable-workstation?
  [citizen fixture kind]
  (and (matches? kind (:place/kind fixture))
       (household/usable? citizen {:owner (:place/owner fixture)})))

(defn- exclusive? [kind] (and kind (not (#{:forest :clay-deposit} kind))))

(defn- workstation-busy?
  [town citizen workstation]
  (let [station (d/entity town [:place/id workstation])
        batch (:place/batch station)
        here (:citizen/position citizen)
        layout (household/room-geometry town)]
    (or (some (fn [{eid :e, p :v}]
                (and (not= eid (:db/id citizen))
                     (= workstation (:workstation p))
                     (exclusive? (:place/kind station))
                     (navigation/visible? layout
                                          here
                                          (:place/position station)
                                          (:fixture/home station))))
              (d/datoms town :aevt :citizen/project))
        (and batch
             (or (= (:producer batch) (:citizen/id citizen))
                 (navigation/visible? layout
                                      here
                                      (:place/position station)
                                      (:fixture/home station))))
        (some (fn [{other-id :e, action :v}]
                (and (not= other-id (:db/id citizen))
                     (= workstation (:workstation action))
                     (:complete-ms action)
                     (exclusive? (:workstation (production/recipes (:good
                                                                     action))))
                     (navigation/visible? layout
                                          here
                                          (:citizen/position
                                            (d/entity town other-id))
                                          true)))
              (d/datoms town :aevt :citizen/action)))))

(defn workstation-job
  ([town citizen good activity]
   (workstation-job town citizen good activity true))
  ([town citizen good activity available?]
   (workstation-job town
                    citizen
                    good
                    activity
                    available?
                    (:town/time-ms (d/entity town [:town/id :town]) 0)))
  ([town citizen good activity available? time]
   (let [{:keys [workstation requires quantity]} (production/recipes good)
         equipped? (or (nil? requires)
                       (household/known-equipment town citizen requires))
         sites
           (for [[id {:keys [kind position]}] (:citizen/discovered-places
                                                citizen)
                 :when (and equipped? (matches? workstation kind))
                 :let [fixture (d/entity town [:place/id id])]
                 :when (and fixture
                            (= position (:place/position fixture))
                            (usable-workstation? citizen fixture workstation)
                            (or (not= kind :sheep-pen)
                                (and (:flock/state fixture)
                                     (flock/ready? fixture time good)))
                            (or (not available?)
                                (not (workstation-busy? town citizen id))))
                 :let [approach
                         (if (= kind :forest)
                           (woodland/work-spot town citizen fixture good time)
                           (household/workstation-position town
                                                           citizen
                                                           fixture))]
                 :when approach
                 :let [distance (navigation/path-distance
                                  (household/room-geometry town)
                                  (:citizen/position citizen)
                                  approach)]
                 :when (< distance ##Inf)
                 :let [score (if (resources/kinds kind)
                               (resources/rank citizen
                                               {:id id}
                                               time
                                               quantity
                                               distance)
                               distance)]
                 :when score]
             [(if (= kind (industry/upgrades workstation)) -1 0) score id
              approach])]
     (when-let [[_ _ id position] (first (sort sites))]
       {:kind :craft,
        :activity activity,
        :good good,
        :workstation id,
        :position position}))))

(defn waiting-for-station?
  [town citizen time good quantity]
  (let [occupied?
          (fn [recipe]
            (when (:workstation (production/recipes recipe))
              (and (batch-fits? citizen recipe)
                   (workstation-job town citizen recipe :crafting false)
                   (not (workstation-job town citizen recipe :crafting)))))]
    (when (some #(and (knowledge/known? citizen %) (occupied? %))
                (keys production/recipes))
      (some? (:step (domestic/plan town
                                   citizen
                                   good
                                   quantity
                                   #(or (craft-action town citizen %)
                                        (occupied? %))
                                   #(purchase town citizen time %1 %2)))))))

(defn- fuel-storage?
  [town citizen]
  ;; Keep space for a batch of planks so unsold fuel cannot strand a
  ;; woodcutter with a pack too full to carry a log.
  (let [stores (filter #(household/workstation-position town citizen %)
                 (household/known-stores town citizen))
        batch (:quantity (production/recipes :firewood))
        reserve (* (:quantity (production/recipes :planks))
                   (goods/grams :planks))]
    (some #(>= (household/storage-space % :firewood)
               (+ batch (/ reserve (goods/grams :firewood))))
          stores)))

(defn- timber-score
  [town citizen context good]
  (let [inventory (:tomorrow context)
        share ((:share context) :logs)
        log-hours (when (pos? share)
                    (/ (production/good-hours citizen :logs) share))
        hours (+ (production/good-hours citizen good) (or log-hours 0))
        revenue (production/proceeds
                  good
                  (proceeds town citizen (keys (production/outputs good))))]
    (when (and (knowledge/known? citizen good)
               (or (pos? (get inventory :logs 0))
                   (and log-hours (knowledge/known? citizen :logs)))
               (or (not= good :firewood) (fuel-storage? town citizen)))
      (first (sort (keep (fn [target]
                           (some-> (production/score context
                                                     target
                                                     (get inventory target 0)
                                                     (/ revenue hours))
                                   (assoc 3 good)))
                         (filter #(or (= good %)
                                      (and (= :bark %)
                                           (pos? (get-in context
                                                         [:advance :bark]
                                                         0))))
                           (keys (production/outputs good)))))))))

(defn- woodcutter-job
  [town citizen context time]
  (let [inventory (:tomorrow context)
        options (sort-by pop
                         (keep #(timber-score town citizen context %)
                               [:planks :firewood]))]
    (some (fn [score]
            (let [good (last score)
                  action (cond (pos? (:logs inventory 0))
                                 (when (craft-site town citizen good)
                                   (let [job (:action
                                               (craft-plan town citizen good))]
                                     (cond-> job
                                       (= :craft (:kind job))
                                         (assoc :activity
                                           (if (= good :planks)
                                             :sawing-planks
                                             :splitting-firewood)))))
                               (knowledge/known? citizen :logs)
                                 (if (pos? (goods/pack-space citizen :logs))
                                   (or (workstation-job town
                                                        citizen
                                                        :logs :cutting-logs
                                                        true time)
                                       (when-not (get-in
                                                   citizen
                                                   [:citizen/discovered-places
                                                    :forest])
                                         {:activity :explore-forest}))
                                   (household/unload town citizen)))]
              (when action
                (assoc action
                  :score score
                  :production-target good))))
          options)))

(defn- batch-work-hours
  [good station]
  (let [{:keys [hours workstation]} (production/recipes good)
        kind (:place/kind station)]
    (* hours
       (cond (and station (= kind (industry/upgrades workstation))) 3/4
             (resources/kinds kind) (resources/work-rate station)
             :else 1))))

(defn- batch-finish
  [town citizen good station time]
  (let [active (batch-work-hours good station)
        [town adjusted]
          (if (and (#{:weaver :tailor :shoemaker :chandler :ropemaker
                      :blacksmith}
                    (:profession (production/recipes good)))
                   (>= (:town/expansion (d/entity town [:town/id :town]) 0) 3))
            (benefits/illuminate town citizen time active)
            [town active])
        recipe (production/recipes good)
        stages (:stages recipe)
        stages (when (seq stages)
                 (map #(update % :hours * (/ adjusted (:hours recipe)))
                   stages))]
    (if stages
      (let [[town elapsed]
              (reduce
                (fn [[db elapsed] stage]
                  (let [worker (d/entity db (:db/id citizen))
                        duration
                          (production/batch-hours worker good {:stages [stage]})
                        db (tools/work db worker (:technique stage) duration)]
                    [db (+ elapsed (skills/hours-ms duration))]))
                [town 0]
                stages)]
        [town (+ time elapsed)])
      (let [duration (skills/good-hours citizen good adjusted)]
        [(tools/work town citizen (skills/recipe-skill good) duration)
         (+ time (skills/hours-ms duration))]))))

(defn- use-work-supplies
  [town citizen good elapsed]
  (let [{:keys [requires water-ml], :as recipe} (production/recipes good)
        carried (min (or water-ml 0) (:citizen/work-water citizen 0))
        purse (when water-ml (household/purse town citizen))]
    (cond-> town
      requires (equipment/wear citizen
                               requires
                               (if (= good :net-fishing) (/ elapsed 3600000) 1))
      water-ml (d/db-with [[:db/add (:db/id purse) :household/production-water
                            (- (:household/production-water purse 0)
                               (- water-ml carried))]
                           [:db/add (:db/id citizen) :citizen/work-water
                            (- (:citizen/work-water citizen 0) carried)]])
      (or requires water-ml) (household/observe-work-supplies citizen recipe))))

(defn- forecast-water
  [town citizen good time]
  (if-let [required (:water-ml (production/recipes good))]
    (let [held (:household/production-water (household/known-purse town citizen)
                                            0)
          required (max 0 (- required (:citizen/work-water citizen 0)))
          missing (- required held)
          load (when (pos? missing) (:load (collect-water town citizen good)))]
      (when (or (not (pos? missing)) load)
        (let [trips (if load (inc (quot (dec missing) load)) 0)
              supply
                (min (+ held (* trips (or load 0)))
                     (household/production-water-capacity town citizen false))]
          (when (>= supply required)
            [(d/db-with town
                        [[:db/add (:db/id (household/purse town citizen))
                          :household/production-water supply]])
             (+ time (* water/jug-ms trips))]))))
    [town time]))

(defn- forecast-pack
  [town citizen good batch]
  (let [inputs (:inputs batch (:inputs (production/recipes good)))
        load (fn [pack]
               (let [loaded (merge-with + pack (missing inputs pack))
                     remaining (merge-with - loaded inputs)
                     water (max (:citizen/work-water citizen 0)
                                (:water-ml batch 0))
                     grams (or (:grams batch)
                               (goods/weight (production/outputs good)))]
                 (when (<= (max (+ (goods/weight loaded) water)
                                (+ (goods/weight remaining) grams))
                           (goods/capacity :pack))
                   remaining)))]
    (or (load (:citizen/inventory citizen {}))
        (load (household/pack-after-unloading town citizen)))))

(defn- forecast-batch
  [town citizen good time batch]
  (let [{:keys [workstation passive-hours quantity]}
          (or batch (production/recipes good))
        site (if workstation
               (workstation-job town citizen good :crafting true time)
               (craft-site town citizen good))
        station (when-let [id (:workstation site)]
                  (d/entity town [:place/id id]))
        pack (when site (forecast-pack town citizen good batch))]
    (when-let [[db ready] (and pack (forecast-water town citizen good time))]
      ;; Later batches must see wear and consumption without spending real
      ;; stock.
      (let [start (max (:place/released-ms station 0) ready)
            db (d/db-with db
                          [{:db/id (:db/id citizen),
                            :citizen/position (:position site),
                            :citizen/inventory pack}])
            worker (d/entity db (:db/id citizen))
            [after stop] (batch-finish db worker good station start)]
        [(cond-> (use-work-supplies after worker good (- stop start))
           (= :sheep-pen workstation) (#(first
                                          (flock/work % station start good)))
           (resources/kinds workstation) (resources/forecast-use citizen
                                                                 (:workstation
                                                                   site)
                                                                 start
                                                                 quantity))
         (+ stop (skills/hours-ms (or passive-hours 0)))]))))

(defn- forecast-output
  [context carry outputs]
  (reduce-kv (fn [[stock carry] good quantity]
               (let [[carry n] ((:forecast context) carry good quantity)]
                 [(update stock good (fnil + 0) n) carry]))
             [{} carry]
             outputs))

(defn- self-supplied-batch
  [town citizen target time context worker]
  (let [action (:citizen/action citizen)
        underway? (and (= :craft (:kind action)) (:complete-ms action))
        held (household/stock town citizen)
        [incoming carry]
          (when underway?
            (forecast-output context {} (production/finishing-outputs citizen)))
        start (if underway?
                (+ (max time (:complete-ms action))
                   (skills/hours-ms
                     (:passive-hours (production/recipes (:good action)) 0)))
                time)]
    (loop [db town
           held held
           incoming incoming
           carry (or carry {})
           at start]
      (let [stock (merge-with + held incoming)
            db (if (seq incoming)
                 (let [pack (:citizen/inventory (d/entity db (:db/id citizen))
                                                {})]
                   (d/db-with db
                              [[:db/add (:db/id citizen) :citizen/inventory
                                (merge-with + pack incoming)]]))
                 db)
            person (d/entity db (:db/id citizen))
            usable (production/input-stock context target stock)
            {:keys [good missing quantity]}
              (production/next-job worker target usable)
            recipe (cond (empty? missing) good
                         (and (:firewood missing)
                              (knowledge/known? person :gather-firewood))
                           :gather-firewood)]
        (when (and recipe (pos? ((:share context) (production/output recipe))))
          (when-let [[after finish] (forecast-batch
                                      db
                                      person
                                      recipe
                                      at
                                      (when (:stages (production/recipes
                                                       recipe))
                                        (kitchen/resolve-batch
                                          (production/recipes recipe)
                                          usable
                                          (ingredient-price db person stock))))]
            (if (= target recipe)
              [finish citizen (production/output target)
               (or quantity (:quantity (production/recipes target)))]
              (let [remaining
                      (merge-with - stock (:inputs (production/recipes recipe)))
                    [output carry] (forecast-output context
                                                    carry
                                                    (production/outputs
                                                      recipe))]
                (recur after remaining output carry finish)))))))))

(defn- intended-batch
  [town citizen good time]
  (when (knowledge/known? citizen good)
    (if-let [yield (farming/yields good)]
      (when-let [well (water/target town
                                    citizen
                                    (:citizen/position citizen)
                                    (household/room-geometry town))]
        (when (and (some (fn [[section {:keys [state]}]]
                           (and (nil? (:crop state))
                                (not= section
                                      (:section (:citizen/action citizen)))))
                         (:citizen/fields citizen))
                   (= good
                      (first (crop-order town
                                         citizen
                                         time
                                         (hauling-hours town citizen well)))))
          [(+ time
              (skills/farm-ms citizen :sow)
              farming/maturity-ms
              (skills/farm-ms citizen :harvest)) citizen good yield]))
      (let [context (production-context town citizen time)
            timber? (= :woodcutter (:profession (production/recipes good)))
            {:keys [worker ranked]} (when-not timber?
                                      (workshop-options town citizen context))
            action (:citizen/action citizen)
            target (cond (= :craft (:kind action)) (:production-target action)
                         timber? (:production-target
                                   (woodcutter-job town citizen context time))
                         :else (first ranked))]
        (when (= target good)
          (self-supplied-batch town
                               citizen
                               good
                               time
                               context
                               (or worker citizen)))))))

(defn- first-surplus
  [town seller good batches]
  (loop [db town
         carry {}
         [[at worker product quantity] & more] (sort-by first batches)]
    (when at
      (let [[next-carry n]
              ((tax/forecast-output town worker) carry product quantity)
            person (d/entity db (:db/id worker))
            db (d/db-with db
                          [[:db/add (:db/id person) :citizen/inventory
                            (update (:citizen/inventory person {})
                                    product
                                    (fnil + 0)
                                    n)]])
            vendor (d/entity db (:db/id seller))]
        (if (and
              (pos? n)
              (pos?
                (:available
                  (availability/sale-stock db vendor good :choose at false))))
          (long (Math/ceil (double at)))
          (recur db next-carry more))))))

(defn restock-estimate
  "Estimate the seller's next saleable batch from their own production."
  [town seller good time]
  (when (seq (production/methods-by-good good))
    (let [members [seller]
          action (:citizen/action seller)
          batches
            (if (farming/yields good)
              (farming/expected-harvests town members time)
              (when-let [quantity (get (production/finishing-outputs seller)
                                       good)]
                [[(+ (:complete-ms action)
                     (skills/hours-ms
                       (:passive-hours (production/recipes (:good action)) 0)))
                  seller good quantity]]))]
      (first-surplus
        town
        seller
        good
        (concat batches
                (filter #(= good (nth % 2)) (supply/passive-output town seller))
                (when (and (or (not (:citizen/project seller))
                               (seq (production/finishing-outputs seller)))
                           (or (not= :craft (:kind action))
                               (and (= good (:production-target action))
                                    (not= good (:good action)))))
                  (when-let [intended (intended-batch town seller good time)]
                    [intended])))))))

(defn opportunity-rate
  "Expected return from the next productive alternative with inputs on hand."
  [town citizen time]
  (let [stock (household/stock town citizen)
        context (production-context town citizen time)
        buy (prices citizen :buy)
        sell (proceeds town citizen)
        well (when (seq (:citizen/fields citizen))
               (water/target town citizen (:citizen/position citizen)))
        options (production/options citizen
                                    (:tomorrow context)
                                    (:costs context)
                                    buy
                                    sell
                                    (hauling-hours town citizen well)
                                    context)
        ready?
          (fn [[priority _ _ good]]
            (and (>= priority 2)
                 (if (farming/yields good)
                   (and well
                        (some #(and (:state %) (not (get-in % [:state :crop])))
                              (vals (:citizen/fields citizen))))
                   (let [available (production/input-stock context
                                                           good
                                                           (:tomorrow context))
                         recipe (production/recipes good)]
                     (if (:stages recipe)
                       (meal-plan town
                                  citizen
                                  good
                                  (meal-batch town citizen good available))
                       (let [job (production/next-job citizen good available)]
                         (and (empty? (:missing job))
                              (empty? (production/missing-inputs (:good job)
                                                                 stock))
                              (craft-location town citizen good)
                              (craft-location town citizen (:good job)))))))))
        timber (when (some #(knowledge/known? citizen %) [:planks :firewood])
                 (woodcutter-job town citizen context time))]
    (if (construction/ready? town citizen time)
      (workload/hourly-rate citizen)
      (if-let [score (first (sort (cond-> (filter ready? options)
                                    (:kind timber) (conj (:score timber)))))]
        (- (nth score 2))
        0))))

(defn- station-demand
  [town citizen time goods]
  (when (some #(knowledge/known? citizen %) goods)
    (let [context (production-context town citizen time)]
      (for [good goods
            :when (and
                    (knowledge/known? citizen good)
                    (not= :sheep-pen (:workstation (production/recipes good)))
                    (if-let [tool (:requires (production/recipes good))]
                      (household/known-equipment town citizen tool)
                      true)
                    (empty? (production/missing-inputs good
                                                       (:tomorrow context)))
                    (if (= good :planks)
                      (timber-score town citizen context :planks)
                      (some
                        (fn [target]
                          (let [stock (production/input-stock context
                                                              target
                                                              (:tomorrow
                                                                context))
                                job (production/next-job citizen target stock)]
                            (and (= good (:good job)) (empty? (:missing job)))))
                        (production/ranked-jobs citizen
                                                (:tomorrow context)
                                                (:costs context)
                                                (prices citizen :buy)
                                                (proceeds town citizen)
                                                0
                                                context))))]
        good))))

(defn missing-workstation
  ([town citizen] (missing-workstation town citizen (now town)))
  ([town citizen time]
   (some (fn [good]
           (when-not (workstation-job town citizen good :crafting false)
             (:workstation (production/recipes good))))
         (station-demand town citizen time production/workstation-recipes))))

(defn blocked-station
  ([town citizen] (blocked-station town citizen (now town)))
  ([town citizen time]
   (some (fn [good]
           (when (and (empty? (production/missing-inputs good
                                                         (:citizen/inventory
                                                           citizen)))
                      (workstation-job town citizen good :crafting false)
                      (not (workstation-job town citizen good :crafting)))
             (:workstation (production/recipes good))))
         (station-demand town citizen time production/workstation-recipes))))

(defn ware-choice
  [town citizen time good quantity]
  (if (>= (get (household/stock town citizen) good 0) quantity)
    (or (when (pos? (get (:citizen/inventory citizen) good 0))
          (when-let [point (household/home-point town citizen)]
            {:action {:kind :install-ware,
                      :activity :stocking-home,
                      :position point,
                      :good good,
                      :domestic good}}))
        (when-let [action (fetch town citizen good 1)]
          {:action (assoc action :domestic good)}))
    (when (or (knowledge/known? citizen good)
              (some #(= (availability/supplier-profession good) (:profession %))
                    (vals (:citizen/discovered-places citizen)))
              (some #(or (= (availability/supplier-profession good)
                            (:profession %))
                         (contains? (:goods %) good))
                    (vals (:people (:citizen/trade-memory citizen)))))
      (domestic-choice town citizen time good quantity))))

(defn- ware-action
  [town citizen time]
  (when (household/managed? town citizen)
    (some (fn [good]
            (when (plans/available? citizen good time)
              (:action (ware-choice town citizen time good 1))))
          (household/ware-needs town citizen))))

(defn- workshop-plan
  [town citizen time]
  (when (some #(and (production/workshop-good? %) (knowledge/known? citizen %))
              (keys production/recipes))
    (craft-or-shop town citizen time (production-context town citizen time))))

(defn workshop-inputs
  [town citizen time]
  (:inputs (decision/reuse town citizen time workshop-plan)))

(defn- production-choice
  [town citizen time farm]
  (let [context (delay (production-context town citizen time))
        {workshop :action} (decision/reuse town citizen time workshop-plan)
        timber (when (some #(knowledge/known? citizen %) [:planks :firewood])
                 (woodcutter-job town citizen @context time))
        choices (filter :kind [workshop timber farm])]
    (or (some-> (first (sort-by :score choices))
                (dissoc :score))
        farm
        timber
        workshop)))

(def garments goods/garments)

(defn clothing-options
  [town citizen]
  (let [owned (household/stock town citizen)
        days #(second (equipment/life %))]
    (sort-by
      (fn [good] [(cond (pos? (get (:citizen/inventory citizen) good 0)) 0
                        (pos? (get owned good 0)) 1
                        :else 2) (/ (personal-limit citizen good) (days good))
                  good])
      (filter #(or (= % :garment)
                   (pos? (get owned % 0))
                   (knowledge/known? citizen %)
                   (some (fn [other] (contains? (:goods other) %))
                         (vals (get-in citizen
                                       [:citizen/trade-memory :people])))
                   (>= (:town/expansion (d/entity town [:town/id :town]) 0) 3))
        garments))))

(defn clothing-choice
  [town citizen time]
  (some #(domestic-choice town citizen time % 1)
        (clothing-options town citizen)))

(defn clothing-action
  [town citizen time]
  (when (goods/clothing-due? (:citizen/clothing-until-ms citizen) time)
    (or (some (fn [good]
                (if (pos? (get (:citizen/inventory citizen) good 0))
                  {:kind :dress, :good good, :activity :dressing}
                  (fetch town citizen good 1)))
              (clothing-options town citizen))
        (:action (clothing-choice town citizen time)))))

(defn- useful-tool?
  [citizen good]
  (some (fn [recipe]
          (let [skill (skills/recipe-skill recipe)]
            (or (tools/for-skill? good skill)
                (and (= skill :cultivation) (tools/for-skill? good :harvesting))
                (and (= recipe :carpentry)
                     (tools/for-skill? good :construction)))))
        (knowledge/known citizen)))

(defn- improvement
  [town citizen time]
  (when (seq (:citizen/benefits citizen))
    (let [purse (household/known-purse town citizen)
          wage (max (domestic/hourly-value town citizen)
                    production/minimum-hourly-return)
          footwear (delay (some #(household/known-equipment town citizen %)
                                [:boots :shoes]))]
      (some (fn [good]
              (when (and
                      (get (:citizen/benefits citizen) good)
                      (plans/available? citizen good time)
                      (if (#{:boots :shoes} good)
                        (not @footwear)
                        (and (not (household/known-equipment town citizen good))
                             (if (= :candle good)
                               (and (zero? (:household/candles purse 0))
                                    (<= (:household/lit-until-ms purse 0) time))
                               (useful-tool? citizen good))))
                      (let [price (personal-limit citizen good)]
                        (and (< (* 2 price) (:household/coins purse 0))
                             (benefits/worthwhile? citizen good price wage))))
                (when-let [a (:action (ware-choice town citizen time good 1))]
                  (assoc a :improvement good))))
            [:boots :shoes :candle :axe :pickaxe :hoe :sickle :knife :shears
             :hammer :rope]))))

(defn- install
  [town citizen good]
  (if (= :candle good)
    (let [[stock costs] (goods/remove-stock (:citizen/inventory citizen)
                                            (:citizen/costs citizen {})
                                            good
                                            1)
          h (household/purse town citizen)]
      (d/db-with town
                 [{:db/id (:db/id citizen),
                   :citizen/inventory stock,
                   :citizen/costs costs}
                  {:db/id (:db/id h),
                   :household/candles (inc (:household/candles h 0))}]))
    (equipment/equip town citizen good)))

(defn- meal-value
  [citizen time lot]
  (- 1
     (min 0.1
          (* 0.0001
             (:boredom (needs/current citizen time))
             (food/satisfaction citizen lot)))))

(defn prepare-food
  [town citizen time]
  (let [hungry? (>= time (supply/energy-deadline town citizen))
        held (:citizen/inventory citizen {})
        immediate? (and hungry? (pos? (kitchen/cold-kcal held)))
        stock (if immediate? held (household/stock town citizen))
        price (ingredient-price town citizen stock)
        wage (domestic/hourly-value town citizen)
        secure? (>= (food/carried-kcal stock) food/provision-kcal)
        choices (for [method (sort (knowledge/known citizen))
                      :let [recipe (production/recipes method)]
                      :when (and (:stages recipe)
                                 (or (= :salad method)
                                     (not (or immediate?
                                              (:citizen/project citizen)))))
                      batch (kitchen/batches recipe stock price)
                      :let [action (:action
                                     (meal-plan town citizen method batch))]
                      :when action
                      :let [hours (production/batch-hours citizen method batch)
                            cost (+ (* wage hours)
                                    (reduce-kv (fn [total g n]
                                                 (+ total (* n (price g))))
                                               0
                                               (:inputs batch)))
                            share (tax/output-share
                                    (tax/effective town citizen :socage)
                                    (:good batch))
                            kcal (* share (:quantity batch))]
                      :when (pos? kcal)]
                  [[(if hungry?
                      hours
                      (* (/ cost kcal)
                         (if secure? (meal-value citizen time batch) 1))) hours
                    method]
                   (assoc action
                     :responsibility :prepare-meals
                     :hours hours)])]
    (second (first (sort-by first choices)))))

(defn refill-water
  [town citizen]
  (let [held (:household/production-water (household/known-purse town citizen)
                                          0)]
    (when-let [method (some #(when (:water-ml (production/recipes %)) %)
                            (sort (knowledge/known citizen)))]
      (when (and (household/at-home? town citizen)
                 (< held
                    (/ (household/production-water-capacity town citizen false)
                       2)))
        (collect-water town citizen method)))))

(defn- discard-project
  [citizen project]
  {:kind :abandon,
   :activity :crafting,
   :position (if (:workstation project)
               (get-in project [:context :position])
               (:citizen/position citizen))})

(defn- recover-supplies
  [town citizen current shortage]
  (let [{:keys [context lot method]} current
        time (:town/time-ms (d/entity town [:town/id :town]) 0)
        price #(trade/expected-price citizen :buy %)
        remaining-cost (reduce-kv (fn [v g n] (+ v (* n (price g)))) 0 shortage)
        worth
          (* (:kcal lot 0)
             (trade/expected-price citizen :sell (production/output method)))]
    (or (when (and (:production-target context) (< remaining-cost worth))
          (some (fn [[good n]]
                  (when (trade/can-source? town citizen time good n)
                    (purchase town citizen time good n)))
                (sort shortage)))
        (discard-project citizen current))))

(defn resume-project
  [town citizen]
  (when-let [{:keys [method context stages index workstation], :as current}
               (:citizen/project citizen)]
    (let [stage (stages index)
          stock (household/stock town citizen)
          shortage (missing (:inputs stage) stock)
          revised (when (and (seq shortage) (:lot current))
                    (kitchen/substitute (production/recipes method)
                                        current
                                        stock
                                        (ingredient-price town citizen stock)))
          job (or revised current)
          site
            (cond workstation
                    (when-let [fixture (d/entity town [:place/id workstation])]
                      (when-let [position (if (= :forest (:place/kind fixture))
                                            (:position context)
                                            (household/workstation-position
                                              town
                                              citizen
                                              fixture))]
                        {:kind :craft,
                         :activity (:activity context :crafting),
                         :workstation workstation,
                         :position position,
                         :good method}))
                  (and (not (:committed? current))
                       (:requires stage)
                       (not (household/known-equipment town
                                                       citizen
                                                       (:requires stage))))
                    (discard-project citizen current)
                  (and (seq shortage) (not revised))
                    (recover-supplies town citizen current shortage)
                  :else (stage-action town citizen method job job))]
      (when site
        (cond-> (assoc site
                  :recipe method
                  :resuming? true)
          (= :craft (:kind site)) (merge (dissoc context :position))
          (and revised (= :craft (:kind site))) (assoc :revised-project
                                                  revised))))))

(defn experiment-location
  [town citizen method]
  (let [recipe (production/recipes method)]
    (when (and (not (:citizen/project citizen)) (seq (:inputs recipe)))
      (some->
        (if (:stages recipe)
          (:action
            (meal-plan town citizen method (meal-batch town citizen method)))
          (:action (craft-plan town citizen method)))
        (assoc :experiment?
          true :recipe
          method)))))


(defn- collect-batch
  [town citizen time]
  (some
    (fn [[fixture {:keys [good ready-ms], :as batch}]]
      (when (and (<= ready-ms time) (knowledge/known? citizen good))
        (if (<= (+ (goods/weight (:citizen/inventory citizen))
                   (goods/weight (production/outputs good)))
                (goods/capacity :pack))
          (when-let [pos (household/workstation-position town citizen fixture)]
            {:kind :craft,
             :activity :collecting,
             :good good,
             :workstation (:place/id fixture),
             :collecting batch,
             :position pos})
          (household/unload town citizen))))
    (supply/processing town citizen)))

(defn decision
  ([town citizen time provision?] (decision town citizen time provision? nil))
  ([town citizen time provision? farm]
   (if provision?
     (or (food-purchase town citizen time)
         {:activity :explore-commerce, :fallback :forage})
     (or
       (clothing-action town citizen time)
       (collect-batch town citizen time)
       (when (knowledge/known? citizen :tend) (craft-site town citizen :tend))
       (when (and farm (not= :sow (:job farm))) farm)
       (ware-action town citizen time)
       (improvement town citizen time)
       (let [seek-clothes? (supply/seek-clothing? town citizen time)
             job (or (when (knowledge/known? citizen :carpentry)
                       (construction/material-purchase town
                                                       citizen
                                                       time
                                                       (balance town citizen)))
                     (production-choice town citizen time farm)
                     (when seek-clothes? {:activity :explore-commerce}))]
         (cond-> job
           (and seek-clothes? (pos? (balance town citizen)))
             (update :questions
                     (fnil conj [])
                     (supplier-question (first (clothing-options town citizen))
                                        :clothing
                                        1
                                        time))))))))

(defn- finish-action
  [town citizen inventory costs extra]
  (d/db-with town
             [[:db/retract (:db/id citizen) :citizen/action]
              (merge {:db/id (:db/id citizen),
                      :citizen/inventory inventory,
                      :citizen/costs costs}
                     extra)]))

(defn- domestic-target
  [context {:keys [domestic responsibility domestic-quantity]}]
  (let [goal
          (if (goods/garment? domestic) :garment (or domestic responsibility))]
    (min domestic-quantity
         (get-in context [:needs goal] (if domestic domestic-quantity 0)))))

(defn- revised-domestic-step
  [town citizen time {:keys [domestic responsibility good], :as action}]
  (let [context (demand/context town citizen time)
        target (domestic-target context action)
        offer (fn [item n]
                (if (and (= :trade (:kind action)) (= item good))
                  (assoc action :wanted n)
                  (purchase town citizen time item n)))]
    (:step (domestic-step town
                          citizen
                          time
                          (or domestic responsibility)
                          target
                          offer
                          context))))

(defn- still-needed?
  [town citizen time
   {:keys [production-target good domestic domestic-quantity responsibility],
    :as action}]
  (if (and domestic-quantity (or domestic responsibility))
    (let [step (revised-domestic-step town citizen time action)]
      (and (= :make (:kind step)) (= good (:good step))))
    (or
      (nil? production-target)
      (let [context (production-context town citizen time)]
        (if (#{:planks :firewood} production-target)
          (and (timber-score town citizen context production-target)
               (or (not= good :logs) (zero? (get (:tomorrow context) :logs 0))))
          (let [{:keys [worker ranked]} (workshop-options town citizen context)]
            (let [stock (production/input-stock context
                                                production-target
                                                (:tomorrow context))
                  job (production/next-job worker production-target stock)]
              (and (some #{production-target} ranked)
                   (if (= :firewood (production/output good))
                     (pos? (get (:missing job) :firewood 0))
                     (and (= good (:good job)) (empty? (:missing job))))))))))))

(defn- obtain-output
  [town citizen {:keys [good input-cost domestic labour-cost]}]
  (let [[town kept] (reduce-kv
                      (fn [[db stock] output n]
                        (if (pos? n)
                          (let [[db qty]
                                  (tax/collect-output db citizen output n)]
                            [db (cond-> stock (pos? qty) (assoc output qty))])
                          [db stock]))
                      [town {}]
                      (production/outputs good))
        [stock basis] (production/complete-batch
                        (:citizen/inventory citizen {})
                        (:citizen/costs citizen {})
                        (prices citizen :buy)
                        good
                        (+ input-cost (or labour-cost 0))
                        kept
                        citizen
                        (cond labour-cost 0
                              domestic (domestic/hourly-value town citizen)
                              :else production/minimum-hourly-return))
        deposits (when (and (not domestic)
                            (not= good :logs)
                            (household/managed? town citizen))
                   (filterv #(zero? (food/kcal-per-unit %)) (keys kept)))]
    (finish-action town
                   citizen
                   stock
                   basis
                   (cond-> {}
                     (seq deposits) (assoc :citizen/deposit
                                      (first deposits) :citizen/byproducts
                                      (vec (rest deposits)))))))

(defn- complete-work
  [town citizen {:keys [workstation good complete-ms domestic], :as action}]
  (let [{:keys [workstation-kind passive-hours]} (production/recipes good)
        station (when workstation (d/entity town [:place/id workstation]))
        town (if (and station (exclusive? (:place/kind station)))
               (d/db-with town
                          [[:db/add (:db/id station) :place/released-ms
                            (max complete-ms (:place/released-ms station 0))]])
               town)]
    (if passive-hours
      (let [batch (assoc (select-keys action
                                      [:good :input-cost :domestic
                                       :labour-cost])
                    :producer (:citizen/id citizen)
                    :ready-ms (+ complete-ms (* 3600000 passive-hours)))]
        (d/db-with town
                   [[:db/add (:db/id station) :place/batch batch]
                    [:db/retract (:db/id citizen) :citizen/action]]))
      (obtain-output town citizen action))))

(defn- store-meal
  [town citizen {:keys [lot input-cost labour-cost]} time]
  (let [{:keys [good kcal]} lot
        lot (assoc lot :prepared-ms time)
        [town kept] (tax/collect-output town citizen good kcal [lot])]
    (if (pos? kept)
      (let [[stock costs] (goods/add-stock (:citizen/inventory citizen {})
                                           (:citizen/costs citizen {})
                                           good
                                           kept
                                           (+ input-cost labour-cost)
                                           [(lots/scale lot kept)])]
        (d/db-with town
                   [{:db/id (:db/id citizen),
                     :citizen/inventory stock,
                     :citizen/costs costs}]))
      town)))

(defn advance-project
  [town citizen time]
  (let [action (:citizen/action citizen)
        elapsed (- time (:started-ms action))
        rate (if (or (:domestic action)
                     (= :prepare-meals (:responsibility action)))
               (domestic/hourly-value town citizen)
               production/minimum-hourly-return)
        charge (* rate (/ elapsed 3600000))
        [db status p] (project/advance
                        (study/end-observations town citizen time)
                        citizen
                        time)
        [db savings] (tools/work-segment db
                                         citizen
                                         (:technique action)
                                         (/ elapsed 3600000)
                                         (:tool-savings p)
                                         (= :paused status))
        current (d/entity db (:db/id citizen))
        cost (+ (:labour-cost p 0) charge)
        station (when-let [id (:workstation action)]
                  (d/entity db [:place/id id]))
        db (if (and station
                    (not= :paused status)
                    (exclusive? (:place/kind station)))
             (d/db-with db [[:db/add (:db/id station) :place/released-ms time]])
             db)]
    (case status
      (:paused :next) (d/db-with db
                                 [[:db/add (:db/id citizen) :citizen/project
                                   (cond-> (assoc p :labour-cost cost)
                                     (seq savings) (assoc :tool-savings savings)
                                     (not (seq savings)) (dissoc
                                                           :tool-savings))]])
      :failed db
      :finished (if (:lot p)
                  (store-meal db current (assoc p :labour-cost cost) time)
                  (complete-work db
                                 current
                                 (assoc action
                                   :input-cost (:input-cost p)
                                   :labour-cost cost))))))

(defn- begin-work
  [town citizen action time]
  (let [{:keys [good workstation position batch resuming? experiment?]} action
        recipe (production/recipes good)
        station (when workstation (d/entity town [:place/id workstation]))
        [town hours]
          (if (or batch resuming?)
            [town nil]
            (let [base (batch-work-hours good station)]
              (if (and (#{:weaver :tailor :shoemaker :chandler :ropemaker
                          :blacksmith}
                        (:profession recipe))
                       (>= (:town/expansion (d/entity town [:town/id :town]) 0)
                           3))
                (benefits/illuminate town citizen time base)
                [town base])))
        stages (or (:stages batch)
                   [(assoc recipe
                      :technique (skills/recipe-skill good)
                      :hours hours)])
        p (if resuming?
            (or (:revised-project action) (:citizen/project citizen))
            (cond-> (assoc (project/begin citizen good stages time experiment?)
                      :context (select-keys action
                                            [:domestic :production-target
                                             :responsibility :activity
                                             :experiment?]))
              (:ingredients batch)
                (assoc :lot
                  (assoc (select-keys batch [:good :grams :ingredients])
                    :kcal (:quantity batch)))))
        stage (get (:stages p) (:index p))
        p (assoc-in p [:context :position] position)
        db (project/start town citizen p workstation time)
        duration (get-in (d/entity db (:db/id citizen))
                         [:citizen/action :duration-ms])]
    (cond-> db
      (not resuming?) (sales/record-start citizen (production/output good) time)
      (and (not resuming?) (= :sheep-pen (:place/kind station)))
        (#(first (flock/work % station time good)))
      (and (not resuming?) (resources/kinds (:workstation recipe)))
        (resources/visit citizen {:id workstation} time (:quantity recipe))
      (and (not (:committed? p)) (:requires stage))
        (equipment/wear citizen
                        (:requires stage)
                        (if (= good :net-fishing) (/ duration 3600000) 1))
      (and (not (:committed? p)) (:water-ml stage))
        (d/db-with [[:db/add (:db/id citizen) :citizen/work-water
                     (- (:citizen/work-water citizen) (:water-ml stage))]])
      (and (not resuming?) (= :forest (:workstation recipe)))
        (woodland/begin citizen station)
      (and (not resuming?) (= good :logs))
        (woodland/cut citizen station position time))))

(defn- take-water
  [town citizen action time end move-towards]
  (if (not= (:position action) (:citizen/position citizen))
    (move-towards town citizen (:position action) time end)
    (let [purse (household/purse town citizen)
          amount (:load action)
          held (:household/production-water purse 0)
          id (:db/id citizen)]
      [(household/observe-work-supplies
         (d/db-with town
                    (cond-> [[:db/retract id :citizen/action]]
                      (>= held amount)
                        (conj [:db/add (:db/id purse)
                               :household/production-water (- held amount)]
                              [:db/add id :citizen/work-water
                               (+ (:citizen/work-water citizen 0) amount)])))
         citizen
         {:water-ml amount}) time])))

(defn- craft-step
  [town citizen
   {:keys [good position complete-ms input-cost workstation collecting],
    :as action} time end move-towards]
  (let [inventory (:citizen/inventory citizen {})
        current (when (:resuming? action)
                  (or (:revised-project action) (:citizen/project citizen)))
        batch (:batch action)
        stage (or (get (:stages current) (:index current))
                  (first (:stages batch))
                  (production/recipes good))
        committed? (:committed? current)
        station (when workstation (d/entity town [:place/id workstation]))
        cancel #(d/db-with town
                           [[:db/retract (:db/id citizen) :citizen/action]])]
    (cond
      complete-ms (if (> complete-ms end)
                    [town end]
                    [(if (:project? action)
                       (advance-project town citizen complete-ms)
                       (complete-work town citizen action)) complete-ms])
      collecting
        (cond (or (not= collecting (:place/batch station))
                  (< time (:ready-ms collecting))
                  (not (knowledge/known? citizen good))
                  (not= (:place/owner station) (:citizen/household citizen))
                  (> (+ (goods/weight inventory)
                        (goods/weight (production/outputs good)))
                     (goods/capacity :pack)))
                [(cancel) time]
              (not= position (:citizen/position citizen))
                (move-towards town citizen position time end)
              :else [(obtain-output (d/db-with town
                                               [[:db/retract (:db/id station)
                                                 :place/batch]])
                                    citizen
                                    collecting) time])
      (and (not current)
           (= :sheep-pen (:place/kind station))
           (not (flock/ready? station time good)))
        [(cancel) time]
      (or (and (not (:experiment? action))
               (not current)
               (not (knowledge/known? citizen good)))
          (and (:citizen/project citizen) (not current) (not= good :salad))
          (and (:stages (production/recipes good)) (not (or current batch)))
          (not (or batch current (batch-fits? citizen good))))
        [(d/db-with town [[:db/retract (:db/id citizen) :citizen/action]]) time]
      (not= position (:citizen/position citizen))
        (let [[moved next-time] (move-towards town citizen position time end)]
          (if (and (< time end)
                   (= (:citizen/position citizen)
                      (:citizen/position (d/entity moved (:db/id citizen)))))
            [(d/db-with moved [[:db/retract (:db/id citizen) :citizen/action]])
             next-time]
            [moved next-time]))
      (and (not committed?)
           (:requires stage)
           (not (equipment/active town citizen (:requires stage))))
        [(household/observe-work-supplies (cancel) citizen stage) time]
      (and (not committed?)
           (> (:water-ml stage 0) (:citizen/work-water citizen 0)))
        [(d/db-with town
                    [[:db/add (:db/id citizen) :citizen/action
                      {:kind :take-water,
                       :load (- (:water-ml stage)
                                (:citizen/work-water citizen 0)),
                       :position (household/home-point town citizen)}]]) time]
      (or (and (not (or batch current (:experiment? action)))
               (not (still-needed? town citizen time action)))
          (seq (missing (:inputs stage) inventory))
          (when-let [kind (:workstation stage)]
            (let [fixture (when workstation
                            (d/entity town [:place/id workstation]))
                  approach
                    (when (and fixture
                               (usable-workstation? citizen fixture kind))
                      (if (= kind :forest)
                        (when (woodland/site? fixture position) position)
                        (household/workstation-position town citizen fixture)))]
              (not (and approach
                        (= position approach)
                        (= position (:citizen/position citizen)))))))
        [(d/db-with town [[:db/retract (:db/id citizen) :citizen/action]]) time]
      (and (not current)
           (= good :logs)
           (not (woodland/timber? (d/entity town [:place/id workstation])
                                  position
                                  time)))
        [(woodland/empty-arrival town citizen time) time]
      (and (not current)
           (resources/kinds (:workstation (production/recipes good)))
           (not (resources/enough? (d/entity town [:place/id workstation])
                                   time
                                   (:quantity (production/recipes good)))))
        [(d/db-with (resources/visit town
                                     citizen
                                     {:id workstation}
                                     time
                                     (:quantity (production/recipes good)))
                    [[:db/retract (:db/id citizen) :citizen/action]]) time]
      (and workstation (workstation-busy? town citizen workstation))
        [(d/db-with town [[:db/retract (:db/id citizen) :citizen/action]]) time]
      (and workstation
           (< time
              (:place/released-ms (d/entity town [:place/id workstation]) 0)))
        [town
         (min end (:place/released-ms (d/entity town [:place/id workstation])))]
      :else [(begin-work town citizen action time) time])))

(defn- purchase-plan
  [town citizen time {:keys [production-target good]}]
  (let [context (production-context town citizen time)
        {:keys [worker ranked forecast]} (workshop-options town citizen context)
        stock (production/input-stock context
                                      production-target
                                      (:tomorrow context))]
    (when (some #{production-target} ranked)
      (some
        (fn [[_ capable job]]
          (when (contains? (:missing job) good)
            (forecast capable production-target)))
        (workshop-routes worker stock production-target (comp seq :missing))))))

(defn- sales-changed?
  [town id since time tx]
  ;; A repeated inquiry can add demand evidence without changing a contact.
  (when (:memory/trade-at (d/schema town))
    (let [seller? #(= :seller (:memory/role (d/entity town (:e %))))
          records (fn [from to]
                    (d/index-range town :memory/trade-at [id from] [id to]))
          cutoff (- time availability/week-ms)]
      (or (some #(and (> (:tx %) tx) (seller? %)) (records since time))
          (and (pos? cutoff)
               (< since time)
               (some #(and (< (second (:v %)) cutoff) (seller? %))
                     (records (- since availability/week-ms) cutoff)))))))

(defn- stable-supplies?
  [town citizen]
  (and (not (household/at-home? town citizen))
       (empty? (:memory/_expecting citizen))
       (not (and (knowledge/known? citizen :carpentry)
                 (construction/assigned-order town citizen)))
       (empty? (supply/processing town citizen))))

(defn- continuing-purchase?
  [town citizen {:keys [started-ms plan-checked-ms position]} time]
  (let [since (or plan-checked-ms started-ms)
        id (:db/id citizen)
        tx (:tx (d/find-datom town :eavt id :citizen/action))
        changed? #(> (:tx (d/find-datom town :eavt id %) 0) tx)]
    (and tx
         since
         (not= position (:citizen/position citizen))
         (= (calendar/calendar-day since) (calendar/calendar-day time))
         (not-any? changed?
                   [:citizen/inventory :citizen/costs :citizen/knowledge
                    :citizen/skills :citizen/trade-memory :citizen/availability
                    :citizen/home-memory :citizen/production-plans
                    :citizen/discovered-places :citizen/fields
                    :citizen/last-conversations :citizen/demand-sales-started
                    :citizen/clothing-until-ms])
         (<= (:tx (d/find-datom town :aevt :town/policies) 0) tx)
         (not (sales-changed? town id since time tx))
         (not-any? #(< since % (inc time)) (farming/field-deadlines citizen))
         (= (goods/clothing-due? (:citizen/clothing-until-ms citizen)
                                 (+ since calendar/day-ms))
            (goods/clothing-due? (:citizen/clothing-until-ms citizen)
                                 (+ time calendar/day-ms))))))

(defn- domestic-order
  [town citizen time {:keys [good], :as action}]
  (let [step (revised-domestic-step town citizen time action)]
    (if (and (= :buy (:kind step)) (= good (:good step))) (:quantity step) 0)))

(defn- shop
  [town citizen
   {:keys [good plan production-target next-turn quantity wanted], :as action}
   time end origin]
  (let [contact (when (and production-target
                           plan
                           (:workshop action)
                           (not (:seller action))
                           (not next-turn)
                           (stable-supplies? town citizen))
                  ;; Use the same encounter for planning and negotiation.
                  (delay (trade/nearby-contact (or origin town)
                                               (household/room-geometry town)
                                               citizen
                                               action
                                               time)))
        check?
          (and (or production-target
                   (:domestic-quantity action)
                   (= :food (:purpose action)))
               (cond
                 next-turn (<= next-turn (if origin time end))
                 (:seller action)
                   (when-let [seller (d/entity (or origin town)
                                               [:citizen/id (:seller action)])]
                     (trade/in-talking-range? (household/room-geometry town)
                                              (:citizen/position citizen)
                                              (:citizen/position seller)))
                 :else
                   (not (and contact
                             (nil? @contact)
                             (continuing-purchase? town citizen action time)))))
        refresh? (and check? production-target)
        plan (if refresh? (purchase-plan town citizen time action) plan)
        ceiling (fn [quantity]
                  (if plan
                    (pricing/bid-limit good
                                       quantity
                                       plan
                                       (prices citizen :buy)
                                       (proceeds town citizen)
                                       (balance town citizen))
                    (min (balance town citizen)
                         (if (or (:domestic action) (:responsibility action))
                           (domestic/purchase-cost citizen action good quantity)
                           (* quantity (personal-limit citizen good))))))
        required (when check?
                   (cond refresh? (get (shortages plan) good 0)
                         (= :food (:purpose action))
                           (requirement/food-units
                             (supply/food-to-buy town citizen time)
                             good)
                         :else (domestic-order town citizen time action)))]
    (if (and check?
             (or (zero? required)
                 (and next-turn (> (or quantity 0) required))
                 (and refresh?
                      (:maximum action)
                      (pos? quantity)
                      (> (:budget action (:maximum action))
                         (or (ceiling quantity) 0)))))
      [(-> town
           (trade/cancel-inquiry citizen action time)
           (d/db-with [[:db/retract (:db/id citizen) :citizen/action]])) time]
      (let [walking? (and contact (nil? @contact))
            ;; Save the recheck once so the same observation cannot restart
            ;; planning on every step of the remaining walk.
            town (if (and refresh?
                          walking?
                          (not= time (:plan-checked-ms action))
                          (not= (:position action) (:citizen/position citizen)))
                   (d/db-with town
                              [[:db/add (:db/id citizen) :citizen/action
                                (assoc action
                                  :plan plan
                                  :plan-checked-ms time)]])
                   town)]
        (trade/step town
                    citizen
                    (if (and next-turn (trade/caravan-trade? action))
                      action
                      (cond-> action
                        refresh? (assoc :plan plan)
                        check? (assoc :wanted (min wanted required))))
                    time
                    end
                    ceiling
                    restock-estimate
                    origin
                    contact)))))

(defn trade-step
  [town citizen {:keys [activity], :as action} time end origin]
  (if (#{:buying-planks :buying-material} activity)
    (construction/step-purchase town
                                citizen
                                action
                                time
                                end
                                restock-estimate
                                origin)
    (shop town citizen action time end origin)))

(defn step
  [town citizen {:keys [kind good plan], :as action} time end move-towards]
  (case kind
    :collect (trade/collect town citizen action time end move-towards)
    :trade (trade-step town citizen action time end nil)
    :install-ware
      (let [point (household/home-point town citizen)
            inventory (:citizen/inventory citizen)
            clear #(d/db-with town
                              [[:db/retract (:db/id citizen) :citizen/action]])]
        (cond (or (nil? point)
                  (not (or (= good (:improvement action))
                           (some #{good} (household/ware-needs town citizen))))
                  (zero? (get inventory good 0)))
                [(clear) time]
              (not= point (:citizen/position citizen))
                (move-towards town citizen point time end)
              :else [(d/db-with (install town citizen good)
                                [[:db/retract (:db/id citizen)
                                  :citizen/action]]) time]))
    :abandon (if (= (:position action) (:citizen/position citizen))
               [(project/abandon town citizen) time]
               (move-towards town citizen (:position action) time end))
    :take-water (take-water town citizen action time end move-towards)
    :craft (craft-step town citizen action time end move-towards)
    :dress (let [good (or good :garment)
                 life-ms (* 86400000 (second (equipment/life good)))
                 db (reduce #(equipment/wear %1 citizen %2 45) town garments)
                 db (equipment/equip db citizen good)]
             [(d/db-with db
                         [[:db/retract (:db/id citizen) :citizen/action]
                          [:db/add (:db/id citizen) :citizen/clothing-until-ms
                           (+ time life-ms)]]) time])))
