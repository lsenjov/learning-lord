(ns learning-lord.town.interface
  (:require [datascript.core :as d]))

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
(def ^:private step-distance (* walking-speed (/ interval-ms 1000.0)))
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

(defn initial-town
  []
  (let [town (d/db-with (d/empty-db schema)
                        [{:town/id :town,
                          :town/dimensions [504.0 288.0],
                          :town/time-ms 0}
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
                          :place/position [492.0 216.0]}])]
    (d/db-with town
               (for [[citizen home] [[:joan :joan-home] [:will :will-home]]
                     :let [position (:place/position
                                      (d/entity town [:place/id home]))]]
                 (assoc (sight town position nil)
                   :citizen/id citizen
                   :citizen/position position
                   :citizen/thirsty? true)))))

(defn peasants
  [town]
  (mapv (fn [citizen]
          {:id (:db/id citizen),
           :name (:citizen/id citizen),
           :position (:citizen/position citizen),
           :thirsty? (:citizen/thirsty? citizen)})
    (entities town :citizen/id)))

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

(defn time-ms
  "Return elapsed simulation time in milliseconds."
  [town]
  (or (:town/time-ms (d/entity town [:town/id :town])) 0))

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
  [town citizen good]
  (into {}
        (for [[[activity _ observed-good] inspection]
                (latest-observations (observations town citizen))
              :when (and (= :draw activity) (= good observed-good))]
          [(:place/id (:observation/place inspection))
           (:observation/available? inspection)])))

(defn remembered-sources
  "Return the places the citizen remembers as sources of the good."
  [town citizen good]
  (into #{}
        (keep (fn [[place available?]] (when available? place)))
        (remembered-availability town citizen good)))

(defn sleep
  "Prune the citizen's superseded observations."
  [town citizen]
  (let [memory (observations town citizen)
        latest (set (vals (latest-observations memory)))
        superseded (remove latest memory)]
    (d/db-with town
               (mapv (fn [observation] [:db/retractEntity (:db/id observation)])
                 superseded))))

(defn make-thirsty
  [town citizen]
  (d/db-with town [[:db/add [:citizen/id citizen] :citizen/thirsty? true]]))

(defn- nearest
  [position targets]
  (first (sort-by (juxt #(distance position %) identity) targets)))

(defn- destination
  [town citizen position inspections]
  (let [known-wells (filter #(= :well (:kind %))
                      (discovered-places town citizen))]
    (or (nearest position
                 (map :position
                   (filter #(true? (inspections (:id %))) known-wells)))
        (nearest position
                 (map :position
                   (remove #(contains? inspections (:id %)) known-wells)))
        (nearest position
                 (remove (explored-regions town citizen)
                   (map :center (regions town)))))))

(defn- step-toward
  [[x y :as position] [target-x target-y :as target]]
  (let [remaining (distance position target)]
    (if (<= remaining step-distance)
      target
      (let [fraction (/ step-distance remaining)]
        [(+ x (* fraction (- target-x x)))
         (+ y (* fraction (- target-y y)))]))))

(defn- advance-citizen
  [town {:keys [name position thirsty?]} time]
  (when thirsty?
    (let [inspections (remembered-availability town name :water)]
      (when-let [target (destination town name position inspections)]
        (let [position (step-toward position target)
              citizen (d/entity town [:citizen/id name])
              well (well-at town position)
              inspect? (and well (not (false? (inspections (:id well)))))]
          (cond-> [(assoc (sight town position citizen)
                     :db/id [:citizen/id name]
                     :citizen/position position)]
            inspect? (conj (inspection name well time))
            (and inspect? (:has-water? well))
              (conj [:db/add [:citizen/id name] :citizen/thirsty? false])))))))

(defn advance
  "Advance the simulation by a nonnegative integer number of milliseconds."
  [town elapsed-ms]
  {:pre [(nat-int? elapsed-ms)]}
  (let [start (time-ms town)
        end (+ start elapsed-ms)
        first-step (+ start (- interval-ms (mod start interval-ms)))]
    (if (zero? elapsed-ms)
      town
      (loop [town town
             time first-step]
        (let [actions (when (<= time end)
                        (seq (mapcat #(advance-citizen town % time)
                               (peasants town))))]
          (if actions
            (recur (d/db-with town actions) (+ time interval-ms))
            (d/db-with town
                       [[:db/add [:town/id :town] :town/time-ms end]])))))))

(defn tick
  "Advance the simulation one interval."
  [town]
  (advance town interval-ms))
