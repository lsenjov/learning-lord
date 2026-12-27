(ns learning-lord.town.navigation
  (:require [learning-lord.town.room :as room]))

(defn distance
  [[x y] [other-x other-y]]
  (Math/hypot (- other-x x) (- other-y y)))

(def ^:private epsilon 1e-8)

(def ^:private ^:const sight-radius 84.0)
;; Leave room for rounding at the inclusive boundary. Only the observer's
;; cell and its eight neighbours can contain a visible point.
(def ^:private sight-cell-size (inc sight-radius))

(defn- sight-cell
  [[x y]]
  [(long (Math/floor (/ (double x) sight-cell-size)))
   (long (Math/floor (/ (double y) sight-cell-size)))])

(defn sight-point-index
  [points position-of]
  (reduce (fn [index point]
            (let [[cell-x cell-y] (sight-cell (position-of point))]
              (reduce (fn [index [dx dy]]
                        (update index
                                [(+ cell-x dx) (+ cell-y dy)]
                                (fnil conj [])
                                point))
                index
                (for [dx [-1 0 1] dy [-1 0 1]] [dx dy]))))
    {}
    points))

(defn sight-candidates [index position] (get index (sight-cell position) []))

(defn- through-door?
  [[door-x door-y] width [inside-x inside-y] [outside-x outside-y]]
  (and (>= outside-y door-y)
       (let [fraction (/ (- door-y inside-y) (- outside-y inside-y))]
         (<= (abs (- (+ inside-x (* fraction (- outside-x inside-x))) door-x))
             (or (some-> width
                         (/ 2.0))
                 1e-8)))))

(declare multi-direct?)

(defn direct?
  "Whether the segment stays on one side of the walls or crosses the doorway."
  [{:keys [bounds door door-width rooms]} from to]
  (if rooms
    (or (= from to) (multi-direct? rooms from to))
    (if bounds
      (let [from-inside? (room/interior? bounds from)
            to-inside? (room/interior? bounds to)]
        (cond (and from-inside? to-inside?) true
              from-inside? (through-door? door door-width from to)
              to-inside? (through-door? door door-width to from)
              :else (not (room/crosses-interior? bounds from to))))
      true)))

(defn visible?
  ([[x y] [px py]]
   (let [dx (double (- px x))]
     (and (<= (Math/abs dx) sight-radius)
          (let [dy (double (- py y))]
            (and (<= (Math/abs dy) sight-radius)
                 (<= (Math/hypot dx dy) sight-radius))))))
  ([layout position point indoors?]
   (and (visible? position point)
        (or (not indoors?) (direct? layout position point)))))

(defn wall-near-paths?
  [{:keys [rooms], :as layout} positions]
  (let [xs (map first positions)
        ys (map second positions)
        left (apply min xs)
        top (apply min ys)
        right (apply max xs)
        bottom (apply max ys)]
    (some (fn [{[l t r bot] :bounds}]
            (and (<= l right)
                 (<= left r)
                 (<= t bottom)
                 (<= top bot)
                 (not (and (< l left right r) (< t top bottom bot)))))
          (or rooms (when (:bounds layout) [layout])))))

(defn visibility-clearance
  "Lower bound on movement before a blocked sight line can clear a wall."
  [{:keys [rooms], :as layout} a b]
  ;; The segment must sweep past a corner or a doorway edge. The excess
  ;; length of a detour via that point is at most twice its distance
  ;; from the segment.
  (let [length (distance a b)
        clearance (fn [p] (/ (- (+ (distance a p) (distance b p)) length) 2.0))]
    (reduce min
      ##Inf
      (for [{[l t r bot :as bounds] :bounds, :keys [doors door door-width]}
              (or rooms (when (:bounds layout) [layout]))
            :when (room/crosses-interior? bounds a b)
            :let [edges (for [{[x y] :at, width :width}
                                (or doors [{:at door, :width door-width}])
                              :let [half (/ (or width
                                                (when rooms room/door-width)
                                                0)
                                            2.0)]
                              offset [half (- half)]]
                          (if (or (== x l) (== x r))
                            [x (+ y offset)]
                            [(+ x offset) y]))]
            p (concat [[l t] [r t] [l bot] [r bot]] edges)]
        (clearance p)))))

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

(defn- inside-room
  [rooms point]
  (some #(when (room/interior? (:bounds %) point) %) rooms))

(defn- multi-direct?
  [rooms [x y :as from] [tx ty :as to]]
  (let [crossing (fn [fraction] [(+ x (* fraction (- tx x)))
                                 (+ y (* fraction (- ty y)))])]
    (every? (fn [{:keys [bounds doors]}]
              (if-let [[enter exit] (room/interior-interval bounds from to)]
                (let [open? (fn [fraction]
                              (let [point (crossing fraction)]
                                (some (fn [{:keys [at width],
                                            :or {width room/door-width}}]
                                        (<= (distance point at) (/ width 2.0)))
                                      doors)))]
                  (and (or (neg? enter) (open? enter))
                       (or (> exit 1) (open? exit))))
                true))
            rooms)))

(defn- outside-clear?
  [rooms a b]
  (not-any? #(room/crosses-interior? (:clearance-bounds %) a b) rooms))

(defn- doorway
  [{[l t r b] :bounds, :as layout}
   {[x y] :at, :keys [to width], :or {width 1.0}}]
  (when-let [[dx dy] (cond (== y b) [0 -0.5]
                           (== y t) [0 0.5]
                           (== x l) [0.5 0]
                           (== x r) [-0.5 0])]
    (let [in [(+ x dx) (+ y dy)]
          out [(- x dx) (- y dy)]]
      (when (and (>= width room/door-width) (room/walkable? layout in))
        {:room (:id layout), :to to, :in in, :out out}))))

(defn- portals
  [rooms]
  (let [open (set (for [r rooms
                        d (:doors r)
                        :let [edge (doorway r d)]
                        :when edge]
                    edge))]
    (filter (fn [{:keys [room to in out]}]
              (if (= :outside to)
                (not-any? #(room/interior? (:clearance-bounds %) out) rooms)
                (contains? open {:room to, :to room, :in out, :out in})))
      open)))

(defn- connect
  [graph a b path]
  (if (or (= a b) (not (seq path)))
    graph
    (let [cost (route-length a path)]
      (-> graph
          (update a (fnil conj []) [b cost path])
          (update b
                  (fnil conj [])
                  [a cost (conj (vec (reverse (butlast path))) a)])))))

(defn- connect-pairs
  [graph points path]
  (let [points (vec (distinct points))]
    (reduce (fn [g [a b]] (connect g a b (path a b)))
      graph
      (for [i (range (count points)) j (range i)] [(points i) (points j)]))))

(defn- network
  [rooms]
  (let [doors (vec (portals rooms))
        passages
          (reduce (fn [g {:keys [in out]}] (connect g in out [out])) {} doors)
        entrances (group-by :room doors)
        indoors (reduce (fn [g r]
                          (connect-pairs g
                                         (map :in (entrances (:id r)))
                                         (partial room/route r)))
                  passages
                  rooms)
        corners (mapcat (fn [{[l t r b] :clearance-bounds}] [[l t] [r t] [r b]
                                                             [l b]])
                  rooms)
        outside (distinct (concat
                            (map :out (filter #(= :outside (:to %)) doors))
                            (filter #(outside-clear? rooms % %) corners)))]
    {:doors doors,
     :outside (vec outside),
     :destinations (atom {}),
     :graph (connect-pairs indoors
                           outside
                           #(when (outside-clear? rooms %1 %2) [%2]))}))

(def ^:private last-prepared (atom nil))
(def ^:private route-cache-limit 128)
(def ^:private route-cache (atom {}))

(defn- prepared-for
  [rooms]
  (let [{cached-rooms :rooms, :as cached} @last-prepared]
    (if (= cached-rooms rooms)
      cached
      (let [prepared
              (mapv (fn [r]
                      (assoc (if (:obstacles r) r (room/with-furniture r))
                        :clearance-bounds (room/outset (:bounds r))))
                rooms)
            bundle {:rooms rooms,
                    :prepared prepared,
                    :network (delay (network prepared))}]
        (reset! last-prepared bundle)
        bundle))))

(defn- attach
  [graph rooms {:keys [doors outside]} point]
  (let [r (inside-room rooms point)
        transit (some (fn [{:keys [in out], :as door}]
                        (when (< (abs (- (+ (distance point in)
                                            (distance point out))
                                         1.0))
                                 epsilon)
                          door))
                      doors)]
    (cond transit (reduce #(connect %1 point %2 [%2])
                    graph
                    [(:in transit) (:out transit)])
          r (reduce (fn [g {:keys [in]}]
                      (connect g point in (room/route r point in)))
              graph
              (filter #(= (:id r) (:room %)) doors))
          :else (reduce (fn [g p]
                          (if (outside-clear? rooms point p)
                            (connect g point p [p])
                            g))
                  graph
                  outside))))

(defn- paths-to
  "Compute paths back to a destination from the fixed network."
  [graph to]
  (let [queue
          (java.util.PriorityQueue. 16 (comparator #(< (first %1) (first %2))))]
    (.add queue [0.0 to []])
    (loop [best {to 0.0}
           result {}]
      (if-let [[cost point path] (.poll queue)]
        (if (contains? result point)
          (recur best result)
          (let [best (reduce (fn [best [next length segment]]
                               (let [total (+ cost length)]
                                 (if (< total (get best next ##Inf))
                                   (do (.add queue
                                             [total next
                                              (into (conj path point)
                                                    (butlast segment))])
                                       (assoc best next total))
                                   best)))
                       best
                       (graph point))]
            (recur best (assoc result point [cost (vec (rseq path))]))))
        result))))

(defn- destination
  [net rooms to]
  (let [cache (:destinations net)]
    (or (get @cache to)
        (let [paths (paths-to (attach (:graph net) rooms net to) to)]
          (swap! cache #(assoc (if (>= (count %) 128) {} %) to paths))
          paths))))

(defn- shortest
  [net rooms from to]
  ;; Moving origins can change every second. Reuse only the fixed part
  ;; of the network and re-evaluate access from the current position.
  (let [paths (destination net rooms to)]
    (if-let [entry (get paths from)]
      (second entry)
      (let [inside? (or (inside-room rooms from)
                        (some #(room/interior? (:clearance-bounds %) from)
                              rooms))
            links (if inside?
                    (get (attach {} rooms net from) from)
                    (map (fn [p] [p (distance from p) [p]]) (:outside net)))]
        (second (reduce (fn [[best-cost :as best] [p length segment]]
                          (let [[tail-cost path] (paths p)]
                            (if (and tail-cost
                                     (< (+ length tail-cost) best-cost)
                                     (or inside? (outside-clear? rooms from p)))
                              [(+ length tail-cost) (into segment path)]
                              best)))
                  [##Inf nil]
                  links))))))

(defn- multi-route
  [{:keys [rooms]} from to]
  (let [{:keys [prepared network]} (prepared-for rooms)
        a (inside-room prepared from)
        b (inside-room prepared to)]
    (or (when (and a (= (:id a) (:id b))) (room/route a from to))
        (when (and (not a) (not b) (outside-clear? prepared from to)) [to])
        (shortest @network prepared from to))))

(defn- compute-route
  [room from to]
  (if (:rooms room)
    (multi-route room from to)
    (if (:door-width room)
      (furnished-route room from to)
      (point-route room from to))))

(defn route
  "Return waypoints to the destination when it is reachable."
  [room from to]
  (let [key [room from to]]
    (if-let [cached (find @route-cache key)]
      (val cached)
      (let [result (compute-route room from to)]
        (swap! route-cache (fn [cache]
                             (assoc (if (>= (count cache) route-cache-limit)
                                      {}
                                      cache)
                               key result)))
        result))))

(defn path-distance
  [room from to]
  (if-let [waypoints (route room from to)]
    (route-length from waypoints)
    ##Inf))

(defn approach-distance
  [from waypoints stop-distance]
  (let [destination (or (peek waypoints) from)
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
