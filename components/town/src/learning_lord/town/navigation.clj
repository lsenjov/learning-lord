(ns learning-lord.town.navigation)

(defn distance
  [[x y] [other-x other-y]]
  (Math/hypot (- other-x x) (- other-y y)))

(defn- inside?
  [[left top right bottom] [x y]]
  (and (< left x right) (< top y bottom)))

(defn- open-interval
  [low high start end]
  (if (== start end)
    (when (< low start high) [##-Inf ##Inf])
    (let [delta (- end start)
          a (/ (- low start) delta)
          b (/ (- high start) delta)]
      [(min a b) (max a b)])))

(defn- crosses-interior?
  [[left top right bottom] [x y] [other-x other-y]]
  (when-let [[enter-x exit-x] (open-interval left right x other-x)]
    (when-let [[enter-y exit-y] (open-interval top bottom y other-y)]
      (< (max 0 enter-x enter-y) (min 1 exit-x exit-y)))))

(defn- through-door?
  [[door-x door-y] [inside-x inside-y] [outside-x outside-y]]
  (and (>= outside-y door-y)
       (let [fraction (/ (- door-y inside-y) (- outside-y inside-y))]
         (< (abs (- (+ inside-x (* fraction (- outside-x inside-x))) door-x))
            1e-8))))

(defn direct?
  "Whether the segment stays on one side of the walls or crosses the doorway."
  [{:keys [bounds door]} from to]
  (if bounds
    (let [from-inside? (inside? bounds from)
          to-inside? (inside? bounds to)]
      (cond (and from-inside? to-inside?) true
            from-inside? (through-door? door from to)
            to-inside? (through-door? door to from)
            :else (not (crosses-interior? bounds from to))))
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

(defn route
  "Return waypoints from the starting point to the destination."
  [{:keys [bounds door], :as room} from to]
  (cond (direct? room from to) [to]
        (inside? bounds from) (into [door] (outside-route room door to))
        (inside? bounds to) (conj (outside-route room from door) to)
        :else (outside-route room from to)))

(defn path-distance [room from to] (route-length from (route room from to)))

(defn walk
  [from waypoints travel]
  (loop [[x y :as from] from
         [to & remaining] waypoints
         travel travel]
    (if (or (nil? to) (not (pos? travel)))
      from
      (let [length (distance from to)]
        (if (>= travel length)
          (recur to remaining (- travel length))
          (let [[tx ty] to
                fraction (/ travel length)]
            [(+ x (* fraction (- tx x))) (+ y (* fraction (- ty y)))]))))))
