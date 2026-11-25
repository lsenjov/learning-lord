(ns learning-lord.town.interface
  (:require [datascript.core :as d]
            [learning-lord.town.food :as food]))

(def ^:private schema
  {:town/id {:db/unique :db.unique/identity},
   :citizen/id {:db/unique :db.unique/identity},
   :place/id {:db/unique :db.unique/identity},
   :observation/citizen {:db/valueType :db.type/ref},
   :observation/place {:db/valueType :db.type/ref}})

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

(defn places
  [town]
  (mapv (fn [place]
          (let [{:place/keys [id kind position]} place]
            (cond-> {:id id, :kind kind, :position position}
              (= kind :well) (assoc :has-water? (:well/has-water? place)))))
    (entities town :place/id)))

(defn- sight
  [town position citizen]
  (let [visible (filter #(visible? position (:position %)) (places town))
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
       (into remembered
             (map (fn [place] [(:id place) (dissoc place :has-water?)]))
             visible)}))

(def ^:private initial-homes [[:joan :joan-home] [:will :will-home]])

(def ^:private forest
  {:place/id :forest, :place/kind :forest, :place/position [275.0 246.0]})

(defn initial-town
  []
  (let [town (d/db-with (d/empty-db schema)
                        [{:town/id :town,
                          :town/dimensions [504.0 288.0],
                          :town/time-ms 0,
                          :town/food-start-ms 0}
                         {:place/id :joan-home,
                          :place/kind :home,
                          :place/position [90.0 144.0]}
                         {:place/id :will-home,
                          :place/kind :home,
                          :place/position [375.0 144.0]}
                         {:place/id :chapel-well,
                          :place/kind :well,
                          :place/position [274.0 138.0],
                          :well/has-water? true}
                         {:place/id :dry-well,
                          :place/kind :well,
                          :place/position [180.0 144.0],
                          :well/has-water? false}
                         {:place/id :south-tree,
                          :place/kind :tree,
                          :place/position [120.0 228.0]}
                         {:place/id :north-tree,
                          :place/kind :tree,
                          :place/position [408.0 36.0]}
                         {:place/id :west-rock,
                          :place/kind :rock,
                          :place/position [48.0 24.0]}
                         {:place/id :east-rock,
                          :place/kind :rock,
                          :place/position [492.0 216.0]} forest])]
    (d/db-with town
               (for [[citizen home] initial-homes
                     :let [position (:place/position
                                      (d/entity town [:place/id home]))]]
                 (assoc (sight town position nil)
                   :citizen/id citizen
                   :citizen/position position
                   :citizen/home home
                   :citizen/hydration [thirsty-water-ml 0]
                   :citizen/activity :seeking-water)))))

(defn time-ms
  "Return elapsed simulation time in milliseconds."
  [town]
  (or (:town/time-ms (d/entity town [:town/id :town])) 0))

(defn clock-minute
  "Return the civil minute of the day."
  [town]
  (quot (mod (+ dawn-ms (time-ms town)) day-ms) 60000))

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

(defn- observations
  [town citizen]
  (:observation/_citizen (d/entity town [:citizen/id citizen])))

(defn- latest-observations
  [observations]
  ;; Recording allocates a fresh entity ID, which breaks ties within a
  ;; timestamp.
  (reduce (fn [latest observation]
            (let [{:observation/keys [activity place good]} observation]
              (assoc latest [activity (:db/id place) good] observation)))
    {}
    (sort-by (juxt #(get % :observation/time-ms -1) :observation/tick :db/id)
             observations)))

(defn- remembered-availability
  [town citizen action good]
  (into {}
        (for [[[activity _ observed-good] inspection]
                (latest-observations (observations town citizen))
              :when (and (= action activity) (= good observed-good))]
          [(:place/id (:observation/place inspection))
           (:observation/available? inspection)])))

(defn remembered-sources
  "Return the places the citizen remembers as sources of the good."
  [town citizen good]
  (into #{}
        (for [[[activity _ observed-good] observation]
                (latest-observations (observations town citizen))
              :let [place (:place/id (:observation/place observation))]
              :when (and place
                         (#{:draw :forage} activity)
                         (= good observed-good)
                         (:observation/available? observation))]
          place)))

(defn sleep
  "Prune the citizen's superseded observations."
  [town citizen]
  (let [memory (observations town citizen)
        latest (set (vals (latest-observations memory)))
        superseded (remove latest memory)]
    (d/db-with town
               (mapv (fn [observation] [:db/retractEntity (:db/id observation)])
                 superseded))))

(defn- nearest
  [position targets]
  (first (sort-by (juxt #(distance position %) identity) targets)))

(defn- water-target
  [town citizen position]
  (let [name (:citizen/id citizen)
        inspections (remembered-availability town name :draw :water)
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

(defn- decision
  [town citizen time]
  (let [{:citizen/keys [position home discovered-places last-bedtime-ms]}
          citizen
        thirsty? (>= time (thirst-time citizen time))
        due (bedtime time)
        sleep-due? (and (>= due first-bedtime-ms)
                        (< (or last-bedtime-ms -1) due))
        home-memory (get discovered-places home)]
    (or (when sleep-due?
          (if (= :home (:kind home-memory))
            [:going-home home-memory]
            [:idle nil]))
        (when thirsty?
          (when-let [target (explore-target town citizen position)]
            [:seeking-water target]))
        (when (< (food/carried-kcal (:citizen/inventory citizen {}))
                 food/provision-kcal)
          (when-let [target (food-target town citizen position)]
            [:seeking-food target]))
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

(defn- eat
  [town citizen time]
  (let [deadline (energy-deadline town citizen)
        inventory (:citizen/inventory citizen {})
        [remaining replenished-deadline]
          (food/eat-while-hungry inventory deadline time)]
    (if (= deadline replenished-deadline)
      town
      (update-citizen town
                      citizen
                      {:citizen/inventory remaining,
                       :citizen/energy-deadline-ms replenished-deadline}))))

(defn- harvest
  [town citizen forest-id time first-batch? completed?]
  (let [id (:db/id citizen)
        known-goods (when first-batch?
                      (for [good (keys food/harvest)
                            :when (not (contains? (remembered-sources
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
    (d/db-with town
               (into (cond-> [{:db/id id,
                               :citizen/inventory (merge-with
                                                    +
                                                    (:citizen/inventory citizen)
                                                    food/harvest)}]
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
                (sleep id))
      (update-citizen town citizen (sight town position citizen)))))

(defn- next-decision
  [town citizen time end]
  (let [thirst (thirst-time citizen time)
        hunger (energy-deadline town citizen)]
    (cond-> (min end (+ (bedtime time) day-ms))
      (< time thirst) (min thirst)
      (< time hunger) (min hunger))))

(defn- advance-citizen
  [town entity-id start end]
  (loop [town town
         time start]
    (let [{:citizen/keys [position wake-ms foraging], :as citizen}
            (d/entity town entity-id)]
      (cond
        (and wake-ms (< time wake-ms))
          (if (<= wake-ms end) (recur town wake-ms) town)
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
                citizen (d/entity town entity-id)
                [activity target]
                  (if well [:seeking-water well] (decision town citizen time))
                deadline (next-decision town citizen time end)
                destination (:position target)]
            (cond (and destination (= position destination))
                    (recur (arrive town citizen target time) time)
                  (and destination (< time deadline))
                    (let [travel-ms (* 1000.0
                                       (/ (distance position destination)
                                          walking-speed))
                          arrival (+ time (long (Math/ceil travel-ms)))
                          next-time (min deadline arrival)
                          next-position
                            (if (<= arrival deadline)
                              destination
                              (walk position destination (- next-time time)))]
                      (recur (update-citizen
                               town
                               citizen
                               (assoc (sight town next-position citizen)
                                 :citizen/position next-position))
                             next-time))
                  (< time deadline) (recur town deadline)
                  :else (update-citizen town
                                        citizen
                                        {:citizen/activity activity})))))))

(defn- migrate-food
  [town citizens start]
  (if (:town/food-start-ms (d/entity town [:town/id :town]))
    town
    (let [town (d/db-with town
                          [{:town/id :town, :town/food-start-ms start} forest])
          forest-position (:place/position forest)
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
  (let [homes (into {} initial-homes)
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
