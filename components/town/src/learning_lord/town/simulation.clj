(ns learning-lord.town.simulation
  (:require [datascript.core :as d]
            [learning-lord.town.food :as food]
            [learning-lord.town.memory :as memory]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.world :as world]))

(defn dimensions [town] (:town/dimensions (d/entity town [:town/id :town])))

(def ^:private sight-radius 84.0)
(def ^:private interval-ms 100)
(def ^:private walking-speed 1.4)
(def ^:private max-step-ms 1000)
(def ^:private hour-ms 3600000)
(def ^:private day-ms (* 24 hour-ms))
(def ^:private dawn-ms (* 6 hour-ms))
(def ^:private first-bedtime-ms (* 16 hour-ms))
(def ^:private full-water-ml 900)
(def ^:private thirsty-water-ml 300)
(def ^:private ms-per-ml (/ hour-ms 100))
(def ^:private sleep-ms (* 8 hour-ms))
;; The half-diagonal must fit within sight so every center can certify its
;; region.
(def ^:private region-size 96.0)

(defn- regions
  [town]
  (let [[width height] (dimensions town)]
    (for [left (range 0.0 width region-size)
          top (range 0.0 height region-size)
          :let [right (min width (+ left region-size))
                bottom (min height (+ top region-size))]]
      {:center [(/ (+ left right) 2.0) (/ (+ top bottom) 2.0)],
       :corners [[left top] [left bottom] [right top] [right bottom]]})))

(defn- distance
  [[x y] [target-x target-y]]
  (Math/hypot (- target-x x) (- target-y y)))

(defn- visible? [position point] (<= (distance position point) sight-radius))

(defn- entities
  [town identity-attribute]
  (map #(d/entity town (:e %)) (d/datoms town :aevt identity-attribute)))

(declare time-ms)

(defn- landmark
  [place]
  (let [{:place/keys [id kind position profession]} place]
    (cond-> {:id id, :kind kind, :position position}
      profession (assoc :profession profession))))

(defn places
  [town]
  (let [time (time-ms town)]
    (mapv (fn [place]
            (let [kind (:place/kind place)]
              (cond-> (landmark place)
                (= kind :well) (assoc :has-water? (:well/has-water? place))
                (= kind :field) (merge (select-keys
                                         (farming/project (:field/state place)
                                                          time)
                                         [:crop :growth :water :weeded?])))))
      (entities town :place/id))))

(defn- sight
  [town position citizen]
  (let [visible (filter #(visible? position (:place/position %))
                  (entities town :place/id))
        remembered (into {}
                         (remove (fn [[_ place]]
                                   (visible? position (:position place))))
                         (:citizen/discovered-places citizen))
        explored (for [{:keys [center corners]} (regions town)
                       :when (every? #(visible? position %) corners)]
                   center)]
    {:citizen/explored-regions
       (into (or (:citizen/explored-regions citizen) #{}) explored),
     :citizen/discovered-places
       (into remembered (map (juxt :place/id landmark)) visible)}))

(defn initial-town
  ([] (initial-town :economy))
  ([scenario] (world/initial-town scenario sight thirsty-water-ml day-ms)))

(defn time-ms
  "Return elapsed simulation time in milliseconds."
  [town]
  (or (:town/time-ms (d/entity town [:town/id :town])) 0))

(defn civil-time-ms [elapsed-ms] (+ dawn-ms elapsed-ms))

(defn calendar-day [elapsed-ms] (inc (quot (civil-time-ms elapsed-ms) day-ms)))

(defn clock-minute
  "Return the civil minute of the day."
  [town]
  (quot (mod (civil-time-ms (time-ms town)) day-ms) 60000))

(defn- hydration
  [citizen time]
  (if-some [thirsty? (:citizen/thirsty? citizen)]
    [(if thirsty? thirsty-water-ml full-water-ml) time]
    (or (:citizen/hydration citizen)
        (when-let [last-drink (:citizen/last-drink-ms citizen)]
          [full-water-ml last-drink])
        [thirsty-water-ml 0])))

(defn- water-ml
  [citizen time]
  (let [[ml since] (hydration citizen time)]
    (- ml (/ (- time since) ms-per-ml))))

(defn- thirst-time
  [citizen time]
  (let [[ml since] (hydration citizen time)]
    (+ since (* (- ml thirsty-water-ml) ms-per-ml))))

(defn- energy-deadline
  [town citizen]
  (or (:citizen/energy-deadline-ms citizen)
      (food/initial-deadline
        (:town/food-start-ms (d/entity town [:town/id :town]) (time-ms town)))))

(defn peasants
  [town]
  (let [time (time-ms town)]
    (mapv (fn [citizen]
            (let [ml (water-ml citizen time)
                  inventory (:citizen/inventory citizen {})]
              {:id (:db/id citizen),
               :name (:citizen/id citizen),
               :position (:citizen/position citizen),
               :profession (:citizen/profession citizen),
               :coins (:household/coins
                        (when-let [household (:citizen/household citizen)]
                          (d/entity town [:household/id household]))),
               :water-ml ml,
               :inventory inventory,
               :carried-kcal (food/carried-kcal inventory),
               :energy-kcal (food/energy-kcal (energy-deadline town citizen)
                                              time),
               :thirsty? (<= ml thirsty-water-ml),
               :activity (:citizen/activity citizen :idle)}))
      (entities town :citizen/id))))

(defn explored-regions
  "Return the centers of regions the citizen has fully seen."
  [town citizen]
  (or (:citizen/explored-regions (d/entity town [:citizen/id citizen])) #{}))

(defn discovered-places
  "Return features the citizen has seen."
  [town citizen]
  (vals (:citizen/discovered-places (d/entity town [:citizen/id citizen]))))

(defn set-well-water
  "Set whether the well currently has water."
  [town has-water?]
  (d/db-with town
             [[:db/add [:place/id :chapel-well] :well/has-water? has-water?]]))

(defn- well-at
  [town position]
  (some #(when (and (= :well (:kind %)) (= position (:position %))) %)
        (places town)))

(defn- inspection
  [citizen well time]
  {:observation/citizen [:citizen/id citizen],
   :observation/activity :draw,
   :observation/place [:place/id (:id well)],
   :observation/good :water,
   :observation/available? (:has-water? well),
   :observation/time-ms time})

(defn observe-well
  "Record the well at the citizen's current position, if any."
  [town citizen]
  (if-let [well (well-at town
                         (:citizen/position (d/entity town
                                                      [:citizen/id citizen])))]
    (d/db-with town [(inspection citizen well (time-ms town))])
    town))

(defn- nearest
  [position targets]
  (first (sort-by (juxt #(distance position %) identity) targets)))

(defn- water-target
  [town citizen position]
  (let [name (:citizen/id citizen)
        inspections (memory/remembered-availability town name :draw :water)
        wells (filter #(= :well (:kind %))
                (vals (:citizen/discovered-places citizen)))]
    (first (sort-by (juxt #(if (true? (inspections (:id %))) 0 1)
                          #(distance position (:position %))
                          :position
                          :id)
                    (remove #(false? (inspections (:id %))) wells)))))

(defn- bedtime
  [time]
  (+ first-bedtime-ms
     (* day-ms (Math/floorDiv (long (- time first-bedtime-ms)) (long day-ms)))))

(defn- sleep-deadline
  [citizen time]
  (let [due (bedtime time)]
    (if (and (>= due first-bedtime-ms)
             (< (:citizen/last-bedtime-ms citizen -1) due))
      due
      (+ due day-ms))))

(defn inspect-citizen
  [town name]
  (when-let [citizen (d/entity town [:citizen/id name])]
    (let [time (time-ms town)
          thirst (thirst-time citizen time)
          hunger (energy-deadline town citizen)
          clothing (:citizen/clothing-until-ms citizen)
          sleep (sleep-deadline citizen time)
          wake (:citizen/wake-ms citizen)]
      {:profession (:citizen/profession citizen),
       :inventory (:citizen/inventory citizen {}),
       :needs {:thirst
                 (if (>= time thirst) {:status :thirsty} {:due-ms thirst}),
               :hunger (if (>= time hunger) {:status :hungry} {:due-ms hunger}),
               :clothing (if (goods/clothing-due? clothing time)
                           {:status :needs-clothes}
                           {:due-ms clothing}),
               :sleep (cond (and wake (< time wake)) {:status :sleeping,
                                                      :wake-ms wake}
                            (>= time sleep) {:status :needs-sleep}
                            :else {:due-ms sleep})}})))

(defn- explore-target
  [town citizen position]
  (let [unexplored (remove (:citizen/explored-regions citizen #{})
                     (map :center (regions town)))]
    (when-let [center (nearest position unexplored)] {:position center})))

(defn- food-target
  [town citizen position]
  (or (first (sort-by (juxt #(distance position (:position %)) :id)
                      (filter #(= :forest (:kind %))
                        (vals (:citizen/discovered-places citizen)))))
      (explore-target town citizen position)))

(defn- travel-ms
  [from to]
  (long (Math/ceil (* 1000.0 (/ (distance from to) walking-speed)))))

(defn- farming-only?
  [town]
  (= :farming (:town/scenario (d/entity town [:town/id :town]))))

(defn- expected-hauling-hours
  [citizen well]
  (let [sections (vals (:citizen/fields citizen))]
    (if (and well (seq sections))
      (/ (* 6
            (reduce +
              (map #(travel-ms (:position %) (:position well)) sections)))
         (* hour-ms (count sections)))
      0)))

(defn- farm-job
  [town citizen time provision?]
  (when (= :farmer (:citizen/profession citizen))
    (let [position (:citizen/position citizen)
          well (water-target town citizen position)
          crop (when-not provision?
                 (if (farming-only? town)
                   (farming/crop-to-sow citizen)
                   (first (economy/crop-order
                            citizen
                            time
                            (farming/expected-inventory citizen)
                            (expected-hauling-hours citizen well)))))]
      (let [job (farming/choose citizen time well travel-ms provision? crop)
            dry-field (when (and (not well) (not provision?))
                        (farming/choose citizen
                                        time
                                        {:position position}
                                        travel-ms
                                        false
                                        crop))]
        (or (when (and (= :water (:job dry-field))
                       (= 0 (first (:priority dry-field))))
              (when-let [target (explore-target town citizen position)]
                (assoc target :activity :seeking-water)))
            job)))))

(defn- decision
  [town citizen time]
  (let [{:citizen/keys [position home discovered-places]} citizen
        thirsty? (>= time (thirst-time citizen time))
        sleep-due? (>= time (sleep-deadline citizen time))
        home-memory (get discovered-places home)]
    (or (when sleep-due?
          (if (= :home (:kind home-memory))
            [:going-home home-memory]
            [:idle nil]))
        (when thirsty?
          (when-let [target (explore-target town citizen position)]
            [:seeking-water target]))
        (if (:citizen/household citizen)
          (or (when (:citizen/restocking? citizen)
                (if-let [job (farm-job town citizen time true)]
                  [:farming job]
                  (when (farming-only? town)
                    (when-let [target (food-target town citizen position)]
                      [:seeking-food target]))))
              (when-let [{:keys [activity], :as action}
                           (when-not (farming-only? town)
                             (economy/decision town citizen time))]
                (case activity
                  :explore-commerce
                    (if-let [target (explore-target town citizen position)]
                      [:exploring target]
                      (when (= :forage (:fallback action))
                        (when-let [target (food-target town citizen position)]
                          [:seeking-food target])))
                  [activity action]))
              (when-let [job (farm-job town citizen time false)]
                [(:activity job) job]))
          (when (< (food/carried-kcal (:citizen/inventory citizen {}))
                   food/provision-kcal)
            (when-let [target (food-target town citizen position)]
              [:seeking-food target])))
        [:idle nil])))

(defn- update-citizen
  [town citizen attributes]
  (let [changes (into {}
                      (remove (fn [[attribute value]]
                                (= value (get citizen attribute))))
                      attributes)]
    (if (seq changes)
      (d/db-with town [(assoc changes :db/id (:db/id citizen))])
      town)))

(defn- update-restocking
  [town citizen]
  (if (:citizen/household citizen)
    (let [food (food/carried-kcal (:citizen/inventory citizen {}))
          restocking? (or (< food 2400)
                          (and (< food 4800)
                               (true? (:citizen/restocking? citizen))))]
      (update-citizen town citizen {:citizen/restocking? restocking?}))
    town))

(defn- eat
  [town citizen time]
  (let [deadline (energy-deadline town citizen)
        inventory (:citizen/inventory citizen {})
        [remaining replenished-deadline]
          (food/eat-while-hungry inventory deadline time)]
    (if (= deadline replenished-deadline)
      town
      (update-citizen
        town
        citizen
        (cond-> {:citizen/inventory remaining,
                 :citizen/energy-deadline-ms replenished-deadline}
          (:citizen/costs citizen)
            (assoc :citizen/costs
              (reduce-kv (fn [costs good quantity]
                           (let [used (- quantity (get remaining good 0))]
                             (if (pos? used)
                               (second
                                 (goods/remove-stock inventory costs good used))
                               costs)))
                         (:citizen/costs citizen)
                         inventory)))))))

(defn- harvest
  [town citizen forest-id time first-batch? completed?]
  (let [id (:db/id citizen)
        costs (:citizen/costs citizen)
        known-goods (when first-batch?
                      (for [good (keys food/harvest)
                            :when (not (contains? (memory/remembered-sources
                                                    town
                                                    (:citizen/id citizen)
                                                    good)
                                                  forest-id))]
                        {:observation/citizen id,
                         :observation/activity :forage,
                         :observation/place [:place/id forest-id],
                         :observation/good good,
                         :observation/available? true,
                         :observation/time-ms time}))]
    (d/db-with
      town
      (into (cond-> [(cond-> {:db/id id,
                              :citizen/inventory (merge-with +
                                                             (:citizen/inventory
                                                               citizen)
                                                             food/harvest)}
                       costs
                         (assoc :citizen/costs
                           (merge-with + costs {:roots 10/3, :berries 5/3})))]
              completed? (conj [:db/retract id :citizen/foraging]))
            known-goods))))

(defn- walk
  [[x y :as position] [target-x target-y] elapsed]
  (let [fraction (/ (* walking-speed (/ elapsed 1000.0))
                    (distance position [target-x target-y]))]
    [(+ x (* fraction (- target-x x))) (+ y (* fraction (- target-y y)))]))

(defn- place-at
  [town {:keys [id kind position]}]
  (when id
    (let [place (d/entity town [:place/id id])]
      (when (and (= kind (:place/kind place))
                 (= position (:place/position place)))
        place))))

(defn- arrive
  [town citizen target time]
  (let [{:citizen/keys [id position]} citizen
        place (place-at town target)]
    (case (:place/kind place)
      :well (let [wet? (true? (:well/has-water? place))]
              (d/db-with
                town
                (cond-> [(inspection id (assoc target :has-water? wet?) time)]
                  wet? (conj [:db/add (:db/id citizen) :citizen/hydration
                              [full-water-ml time]]))))
      :forest (update-citizen town
                              citizen
                              {:citizen/activity :foraging,
                               :citizen/foraging [(:id target) time]})
      :home (-> town
                (update-citizen citizen
                                {:citizen/activity :sleeping,
                                 :citizen/last-bedtime-ms (bedtime time),
                                 :citizen/wake-ms (+ time sleep-ms)})
                (memory/sleep id))
      (update-citizen town citizen (sight town position citizen)))))

(defn- next-decision
  [town citizen time end]
  (let [thirst (thirst-time citizen time)
        hunger (energy-deadline town citizen)]
    (cond-> (min end (+ (bedtime time) day-ms))
      (< time thirst) (min thirst)
      (< time hunger) (min hunger))))

(defn move-towards
  [town citizen destination time end]
  (let [position (:citizen/position citizen)
        arrival (+ time (travel-ms position destination))
        next-time (min end arrival)
        next-position (if (<= arrival end)
                        destination
                        (walk position destination (- next-time time)))]
    [(update-citizen town
                     citizen
                     (assoc (sight town next-position citizen)
                       :citizen/position next-position)) next-time]))

(defn- farm-step
  [town citizen
   {:keys [job section stage well position complete-ms], :as action} time end]
  (let [here (:citizen/position citizen)
        field (d/entity town [:place/id section])
        clear-action
          #(d/db-with % [[:db/retract (:db/id citizen) :citizen/action]])
        change-action #(update-citizen %1 citizen {:citizen/action %2})]
    (cond
      complete-ms (if (> complete-ms end)
                    [town end]
                    (if (= stage :fill)
                      [(change-action town
                                      (dissoc (assoc action :stage :deliver)
                                        :complete-ms)) complete-ms]
                      [(farming/finish town citizen action complete-ms)
                       complete-ms]))
      (and (= job :water) (nil? stage))
        (if (= here (:position well))
          (let [live-well (well-at town here)
                town (if live-well
                       (d/db-with
                         town
                         [(inspection (:citizen/id citizen) live-well time)])
                       (update-citizen town citizen (sight town here citizen)))]
            [(if (:has-water? live-well)
               (change-action town
                              (assoc action
                                :stage :fill
                                :complete-ms (+ time farming/handling-ms)))
               (clear-action town)) time])
          (if (< time end)
            (move-towards town citizen (:position well) time end)
            [town end]))
      (not= here position) (if (< time end)
                             (move-towards town citizen position time end)
                             [town end])
      :else (let [town (farming/remember town citizen field time)
                  state (farming/project (:field/state field) time)]
              [(if (and (not= job :inspect) (farming/possible? state job))
                 (let [action (assoc action
                                :complete-ms (+ time
                                                (if (= job :water)
                                                  farming/handling-ms
                                                  hour-ms)))]
                   (if (= :sow job)
                     (update-citizen town
                                     citizen
                                     {:citizen/action action,
                                      :citizen/plantings
                                        (inc (:citizen/plantings citizen 0))})
                     (change-action town action)))
                 (clear-action town)) time]))))

(defn- advance-citizen
  [town entity-id start end]
  (loop [town town
         time start]
    (let [{:citizen/keys [position wake-ms foraging action], :as citizen}
            (d/entity town entity-id)]
      (cond
        (and wake-ms (< time wake-ms))
          (if (<= wake-ms end) (recur town wake-ms) town)
        wake-ms (recur (trade/wake (d/db-with town
                                              [[:db/retract entity-id
                                                :citizen/wake-ms]])
                                   citizen)
                       time)
        action
          (let [[next-town next-time]
                  (if (= :farm (:kind action))
                    (farm-step town citizen action time end)
                    (economy/step town citizen action time end move-towards))
                next-town (if (= :trade (:kind action))
                            (let [moved (d/entity next-town entity-id)
                                  next-position (:citizen/position moved)]
                              (if (= position next-position)
                                next-town
                                (update-citizen
                                  next-town
                                  moved
                                  (sight next-town next-position moved))))
                            next-town)]
            (if (and (= time end) (identical? next-town town))
              town
              (recur next-town next-time)))
        foraging (let [[forest-id started] foraging
                       batch (inc (quot (- time started) food/batch-ms))
                       next-time (+ started (* batch food/batch-ms))]
                   (if (<= next-time end)
                     (recur (harvest town
                                     citizen
                                     forest-id
                                     next-time
                                     (= batch 1)
                                     (= next-time (+ started food/block-ms)))
                            next-time)
                     town))
        :else
          (let [well (when (>= time (thirst-time citizen time))
                       (water-target town citizen position))
                town (if well town (eat town citizen time))
                town (update-restocking town (d/entity town entity-id))
                citizen (d/entity town entity-id)
                [activity target]
                  (if well [:seeking-water well] (decision town citizen time))
                deadline (next-decision town citizen time end)
                destination (:position target)]
            (cond
              (#{:farm :trade :dress :craft} (:kind target))
                (recur (update-citizen town
                                       citizen
                                       {:citizen/action (assoc target
                                                          :started-ms time),
                                        :citizen/activity activity})
                       time)
              (and destination (= position destination))
                (recur (arrive town citizen target time) time)
              (and destination (< time deadline))
                (let [[next-town next-time]
                        (move-towards town citizen destination time deadline)]
                  (recur next-town next-time))
              (< time deadline) (recur town deadline)
              :else
                (update-citizen town citizen {:citizen/activity activity})))))))

(defn- migrate-food
  [town citizens start]
  (if (:town/food-start-ms (d/entity town [:town/id :town]))
    town
    (let [town (d/db-with town
                          [{:town/id :town, :town/food-start-ms start}
                           world/forest])
          forest-position (:place/position world/forest)
          region (nearest forest-position (map :center (regions town)))]
      (reduce (fn [town id]
                (let [{:citizen/keys [position explored-regions], :as citizen}
                        (d/entity town id)]
                  (update-citizen town
                                  citizen
                                  (if (visible? position forest-position)
                                    (sight town position citizen)
                                    {:citizen/explored-regions
                                       (disj explored-regions region)}))))
        town
        citizens))))

(defn- migrate-citizens
  [town citizens start]
  (let [homes (into {} world/initial-homes)
        changes (for [entity-id citizens
                      :let [{:citizen/keys [id home thirsty?], :as citizen}
                              (d/entity town entity-id)]
                      :when (some? thirsty?)
                      :let [original-home (homes id)]]
                  (cond-> [[:db/retract entity-id :citizen/thirsty?]
                           [:db/add entity-id :citizen/hydration
                            (hydration citizen start)]]
                    (and (nil? home)
                         original-home
                         (= :home
                            (:place/kind (d/entity town
                                                   [:place/id original-home]))))
                      (conj [:db/add entity-id :citizen/home original-home])))]
    (if (seq changes) (d/db-with town (into [] cat changes)) town)))

(defn make-thirsty
  [town citizen]
  (let [id [:citizen/id citizen]
        town (migrate-citizens town [id] (time-ms town))]
    (d/db-with town
               [[:db/add id :citizen/hydration
                 [thirsty-water-ml (time-ms town)]]])))

(defn advance
  "Advance the simulation by a nonnegative integer number of milliseconds."
  [town elapsed-ms]
  {:pre [(nat-int? elapsed-ms)]}
  (if (zero? elapsed-ms)
    town
    (let [start (time-ms town)
          end (+ start elapsed-ms)
          citizens (mapv :db/id (entities town :citizen/id))]
      (loop [town (migrate-food (migrate-citizens town citizens start)
                                citizens
                                start)
             time start]
        (if (= time end)
          (d/db-with town [[:db/add [:town/id :town] :town/time-ms end]])
          (let [next-time (min end (+ time max-step-ms))]
            (recur
              (reduce #(advance-citizen %1 %2 time next-time) town citizens)
              next-time)))))))

(defn tick
  "Advance the simulation one interval."
  [town]
  (advance town interval-ms))
