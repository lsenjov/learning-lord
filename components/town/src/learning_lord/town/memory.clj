(ns learning-lord.town.memory
  (:require [datascript.core :as d]))

(defn- observations
  [town citizen]
  (:observation/_citizen (d/entity town [:citizen/id citizen])))

(defn- rank
  [observation]
  ;; Recording allocates a fresh entity ID, which breaks ties within a
  ;; timestamp.
  [(get observation :observation/time-ms -1)
   (get observation :observation/tick -1) (:db/id observation)])

(defn newer
  [previous observation]
  (if (or (nil? previous) (pos? (compare (rank observation) (rank previous))))
    observation
    previous))

(defn- latest-observations
  [observations]
  (reduce (fn [latest observation]
            (let [{:observation/keys [activity place good key]} observation]
              (update latest
                      (or key [activity (:db/id place) good])
                      newer
                      observation)))
    {}
    observations))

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
