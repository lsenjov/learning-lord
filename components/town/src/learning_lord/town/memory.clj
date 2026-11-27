(ns learning-lord.town.memory
  (:require [datascript.core :as d]))

(defn- observations
  [town citizen]
  (:observation/_citizen (d/entity town [:citizen/id citizen])))

(defn- latest-observations
  [observations]
  ;; Recording allocates a fresh entity ID, which breaks ties within a
  ;; timestamp.
  (reduce (fn [latest observation]
            (let [{:observation/keys [activity place good key]} observation]
              (assoc latest
                (or key [activity (:db/id place) good]) observation)))
    {}
    (sort-by (juxt #(get % :observation/time-ms -1) :observation/tick :db/id)
             observations)))

(defn- latest-availability
  [town citizen activities good]
  (vals (latest-observations (filter #(and (activities (:observation/activity
                                                         %))
                                           (= good (:observation/good %)))
                               (observations town citizen)))))

(defn remembered-availability
  [town citizen action good]
  (into {}
        (map (fn [observation] [(:place/id (:observation/place observation))
                                (:observation/available? observation)]))
        (latest-availability town citizen #{action} good)))

(defn remembered-sources
  "Return the places the citizen remembers as sources of the good."
  [town citizen good]
  (into #{}
        (keep #(when (:observation/available? %)
                 (:place/id (:observation/place %))))
        (latest-availability town citizen #{:draw :forage} good)))

(defn sleep
  "Prune the citizen's superseded observations."
  [town citizen]
  (let [memory (observations town citizen)
        latest (set (vals (latest-observations memory)))
        superseded (remove latest memory)]
    (d/db-with town
               (mapv (fn [observation] [:db/retractEntity (:db/id observation)])
                 superseded))))
