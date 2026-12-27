(ns learning-lord.town.exploration
  (:require [datascript.core :as d]
            [learning-lord.town.woodland :as woodland]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]))

;; The half-diagonal must fit within sight so every center can certify its
;; region.
(def ^:private region-size 96.0)

(def ^:private grid
  (memoize (fn [[width height]]
             (vec (for [left (range 0.0 width region-size)
                        top (range 0.0 height region-size)
                        :let [right (min width (+ left region-size))
                              bottom (min height (+ top region-size))]]
                    {:center [(/ (+ left right) 2.0) (/ (+ top bottom) 2.0)],
                     :corners [[left top] [left bottom] [right top]
                               [right bottom]]})))))
(defn regions [town] (grid (:town/dimensions (d/entity town [:town/id :town]))))

(def ^:private region-index
  (memoize (fn [dimensions]
             (navigation/sight-point-index (grid dimensions) :center))))

(defn nearby-regions
  [town position]
  (let [dimensions (:town/dimensions (d/entity town [:town/id :town]))]
    (navigation/sight-candidates (region-index dimensions) position)))

(defn target
  [town citizen position]
  (let [unexplored (remove (:citizen/explored-regions citizen #{})
                     (map :center (regions town)))
        room (household/room-geometry town)
        candidates (for [center unexplored]
                     [(navigation/distance position center) center])
        nearer (fn [[length _ :as best] [lower-bound center]]
                 ;; A route cannot beat the straight-line distance.
                 (if (> lower-bound length)
                   (reduced best)
                   (let [candidate [(navigation/path-distance room
                                                              position
                                                              center) center]]
                     (if (neg? (compare candidate best)) candidate best))))
        [length center] (reduce nearer [##Inf nil] (sort-by first candidates))]
    (when (< length ##Inf) {:position center})))

(defn forage-target
  [town citizen position]
  (let [room (household/room-geometry town)
        distance #(navigation/path-distance room position (:position %))]
    (or (first
          (sort-by
            (juxt distance :id)
            (for [{:keys [kind id], :as known} (vals (:citizen/discovered-places
                                                       citizen))
                  :when (= :forest kind)
                  :let [place (d/entity town [:place/id id])]
                  :when (and (= kind (:place/kind place))
                             (= (:position known) (:place/position place)))
                  :let [spot
                          (woodland/work-spot town citizen place :forage nil)]
                  :when (and spot
                             (< (navigation/path-distance room position spot)
                                ##Inf))]
              (assoc known :position spot))))
        (target town citizen position))))
