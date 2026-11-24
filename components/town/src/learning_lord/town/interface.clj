(ns learning-lord.town.interface
  (:require [datascript.core :as d]))

(def ^:private schema
  {:town/id {:db/unique :db.unique/identity},
   :citizen/id {:db/unique :db.unique/identity},
   :place/id {:db/unique :db.unique/identity},
   :observation/citizen {:db/valueType :db.type/ref},
   :observation/place {:db/valueType :db.type/ref}})

(defn dimensions [town] (:town/dimensions (d/entity town [:town/id :town])))

(def ^:private sight-radius 7.0)
(def ^:private walking-speed 2.0)
;; The half-diagonal must fit within sight so every center can certify its
;; region.
(def ^:private region-size 8.0)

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
  (let [town (d/db-with
               (d/empty-db schema)
               [{:town/id :town, :town/dimensions [42.0 24.0], :town/tick 0}
                {:place/id :joan-home,
                 :place/kind :home,
                 :place/position [1.0 12.0]}
                {:place/id :will-home,
                 :place/kind :home,
                 :place/position [34.4 12.0]}
                {:place/id :chapel-well,
                 :place/kind :well,
                 :place/position [26.0 11.0],
                 :well/has-water? true}
                {:place/id :dry-well,
                 :place/kind :well,
                 :place/position [7.0 5.0],
                 :well/has-water? false}
                {:place/id :south-tree,
                 :place/kind :tree,
                 :place/position [10.0 19.0]}
                {:place/id :north-tree,
                 :place/kind :tree,
                 :place/position [34.0 3.0]}
                {:place/id :west-rock,
                 :place/kind :rock,
                 :place/position [4.0 2.0]}
                {:place/id :east-rock,
                 :place/kind :rock,
                 :place/position [41.0 18.0]}])]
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
  [citizen well tick]
  {:observation/citizen [:citizen/id citizen],
   :observation/activity :draw,
   :observation/place [:place/id (:id well)],
   :observation/good :water,
   :observation/available? (:has-water? well),
   :observation/tick tick})

(defn- tick-number [town] (:town/tick (d/entity town [:town/id :town])))

(defn observe-well
  "Record the well at the citizen's current position, if any."
  [town citizen tick]
  (if-let [well (well-at town
                         (:citizen/position (d/entity town
                                                      [:citizen/id citizen])))]
    (d/db-with town
               [(inspection citizen well tick)
                [:db/add [:town/id :town] :town/tick
                 (max (tick-number town) tick)]])
    town))

(defn- observations
  [town citizen]
  (:observation/_citizen (d/entity town [:citizen/id citizen])))

(defn- latest-observations
  [observations]
  ;; Recording allocates a fresh entity ID, which breaks ties within a
  ;; tick.
  (reduce (fn [latest observation]
            (let [{:observation/keys [activity place good]} observation]
              (assoc latest [activity (:db/id place) good] observation)))
    {}
    (sort-by (juxt :observation/tick :db/id) observations)))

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
    (if (<= remaining walking-speed)
      target
      (let [fraction (/ walking-speed remaining)]
        [(+ x (* fraction (- target-x x)))
         (+ y (* fraction (- target-y y)))]))))

(defn- advance-citizen
  [town {:keys [name position thirsty?]} tick-number]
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
            inspect? (conj (inspection name well tick-number))
            (and inspect? (:has-water? well))
              (conj [:db/add [:citizen/id name] :citizen/thirsty? false])))))))

(defn tick
  "Advance thirsty citizens one step."
  [town]
  (let [tick-number (inc (tick-number town))
        actions (mapcat #(advance-citizen town % tick-number) (peasants town))]
    (if (seq actions)
      (d/db-with town
                 (into [[:db/add [:town/id :town] :town/tick tick-number]]
                       actions))
      town)))
