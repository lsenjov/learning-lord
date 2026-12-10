(ns learning-lord.town.navigation
  (:require [learning-lord.town.room :as room]))

(defn distance
  [[x y] [other-x other-y]]
  (Math/hypot (- other-x x) (- other-y y)))

(defn- through-door?
  [[door-x door-y] width [inside-x inside-y] [outside-x outside-y]]
  (and (>= outside-y door-y)
       (let [fraction (/ (- door-y inside-y) (- outside-y inside-y))]
         (<= (abs (- (+ inside-x (* fraction (- outside-x inside-x))) door-x))
             (or (some-> width
                         (/ 2.0))
                 1e-8)))))

(defn direct?
  "Whether the segment stays on one side of the walls or crosses the doorway."
  [{:keys [bounds door door-width]} from to]
  (if bounds
    (let [from-inside? (room/interior? bounds from)
          to-inside? (room/interior? bounds to)]
      (cond (and from-inside? to-inside?) true
            from-inside? (through-door? door door-width from to)
            to-inside? (through-door? door door-width to from)
            :else (not (room/crosses-interior? bounds from to))))
    true))

(defn route-length
  [from waypoints]
  (reduce + (map distance (cons from waypoints) waypoints)))

(defn- outside-route
  [room from to]
  (if (direct? room from to)
    [to]
    (let [[left top right bottom] (:bounds room)
          corners [[left top] [right top] [right bottom] [left bottom]]]
      (apply min-key
        (partial route-length from)
        (for [start (range 4)
              :when (direct? room from (corners start))
              direction [1 -1]
              steps (range 4)
              :let [end (mod (+ start (* direction steps)) 4)]
              :when (direct? room (corners end) to)]
          (conj (mapv #(corners (mod (+ start (* direction %)) 4))
                  (range (inc steps)))
                to))))))

(defn- point-route
  [{:keys [bounds door], :as room} from to]
  (cond (direct? room from to) [to]
        (room/interior? bounds from) (into [door] (outside-route room door to))
        (room/interior? bounds to) (conj (outside-route room from door) to)
        :else (outside-route room from to)))

(defn- furnished-route
  [{:keys [bounds door-width], :as room} from to]
  (let [inside? #(room/interior? bounds %)
        at-door? #(room/doorway? room %)
        inner (room/inner-door room)
        outer (room/outer-door room)
        exterior {:bounds (room/outset bounds)}
        route-outside #(when-not (or (room/interior? (:bounds exterior) %1)
                                     (room/interior? (:bounds exterior) %2))
                         (outside-route exterior %1 %2))]
    (cond (and (inside? from)
               (inside? to)
               (room/walkable? room from)
               (room/walkable? room to))
            (room/route room from to)
          (and (at-door? from) (at-door? to)) [to]
          (< door-width room/door-width)
            (when-not (or (inside? from) (inside? to)) (route-outside from to))
          (at-door? from)
            (if (inside? to)
              (when-let [route (room/route room inner to)] (into [inner] route))
              (when-let [route (route-outside outer to)] (into [outer] route)))
          (at-door? to)
            (if (inside? from)
              (when-let [route (room/route room from inner)] (conj route to))
              (when-let [route (route-outside from outer)] (conj route to)))
          (inside? from) (when-let [route (and (not (inside? to))
                                               (room/route room from inner))]
                           (when-let [outside (route-outside outer to)]
                             (into (conj route outer) outside)))
          (inside? to) (when-let [route (route-outside from outer)]
                         (when-let [inside (room/route room inner to)]
                           (into (conj route inner) inside)))
          :else (route-outside from to))))

(defn route
  "Return waypoints to the destination when it is reachable."
  [room from to]
  (if (:door-width room)
    (furnished-route room from to)
    (point-route room from to)))

(defn path-distance
  [room from to]
  (if-let [waypoints (route room from to)]
    (route-length from waypoints)
    ##Inf))

(defn approach-distance
  [from waypoints stop-distance]
  (let [destination (peek waypoints)
        last-start (or (first (drop-while #(zero? (distance % destination))
                                          (rseq waypoints)))
                       from)
        last-length (distance last-start destination)]
    (- (route-length from waypoints) (min stop-distance last-length))))

(defn walk
  [from waypoints travel]
  (loop [[x y :as from] from
         [to & remaining] waypoints
         travel travel]
    (if (or (nil? to) (not (pos? travel)))
      from
      (let [length (distance from to)]
        (if (>= (+ travel 1e-9) length)
          (recur to remaining (- travel length))
          (let [[tx ty] to
                fraction (/ travel length)]
            [(+ x (* fraction (- tx x))) (+ y (* fraction (- ty y)))]))))))
