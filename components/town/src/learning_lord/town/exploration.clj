(ns learning-lord.town.exploration
  (:require [datascript.core :as d]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]))

;; The half-diagonal must fit within sight so every center can certify its
;; region.
(def ^:private region-size 96.0)

(defn regions
  [town]
  (let [[width height] (:town/dimensions (d/entity town [:town/id :town]))]
    (for [left (range 0.0 width region-size)
          top (range 0.0 height region-size)
          :let [right (min width (+ left region-size))
                bottom (min height (+ top region-size))]]
      {:center [(/ (+ left right) 2.0) (/ (+ top bottom) 2.0)],
       :corners [[left top] [left bottom] [right top] [right bottom]]})))

(defn target
  [town citizen position]
  (let [unexplored (remove (:citizen/explored-regions citizen #{})
                     (map :center (regions town)))
        room (household/room-geometry town)
        direct (partial navigation/distance position)
        nearer (fn [[length _ :as best] center]
                 ;; A route cannot beat the straight-line distance.
                 (if (> (direct center) length)
                   (reduced best)
                   (let [candidate [(navigation/path-distance room
                                                              position
                                                              center) center]]
                     (if (neg? (compare candidate best)) candidate best))))
        [length center] (reduce nearer [##Inf nil] (sort-by direct unexplored))]
    (when (< length ##Inf) {:position center})))

(defn forage-target
  [town citizen position]
  (let [room (household/room-geometry town)
        distance #(navigation/path-distance room position (:position %))]
    (or (first (sort-by (juxt distance :id)
                        (filter #(and (= :forest (:kind %))
                                      (< (distance %) ##Inf))
                          (vals (:citizen/discovered-places citizen)))))
        (target town citizen position))))
