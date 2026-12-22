(ns learning-lord.town.woodland
  (:require [datascript.core :as d]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]))

(def bounds [516.0 993.0 636.0 1033.0])

(def spots
  (let [[left top right bottom] bounds]
    (vec (for [y (range (+ top 6) bottom 14)
               x (range (+ left 12) right 24)]
           [x y]))))

(defn inside?
  [place [x y]]
  (when-let [[left top right bottom] (:woodland/bounds place)]
    (and (<= left x right) (<= top y bottom))))

(defn site?
  [place position]
  (if (:woodland/bounds place)
    (some #{position} spots)
    (= position (:place/position place))))

(defn work-spot
  [town citizen place]
  (if-not (:woodland/bounds place)
    (:place/position place)
    (let [from (:citizen/position citizen)
          {:keys [visits last-spot], :or {visits 0}} (:citizen/woodland citizen)
          room (household/room-geometry town)
          start (mod (+ (hash (:citizen/id citizen)) (* 7 visits))
                     (count spots))
          choices (concat (subvec spots start) (subvec spots 0 start))]
      (if (= last-spot from)
        from
        (some #(when (and (not (household/room-at town %))
                          (navigation/route room from %))
                 %)
              choices)))))

(defn begin
  [town citizen place]
  (let [position (:citizen/position citizen)
        state (:citizen/woodland citizen)]
    (if (and (:woodland/bounds place) (not= (:last-spot state) position))
      (d/db-with town
                 [{:db/id (:db/id citizen),
                   :citizen/woodland (-> state
                                         (update :visits (fnil inc 0))
                                         (assoc :last-spot position))}])
      town)))
