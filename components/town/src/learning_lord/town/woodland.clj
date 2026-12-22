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

(defn- timber-spot
  [town citizen choices time]
  (let [memory (get-in citizen [:citizen/woodland :timber])
        room (household/room-geometry town)
        from (:citizen/position citizen)
        candidates (for [spot choices
                         :let [seen (get memory spot)]
                         :when (and (>= time (:retry-ms seen 0))
                                    (not (household/room-at town spot)))
                         :let [walk (navigation/path-distance room from spot)]
                         :when (< walk ##Inf)]
                     [(+ walk (if (= 1 (:yield seen)) 0 30)) spot])]
    (second (first (sort-by first candidates)))))

(defn work-spot
  [town citizen place good time]
  (if-not (:woodland/bounds place)
    (:place/position place)
    (let [from (:citizen/position citizen)
          {:keys [visits last-spot timber], :or {visits 0}} (:citizen/woodland
                                                              citizen)
          room (household/room-geometry town)
          start (mod (+ (hash (:citizen/id citizen)) (* 7 visits))
                     (count spots))
          choices (concat (subvec spots start) (subvec spots 0 start))]
      (cond (and (= good :logs) (seq timber))
              (timber-spot town citizen choices time)
            (= last-spot from) from
            :else (some #(when (and (not (household/room-at town %))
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

(def regrowth-ms (* 48 3600000))

(defn timber?
  [forest spot time]
  (>= time (get (:woodland/regrows-ms forest) spot 0)))

(defn- observe
  [state position time yield]
  (let [{:keys [cut-ms seen-ms recovery-ms]} (get-in state [:timber position])
        day 86400000
        ;; A return visit only bounds when the replacement tree appeared.
        estimate (if (and cut-ms (pos? yield))
                   (max (quot day 2) (- (quot (+ seen-ms time) 2) cut-ms))
                   (or recovery-ms day))
        record {:yield yield,
                :seen-ms time,
                :recovery-ms estimate,
                :retry-ms (+ time (if (pos? yield) estimate day))}]
    (-> state
        (assoc :checked-ms time)
        (assoc-in [:timber position]
                  (cond-> record
                    (or cut-ms (pos? yield))
                      (assoc :cut-ms (if (pos? yield) time cut-ms)))))))

(defn empty-arrival
  [town citizen time]
  (let [id (:db/id citizen)
        state (-> (:citizen/woodland citizen)
                  (update :visits (fnil inc 0))
                  (dissoc :last-spot)
                  (observe (:citizen/position citizen) time 0))]
    (d/db-with town
               [[:db/retract id :citizen/action]
                {:db/id id, :citizen/woodland state}])))

(defn cut
  [town citizen forest position time]
  (if (:woodland/bounds forest)
    (let [id (:db/id citizen)
          state (:citizen/woodland (d/entity town id))]
      (d/db-with town
                 [{:db/id id, :citizen/woodland (observe state position time 1)}
                  {:db/id (:db/id forest),
                   :woodland/regrows-ms (assoc (:woodland/regrows-ms forest {})
                                          position (+ time regrowth-ms))}]))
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
