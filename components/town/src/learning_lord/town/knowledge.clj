(ns learning-lord.town.knowledge
  (:require [datascript.core :as d]))

(def catalogue
  {:forage ["Foraging" 2],
   :water ["Fetching drinking water" 2],
   :potatoes ["Growing potatoes" 24],
   :onions ["Growing onions" 24],
   :flax ["Growing flax" 24],
   :thread ["Spinning thread" 16],
   :cloth ["Weaving cloth" 40],
   :clothing-block ["Cutting clothing blocks" 16],
   :garment ["Sewing garments" 32],
   :logs ["Felling trees" 16],
   :planks ["Sawing planks" 16],
   :carpentry ["Carpentry and construction" 120]})

(def ^:private backgrounds
  {:farmer [:potatoes :onions :flax],
   :weaver [:thread :cloth],
   :tailor [:clothing-block :garment],
   :woodcutter [:logs :planks],
   :carpenter [:carpentry]})

(defn initial
  [profession]
  (zipmap (concat [:forage :water] (backgrounds profession))
          (repeat {:state :known, :source :background})))

(defn records
  [citizen]
  (or (:citizen/knowledge citizen)
      (initial (if (keyword? citizen) citizen (:citizen/profession citizen)))))

(defn known?
  [citizen recipe]
  (= :known (:state (get (records citizen) recipe))))

(defn known
  [citizen]
  (into #{}
        (keep (fn [[k record]] (when (= :known (:state record)) k)))
        (records citizen)))

(defn required-ms [recipe] (* 3600000 (second (catalogue recipe))))

(defn inspect
  [town id]
  (let [citizen (d/entity town [:citizen/id id])]
    (->> (records citizen)
         (map (fn [[recipe data]]
                (merge {:recipe recipe,
                        :name (first (catalogue recipe)),
                        :progress-ms 0,
                        :pending-ms 0,
                        :required-ms (required-ms recipe)}
                       data)))
         (sort-by :name)
         vec)))
