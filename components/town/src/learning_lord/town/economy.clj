(ns learning-lord.town.economy
  (:require [learning-lord.town.tools :as tools]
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

;; Value work and bids across batches. Pricing just the next retained batch
;; would stop production whenever the next single item is owed as socage.
(defn- proceeds
  ([town citizen] (proceeds town citizen (keys pricing/starting-prices)))
  ([town citizen goods]
   (let [net (tax/revenue-share town citizen)
         socage (tax/effective town citizen :socage)
         ;; A change in input prices can raise a remembered asking price.
         ;; Do not count on earning more than the last clearance sale.
         sales (get-in citizen [:citizen/trade-memory :prices :sell])
         gross (reduce-kv (fn [prices good {:keys [clearance? coins quantity]}]
                            (if (and clearance? (contains? prices good))
                              (update prices good min (/ coins quantity))
                              prices))
                          (prices citizen :sell goods)
                          sales)]
     (if (and (= 1 net) (zero? (:rate socage)))
       gross
       (into {}
             (map (fn [[good price]]
                    [good (* price net (tax/output-share socage good))]))
             gross)))))

(defn- now [town] (:town/time-ms (d/entity town [:town/id :town]) 0))

(defn- balance
  [town citizen]
  (:household/coins (d/entity town [:household/id (:citizen/household citizen)])
                    0))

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

(def ^:private recipe-inputs
  (into #{} (mapcat (comp keys :inputs val)) production/recipes))

(defn- ingredient-needs
  [town context producers]
  ;; Keep the purpose of each batch. A trial in another workshop must not
  ;; release stock reserved for customers or outrank their orders.
  (reduce (fn [targets [member external]]
            (let [{:keys [worker forecast ranked]}
                    (workshop-options town
                                      member
                                      (assoc context :track-purpose? true))
                  plan (when-let [target (first ranked)]
                         (forecast worker target))]
              (reduce (fn [result [priority steps]]
                        (let [needed (reduce (partial merge-with +)
                                       {}
                                       (map #(get-in production/recipes
                                                     [(:good %) :inputs])
                                         steps))]
                          (reduce-kv
                            (fn [result good n]
                              (update-in result [good priority] (fnil max 0) n))
                            result
                            (select-keys needed external))))
                targets
                (group-by :priority plan))))
    {}
    producers))

(defn- common-inputs
  [projections]
  (into {}
        (for [[good purposes] (first projections)
              :let [shared (into
                             {}
                             (for [[priority _] purposes
                                   :let [n (apply min
                                             (map #(get-in % [good priority] 0)
                                               projections))]
                                   :when (pos? n)]
                               [priority n]))]
              :when (seq shared)]
          [good shared])))

(defn- projected-inputs
  [project]
  ;; A worker can alternate between supplying a housemate and doing their
  ;; own work. Only reserve quantities supported throughout a repeated
  ;; cycle.
  (loop [history [{}]]
    (let [current (peek history)
          inputs (project current)
          seen (.indexOf history inputs)]
      (cond (= inputs current) inputs
            (not (neg? seen)) (common-inputs (subvec history seen))
            (> (count history) (count recipe-inputs)) (common-inputs [current
                                                                      inputs])
            :else (recur (conj history inputs))))))

(defn- compute-production-context
  [town citizen time]
  (let [members (household/members town (:citizen/household citizen))
        known (filter (fn [good] (some #(knowledge/known? % good) members))
                recipe-inputs)
        producers (for [member members
                        :let [external
                                (filter #(or (not (production/workshop-good? %))
                                             (not (knowledge/known? member %)))
                                  known)]
                        :when (and (seq external)
                                   (some #(and (production/workshop-good? %)
                                               (knowledge/known? member %))
                                         (keys production/recipes)))]
                    [member external])]
    (let [context (demand/context town citizen time)]
      (assoc context
        :ingredients (projected-inputs #(ingredient-needs town
                                                          (assoc context
                                                            :ingredients %)
                                                          producers))))))

(defn- production-context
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

(defn food-purchase
  [town citizen time]
  (let [needed (household/food-needed town citizen)
        position (:citizen/position citizen)
        room (household/room-geometry town)
        choices (for [good (known-foods citizen)
                      :let [kcal (food/kcal-per-unit good)
                            wanted (long (Math/ceil (double (/ needed kcal))))
                            action (purchase town citizen time good wanted)]
                      :when action]
                  [[(boolean (:warned? action))
                    (* (if (and (seq (:citizen/meals citizen))
                                (not (some #{good} (:citizen/meals citizen)))
                                (> (balance town citizen)
                                   (* 4 wanted (personal-limit citizen good)))
                                (pos? (food/carried-kcal (:citizen/inventory
                                                           citizen))))
                         19/20
                         1)
                       (/ (or (:quote action) (personal-limit citizen good))
                          kcal))
                    (navigation/path-distance room position (:position action))
                    good] action])]
    (or (when-let [[[_ cost] action] (first (sort-by first choices))]
          (let [rate (max (domestic/hourly-value town citizen)
                          (opportunity-rate town citizen time))]
            (if (and (pos? rate)
                     (pos? cost)
                     (> (or (forage-rate town citizen) 0) (/ rate cost)))
              {:activity :forage}
              action)))
        (when (and (pos? needed) (pos? (balance town citizen)))
          {:activity :explore-commerce,
           :fallback :forage,
           :questions [(supplier-question :potatoes
                                          :food
                                          (long (Math/ceil
                                                  (double (/ needed
                                                             (food/kcal-per-unit
                                                               :potatoes)))))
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
     (:household/production-water (household/purse town citizen) 0)))

(defn- collect-water
  [town citizen]
  (let [owner (:citizen/household citizen)
        barrel? (some #(= owner (:place/owner (d/entity town (:e %))))
                      (filter #(= :water-barrel (:v %))
                        (d/datoms town :aevt :place/kind)))
        load (min (goods/pack-space citizen :roots)
                  (- (+
                       (if barrel? 12000 3000)
                       (if (equipment/active town citizen :storage-jar) 3000 0))
                     (:household/production-water (household/purse town citizen)
                                                  0)))]
    (when-not (some #(= :work-water (:kind (:citizen/action %)))
                    (household/members town owner))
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
            (household/unload-food town citizen)))))))

(defn- craft-action
  [town citizen good]
  (when-let [site (craft-site town citizen good)]
    (cond (not (batch-fits? citizen good)) (household/unload-food town citizen)
          (water-short? town citizen good) (collect-water town citizen)
          :else site)))

(defn- fetch
  [town citizen good quantity]
  (if (pos? (goods/pack-space citizen good))
    (household/fetch town citizen good quantity)
    (when (pos? (get (household/storage-total town citizen :chest/inventory)
                     good
                     0))
      (household/unload-food town citizen))))

(defn- craft-plan
  [town citizen good]
  (let [pack (:citizen/inventory citizen {})
        needed (production/missing-inputs good pack)]
    (if (and (seq needed)
             (> (+ (goods/weight pack) (goods/weight needed))
                (goods/capacity :pack)))
      {:action (household/unload-food town citizen)}
      {:inputs (:inputs (production/recipes good)),
       :action (if (seq needed)
                 (some (fn [[input n]] (fetch town citizen input n)) needed)
                 (craft-action town citizen good))})))

(defn- choose-domestic
  [town citizen time target quantity offer]
  (let [{:keys [step cost hours]} (domestic/plan
                                    town
                                    citizen
                                    target
                                    quantity
                                    #(craft-action town citizen %)
                                    offer
                                    (demand/context town citizen time))
        {:keys [kind action good]} step]
    (when-let [choice (case kind
                        :buy action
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

(defn- workshop-options
  [town citizen context]
  (let [inventory (:tomorrow context)
        costs (:costs context)
        worker {:tools (tools/equipped town citizen),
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
        sell-goods (into #{}
                         (comp (mapcat (comp keys production/outputs))
                               (filter pricing/starting-prices))
                         recipes)
        buy-goods (into sell-goods
                        (comp (mapcat (comp keys :inputs production/recipes))
                              (filter pricing/starting-prices))
                        recipes)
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
        inputs (map #(-> %
                         :good
                         production/recipes
                         :inputs)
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
        stock (delay (household/stock town citizen))
        confirmed? (fn [{:keys [kind seller workshop]}]
                     (or (#{:craft :household-stock :work-water} kind)
                         workshop
                         (get-in (:citizen/trade-memory citizen)
                                 [:people seller])))
        choose
          (fn [best [target worker {:keys [good missing]}]]
            (let [{:keys [action inputs]}
                    (if (seq missing)
                      {:action (shop-for-inputs missing
                                                (delay (forecast worker target))
                                                supplier
                                                fuel)}
                      (when (empty? (production/missing-inputs good @stock))
                        (craft-plan town citizen good)))
                  ;; Earlier blocked jobs would fetch these inputs
                  ;; back. Alternatives can use the same units.
                  best (if inputs
                         (update best :inputs #(merge-with max % inputs))
                         best)]
              (if action
                (let [choice (cond-> (assoc action :score (scores target))
                               (#{:craft :trade} (:kind action))
                                 (assoc :production-target target))]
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
  (or (:place/batch (d/entity town [:place/id workstation]))
      (some (fn [{other-id :e, action :v}]
              (and (not= other-id (:db/id citizen))
                   (= workstation (:workstation action))
                   (:complete-ms action)
                   (exclusive? (:workstation (production/recipes (:good
                                                                   action))))))
            (d/datoms town :aevt :citizen/action))))

(defn- workstation-job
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
         equipped? (or (nil? requires) (equipment/active town citizen requires))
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
                 (household/stores town citizen))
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
        revenue (production/proceeds good (proceeds town citizen [good :bark]))]
    (when (and (knowledge/known? citizen good)
               (or (pos? (get inventory :logs 0))
                   (and log-hours (knowledge/known? citizen :logs)))
               (or (not= good :firewood) (fuel-storage? town citizen)))
      (production/score context
                        good
                        (get inventory good 0)
                        (/ revenue hours)))))

(defn- woodcutter-job
  [town citizen context time]
  (let [inventory (:tomorrow context)
        options (sort-by pop
                         (keep #(timber-score town citizen context %)
                               [:planks :firewood]))]
    (some
      (fn [score]
        (let [good (last score)
              action (cond
                       (pos? (:logs (:citizen/inventory citizen) 0))
                         (if (= good :planks)
                           (workstation-job town citizen good :sawing-planks)
                           (when-let [action (craft-location town citizen good)]
                             (assoc action :activity :splitting-firewood)))
                       (pos? (:logs inventory 0)) (fetch town citizen :logs 1)
                       (knowledge/known? citizen :logs)
                         (if (pos? (goods/pack-space citizen :logs))
                           (or (workstation-job town
                                                citizen
                                                :logs :cutting-logs
                                                true time)
                               (when-not (get-in citizen
                                                 [:citizen/discovered-places
                                                  :forest])
                                 {:activity :explore-forest}))
                           (household/unload-food town citizen)))]
          (when action
            (assoc action
              :score score
              :production-target good))))
      options)))

(defn- intended-batch
  [town member good time]
  (when (knowledge/known? member good)
    (if-let [yield (farming/yields good)]
      (when-let [well (water/target town
                                    member
                                    (:citizen/position member)
                                    (household/room-geometry town))]
        (when (and (some (fn [[section {:keys [state]}]]
                           (and (nil? (:crop state))
                                (not= section
                                      (:section (:citizen/action member)))))
                         (:citizen/fields member))
                   (= good
                      (first (crop-order town
                                         member
                                         time
                                         (hauling-hours town member well)))))
          [(+ time
              (skills/farm-ms member :sow)
              farming/maturity-ms
              (skills/farm-ms member :harvest)) member good yield]))
      (let [context (production-context town member time)
            timber? (= :woodcutter (:profession (production/recipes good)))
            target (if timber?
                     (:production-target
                       (woodcutter-job town member context time))
                     (first (:ranked (workshop-options town member context))))]
        (when (and (= target good)
                   (or timber?
                       (empty? (production/missing-inputs
                                 good
                                 (production/input-stock context
                                                         good
                                                         (:tomorrow context)))))
                   (empty? (production/missing-inputs
                             good
                             (household/stock town member))))
          [(+ time (skills/hours-ms (production/good-hours member good))) member
           good (:quantity (production/recipes good))])))))

(defn- first-surplus
  [town seller good batches]
  (loop [db town
         carry {}
         [[at worker product quantity] & more] (sort-by first batches)]
    (when at
      (let [[next-carry n]
              ((tax/forecast-output town worker) carry product quantity)
            ;; An estimate can include several harvests before the food
            ;; floor is met.
            person (d/entity db (:db/id worker))
            db (d/db-with db
                          [[:db/add (:db/id person) :citizen/inventory
                            (update (:citizen/inventory person {})
                                    product
                                    (fnil + 0)
                                    n)]])
            vendor (d/entity db (:db/id seller))]
        (if (and (pos? n)
                 (pos? (:available
                         (availability/sale-stock db vendor good :choose nil))))
          (long (Math/ceil (double at)))
          (recur db next-carry more))))))

(defn restock-estimate
  "Estimate the next saleable batch from the seller's household plans."
  [town seller good time]
  (when (seq (production/methods-by-good good))
    (let [members (household/members town (:citizen/household seller))
          batches (if (farming/yields good)
                    (farming/expected-harvests town members time)
                    (for [member members
                          :let [{:keys [kind complete-ms], recipe :good}
                                  (:citizen/action member)]
                          :when (and (= :craft kind)
                                     complete-ms
                                     (get (production/outputs recipe) good))]
                      [(+ complete-ms
                          (* 3600000
                             (:passive-hours (production/recipes recipe) 0)))
                       member good (get (production/outputs recipe) good)]))]
      (first-surplus
        town
        seller
        good
        (concat batches
                (filter #(= good (nth % 2)) (supply/passive-output town seller))
                (when-not (= :craft (:kind (:citizen/action seller)))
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
                         job (production/next-job citizen good available)]
                     (and (empty? (:missing job))
                          (empty? (production/missing-inputs (:good job) stock))
                          (craft-location town citizen good)
                          (craft-location town citizen (:good job)))))))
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
                      (equipment/active town citizen tool)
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
    (let [members (household/members town (:citizen/household citizen))
          pending
            (into #{} (keep #(get-in % [:citizen/action :domestic])) members)]
      (some (fn [good]
              (when (plans/available? citizen good time)
                (:action (ware-choice town citizen time good 1))))
            (remove pending (household/ware-needs town citizen))))))

(defn- share-stock
  [town citizen time protected]
  ;; Other members can see a pack in the forecast but can only fetch from
  ;; storage.
  (let [pack (:citizen/inventory citizen)
        surplus #(- (get pack % 0) (get protected % 0))]
    (when (some #(and (pos? (surplus %)) (zero? (food/kcal-per-unit %)))
                (keys pack))
      (some
        (fn [other]
          (when (not= (:db/id citizen) (:db/id other))
            (let [accessible (household/stock town other)
                  deliver
                    (fn [good n score]
                      (let [spare (surplus good)]
                        (when (pos? spare)
                          (some->
                            (household/delivery town citizen good (min n spare))
                            (assoc :score score)))))
                  due? (goods/clothing-due? (:citizen/clothing-until-ms other)
                                            time)]
              (or
                (when (and due? (zero? (goods/clothing-count accessible)))
                  (some #(deliver % 1 [-1 0 0 %]) goods/garments))
                (when (knowledge/known? other :carpentry)
                  (when-let [project (construction/assigned-order town other)]
                    (let [stored (household/storage-total town
                                                          other
                                                          :chest/inventory)
                          assigned (some->>
                                     (construction/assigned-order town citizen)
                                     (construction/required-materials town))]
                      (some
                        (fn [[g n]]
                          (let [spare (min (- n (get stored g 0))
                                           (- (surplus g) (get assigned g 0)))]
                            (when (pos? spare) (deliver g spare [0 0 0 g]))))
                        (construction/missing-materials town other project)))))
                (some (fn [good]
                        (when (zero? (get accessible good 0))
                          (deliver good 1 [1 0 0 good])))
                      (household/ware-needs town other))
                (let [context (production-context town other time)
                      {:keys [worker ranked scores]}
                        (workshop-options town other context)]
                  (some
                    (fn [target]
                      (let [inputs (production/input-stock context
                                                           target
                                                           (:tomorrow context))
                            {:keys [good missing]}
                              (production/next-job worker target inputs)]
                        (when (empty? missing)
                          (some (fn [[input n]]
                                  (deliver input n (scores target)))
                                (production/missing-inputs good accessible)))))
                    ranked))))))
        (household/members town (:citizen/household citizen))))))

(defn- production-choice
  [town citizen time farm]
  (let [context (delay (production-context town citizen time))
        {workshop :action, protected :inputs}
          (when (some #(and (production/workshop-good? %)
                            (knowledge/known? citizen %))
                      (keys production/recipes))
            (craft-or-shop town citizen time @context))
        timber (when (some #(knowledge/known? citizen %) [:planks :firewood])
                 (woodcutter-job town citizen @context time))
        choices (filter :kind
                  [workshop timber farm
                   (share-stock town citizen time protected)])]
    (or (some-> (first (sort-by :score choices))
                (dissoc :score))
        farm
        timber
        workshop)))

(def garments goods/garments)

(defn- clothing-options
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

(defn clothing-action
  [town citizen time]
  (when (goods/clothing-due? (:citizen/clothing-until-ms citizen) time)
    (some (fn [good]
            (if (pos? (get (:citizen/inventory citizen) good 0))
              {:kind :dress, :good good, :activity :dressing}
              (or (fetch town citizen good 1)
                  (when (plans/available? citizen good time)
                    (domestic-action town citizen time good 1)))))
          (clothing-options town citizen))))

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
    (let [purse (household/purse town citizen)
          wage (max (domestic/hourly-value town citizen)
                    production/minimum-hourly-return)
          footwear (delay (equipment/active-footwear town citizen))]
      (some
        (fn [good]
          (when (and (get (:citizen/benefits citizen) good)
                     (plans/available? citizen good time)
                     (if (#{:boots :shoes} good)
                       (not @footwear)
                       (and (not (equipment/active town citizen good))
                            (case good
                              :candle (and (zero? (:household/candles purse 0))
                                           (<= (:household/lit-until-ms purse 0)
                                               time))
                              :blanket
                                (pos? (:citizen/floor-sleep-nights citizen 0))
                              (useful-tool? citizen good))))
                     (let [price (personal-limit citizen good)]
                       (and (< (* 2 price) (:household/coins purse 0))
                            (benefits/worthwhile? citizen good price wage))))
            (when-let [a (:action (ware-choice town citizen time good 1))]
              (assoc a :improvement good))))
        [:boots :shoes :blanket :candle :axe :pickaxe :hoe :sickle :knife
         :shears :hammer :rope]))))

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

(defn- prepare-food
  [town citizen time]
  (when (some #(knowledge/known? citizen %) (keys industry/meals))
    (let [stock (household/stock town citizen)]
      (some (fn [id]
              (when (and (knowledge/known? citizen id)
                         (empty? (production/missing-inputs id stock))
                         (craft-site town citizen id))
                (:action (craft-plan town citizen id))))
            (sort-by #(production/good-hours citizen %)
                     (keys industry/meals))))))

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
          (household/unload-food town citizen))))
    (supply/processing town citizen)))

(defn decision
  ([town citizen time provision?] (decision town citizen time provision? nil))
  ([town citizen time provision? farm]
   (if provision?
     (or (prepare-food town citizen time)
         (food-purchase town citizen time)
         {:activity :explore-commerce, :fallback :forage})
     (or
       (clothing-action town citizen time)
       (collect-batch town citizen time)
       (when (knowledge/known? citizen :tend) (craft-site town citizen :tend))
       (when (and farm (not= :sow (:job farm))) farm)
       (ware-action town citizen time)
       (improvement town citizen time)
       (let [seek-clothes? (when (goods/clothing-due?
                                   (:citizen/clothing-until-ms citizen)
                                   time)
                             (let [{:keys [needs tomorrow]}
                                     (demand/context town citizen time)]
                               (> (:garment needs) (get tomorrow :garment 0))))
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
  (let [goal (or domestic responsibility)]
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
    (:step (domestic/plan town
                          citizen
                          (or domestic responsibility)
                          target
                          #(craft-action town citizen %)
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
                    :ready-ms (+ complete-ms (* 3600000 passive-hours)))]
        (d/db-with town
                   [[:db/add (:db/id station) :place/batch batch]
                    [:db/retract (:db/id citizen) :citizen/action]]))
      (obtain-output town citizen action))))

(defn- craft-step
  [town citizen
   {:keys [good position complete-ms input-cost workstation collecting],
    :as action} time end move-towards]
  (let [inventory (:citizen/inventory citizen {})
        costs (:citizen/costs citizen {})
        station (when workstation (d/entity town [:place/id workstation]))
        cancel #(d/db-with town
                           [[:db/retract (:db/id citizen) :citizen/action]])]
    (cond
      complete-ms (if (> complete-ms end)
                    [town end]
                    [(complete-work town citizen action) complete-ms])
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
      (and (= :sheep-pen (:place/kind station))
           (not (flock/ready? station time good)))
        [(cancel) time]
      (or (not (knowledge/known? citizen good))
          (not (batch-fits? citizen good)))
        [(d/db-with town [[:db/retract (:db/id citizen) :citizen/action]]) time]
      (not= position (:citizen/position citizen))
        (let [[moved next-time] (move-towards town citizen position time end)]
          (if (and (< time end)
                   (= (:citizen/position citizen)
                      (:citizen/position (d/entity moved (:db/id citizen)))))
            [(d/db-with moved [[:db/retract (:db/id citizen) :citizen/action]])
             next-time]
            [moved next-time]))
      (or (when-let [item (:requires (production/recipes good))]
            (not (equipment/active town citizen item)))
          (water-short? town citizen good)
          (not (still-needed? town citizen time action))
          (seq (production/missing-inputs good inventory))
          (when-let [kind (:workstation (production/recipes good))]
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
      (and (= good :logs)
           (not (woodland/timber? (d/entity town [:place/id workstation])
                                  position
                                  time)))
        [(woodland/empty-arrival town citizen time) time]
      (and (resources/kinds (:workstation (production/recipes good)))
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
      :else
        (let [{:keys [inputs hours]} (production/recipes good)
              [stock basis cost] (production/commit-inputs
                                   inventory
                                   costs
                                   (prices citizen :buy (keys inputs))
                                   good)
              rate (cond (and station
                              (= (:place/kind station)
                                 (industry/upgrades
                                   (:workstation (production/recipes good)))))
                           3/4
                         (resources/kinds (:place/kind station))
                           (resources/work-rate station)
                         :else 1)
              active (* rate hours)
              [town adjusted] (if (and (#{:weaver :tailor :shoemaker :chandler
                                          :ropemaker :blacksmith}
                                        (:profession (production/recipes good)))
                                       (>= (:town/expansion
                                             (d/entity town [:town/id :town])
                                             0)
                                           3))
                                (benefits/illuminate town citizen time active)
                                [town active])
              duration (skills/good-hours citizen good adjusted)
              town (tools/work town citizen (skills/recipe-skill good) duration)
              finish (+ time (skills/hours-ms duration))]
          [(d/db-with
             (cond->
               (sales/record-start town citizen (production/output good) time)
               (= :sheep-pen (:place/kind station))
                 (#(first (flock/work % station time good)))
               (resources/kinds (:workstation (production/recipes good)))
                 (resources/visit citizen
                                  {:id workstation}
                                  time
                                  (:quantity (production/recipes good)))
               (:requires (production/recipes good))
                 (equipment/wear
                   citizen
                   (:requires (production/recipes good))
                   (if (= good :net-fishing) (/ (- finish time) 3600000) 1))
               (:water-ml (production/recipes good))
                 (d/db-with [[:db/add (:db/id (household/purse town citizen))
                              :household/production-water
                              (- (:household/production-water
                                   (household/purse town citizen))
                                 (:water-ml (production/recipes good)))]])
               (= :forest (:workstation (production/recipes good)))
                 (woodland/begin citizen
                                 (d/entity town [:place/id workstation]))
               (= good :logs) (woodland/cut citizen
                                            (d/entity town
                                                      [:place/id workstation])
                                            position
                                            time))
             [{:db/id (:db/id citizen),
               :citizen/inventory stock,
               :citizen/costs basis,
               :citizen/action (assoc action
                                 :input-cost cost
                                 :labour-cost
                                   (* (/ (- finish time) 3600000)
                                      (if (:domestic action)
                                        (domestic/hourly-value town citizen)
                                        production/minimum-hourly-return))
                                 :complete-ms finish)}]) time]))))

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

(defn- domestic-order
  [town citizen time {:keys [good], :as action}]
  (let [step (revised-domestic-step town citizen time action)]
    (if (and (= :buy (:kind step)) (= good (:good step))) (:quantity step) 0)))

(defn- shop
  [town citizen
   {:keys [good plan production-target next-turn quantity wanted], :as action}
   time end origin]
  (let [check? (and (or production-target (:domestic-quantity action))
                    (if next-turn
                      (<= next-turn (if origin time end))
                      (or (not (:seller action))
                          (when-let [seller (d/entity (or origin town)
                                                      [:citizen/id
                                                       (:seller action)])]
                            (trade/in-talking-range?
                              (household/room-geometry town)
                              (:citizen/position citizen)
                              (:citizen/position seller))))))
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
                   (if refresh?
                     (get (shortages plan) good 0)
                     (domestic-order town citizen time action)))]
    (if (and check?
             (or (zero? required)
                 (and next-turn (> (or quantity 0) required))
                 (and refresh?
                      (:maximum action)
                      (pos? quantity)
                      (> (:maximum action) (or (ceiling quantity) 0)))))
      [(-> town
           (trade/cancel-inquiry citizen action time)
           (d/db-with [[:db/retract (:db/id citizen) :citizen/action]])) time]
      (trade/step town
                  citizen
                  (cond-> action
                    refresh? (assoc :plan plan)
                    check? (assoc :wanted (min wanted required)))
                  time
                  end
                  ceiling
                  restock-estimate
                  origin))))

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
    :craft (craft-step town citizen action time end move-towards)
    :dress (let [good (or good :garment)
                 life-ms (* 86400000 (second (equipment/life good)))
                 db (reduce #(equipment/wear %1 citizen %2 45) town garments)
                 db (equipment/equip db citizen good)]
             [(d/db-with db
                         [[:db/retract (:db/id citizen) :citizen/action]
                          [:db/add (:db/id citizen) :citizen/clothing-until-ms
                           (+ time life-ms)]]) time])))
