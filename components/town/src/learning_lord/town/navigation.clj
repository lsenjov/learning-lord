(ns learning-lord.town.navigation
  (:require [learning-lord.town.room :as room]))

(defn distance
  [[x y] [other-x other-y]]
  (Math/hypot (- other-x x) (- other-y y)))

(def ^:private epsilon 1e-8)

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
    (multi-direct? rooms from to)
    (if bounds
      (let [from-inside? (room/interior? bounds from)
            to-inside? (room/interior? bounds to)]
        (cond (and from-inside? to-inside?) true
              from-inside? (through-door? door door-width from to)
              to-inside? (through-door? door door-width to from)
              :else (not (room/crosses-interior? bounds from to))))
      true)))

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
  (not-any? #(room/crosses-interior? (room/outset (:bounds %)) a b) rooms))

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
                (not-any? #(room/interior? (room/outset (:bounds %)) out) rooms)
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
        corners (mapcat (fn [{:keys [bounds]}]
                          (let [[l t r b] (room/outset bounds)]
                            [[l t] [r t] [r b] [l b]]))
                  rooms)
        outside (distinct (concat
                            (map :out (filter #(= :outside (:to %)) doors))
                            (filter #(outside-clear? rooms % %) corners)))]
    {:doors doors,
     :outside outside,
     :graph (connect-pairs indoors
                           outside
                           #(when (outside-clear? rooms %1 %2) [%2]))}))

(def ^:private last-network (atom nil))
(def ^:private route-cache-limit 128)
(def ^:private route-cache (atom {}))

(defn- network-for
  [rooms]
  (let [[old graph] @last-network]
    (if (= old rooms)
      graph
      (let [graph (network rooms)]
        (reset! last-network [rooms graph])
        graph))))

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

(defn- shortest
  [graph from to]
  (loop [pending {from [0.0 []]}
         seen #{}]
    (when (seq pending)
      (let [[point [distance path]] (apply min-key (comp first val) pending)]
        (if (= point to)
          path
          (recur (reduce (fn [costs [next length segment]]
                           (let [total (+ distance length)]
                             (if (or (seen next)
                                     (>= total
                                         (first (get costs next [##Inf]))))
                               costs
                               (assoc costs next [total (into path segment)]))))
                   (dissoc pending point)
                   (graph point))
                 (conj seen point)))))))

(defn- multi-route
  [{:keys [rooms]} from to]
  (let [rooms (mapv #(if (:obstacles %) % (room/with-furniture %)) rooms)
        a (inside-room rooms from)
        b (inside-room rooms to)]
    (or (when (and a (= (:id a) (:id b))) (room/route a from to))
        (when (and (not a) (not b) (outside-clear? rooms from to)) [to])
        (let [net (network-for rooms)]
          (-> (:graph net)
              (attach rooms net from)
              (attach rooms net to)
              (shortest from to))))))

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

(defn- revision
  [room]
  ;; A tentative snapshot can evict the geometry cache during a walk.
  (if room
    (or (::revision (meta room))
        (binding [*print-level* nil
                  *print-length* nil
                  *print-meta* false
                  *print-readably* true]
          (java.util.UUID/nameUUIDFromBytes
            (.getBytes (pr-str room) java.nio.charset.StandardCharsets/UTF_8))))
    :outside))

(defn with-revision [room] (vary-meta room assoc ::revision (revision room)))

(defn walking-route
  [room {position :citizen/position, saved :citizen/route} destination]
  (if (and (= position (:from saved))
           (= destination (peek (:waypoints saved)))
           (= (revision room) (:revision saved)))
    (:waypoints saved)
    (route room position destination)))

(defn walk-step
  "Return the new position and the remaining waypoints."
  [from waypoints travel]
  (loop [[x y :as from] from
         points waypoints
         travel travel]
    (if (or (empty? points) (not (pos? travel)))
      [from points]
      (let [[tx ty :as to] (first points)
            length (distance from to)]
        (if (>= (+ travel 1e-9) length)
          (recur to (subvec points 1) (- travel length))
          (let [fraction (/ travel length)]
            [[(+ x (* fraction (- tx x))) (+ y (* fraction (- ty y)))]
             points]))))))

(defn walk [from waypoints travel] (first (walk-step from waypoints travel)))

(defn movement-tx
  [citizen room position remaining attributes]
  (let [id (:db/id citizen)
        saved
          (when (seq remaining)
            {:from position, :waypoints remaining, :revision (revision room)})]
    (cond-> [(cond-> (assoc attributes
                       :db/id id
                       :citizen/position position)
               saved (assoc :citizen/route saved))]
      (and (not saved) (:citizen/route citizen)) (conj [:db/retract id
                                                        :citizen/route]))))
