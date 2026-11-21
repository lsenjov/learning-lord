(ns learning-lord.town.interface
  (:require [datascript.core :as d]))

(def ^:private schema
  {:citizen/id {:db/unique :db.unique/identity},
   :place/id {:db/unique :db.unique/identity},
   :observation/citizen {:db/valueType :db.type/ref},
   :observation/place {:db/valueType :db.type/ref}})

(defn initial-town
  []
  (d/db-with (d/empty-db schema)
             [{:citizen/id :joan} {:citizen/id :will}
              {:place/id :chapel-well, :well/has-water? true}]))

(defn peasants
  [town]
  (mapv (fn [datom] {:id (:e datom)}) (d/datoms town :aevt :citizen/id)))

(defn set-well-water
  "Set whether the well currently has water."
  [town has-water?]
  (d/db-with town
             [[:db/add [:place/id :chapel-well] :well/has-water? has-water?]]))

(defn observe-well
  "Record what the citizen sees at the well."
  [town citizen tick]
  (let [place [:place/id :chapel-well]]
    (d/db-with town
               [{:observation/citizen [:citizen/id citizen],
                 :observation/activity :draw,
                 :observation/place place,
                 :observation/good :water,
                 :observation/available? (:well/has-water? (d/entity town
                                                                     place)),
                 :observation/tick tick}])))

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

(defn remembered-sources
  "Return the places the citizen remembers as sources of the good."
  [town citizen good]
  (into #{}
        (for [[[activity _ observed-good] observation]
                (latest-observations (observations town citizen))
              :when (and (= :draw activity)
                         (= good observed-good)
                         (:observation/available? observation))]
          (:place/id (:observation/place observation)))))

(defn sleep
  "Prune the citizen's superseded observations."
  [town citizen]
  (let [memory (observations town citizen)
        latest (set (vals (latest-observations memory)))
        superseded (remove latest memory)]
    (d/db-with town
               (mapv (fn [observation] [:db/retractEntity (:db/id observation)])
                 superseded))))
