(ns learning-lord.town.water
  (:require [datascript.core :as d]
            [learning-lord.town.household :as household]
            [learning-lord.town.memory :as memory]
            [learning-lord.town.navigation :as navigation]))

(defn permitted-well?
  [town citizen well]
  (let [fixture (d/entity town [:place/id (:id well)])]
    (and (= :well (:place/kind fixture))
         (= (:position well) (:place/position fixture))
         (household/usable? citizen {:owner (:place/owner fixture)}))))

(defn target
  ([town citizen position]
   (target town citizen position (household/room-geometry town)))
  ([town citizen position room]
   (let [name (:citizen/id citizen)
         inspections (memory/remembered-availability town name :draw :water)
         wells (filter #(and (= :well (:kind %))
                             (permitted-well? town citizen %)
                             (navigation/route room position (:position %)))
                 (vals (:citizen/discovered-places citizen)))]
     (first (sort-by (juxt
                       #(if (true? (inspections (:id %))) 0 1)
                       #(navigation/path-distance room position (:position %))
                       :position
                       :id)
                     (remove #(false? (inspections (:id %))) wells))))))

(def capacity 3000)
(def drink-ms 60000)
(def jug-ms 120000)

(defn draw?
  [action]
  ;; Preserve concurrent fills already underway in older saves. New
  ;; arrivals wait for all of them to finish.
  (boolean (or (:queued-ms action)
               (and (= :fill (:stage action)) (:complete-ms action)))))

(defn waiting?
  [action]
  (boolean (and (:queued-ms action) (not (:complete-ms action)))))
