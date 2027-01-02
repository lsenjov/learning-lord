(ns learning-lord.town.construction
  (:require [learning-lord.town.availability :as availability]
            [learning-lord.town.tools :as tools]
            [learning-lord.town.supply :as supply]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.study :as study]
            [learning-lord.town.tax :as tax]
            [datascript.core :as d]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.production :as production]
            [learning-lord.town.room :as room]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.report :as report]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.workload :as workload]))

(def stations
  #{:mill :hand-mill :oven :drying-rack :hearth :ropewalk :sheep-pen
    :butchers-block :tanning-vat :shoemakers-bench :candle-bench :charcoal-mound
    :furnace :forge :improved-loom :improved-sawbench :kiln :water-barrel})

(def ^:private projects
  {:bed {:planks 2, :hours 2},
   :table {:planks 3, :hours 3},
   :chair {:planks 1, :hours 1},
   :chest {:planks 2, :hours 2},
   :wardrobe {:planks 4, :hours 4},
   :loom {:planks 5, :hours 4},
   :sawbench {:planks 6, :hours 5, :outdoor? true},
   :extension {:planks 8, :hours 6},
   :building {:planks 12, :hours 8},
   :well {:planks 8, :hours 8, :outdoor? true},
   :mill {:materials {:planks 4}, :hours 3, :outdoor? true},
   :hand-mill {:materials {:planks 2}, :hours 2, :outdoor? true},
   :oven {:materials {:planks 5, :bricks 8}, :hours 6, :outdoor? true},
   :drying-rack {:materials {:planks 3, :rope 1}, :hours 3, :outdoor? true},
   :hearth {:materials {:bricks 4}, :hours 4, :outdoor? true},
   :ropewalk {:materials {:planks 4}, :hours 4, :outdoor? true},
   :sheep-pen {:materials {:planks 8, :rope 2}, :hours 6, :outdoor? true},
   :butchers-block {:materials {:planks 3}, :hours 3, :outdoor? true},
   :tanning-vat {:materials {:planks 4, :bricks 3}, :hours 5, :outdoor? true},
   :shoemakers-bench {:materials {:planks 4}, :hours 3, :outdoor? true},
   :candle-bench {:materials {:planks 3}, :hours 3, :outdoor? true},
   :charcoal-mound {:materials {:planks 4}, :hours 3, :outdoor? true},
   :furnace
     {:materials {:stone 8, :bricks 6, :planks 4}, :hours 8, :outdoor? true},
   :forge {:materials {:stone 8, :planks 4}, :hours 8, :outdoor? true},
   :improved-loom {:materials {:planks 6, :rope 2, :nails 4, :fittings 2},
                   :hours 7,
                   :outdoor? true},
   :improved-sawbench
     {:materials {:planks 8, :nails 4, :fittings 2}, :hours 7, :outdoor? true},
   :kiln {:materials {:stone 8, :planks 2}, :hours 7, :outdoor? true},
   :water-barrel {:materials {:planks 3}, :hours 3, :outdoor? true}})
(def ^:private plank-cost (pricing/baseline :planks))
(def ^:private retry-ms 60000)

(defn- expected-plank-price
  [carpenter]
  (or (trade/remembered-price carpenter :buy :planks)
      (trade/latest-asking-price carpenter :planks)
      plank-cost))

(defn- material-cost
  [carpenter quantity]
  (let [stock (:citizen/inventory carpenter {})
        costs (:citizen/costs carpenter {})
        priced (if (contains? costs :planks) (min quantity (:planks stock 0)) 0)
        owned (goods/stock-cost stock costs :planks priced)
        missing (- quantity priced)]
    (if (pos? missing)
      (+ owned (* missing (expected-plank-price carpenter)))
      owned)))

(defn- remaining-work
  [{:keys [kind hours remaining-ms]}]
  (or remaining-ms (skills/hours-ms (or hours (:hours (projects kind))))))

(defn- project-ms
  [carpenter project]
  (skills/hours-ms (skills/project-hours carpenter
                                         (:kind project)
                                         (/ (remaining-work project) 3600000))))

(defn- project-materials
  [{:keys [kind materials]}]
  (let [plan (projects kind)]
    (or materials
        (:materials plan)
        (when-let [n (:planks plan)] {:planks n})
        {})))

;; Snapshot the terms before negotiation. Existing saves without terms
;; keep the original hours and material quantities from the project table.
(defn- with-terms
  [{:keys [kind], :as request}]
  (assoc request
    :hours (* 10 (:hours (projects kind)))
    :materials (update-vals (project-materials request) #(* 3 %))))

(defn- quotation
  [carpenter {:keys [hours materials], :as request}]
  (let [cost (reduce-kv
               (fn [total good quantity]
                 (+ total
                    (if (= good :planks)
                      (material-cost carpenter quantity)
                      (* quantity
                         (or (trade/remembered-price carpenter :buy good)
                             (trade/latest-asking-price carpenter good)
                             (pricing/baseline good))))))
               0
               materials)
        materials-cost (long (Math/ceil (double cost)))]
    {:material-coins materials-cost,
     :asking (+ materials-cost (* hours (workload/hourly-rate carpenter))),
     :minimum (+ materials-cost
                 (* (/ (project-ms carpenter request) 3600000)
                    production/minimum-hourly-return))}))

(defn quote-project
  [carpenter kind]
  (:asking (quotation carpenter (with-terms {:kind kind}))))

(defn- customer-limit
  [purse budget need {:keys [hours materials]}]
  (let [extra-days (max 0 (- (household/shortage-days purse need) 2))
        labour (* hours pricing/baseline-hourly-return)
        value (+ (reduce-kv (fn [total good quantity]
                              (+ total (* quantity (pricing/baseline good))))
                            0
                            materials)
                 labour
                 (* extra-days 1/20 labour))]
    (long (min budget value))))

(defn- order-attribute
  [kind]
  (if (= :bed kind) :household/bed-order :household/order))

(defn- order
  [purse]
  (or (:household/order purse)
      (when-let [bed (:household/bed-order purse)]
        (assoc bed
          :kind :bed
          :object (:bed bed)))))

(defn- orders
  [town]
  (for [attribute [:household/bed-order :household/order]
        {:keys [e]} (d/datoms town :aevt attribute)
        :let [purse (d/entity town e)]]
    (assoc (order purse) :customer (:household/id purse))))

(defn required-materials
  [town {:keys [position], :as project}]
  (let [pile (get-in (d/entity town [:town/id :town])
                     [:town/construction-stockpiles position]
                     {})]
    (into {}
          (for [[good quantity] (project-materials project)]
            [good (max 0 (- quantity (get pile good 0)))]))))

(defn required-planks
  [town project]
  (get (required-materials town project) :planks 0))

(defn missing-materials
  [town carpenter project]
  (into {}
        (for [[good quantity] (required-materials town project)]
          [good
           (max 0 (- quantity (get (:citizen/inventory carpenter) good 0)))])))

(defn missing-planks
  [town carpenter project]
  (get (missing-materials town carpenter project) :planks 0))

(defn assigned-order
  [town carpenter]
  (some #(when (= (:citizen/id carpenter) (:carpenter %)) %) (orders town)))

(defn- site-pile
  [town position]
  (get-in (d/entity town [:town/id :town])
          [:town/construction-stockpiles position]
          {}))

(defn- set-site-pile
  [town position pile]
  (let [entity (d/entity town [:town/id :town])
        piles (:town/construction-stockpiles entity {})
        piles (if (some pos? (vals (dissoc pile :cost :costs)))
                (assoc piles position pile)
                (dissoc piles position))]
    (d/db-with town
               [{:db/id (:db/id entity),
                 :town/construction-stockpiles piles}])))

(defn spare-planks
  [town member]
  (let [held (get (:citizen/inventory member) :planks 0)]
    (if-let [project (assigned-order town member)]
      (max 0 (- held (required-planks town project)))
      held)))

(defn- material-allocation
  [town carpenter project time good]
  (let [supply (supply/forecast town carpenter time)
        own (+ (get (:citizen/inventory carpenter) good 0)
               (get-in supply [:incoming (:db/id carpenter) good] 0))
        required (get (required-materials town project) good 0)
        stored (get
                 (household/known-storage-total town carpenter :chest/inventory)
                 good
                 0)]
    {:buy (max 0 (- required (get-in supply [:tomorrow good] 0))),
     :fetch (min stored (max 0 (- required own)))}))

(defn- shortfalls
  [town project supply]
  (into {}
        (for [[good n] (required-materials town project)
              :let [missing (- n (get-in supply [:tomorrow good] 0))]
              :when (pos? missing)]
          [good missing])))

(defn materials-to-buy
  [town carpenter project time]
  (shortfalls town project (supply/forecast town carpenter time)))

(defn- outstanding-at-agreement
  [town builder project time]
  (let [stock (merge-with
                +
                (:citizen/inventory builder {})
                (household/storage-total town builder :chest/inventory))]
    (shortfalls town project (supply/forecast-from town builder time stock))))

(defn planks-to-buy
  [town carpenter project time]
  (get (materials-to-buy town carpenter project time) :planks 0))

(defn- search-possible?
  [town carpenter project time [good quantity]]
  ;; Only an accepted order has a site where we can unload a partial batch.
  (or (and (:object project)
           (pos? (get (:citizen/inventory carpenter) good 0))
           (zero? (goods/pack-space carpenter good)))
      (trade/shopping-target town carpenter time good quantity true)
      ;; A supplier who asked us to come back later is still a lead.
      (trade/pending-supplier? carpenter good time)
      (some (fn [[id item]]
              (and (= item good)
                   (let [lead (or (get-in carpenter
                                          [:citizen/trade-memory :people id])
                                  (get-in carpenter
                                          [:citizen/discovered-places id]))]
                     (and lead
                          (if (:goods lead)
                            (contains? (:goods lead) good)
                            (= (availability/supplier-profession good)
                               (:profession lead)))))))
            (get-in carpenter [:citizen/trade-memory :missed]))
      (exploration/target town carpenter (:citizen/position carpenter))))

(defn- material-budget
  [missing]
  (reduce-kv (fn [total good quantity]
               (+ total (* quantity (pricing/baseline good))))
             0
             missing))

(defn- can-source?
  [town carpenter project]
  (let [time (:town/time-ms (d/entity town [:town/id :town]) 0)
        missing (materials-to-buy town carpenter project time)
        purse (household/known-purse town carpenter)]
    (or (empty? missing)
        (and (not (:plank-order-failed? (:citizen/trade-memory carpenter)))
             (>= (:household/coins purse 0) (material-budget missing))
             (or (not (and (:object project) (:player-order? project)))
                 (every? (partial search-possible? town carpenter project time)
                         missing))))))

(defn- space-project
  [town purse need]
  (let [home (:household/home purse)]
    (when (and home (not (household/outdoor? need)))
      (when-let [shell (household/expansion-site town home)]
        (let [kind (if (:parent shell) :extension :building)]
          {:kind kind,
           :need need,
           :shell shell,
           :position (room/outer-door shell)})))))

(defn- request-for
  [town purse need]
  (if-let [site (household/object-site town purse need)]
    (cond-> {:kind need, :position site}
      (and (= :mill need)
           (some #(= :quarry (:v %)) (d/datoms town :aevt :place/kind)))
        (assoc :materials {:planks 4, :stone 4}))
    (if-let [table (when (= :chair need)
                     (household/object-site town purse :table))]
      {:kind :table, :need need, :position table}
      (space-project town purse need))))

(defn- budget
  [purse missing-food]
  (long (- (:household/coins purse 0)
           (* (pricing/baseline :roots) missing-food))))

(defn household-requests
  [town citizen]
  (when-not (= household/estate-id (:citizen/household citizen))
    (let [known (household/known-purse town citizen)]
      (when-not (order known)
        (let [available (delay (budget known
                                       (household/food-needed town citizen)))]
          (not-empty
            (vec (for [need (household/needs known)
                       :when (projects need)
                       :let [request (some-> (request-for town known need)
                                             with-terms)]
                       :when request
                       :let [limit
                               (customer-limit known @available need request)]
                       :when (pos? limit)]
                   (assoc request :limit limit)))))))))

(defn remember-plan
  [town citizen]
  (if (and (not= household/estate-id (:citizen/household citizen))
           (household/at-home? town citizen))
    (let [requests (household-requests town citizen)]
      (cond (= requests (:citizen/construction-plan citizen)) town
            requests (d/db-with town
                                [[:db/add (:db/id citizen)
                                  :citizen/construction-plan requests]])
            :else (d/db-with town
                             [[:db/retract (:db/id citizen)
                               :citizen/construction-plan]])))
    town))

(defn- reserve
  [town purse {:keys [kind coins], :as request} time]
  (let [id (keyword (str "commissioned-" (name kind))
                    (str (name (:household/id purse)) "-" time))
        project (assoc request
                  :ordered-ms time
                  :object id)]
    (d/db-with town
               (cond-> [(assoc (report/payment purse {:construction (- coins)})
                          (order-attribute kind)
                            (cond-> project (= :bed kind) (assoc :bed id)))]
                 (:household/estate-order-failure purse)
                   (conj [:db/retract (:db/id purse)
                          :household/estate-order-failure])))))



(defn- valid-site?
  [town purse {:keys [kind need shell position player-order?], :as project}]
  (cond player-order? (household/estate-site-valid? town project)
        shell (and (not (household/object-site town purse need))
                   (= shell
                      (household/expansion-site town (:household/home purse))))
        :else (or (= position (household/object-site town purse kind))
                  (household/site-valid? town purse kind position))))

(defn- needed?
  [purse {:keys [need kind player-order?]}]
  (or player-order? (some #{(or need kind)} (household/needs purse))))

(defn- sourcing?
  [town carpenter {:keys [customer kind], :as project}]
  (let [purse (d/entity town [:household/id customer])]
    (and (some pos? (vals (missing-materials town carpenter project)))
         (needed? purse project)
         (valid-site? town purse project)
         (can-source? town carpenter project))))

(defn material-purchase
  [town carpenter time coins]
  (when-let [{:keys [customer object ordered-ms kind], :as project}
               (assigned-order town carpenter)]
    (when (and (>= time ordered-ms) (sourcing? town carpenter project))
      (when-let [[good {missing :buy, available :fetch}]
                   (first (keep (fn [good]
                                  (let [allocation (material-allocation
                                                     town
                                                     carpenter
                                                     project
                                                     time
                                                     good)]
                                    (when (or (pos? (:buy allocation))
                                              (pos? (:fetch allocation)))
                                      [good allocation])))
                                (keys (project-materials project))))]
        (let [carried (get (:citizen/inventory carpenter) good 0)
              pile (site-pile town (:position project))
              load-capacity (goods/pack-space carpenter good)
              fetch-quantity (min available load-capacity)]
          (cond
            (zero? load-capacity) (household/unload
                                    town
                                    carpenter
                                    (required-materials town project))
            (pos? fetch-quantity)
              (some-> (household/fetch town carpenter good fetch-quantity)
                      (assoc :commission object))
            (zero? missing) nil
            :else
              (let [price (or (trade/remembered-price carpenter :buy good)
                              (trade/latest-asking-price carpenter good)
                              (pricing/baseline good))
                    held-cost (+ (* carried price)
                                 (get-in
                                   pile
                                   [:costs good]
                                   (if (= good :planks) (:cost pile 0) 0)))
                    ;; Price surprises reduce earnings on the agreed job.
                    budget (min coins
                                (- (:quoted-net project (:coins project))
                                   held-cost))]
                (if-let [action
                           (trade/decision town carpenter time good missing)]
                  (assoc action
                    :activity
                      (if (= good :planks) :buying-planks :buying-material)
                    :commission object
                    :customer customer
                    :good good
                    :unit-price-limit (/ budget missing))
                  {:activity :explore-commerce,
                   :purpose
                     (if (= good :planks) :buying-planks :buying-material),
                   :questions
                     [{:type :supplier,
                       :good good,
                       :cause
                         {:kind :no-supplier,
                          :purpose :commission,
                          :commission object,
                          :wanted missing,
                          :time-ms time,
                          :text
                            "Could not find anyone who can supply this construction material."}}]}))))))))

(def plank-purchase material-purchase)

(defn- carried-material
  [town citizen project]
  (some (fn [[good quantity]]
          (when (and (pos? quantity)
                     (pos? (get (:citizen/inventory citizen) good 0)))
            good))
        (required-materials town project)))

(defn decision
  [town citizen]
  (when (knowledge/known? citizen :carpentry)
    (when-let [{:keys [customer kind ordered-ms], :as project}
                 (assigned-order town citizen)]
      (let [source? (sourcing? town citizen project)
            delivery (when (and source?
                                (some (fn [[good quantity]]
                                        (and (pos? quantity)
                                             (zero? (goods/pack-space citizen
                                                                      good))))
                                      (missing-materials town citizen project)))
                       (carried-material town citizen project))]
        (when (or (not source?) delivery)
          {:kind (if (= kind :bed) :build-bed :build-object),
           :activity (if delivery
                       :delivering-material
                       (case kind
                         :bed :building-bed
                         :extension :extending-home
                         :building :constructing-building
                         :building-object)),
           :ordered-ms ordered-ms,
           :customer customer})))))

(defn- clear-action
  [carpenter]
  [:db/retract (:db/id carpenter) :citizen/action])

(defn fetch-materials
  [town carpenter action time]
  (let [order (assigned-order town carpenter)
        good (or (:fetch action) (:good action) :planks)
        quantity (when (and order
                            (or (nil? (:commission action))
                                (= (:commission action) (:object order))))
                   (:fetch
                     (material-allocation town carpenter order time good)))]
    (if (pos? (or quantity 0))
      (household/transfer town
                          carpenter
                          (-> action
                              (assoc :good good)
                              (update :quantity min quantity)))
      (d/db-with town [(clear-action carpenter)]))))

(def fetch-planks fetch-materials)

(defn- close-questions
  [carpenter order status time]
  (let [reason (if (= status :resolved)
                 "I had enough materials to finish the work."
                 "The commission was cancelled.")]
    (mapcat #(when (= (:object order) (:commission (peek (:question/causes %))))
               (questions/close % status time reason))
      (questions/active carpenter))))

(defn- refund
  [town carpenter purse project time]
  (d/db-with town
             (into [[:db/retract (:db/id purse)
                     (order-attribute (:kind project))]
                    (report/payment purse {:construction (:coins project)})]
                   (close-questions carpenter project :obsolete time))))

(defn- cancel
  [town carpenter purse kind order time]
  (let [reason (when (:player-order? order)
                 (cond
                   (not (valid-site? town purse order))
                     "The chosen site is blocked."
                   (some pos? (vals (missing-materials town carpenter order)))
                     "The carpenter could not obtain the required materials."
                   :else "The carpenter could not reach the site."))]
    [(d/db-with (refund town carpenter purse order time)
                (cond-> [(clear-action carpenter)]
                  (:player-order? order) (conj [:db/add (:db/id purse)
                                                :household/estate-order-failure
                                                reason]))) time]))

(defn step-purchase
  ([town carpenter action time end]
   (step-purchase town carpenter action time end nil nil))
  ([town carpenter action time end estimate]
   (step-purchase town carpenter action time end estimate nil))
  ([town carpenter
    {:keys [commission customer wanted unit-price-limit good], :as action} time
    end estimate origin]
   (let [purse (when customer (d/entity town [:household/id customer]))
         {:keys [kind], :as project} (order purse)
         interrupted #(trade/cancel-inquiry town carpenter action time)]
     (cond (or (not project)
               (not= commission (:object project))
               (not= (:citizen/id carpenter) (:carpenter project))
               (not= wanted
                     (get (materials-to-buy town carpenter project time)
                          (or good :planks)
                          0)))
             [(d/db-with (interrupted) [(clear-action carpenter)]) time]
           (not (and (needed? purse project) (valid-site? town purse project)))
             (cancel (interrupted) carpenter purse kind project time)
           :else (let [[after stop] (trade/step town
                                                carpenter
                                                action
                                                time
                                                end
                                                #(* % unit-price-limit)
                                                estimate
                                                origin)
                       buyer (d/entity after (:db/id carpenter))]
                   ;; Personal needs can take priority immediately after
                   ;; this trade.
                   (if (:plank-order-failed? (:citizen/trade-memory buyer))
                     (cancel after buyer purse kind project stop)
                     [after stop]))))))

(defn- work-position
  [town kind position]
  (if (or (#{:extension :building} kind) (:outdoor? (projects kind)))
    position
    (let [layout (household/room-at town position)
          furnished (room/with-object layout kind position)
          fixture (peek (:fixtures furnished))
          entry (room/inner-door furnished)]
      (some #(when (room/route furnished entry %) %)
            (room/access-points furnished fixture)))))

(defn ready?
  [town carpenter time]
  (when-let [{:keys [kind position customer ordered-ms], :as order}
               (and (knowledge/known? carpenter :carpentry)
                    (assigned-order town carpenter))]
    (let [purse (d/entity town [:household/id customer])]
      (and (<= ordered-ms time)
           (not-any? pos? (vals (missing-materials town carpenter order)))
           (needed? purse order)
           (valid-site? town purse order)
           (when-let [point (work-position town kind position)]
             (navigation/route (household/room-geometry town)
                               (:citizen/position carpenter)
                               point))))))

(defn- finish
  [town carpenter purse kind {:keys [object position coins shell], :as order}
   time]
  (let [payee (d/entity town [:household/id (:citizen/household carpenter)])
        materials (project-materials order)
        pile (site-pile town position)
        initial-costs (cond-> (:costs pile {})
                        (and (pos? (:planks pile 0))
                             (not (contains? (:costs pile {}) :planks)))
                          (assoc :planks (:cost pile 0)))
        [inventory costs remaining-pile remaining-costs]
          (reduce-kv
            (fn [[inventory costs remaining-pile remaining-costs] good quantity]
              (let [from-pile (min quantity (get pile good 0))
                    from-pack (- quantity from-pile)
                    [inventory costs]
                      (goods/remove-stock inventory costs good from-pack)
                    left (- (get pile good 0) from-pile)
                    spent (get-in pile
                                  [:costs good]
                                  (if (= good :planks) (:cost pile 0) 0))
                    left-cost
                      (if (pos? left) (* spent (/ left (get pile good))) 0)]
                [inventory costs
                 (if (pos? left)
                   (assoc remaining-pile good left)
                   (dissoc remaining-pile good))
                 (if (pos? left)
                   (assoc remaining-costs good left-cost)
                   (dissoc remaining-costs good))]))
            [(:citizen/inventory carpenter) (:citizen/costs carpenter {})
             (dissoc pile :cost :costs) initial-costs]
            materials)
        town (set-site-pile town
                            position
                            (assoc remaining-pile :costs remaining-costs))
        [town net] (tax/collect-revenue town carpenter coins)
        attribute (order-attribute kind)]
    (household/invalidate-movement-room-geometry!)
    (household/record-payment
      (d/db-with
        (if shell
          (buildings/install town (:household/home purse) object shell)
          (household/add-object town
                                (:household/id purse)
                                object
                                kind
                                position))
        (into [(clear-action carpenter) [:db/retract (:db/id purse) attribute]
               (report/payment payee
                               {:commissions coins, :revenue-tax (- net coins)})
               {:db/id (:db/id carpenter),
                :citizen/inventory inventory,
                :citizen/costs costs}]
              (close-questions carpenter order :resolved time)))
      carpenter
      net)))

(defn- update-action
  [town carpenter action]
  (d/db-with town [[:db/add (:db/id carpenter) :citizen/action action]]))

(defn- stop-work
  [town carpenter {:keys [work-start-ms project complete-ms]} time]
  (cond-> town
    (and complete-ms (< time complete-ms)) (study/end-observations carpenter
                                                                   time)
    ;; Older saves already charged the entire job when work started.
    (and work-start-ms (> time work-start-ms))
      (tools/work carpenter
                  (skills/project-skill project)
                  (/ (- time work-start-ms) 3600000))))

(defn- pause
  [town carpenter purse project
   {:keys [work-start-ms waiting-for-site?], :as action} time]
  (let [kind (:kind project)
        attribute (order-attribute kind)
        remaining (cond waiting-for-site? 0
                        (nil? work-start-ms) (- (:complete-ms action) time)
                        :else (- (remaining-work project)
                                 (skills/project-work-ms carpenter
                                                         kind
                                                         (- time
                                                            work-start-ms))))]
    [(d/db-with (stop-work town carpenter action time)
                [(clear-action carpenter)
                 [:db/add (:db/id purse) attribute
                  (cond-> (assoc (get purse attribute)
                            :remaining-ms (max 0 remaining))
                    (and (not waiting-for-site?) (nil? work-start-ms))
                      (assoc :prepaid-work? true))]]) time]))

(defn step
  [town carpenter {:keys [customer complete-ms], :as action} time end
   move-towards & [break-ms]]
  (let [purse (d/entity town [:household/id customer])
        {:keys [ordered-ms position kind shell], :as order} (order purse)
        work-target (:work-position action)
        end (if break-ms (max time (min end break-ms)) end)
        delivering? (#{:delivering-planks :delivering-material}
                     (:activity action))]
    (cond
      (not= (:citizen/id carpenter) (:carpenter order))
        [(d/db-with town [(clear-action carpenter)]) time]
      (and (not complete-ms) break-ms (<= break-ms time))
        [(d/db-with town [(clear-action carpenter)]) end]
      (< time ordered-ms) [town (min ordered-ms end)]
      (or (not (needed? purse order))
          (and (not delivering?)
               (some pos? (vals (missing-materials town carpenter order)))))
        (cancel (stop-work town carpenter action time)
                carpenter
                purse
                kind
                order
                time)
      (and complete-ms break-ms (<= break-ms end) (< break-ms complete-ms))
        (pause town carpenter purse order action end)
      (and complete-ms (> complete-ms end)) [town end]
      (and complete-ms (not (valid-site? town purse order)))
        (cancel (stop-work town carpenter action complete-ms)
                carpenter
                purse
                kind
                order
                (max time complete-ms))
      complete-ms
        (let [furnished (when-not (or shell (:outdoor? (projects kind)))
                          (room/with-object (household/room-at town position)
                                            kind
                                            position))
              time (max time complete-ms)
              town (stop-work town carpenter action complete-ms)]
          (if (or (and shell (buildings/occupied? town shell))
                  (and furnished
                       (household/installation-blocker town furnished)))
            [(update-action town
                            carpenter
                            (assoc (dissoc action :work-start-ms)
                              :waiting-for-site? true
                              :complete-ms (+ time retry-ms))) time]
            [(finish town carpenter purse kind order time) time]))
      delivering?
        (let [target (or work-target (work-position town kind position))]
          (cond (nil? target) (cancel town carpenter purse kind order time)
                (not= target (:citizen/position carpenter))
                  (let [[moved next-time]
                          (move-towards town carpenter target time end)]
                    (if (and (< time end) (identical? moved town))
                      (cancel town carpenter purse kind order time)
                      [(if (identical? moved town)
                         town
                         (update-action moved
                                        carpenter
                                        (assoc action :work-position target)))
                       next-time]))
                :else
                  (let [good (or (:good action)
                                 (when (= :delivering-planks (:activity action))
                                   :planks)
                                 (carried-material town carpenter order))
                        inventory (:citizen/inventory carpenter {})
                        costs (:citizen/costs carpenter {})
                        quantity (min
                                   (get inventory good 0)
                                   (get (required-materials town order) good 0))
                        [inventory costs cost]
                          (goods/remove-stock inventory costs good quantity)
                        pile (site-pile town position)
                        old-quantity (get pile good 0)
                        old-cost (get-in pile
                                         [:costs good]
                                         (if (= good :planks) (:cost pile 0) 0))
                        next (set-site-pile
                               town
                               position
                               (-> pile
                                   (assoc good (+ old-quantity quantity))
                                   (assoc-in [:costs good] (+ old-cost cost))))]
                    [(d/db-with next
                                [{:db/id (:db/id carpenter),
                                  :citizen/inventory inventory,
                                  :citizen/costs costs}
                                 [:db/retract (:db/id carpenter)
                                  :citizen/action]]) time])))
      (nil? work-target)
        (if (valid-site? town purse order)
          (if-let [target (work-position town kind position)]
            [(update-action town carpenter (assoc action :work-position target))
             time]
            (cancel town carpenter purse kind order time))
          (cancel town carpenter purse kind order time))
      (= work-target (:citizen/position carpenter))
        (let [prepaid? (:prepaid-work? order)
              ms (if prepaid?
                   (:remaining-ms order)
                   (project-ms carpenter order))]
          [(update-action town
                          carpenter
                          (cond-> (assoc action
                                    :project kind
                                    :complete-ms (+ time ms))
                            (not prepaid?) (assoc :work-start-ms time))) time])
      :else (let [[moved next-time]
                    (move-towards town carpenter work-target time end)]
              (if (and (< time end) (identical? moved town))
                (cancel town carpenter purse kind order time)
                [moved next-time])))))

(defn- estate-purse [town] (d/entity town [:household/id household/estate-id]))

(defn- now [town] (:town/time-ms (d/entity town [:town/id :town]) 0))

(def ^:private contingency 15/100)

(defn estate-estimate
  [town site]
  (let [lord (d/entity town [:citizen/id household/estate-id])
        {:keys [materials hours]} (with-terms site)
        rate (:citizen/last-carpentry-rate lord pricing/baseline-hourly-return)
        estimate (long (Math/ceil
                         (double
                           (reduce-kv
                             (fn [sum good n]
                               (+ sum
                                  (* n
                                     (or (trade/remembered-price lord :buy good)
                                         (trade/latest-asking-price lord good)
                                         (pricing/baseline good)))))
                             (* hours rate)
                             materials))))]
    {:estimate estimate,
     :limit (long (Math/ceil (double (* estimate (inc contingency)))))}))

(defn request-estate
  [town site limit]
  (let [purse (estate-purse town)]
    (when (or (order purse) (:household/construction-request purse))
      (throw (ex-info "The estate already has a construction request." {})))
    (when-not (and purse
                   (some #{site} (household/estate-sites town (:kind site))))
      (throw (ex-info "That estate site is no longer available." {})))
    (when-not (pos-int? limit)
      (throw (ex-info "Enter a positive whole number of coins." {})))
    (let [request (with-terms (assoc site
                                :player-order? true
                                :limit limit
                                :estimate (:estimate (estate-estimate town
                                                                      site))))]
      (d/db-with
        town
        [[:db/add (:db/id purse) :household/construction-request request]
         [:db/retract (:db/id purse) :household/estate-order-failure]]))))

(defn- clear-request
  [town]
  (let [lord (d/entity town [:citizen/id household/estate-id])]
    (d/db-with
      town
      (cond-> [[:db/retract (:db/id (estate-purse town))
                :household/construction-request]
               [:db/retract (:db/id lord) :citizen/construction-status]
               [:db/retract (:db/id lord) :citizen/construction-retries]
               [:db/add (:db/id lord) :citizen/estate-orders
                (dissoc (:citizen/estate-orders lord {}) :construction)]]
        (= :commission (:kind (:citizen/action lord))) (conj (clear-action
                                                               lord))))))

(defn current-request?
  [town customer request]
  (let [purse (household/purse town customer)]
    (and (not (order purse))
         (if (:player-order? request)
           (and (= household/estate-id (:citizen/id customer))
                (= request (:household/construction-request purse)))
           (and (not= household/estate-id (:citizen/household customer))
                (needed? purse request)))
         (valid-site? town purse request))))

(defn- bargain
  [town customer builder request]
  (let [limit (min (:limit request)
                   (budget (household/known-purse town customer)
                           (household/food-needed town customer)))
        {:keys [asking minimum]} (quotation builder request)
        share (tax/revenue-share town builder)
        asking (tax/gross-price asking share)
        minimum (tax/gross-price minimum share)
        bid (when asking (min asking limit))]
    (cond (not asking) {:status :unavailable}
          (not (pos? limit)) {:status :unfunded}
          :else (let [agreed? (>= bid minimum)]
                  (cond-> {:asking asking,
                           :bid bid,
                           :rate (workload/hourly-rate builder),
                           :status (cond agreed? :agreed
                                         (< limit (:limit request)) :unfunded
                                         :else :declined)}
                    agreed? (assoc :deal
                              (cond-> (assoc (dissoc request :limit :estimate)
                                        :asked-coins asking
                                        :coins bid
                                        :carpenter (:citizen/id builder))
                                (< share 1) (assoc :quoted-net
                                              (* bid share)))))))))

(defn- remaining-ms
  [builder job customer time]
  (let [action (:citizen/action builder)
        working? (and (= customer (:customer action))
                      (#{:build-bed :build-object} (:kind action)))]
    (cond (and working? (:waiting-for-site? action)) 0
          (and working? (:complete-ms action))
            (max 0 (- (:complete-ms action) time))
          (:prepaid-work? job) (:remaining-ms job)
          :else (project-ms builder job))))

(defn- offer
  [town customer builder request time]
  (if-let [job (assigned-order town builder)]
    (let [ms (remaining-ms builder job (:customer job) time)]
      {:status :busy, :hours (max 1 (long (Math/ceil (/ ms 3600000.0))))})
    (let [point (work-position town (:kind request) (:position request))]
      (cond (not (and point
                      (navigation/route (household/room-geometry town)
                                        (:citizen/position builder)
                                        point)))
              {:status :unreachable}
            (not (can-source? town builder request)) {:status :unavailable}
            :else (bargain town customer builder request)))))

(defn commission
  [town customer builder request time]
  (let [purse (household/purse town customer)]
    (if (and (current-request? town customer request)
             (not= (:citizen/household customer) (:citizen/household builder))
             (knowledge/known? builder :carpentry))
      (let [{:keys [deal], :as result}
              (offer town customer builder request time)]
        (cond (not deal) [town result]
              (< (:household/coins (household/purse town builder) 0)
                 (material-budget
                   (outstanding-at-agreement town builder request time)))
                [town {:status :unavailable}]
              (> (:coins deal)
                 (budget purse (household/actual-food-needed town customer)))
                [town (assoc result :status :unfunded)]
              :else [(cond-> (-> town
                                 (reserve purse deal time)
                                 (household/record-payment customer
                                                           (- (:coins deal))))
                       (:player-order? request) clear-request) result]))
      [town {:status :unavailable}])))

(defn- building-estate?
  [action]
  (and (= household/estate-id (:customer action))
       (#{:build-object :build-bed} (:kind action))))

(defn cancel-estate-order
  [town]
  (let [purse (estate-purse town)
        project (order purse)]
    (cond (:household/construction-request purse) (clear-request town)
          (:player-order? project)
            (let [carpenter (d/entity town [:citizen/id (:carpenter project)])
                  action (:citizen/action carpenter)
                  building? (building-estate? action)
                  sourcing? (= (:object project) (:commission action))
                  time (now town)]
              (cond-> (refund town carpenter purse project time)
                building? (stop-work carpenter action time)
                (and sourcing? (= :trade (:kind action)))
                  (trade/cancel-inquiry carpenter action time)
                (or building? sourcing?) (d/db-with [(clear-action
                                                       carpenter)])))
          :else town)))

(defn estate-status
  [town]
  (let [purse (estate-purse town)
        project (order purse)]
    (if (:player-order? project)
      (let [builder (d/entity town [:citizen/id (:carpenter project)])
            remaining
              (remaining-ms builder project household/estate-id (now town))]
        (assoc project
          :delivered (select-keys (site-pile town (:position project))
                                  (keys (:materials project)))
          :remaining-ms remaining))
      (if-let [request (:household/construction-request purse)]
        (let [lord (d/entity town [:citizen/id household/estate-id])]
          (assoc request
            :status
              (cond (not (household/estate-site-valid? town request)) :blocked
                    (= :commission (:kind (:citizen/action lord))) :seeking
                    :else (:citizen/construction-status lord :pending))))
        (when-let [failure (:household/estate-order-failure purse)]
          {:failure failure})))))
