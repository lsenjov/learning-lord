(ns learning-lord.town.economy
  (:require [learning-lord.town.farming :as farming]
            [learning-lord.town.workload :as workload]
            [learning-lord.town.domestic :as domestic]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.tax :as tax]
            [datascript.core :as d]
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

(defn crop-order
  [town citizen inventory extra-hours]
  (production/ranked-jobs citizen
                          inventory
                          (proceeds town citizen crops)
                          extra-hours))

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

(declare workstation-job blocked-station)

(defn food-purchase
  [town citizen time]
  (let [needed (household/food-needed town citizen)
        position (:citizen/position citizen)
        room (household/room-geometry town)
        choices (for [good [:potatoes :onions :roots :berries]
                      :let [kcal (food/kcal-per-unit good)
                            wanted (long (Math/ceil (double (/ needed kcal))))
                            action (purchase town citizen time good wanted)]
                      :when action]
                  [[(/ (or (:quote action) (personal-limit citizen good)) kcal)
                    (navigation/path-distance room position (:position action))
                    good] action])]
    (or (second (first (sort-by first choices)))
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
    (or (seq inputs)
        (<= quantity (goods/pack-space citizen (production/output good))))))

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

(defn- craft-action
  [town citizen good]
  (when-let [site (craft-site town citizen good)]
    (if (batch-fits? citizen good) site (household/unload-food town citizen))))

(defn- fetch
  [town citizen good quantity]
  (if (pos? (goods/pack-space citizen good))
    (household/fetch town citizen good quantity)
    (when (pos? (get (household/storage-total town citizen :chest/inventory)
                     good
                     0))
      (household/unload-food town citizen))))

(defn- start-craft
  [town citizen good]
  (if-let [needed (seq (production/missing-inputs good
                                                  (:citizen/inventory citizen
                                                                      {})))]
    (some (fn [[input n]] (fetch town citizen input n)) needed)
    (craft-action town citizen good)))

(defn domestic-choice
  [town citizen time target quantity]
  (let [offer #(purchase town citizen time %1 %2)
        {:keys [step cost hours]} (domestic/plan town
                                                 citizen
                                                 target
                                                 quantity
                                                 #(craft-action town citizen %)
                                                 offer)
        {:keys [kind action good]} step]
    (when-let [choice (case kind
                        :buy action
                        :make (start-craft town citizen good)
                        nil)]
      {:action (assoc choice :domestic target),
       :hours hours,
       :expenses (- cost (* hours (domestic/hourly-value town citizen)))})))

(defn domestic-action
  [town citizen time target quantity]
  (:action (domestic-choice town citizen time target quantity)))

(defn- fuel-action
  [town citizen time plan]
  (when-let [action (domestic-action town citizen time :firewood 1)]
    (cond-> (dissoc action :domestic)
      (= :trade (:kind action)) (assoc :plan plan))))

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
  [town citizen inventory costs]
  (let [buy-prices (prices citizen :buy)
        sell-prices (proceeds town citizen)
        worker {:citizen/skills (:citizen/skills citizen),
                :citizen/knowledge
                  (into {}
                        (remove (fn [[good record]]
                                  (and (= :known (:state record))
                                       (:workstation (production/recipes good))
                                       (not (workstation-job town
                                                             citizen
                                                             good
                                                             :crafting
                                                             false)))))
                        (knowledge/records citizen))}
        ranked (filter production/workshop-good?
                 (production/ranked-jobs worker
                                         inventory
                                         costs
                                         buy-prices
                                         sell-prices
                                         0))
        forecast (fn [worker target]
                   (production/material-plan worker
                                             inventory
                                             costs
                                             buy-prices
                                             sell-prices
                                             target
                                             (tax/forecast-output town
                                                                  citizen)))]
    {:worker worker,
     :ranked ranked,
     :forecast forecast,
     :sell-prices sell-prices}))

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
  (let [inventory (household/planning-stock town citizen)
        {:keys [kind good coins]} (:citizen/action citizen)
        costs (cond-> (household/stock-costs town citizen)
                (and (= :collect kind) coins) (update good (fnil + 0) coins))
        {:keys [ranked worker forecast]}
          (workshop-options town citizen inventory costs)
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
                 (fallback-needs town citizen time inventory worker target))}))

(defn- craft-or-shop
  [town citizen time]
  (let [inventory (household/stock town citizen)
        {:keys [worker ranked forecast sell-prices]}
          (workshop-options town
                            citizen
                            inventory
                            (household/stock-costs town citizen))
        routes (mapcat #(workshop-routes worker inventory % (comp seq :missing))
                 ranked)
        choices (keep (fn [[target worker {:keys [good missing]}]]
                        (when (pos? (get sell-prices good 0))
                          (if (seq missing)
                            (let [plan (forecast worker target)
                                  quantities (shortages plan)]
                              (or (when (:firewood missing)
                                    (fuel-action town citizen time plan))
                                  (some (fn [material]
                                          (when-let [action (purchase
                                                              town
                                                              citizen
                                                              time
                                                              material
                                                              (get quantities
                                                                   material
                                                                   0))]
                                            (assoc action :plan plan)))
                                        (sort (keys missing)))))
                            (start-craft town citizen good))))
                      routes)
        confirmed? (fn [{:keys [kind seller workshop]}]
                     (or (#{:craft :household-stock} kind)
                         workshop
                         (get-in (:citizen/trade-memory citizen)
                                 [:people seller])))]
    (or (first (filter confirmed? choices))
        (first choices)
        (when (and (seq ranked) (not (blocked-station town citizen)))
          (let [[good n] (some #(first (sort (:missing (production/next-job
                                                         worker
                                                         %
                                                         inventory))))
                               ranked)]
            (cond-> {:activity :explore-commerce,
                     :fallback :forage,
                     :purpose :work-travel}
              (and good (pos? (balance town citizen)))
                (assoc :questions
                  [(supplier-question good :production n time)])))))))

(defn- usable-workstation?
  [citizen fixture kind]
  (and (= kind (:place/kind fixture))
       (household/usable? citizen {:owner (:place/owner fixture)})))

(defn- workstation-busy?
  [town citizen workstation]
  (some (fn [{other-id :e, action :v}]
          (and (not= other-id (:db/id citizen))
               (= workstation (:workstation action))
               (:complete-ms action)
               (#{:loom :sawbench :kiln}
                (:workstation (production/recipes (:good action))))))
        (d/datoms town :aevt :citizen/action)))

(defn- workstation-job
  ([town citizen good activity]
   (workstation-job town citizen good activity true))
  ([town citizen good activity available?]
   (let [{:keys [workstation]} (production/recipes good)
         sites
           (for [[id {:keys [kind position]}] (:citizen/discovered-places
                                                citizen)
                 :when (= workstation kind)
                 :let [fixture (d/entity town [:place/id id])]
                 :when (and fixture
                            (= position (:place/position fixture))
                            (usable-workstation? citizen fixture workstation)
                            (or (not available?)
                                (not (workstation-busy? town citizen id))))
                 :let [approach
                         (household/workstation-position town citizen fixture)]
                 :when approach
                 :let [distance (navigation/path-distance
                                  (household/room-geometry town)
                                  (:citizen/position citizen)
                                  approach)]
                 :when (< distance ##Inf)]
             [distance id approach])]
     (when-let [[_ id position] (first (sort sites))]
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
  [town citizen inventory good]
  (let [{:keys [quantity]} (production/recipes good)
        standard (+ (production/stock-hours good quantity)
                    (production/stock-hours :logs 1))
        stock (* standard (/ (get inventory good 0) quantity))
        share (tax/output-share (tax/effective town citizen :socage) :logs)
        log-hours (when (pos? share)
                    (/ (production/good-hours citizen :logs) share))
        hours (+ (production/good-hours citizen good) (or log-hours 0))
        revenue (* quantity (get (proceeds town citizen [good]) good))]
    (when (and (knowledge/known? citizen good)
               (< stock production/stock-target-hours)
               (or (not= good :firewood) (fuel-storage? town citizen))
               (or (pos? (get inventory :logs 0)) log-hours)
               (>= revenue (* hours production/minimum-hourly-return)))
      [(/ stock (/ revenue hours)) (- (/ revenue hours))])))

(defn- woodcutter-job
  [town citizen]
  (let [inventory (household/stock town citizen)
        options (for [good [:planks :firewood]
                      :let [score (timber-score town citizen inventory good)]
                      :when score]
                  [score good])]
    (when (seq options)
      (cond (pos? (:logs (:citizen/inventory citizen) 0))
              (some (fn [[_ good]]
                      (if (= good :planks)
                        (workstation-job town citizen good :sawing-planks)
                        (when-let [action (craft-location town citizen good)]
                          (assoc action :activity :splitting-firewood))))
                    (sort-by first options))
            (pos? (:logs inventory 0)) (fetch town citizen :logs 1)
            (knowledge/known? citizen :logs)
              (if (pos? (goods/pack-space citizen :logs))
                (or (workstation-job town citizen :logs :cutting-logs)
                    {:activity :explore-forest})
                (household/unload-food town citizen))))))

(defn opportunity-rate
  "Expected return from the next productive alternative with inputs on hand."
  [town citizen time]
  (let [stock (household/stock town citizen)
        costs (household/stock-costs town citizen)
        buy (prices citizen :buy)
        sell (proceeds town citizen)
        ranked (production/ranked-jobs citizen stock costs buy sell 0)
        ready? (fn [good]
                 (and (empty? (production/missing-inputs good stock))
                      (case (:profession (production/recipes good))
                        :farmer (farming/could-produce-job? (:citizen/fields
                                                              citizen)
                                                            time)
                        :woodcutter false
                        (craft-location town citizen good))))]
    (or (when (construction/ready? town citizen time)
          (workload/hourly-rate citizen))
        (when-let [good (first (filter ready? ranked))]
          (production/hourly-return citizen good stock costs buy sell 0))
        (when-let [action (and (some #(knowledge/known? citizen %)
                                     [:planks :firewood])
                               (woodcutter-job town citizen))]
          (when (:kind action)
            (some->> [:planks :firewood]
                     (keep #(timber-score town citizen stock %))
                     sort
                     first
                     second
                     -)))
        0)))

(defn- station-demand
  [town citizen]
  (let [inventory (household/stock town citizen)]
    (for [good [:cloth :planks]
          :when (and (knowledge/known? citizen good)
                     (empty? (production/missing-inputs good inventory))
                     (if (= good :planks)
                       (timber-score town citizen inventory :planks)
                       (some #{good}
                             (production/ranked-jobs
                               citizen
                               inventory
                               (household/stock-costs town citizen)
                               (prices citizen :buy)
                               (proceeds town citizen)
                               0))))]
      good)))

(defn missing-workstation
  [town citizen]
  (some (fn [good]
          (when-not (workstation-job town citizen good :crafting false)
            (:workstation (production/recipes good))))
        (station-demand town citizen)))

(defn blocked-station
  [town citizen]
  (some (fn [good]
          (when (and (empty? (production/missing-inputs good
                                                        (:citizen/inventory
                                                          citizen)))
                     (workstation-job town citizen good :crafting false)
                     (not (workstation-job town citizen good :crafting)))
            (:workstation (production/recipes good))))
        (station-demand town citizen)))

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
              (some #(= :potter (:profession %))
                    (vals (:citizen/discovered-places citizen)))
              (some #(or (= :potter (:profession %))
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

(defn decision
  [town citizen time provision?]
  (let [inventory (:citizen/inventory citizen {})
        clothes-due? (goods/clothing-due? (:citizen/clothing-until-ms citizen)
                                          time)]
    (if provision?
      (or (food-purchase town citizen time)
          {:activity :explore-commerce, :fallback :forage})
      (or (when clothes-due?
            (if (pos? (get inventory :garment 0))
              {:kind :dress, :activity :dressing}
              (or (fetch town citizen :garment 1)
                  (when (plans/available? citizen :garment time)
                    (domestic-action town citizen time :garment 1)))))
          (ware-action town citizen time)
          (let [commission (when (knowledge/known? citizen :carpentry)
                             (construction/plank-purchase town
                                                          citizen
                                                          time
                                                          (balance town
                                                                   citizen)))
                workshop (when (and (not commission)
                                    (some #(and (production/workshop-good? %)
                                                (knowledge/known? citizen %))
                                          (keys production/recipes)))
                           (craft-or-shop town citizen time))
                job (or commission
                        (when (:kind workshop) workshop)
                        (when (or (knowledge/known? citizen :planks)
                                  (knowledge/known? citizen :firewood))
                          (woodcutter-job town citizen))
                        workshop
                        (when clothes-due? {:activity :explore-commerce}))]
            (cond-> job
              (and clothes-due? (pos? (balance town citizen)))
                (update :questions
                        (fnil conj [])
                        (supplier-question :garment :clothing 1 time))))))))

(defn- finish-action
  [town citizen inventory costs extra]
  (d/db-with town
             [[:db/retract (:db/id citizen) :citizen/action]
              (merge {:db/id (:db/id citizen),
                      :citizen/inventory inventory,
                      :citizen/costs costs}
                     extra)]))

(defn- craft-step
  [town citizen
   {:keys [good position complete-ms input-cost workstation], :as action} time
   end move-towards]
  (let [inventory (:citizen/inventory citizen {})
        costs (:citizen/costs citizen {})]
    (cond
      complete-ms
        (if (> complete-ms end)
          [town end]
          (let [[town retained] (tax/collect-output
                                  town
                                  citizen
                                  (production/output good)
                                  (:quantity (production/recipes good)))
                [stock basis] (if (pos? retained)
                                (production/complete-job
                                  inventory
                                  costs
                                  (prices citizen :buy)
                                  good
                                  input-cost
                                  retained
                                  citizen
                                  (if (:domestic action)
                                    (domestic/hourly-value town citizen)
                                    production/minimum-hourly-return))
                                [inventory costs])]
            [(cond-> (finish-action town
                                    citizen
                                    stock
                                    basis
                                    (if (and (pos? retained)
                                             (not= good :logs)
                                             (not (:domestic action))
                                             (household/managed? town citizen))
                                      {:citizen/deposit (production/output
                                                          good)}
                                      {}))
               ;; Later citizens can still be at the beginning of this
               ;; slice.
               (and workstation
                    (#{:loom :sawbench :kiln}
                     (:workstation (production/recipes good)))
                    (d/entity town [:place/id workstation]))
                 (d/db-with [[:db/add [:place/id workstation] :place/released-ms
                              (max complete-ms
                                   (:place/released-ms
                                     (d/entity town [:place/id workstation])
                                     0))]])) complete-ms]))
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
      (or (seq (production/missing-inputs good inventory))
          (when-let [kind (:workstation (production/recipes good))]
            (let [fixture (when workstation
                            (d/entity town [:place/id workstation]))
                  approach
                    (when (and fixture
                               (usable-workstation? citizen fixture kind))
                      (household/workstation-position town citizen fixture))]
              (not (and approach
                        (= position approach)
                        (= position (:citizen/position citizen)))))))
        [(d/db-with town [[:db/retract (:db/id citizen) :citizen/action]]) time]
      (and workstation (workstation-busy? town citizen workstation))
        [(d/db-with town [[:db/retract (:db/id citizen) :citizen/action]]) time]
      (and workstation
           (< time
              (:place/released-ms (d/entity town [:place/id workstation]) 0)))
        [town
         (min end (:place/released-ms (d/entity town [:place/id workstation])))]
      :else (let [{:keys [inputs hours]} (production/recipes good)
                  [stock basis cost] (production/commit-inputs
                                       inventory
                                       costs
                                       (prices citizen :buy (keys inputs))
                                       good)
                  finish (+ time
                            (skills/hours-ms
                              (skills/good-hours citizen good hours)))]
              [(d/db-with town
                          [{:db/id (:db/id citizen),
                            :citizen/inventory stock,
                            :citizen/costs basis,
                            :citizen/action (assoc action
                                              :input-cost cost
                                              :complete-ms finish)}]) time]))))

(defn step
  [town citizen {:keys [kind good plan activity], :as action} time end
   move-towards]
  (case kind
    :collect (trade/collect town citizen action time end move-towards)
    :trade (if (= :buying-planks activity)
             (construction/step-purchase town citizen action time end)
             (trade/step
               town
               citizen
               action
               time
               end
               (fn [quantity]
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
                          (* quantity (personal-limit citizen good))))))))
    :install-ware
      (let [point (household/home-point town citizen)
            inventory (:citizen/inventory citizen)
            clear #(d/db-with town
                              [[:db/retract (:db/id citizen) :citizen/action]])]
        (cond (or (nil? point)
                  (not (some #{good} (household/ware-needs town citizen)))
                  (zero? (get inventory good 0)))
                [(clear) time]
              (not= point (:citizen/position citizen))
                (move-towards town citizen point time end)
              :else (let [[stock costs] (goods/remove-stock
                                          inventory
                                          (:citizen/costs citizen {})
                                          good
                                          1)
                          purse (household/purse town citizen)]
                      [(d/db-with (finish-action town citizen stock costs {})
                                  [(if (= good :bowl)
                                     {:db/id (:db/id purse),
                                      :household/bowls
                                        (inc (:household/bowls purse 0))}
                                     {:db/id (:db/id purse),
                                      :household/jug? true,
                                      :household/water-ml 0})]) time])))
    :craft (craft-step town citizen action time end move-towards)
    :dress (let [[stock basis] (goods/remove-stock (:citizen/inventory citizen)
                                                   (:citizen/costs citizen {})
                                                   :garment
                                                   1)]
             [(finish-action town
                             citizen
                             stock
                             basis
                             {:citizen/clothing-until-ms
                                (+ time goods/garment-life-ms)}) time])))
