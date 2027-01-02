(ns learning-lord.town.knowledge
  (:require [learning-lord.town.techniques :as tech]
            [learning-lord.town.industry :as industry]
            [datascript.core :as d]))

(def catalogue
  (merge (into {}
               (for [[id {:keys [hours]}] industry/recipes]
                 [id [(industry/label id) (max 8 (long (* hours 16)))]]))
         {:forage ["Foraging" 2],
          :water ["Fetching drinking water" 2],
          :potatoes ["Growing potatoes" 24],
          :onions ["Growing onions" 24],
          :flax ["Growing flax" 24],
          :clay ["Digging clay" 8],
          :bowl ["Making bowls" 80],
          :water-jug ["Making water jugs" 80],
          :thread ["Spinning thread" 16],
          :cloth ["Weaving cloth" 40],
          :clothing-block ["Cutting clothing blocks" 16],
          :garment ["Sewing garments" 32],
          :gather-firewood ["Gathering firewood" 2],
          :firewood ["Splitting firewood" 8],
          :logs ["Felling trees" 16],
          :planks ["Sawing planks" 16],
          :carpentry ["Carpentry and construction" 120]}))

(def ^:private backgrounds
  {:farmer [:potatoes :onions :flax],
   :potter [:clay :bowl :water-jug],
   :weaver [:thread :cloth],
   :tailor [:clothing-block :garment],
   :woodcutter [:logs :planks :firewood],
   :carpenter [:carpentry]})

(defn initial
  [profession]
  (zipmap (concat [:forage :water :gather-firewood] (backgrounds profession))
          (repeat {:state :known, :source :background})))

(defn trained
  [stage profession]
  (merge (initial profession) (industry/training stage profession)))

(defn initial-techniques
  [stage profession]
  (tech/background (keys (trained stage profession))))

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

(defn missing-techniques
  [citizen method]
  (let [records (:citizen/techniques citizen {})]
    (remove #(tech/knows? records %) (sort (tech/required method)))))

(defn study-target
  [citizen method]
  (let [records (:citizen/techniques citizen {})]
    (some #(when (tech/can-learn? records %) %)
          (missing-techniques citizen method))))

(defn required-ms [recipe] (* 3600000 (second (catalogue recipe))))

(defn pending
  [citizen recipe]
  (reduce +
    (for [item (:study/_pending-for citizen)
          :when (= recipe (:study/recipe item))]
      (:study/progress-ms item))))

(defn inspect
  [town id]
  (let [citizen (d/entity town [:citizen/id id])]
    (->> (reduce (fn [rows item]
                   (let [recipe (:study/recipe item)
                         mode (:study/mode item)]
                     (if (or (= mode :teaching) (known? citizen recipe))
                       rows
                       (assoc rows
                         recipe (merge {:state :aware}
                                       (get rows recipe)
                                       (when (pos? (pending citizen recipe))
                                         {:state :learning})
                                       {:source mode,
                                        :teacher (:study/teacher item),
                                        :pending-ms (pending citizen
                                                             recipe)})))))
           (records citizen)
           (sort-by :study/end-ms (:study/_pending-for citizen)))
         (map (fn [[recipe data]]
                (merge {:recipe recipe,
                        :name (first (catalogue recipe)),
                        :progress-ms 0,
                        :pending-ms 0,
                        :required-ms (required-ms recipe)}
                       data)))
         (sort-by :name)
         vec)))
