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
  [town citizen place good]
  (if-not (:woodland/bounds place)
    (:place/position place)
    (let [from (:citizen/position citizen)
          {:keys [visits last-spot missed], :or {visits 0}} (:citizen/woodland
                                                              citizen)
          room (household/room-geometry town)
          start (mod (+ (hash (:citizen/id citizen)) (* 7 visits))
                     (count spots))
          choices (concat (subvec spots start) (subvec spots 0 start))]
      (if (= last-spot from)
        from
        (some #(when (and (not (and (= good :logs) (= missed % from)))
                          (not (household/room-at town %))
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
                                         (dissoc :missed)
                                         (assoc :last-spot position))}])
      town)))

(def regrowth-ms (* 48 3600000))

(defn timber?
  [forest spot time]
  (>= time (get (:woodland/regrows-ms forest) spot 0)))

(defn empty-arrival
  [town citizen time]
  (let [id (:db/id citizen)
        state (-> (:citizen/woodland citizen)
                  (update :visits (fnil inc 0))
                  (dissoc :last-spot)
                  (assoc :missed (:citizen/position citizen)
                         :checked-ms time))]
    (d/db-with town
               [[:db/retract id :citizen/action]
                {:db/id id, :citizen/woodland state}])))

(defn cut
  [town citizen forest position time]
  (if (:woodland/bounds forest)
    (d/db-with town
               [{:db/id (:db/id citizen),
                 :citizen/woodland (assoc (:citizen/woodland
                                            (d/entity town (:db/id citizen)))
                                     :checked-ms time)}
                {:db/id (:db/id forest),
                 :woodland/regrows-ms (assoc (:woodland/regrows-ms forest {})
                                        position (+ time regrowth-ms))}])
    town))


(defn first-check
  [before after start]
  (first (sort (for
                 [{:keys [e v]} (d/datoms after :aevt :citizen/woodland)
                  :let [at (:checked-ms v)]
                  :when (and at
                             (<= start at)
                             (not= at
                                   (get-in (d/entity before e)
                                           [:citizen/woodland :checked-ms])))]
                 at))))
