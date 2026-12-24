(ns learning-lord.town.construction
  (:require [learning-lord.town.supply :as supply]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.skills :as skills]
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
   :well {:planks 8, :hours 8, :outdoor? true}})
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

(defn- project-ms
  [carpenter kind]
  (skills/hours-ms
    (skills/project-hours carpenter kind (:hours (projects kind)))))

(defn- quotation
  [carpenter kind]
  (let [{:keys [planks hours]} (projects kind)
        materials (long (Math/ceil (double (material-cost carpenter planks))))]
    {:asking (+ materials (* hours (workload/hourly-rate carpenter))),
     :minimum (+ materials
                 (* (/ (project-ms carpenter kind) 3600000)
                    production/minimum-hourly-return))}))

(defn quote-project [carpenter kind] (:asking (quotation carpenter kind)))

(defn- customer-limit
  [purse budget need kind]
  (let [{:keys [planks hours]} (projects kind)
        extra-days (max 0 (- (household/shortage-days purse need) 2))
        labour (* hours pricing/baseline-hourly-return)
        value (+ (* planks plank-cost) labour (* extra-days 1/20 labour))]
    (long (min budget value))))

(defn- negotiate
  [town request limit carpenter]
  (let [{:keys [asking minimum]} (quotation carpenter (:kind request))
        share (tax/revenue-share town carpenter)
        asking (tax/gross-price asking share)
        minimum (tax/gross-price minimum share)
        ;; The household accepts the ask or counters once at its own limit.
        price (when asking (min asking limit))]
    (when (and price (>= price minimum))
      (cond-> (assoc request
                :carpenter (:citizen/id carpenter)
                :asked-coins asking
                :coins price)
        (< share 1) (assoc :quoted-net (* price share))))))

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

(defn required-planks
  [town {:keys [kind position]}]
  (max 0
       (- (:planks (projects kind))
          (get-in (d/entity town [:town/id :town])
                  [:town/construction-stockpiles position :planks]
                  0))))

(defn missing-planks
  [town carpenter project]
  (max 0
       (- (required-planks town project)
          (get (:citizen/inventory carpenter) :planks 0))))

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
        piles (if (pos? (:planks pile 0))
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

(defn- plank-allocation
  [town carpenter project time]
  ;; Each carpenter keeps their own load. Earlier commissions have first
  ;; claim on both stored and incoming planks.
  (let [members (household/members town (:citizen/household carpenter))
        supply (supply/forecast town carpenter members time)
        priority (juxt :ordered-ms :carpenter)
        load (fn [member]
               (+ (get (:citizen/inventory member) :planks 0)
                  (get-in supply [:incoming (:db/id member) :planks] 0)))
        others (for [member members
                     :when (not= (:db/id member) (:db/id carpenter))
                     :let [order (assigned-order town member)]
                     :when order]
                 [member order])
        earlier (reduce +
                  (for [[member order] others
                        :when (or (nil? (:ordered-ms project))
                                  (neg? (compare (priority order)
                                                 (priority project))))]
                    (max 0 (- (required-planks town order) (load member)))))
        reserved (reduce +
                   (for [[member order] others]
                     (min (required-planks town order) (load member))))
        stored (get (household/storage-total town carpenter :chest/inventory)
                    :planks
                    0)
        available (max 0
                       (- (get-in supply [:tomorrow :planks] 0)
                          reserved
                          (load carpenter)
                          earlier))
        missing (max 0 (- (required-planks town project) (load carpenter)))]
    {:buy (max 0 (- missing available)),
     :fetch (min missing (max 0 (- stored earlier)))}))

(defn planks-to-buy
  [town carpenter project time]
  (:buy (plank-allocation town carpenter project time)))

(defn- can-source?
  [town carpenter project]
  (let [missing (planks-to-buy town
                               carpenter
                               project
                               (:town/time-ms (d/entity town [:town/id :town])
                                              0))]
    (or (zero? missing)
        (let [purse (d/entity town
                              [:household/id (:citizen/household carpenter)])]
          (and (not (:plank-order-failed? (:citizen/trade-memory carpenter)))
               (>= (:household/coins purse 0)
                   (* missing (expected-plank-price carpenter))))))))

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
    {:kind need, :position site}
    (if-let [table (when (= :chair need)
                     (household/object-site town purse :table))]
      {:kind :table, :need need, :position table}
      (space-project town purse need))))

(defn- offers
  [town purse citizen carpenters]
  (when (and (seq (household/needs purse)) (not (order purse)) (seq carpenters))
    (let [budget (- (:household/coins purse)
                    (* (pricing/baseline :roots)
                       (household/food-needed town citizen)))]
      (some (fn [need]
              (when (projects need)
                (when-let [request (request-for town purse need)]
                  (let [limit
                          (customer-limit purse budget need (:kind request))]
                    (seq (sort-by (juxt :coins :asked-coins :carpenter)
                                  (keep #(when (can-source? town % request)
                                           (negotiate town request limit %))
                                        carpenters)))))))
            (household/needs purse)))))

(defn- available-offer
  [town purse citizen]
  (when (and (seq (household/needs purse)) (not (order purse)))
    (let [booked (into #{} (map :carpenter) (orders town))
          carpenters (for [{:keys [e]} (d/datoms town :aevt :citizen/id)
                           :let [carpenter (d/entity town e)]
                           :when (knowledge/known? carpenter :carpentry)
                           :when (and (not= (:household/id purse)
                                            (:citizen/household carpenter))
                                      (not (booked (:citizen/id carpenter))))]
                       carpenter)
          quotes (offers town purse citizen carpenters)]
      (first quotes))))

(defn commission
  [town citizen time]
  (let [customer (:citizen/household citizen)
        purse (when customer (d/entity town [:household/id customer]))]
    (if-let [{:keys [kind coins], :as request}
               (available-offer town purse citizen)]
      (let [id (keyword (str "commissioned-" (name kind))
                        (str (name customer) "-" time))
            project (assoc request
                      :ordered-ms time
                      :object id)]
        (d/db-with town
                   [(assoc (report/payment purse {:construction (- coins)})
                      (order-attribute kind)
                        (cond-> project (= :bed kind) (assoc :bed id)))]))
      town)))

(def commission-bed commission)

(defn- valid-site?
  [town purse {:keys [kind need shell position]}]
  (if shell
    (and (not (household/object-site town purse need))
         (= shell (household/expansion-site town (:household/home purse))))
    (or (= position (household/object-site town purse kind))
        (household/site-valid? town purse kind position))))

(defn- needed?
  [purse {:keys [need kind]}]
  (some #{(or need kind)} (household/needs purse)))

(defn- sourcing?
  [town carpenter {:keys [customer kind], :as project}]
  (let [purse (d/entity town [:household/id customer])]
    (and (pos? (missing-planks town carpenter project))
         (needed? purse project)
         (valid-site? town purse project)
         (can-source? town carpenter project))))

(defn plank-purchase
  [town carpenter time coins]
  (when-let [{:keys [customer object ordered-ms kind], :as project}
               (assigned-order town carpenter)]
    (when (and (>= time ordered-ms) (sourcing? town carpenter project))
      (let [{missing :buy, available :fetch}
              (plank-allocation town carpenter project time)
            carried (get (:citizen/inventory carpenter) :planks 0)
            pile (site-pile town (:position project))
            load-capacity (goods/pack-space carpenter :planks)
            fetch-quantity (min available load-capacity)]
        (cond
          (zero? load-capacity) (household/unload-food town carpenter)
          (pos? fetch-quantity)
            (some-> (household/fetch town carpenter :planks fetch-quantity)
                    (assoc :commission object))
          (zero? missing) nil
          :else
            (let [held-cost (+ (material-cost carpenter carried) (:cost pile 0))
                  ;; Price surprises reduce earnings on the agreed job.
                  budget (min coins
                              (- (:quoted-net project (:coins project))
                                 held-cost))]
              (if-let [action
                         (trade/decision town carpenter time :planks missing)]
                (assoc action
                  :activity :buying-planks
                  :commission object
                  :customer customer
                  :unit-price-limit (/ budget missing))
                {:activity :explore-commerce,
                 :purpose :buying-planks,
                 :questions
                   [{:type :supplier,
                     :good :planks,
                     :cause
                       {:kind :no-supplier,
                        :purpose :commission,
                        :commission object,
                        :wanted missing,
                        :time-ms time,
                        :text
                          "Could not find anyone who can supply planks for the commissioned project."}}]})))))))

(defn decision
  [town citizen]
  (when (knowledge/known? citizen :carpentry)
    (when-let [{:keys [customer kind ordered-ms], :as project}
                 (assigned-order town citizen)]
      (when (or (not (sourcing? town citizen project))
                (and (pos? (get (:citizen/inventory citizen) :planks 0))
                     (zero? (goods/pack-space citizen :planks))))
        {:kind (if (= kind :bed) :build-bed :build-object),
         :activity (if (and (sourcing? town citizen project)
                            (pos? (get (:citizen/inventory citizen) :planks 0)))
                     :delivering-planks
                     (case kind
                       :bed :building-bed
                       :extension :extending-home
                       :building :constructing-building
                       :building-object)),
         :ordered-ms ordered-ms,
         :customer customer}))))

(defn- clear-action
  [carpenter]
  [:db/retract (:db/id carpenter) :citizen/action])

(defn fetch-planks
  [town carpenter action time]
  (let [order (assigned-order town carpenter)
        quantity (when (and order
                            (or (nil? (:commission action))
                                (= (:commission action) (:object order))))
                   (:fetch (plank-allocation town carpenter order time)))]
    (if (pos? (or quantity 0))
      (household/transfer town carpenter (update action :quantity min quantity))
      (d/db-with town [(clear-action carpenter)]))))

(defn- close-questions
  [carpenter order status time]
  (let [reason (if (= status :resolved)
                 "I had enough planks to finish the work."
                 "The commission was cancelled.")]
    (mapcat #(when (= (:object order) (:commission (peek (:question/causes %))))
               (questions/close % status time reason))
      (questions/active carpenter))))

(defn- cancel
  [town carpenter purse kind order time]
  [(d/db-with town
              (into [(clear-action carpenter)
                     [:db/retract (:db/id purse) (order-attribute kind)]
                     (report/payment purse {:construction (:coins order)})]
                    (close-questions carpenter order :obsolete time))) time])

(defn step-purchase
  ([town carpenter action time end]
   (step-purchase town carpenter action time end nil))
  ([town carpenter
    {:keys [commission customer wanted unit-price-limit], :as action} time end
    estimate]
   (let [purse (when customer (d/entity town [:household/id customer]))
         {:keys [kind], :as project} (order purse)
         interrupted #(trade/cancel-inquiry town carpenter action time)]
     (cond (or (not project)
               (not= commission (:object project))
               (not= (:citizen/id carpenter) (:carpenter project))
               (not= wanted (planks-to-buy town carpenter project time)))
             [(d/db-with (interrupted) [(clear-action carpenter)]) time]
           (not (and (needed? purse project) (valid-site? town purse project)))
             (cancel (interrupted) carpenter purse kind project time)
           :else (let [[after stop] (trade/step town
                                                carpenter
                                                action
                                                time
                                                end
                                                #(* % unit-price-limit)
                                                estimate)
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
           (zero? (missing-planks town carpenter order))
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
        {:keys [planks]} (projects kind)
        pile (site-pile town position)
        from-pile (min planks (:planks pile 0))
        from-pack (- planks from-pile)
        [inventory costs] (goods/remove-stock (:citizen/inventory carpenter)
                                              (:citizen/costs carpenter {})
                                              :planks
                                              from-pack)
        pile-left (- (:planks pile 0) from-pile)
        pile-cost-left (if (pos? pile-left)
                         (* (:cost pile 0) (/ pile-left (:planks pile)))
                         0)
        town (set-site-pile town
                            position
                            {:planks pile-left, :cost pile-cost-left})
        [town net] (tax/collect-revenue town carpenter coins)
        attribute (order-attribute kind)]
    (d/db-with
      (if shell
        (buildings/install town (:household/home purse) object shell)
        (household/add-object town (:household/id purse) object kind position))
      (into [(clear-action carpenter) [:db/retract (:db/id purse) attribute]
             (report/payment payee
                             {:commissions coins, :revenue-tax (- net coins)})
             {:db/id (:db/id carpenter),
              :citizen/inventory inventory,
              :citizen/costs costs}]
            (close-questions carpenter order :resolved time)))))

(defn- update-action
  [town carpenter action]
  (d/db-with town [[:db/add (:db/id carpenter) :citizen/action action]]))

(defn step
  [town carpenter {:keys [customer complete-ms], :as action} time end
   move-towards]
  (let [purse (d/entity town [:household/id customer])
        {:keys [ordered-ms position kind shell], :as order} (order purse)
        work-target (:work-position action)
        delivering? (= :delivering-planks (:activity action))]
    (cond
      (not= (:citizen/id carpenter) (:carpenter order))
        [(d/db-with town [(clear-action carpenter)]) time]
      (< time ordered-ms) [town (min ordered-ms end)]
      (or (not (needed? purse order))
          (and (not delivering?) (pos? (missing-planks town carpenter order))))
        (cancel town carpenter purse kind order time)
      (and complete-ms (> complete-ms end)) [town end]
      (and complete-ms (not (valid-site? town purse order)))
        (cancel town carpenter purse kind order (max time complete-ms))
      complete-ms
        (let [furnished (when-not (or shell (:outdoor? (projects kind)))
                          (room/with-object (household/room-at town position)
                                            kind
                                            position))
              time (max time complete-ms)]
          (if (or (and shell (buildings/occupied? town shell))
                  (and furnished
                       (household/installation-blocker town furnished)))
            [(update-action town
                            carpenter
                            (assoc action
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
                  (let [inventory (:citizen/inventory carpenter {})
                        costs (:citizen/costs carpenter {})
                        quantity (min (get inventory :planks 0)
                                      (max 0
                                           (- (:planks (projects kind))
                                              (:planks (site-pile town position)
                                                       0))))
                        [inventory costs cost]
                          (goods/remove-stock inventory costs :planks quantity)
                        pile (site-pile town position)
                        next (set-site-pile town
                                            position
                                            {:planks (+ (:planks pile 0)
                                                        quantity),
                                             :cost (+ (:cost pile 0) cost)})]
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
        [(update-action town
                        carpenter
                        (assoc action
                          :project kind
                          :complete-ms (+ time (project-ms carpenter kind))))
         time]
      :else (let [[moved next-time]
                    (move-towards town carpenter work-target time end)]
              (if (and (< time end) (identical? moved town))
                (cancel town carpenter purse kind order time)
                [moved next-time])))))
