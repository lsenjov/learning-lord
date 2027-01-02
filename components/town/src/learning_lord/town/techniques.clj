(ns learning-lord.town.techniques
  (:require [learning-lord.town.industry :as industry]))

(def hours
  {:basic 2, :simple 8, :intermediate 24, :advanced 60, :specialist 120})

(def difficulties
  (into {}
        (for [[level ids]
                {:basic [:food-preparation :roasting :gathering :clay-digging
                         :splitting :harvesting :irrigation],
                 :simple [:boiling :meat-preparation :dough-making :sawing
                          :felling :spinning :shearing :fishing :cultivation],
                 :advanced [:pastry-making :construction :smelting],
                 :specialist [:smithing]}
              id ids]
          [id level])))

(def prerequisites {:pastry-making #{:dough-making}})
(defn closure
  [ids]
  (loop [found (set ids)]
    (let [more (into found (mapcat prerequisites) found)]
      (if (= more found) found (recur more)))))

(defn required-ms [id] (* 3600000 (hours (difficulties id :intermediate))))

(def basic-methods
  #{:salad :roasted-vegetables :forage :gather-firewood :water})

(def ordinary
  {:potatoes :cultivation,
   :onions :cultivation,
   :flax :cultivation,
   :wheat :cultivation,
   :carpentry :woodworking,
   :clay :clay-digging,
   :bowl :pottery,
   :water-jug :pottery,
   :thread :spinning,
   :cloth :weaving,
   :clothing-block :cutting,
   :garment :sewing,
   :gather-firewood :gathering,
   :firewood :splitting,
   :logs :felling,
   :planks :sawing})

(defn steps
  [method]
  (let [r (industry/recipes method)]
    (or (:stages r)
        (when-let [t (or (ordinary method) (:skill r))] [{:technique t}]))))

(defn practised [method] (mapv :technique (steps method)))

(defn required
  [method]
  (if (basic-methods method)
    #{}
    (closure (keep #(when-not (:practice-only? %) (:technique %))
                   (steps method)))))

(defn background
  [methods]
  (into {}
        (for [t (into #{} (mapcat required) methods)]
          [t {:state :known, :source :background}])))

(defn knows? [records id] (= :known (get-in records [id :state])))

(defn can-learn? [records id] (every? #(knows? records %) (prerequisites id)))

(defn credit
  [records id amount source]
  (if (or (nil? id) (knows? records id) (not (can-learn? records id)))
    records
    (let [required (required-ms id)
          progress (min required
                        (+ (get-in records [id :progress-ms] 0) amount))]
      (assoc records
        id {:state (cond (>= progress required) :known
                         (pos? progress) :learning
                         :else :aware),
            :progress-ms progress,
            :source source}))))

(defn experiment-multiplier
  [records id]
  (- 10 (* 7 (/ (get-in records [id :progress-ms] 0) (required-ms id)))))

(defn experiment-chance
  [records id failures]
  (if id
    (+ 1/10 (* 4/5 (/ (get-in records [id :progress-ms] 0) (required-ms id))))
    (min 9/10 (+ 3/5 (/ failures 10)))))
