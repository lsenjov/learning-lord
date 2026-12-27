(ns learning-lord.town.room)

(def cell 0.5)
(def clearance 0.5)
(def door-width 1.0)

(defn furniture-bounds
  [kind [x y]]
  (case kind
    :bed [(- x 0.5) (- y 1.0) (+ x 0.5) (+ y 1.0)]
    :chest [(- x 0.5) (- y 0.5) (+ x 0.5) y]
    :table [(- x 1.0) (- y 0.5) (+ x 1.0) (+ y 0.5)]
    :chair [(- x 0.5) (- y 0.5) (+ x 0.5) (+ y 0.5)]
    :wardrobe [(- x 0.5) (- y 1.0) (+ x 0.5) (+ y 1.0)]
    :loom [(- x 1.0) (- y 0.5) (+ x 1.0) (+ y 0.5)]
    nil))

(defn- expand
  [[left top right bottom] margin]
  [(- left margin) (- top margin) (+ right margin) (+ bottom margin)])

(defn inset [bounds] (expand bounds (- clearance)))
(defn outset [bounds] (expand bounds clearance))

(defn- contains-point?
  [[left top right bottom] [x y]]
  (and (<= left x right) (<= top y bottom)))

(defn interior?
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

(defn interior-interval
  [[left top right bottom] [x y] [other-x other-y]]
  (when-not (or (and (<= x left) (<= other-x left))
                (and (>= x right) (>= other-x right))
                (and (<= y top) (<= other-y top))
                (and (>= y bottom) (>= other-y bottom)))
    (when-let [[enter-x exit-x] (open-interval left right x other-x)]
      (when-let [[enter-y exit-y] (open-interval top bottom y other-y)]
        (let [enter (max enter-x enter-y)
              exit (min exit-x exit-y)]
          (when (< (max 0 enter) (min 1 exit)) [enter exit]))))))

(defn crosses-interior? [bounds a b] (boolean (interior-interval bounds a b)))

(defn- overlap?
  [[left top right bottom] [other-left other-top other-right other-bottom]]
  (and (< (max left other-left) (min right other-right))
       (< (max top other-top) (min bottom other-bottom))))

(defn inner-door [{[x y] :door}] [x (- y clearance)])

(defn outer-door [{[x y] :door}] [x (+ y clearance)])

(defn doorway?
  [{:keys [door], width :door-width} [x y]]
  (let [[door-x door-y] door]
    (and (>= width door-width)
         (<= (abs (- x door-x)) (/ (- width door-width) 2.0))
         (<= (- door-y clearance) y (+ door-y clearance)))))

(defn walkable?
  [{:keys [bounds obstacles]} point]
  (and (contains-point? (inset bounds) point)
       (not-any? #(interior? % point) obstacles)))

(defn- straight?
  [{:keys [obstacles], :as room} from to]
  (and (walkable? room from)
       (walkable? room to)
       (not-any? #(crosses-interior? % from to) obstacles)))

(defn with-furniture
  [{:keys [fixtures], :as room}]
  (assoc room :obstacles (mapv (comp outset :bounds) fixtures)))

(defn- adjacent
  [[x y]]
  [[(- x cell) y] [(+ x cell) y] [x (- y cell)] [x (+ y cell)]])

(defn- grid-coordinates
  [origin coordinate]
  (let [offset (/ (- coordinate origin) cell)
        lower (+ origin (* cell (Math/floor offset)))]
    (if (== lower coordinate) [lower] [lower (+ lower cell)])))

(defn- nearby-nodes
  [{[left top] :bounds} [x y]]
  (for [nx (grid-coordinates left x) ny (grid-coordinates top y)] [nx ny]))

(defn- horizontal-distance
  [[x y] [other-x other-y]]
  (+ (abs (- x other-x)) (abs (- y other-y))))

(defn- search
  [room starts goals]
  (let [heuristic (fn [node]
                    (reduce min (map #(horizontal-distance node %) goals)))
        initial (map (fn [node] [(heuristic node) 0.0 node]) starts)]
    (when (and (seq starts) (seq goals))
      (loop [pending (into (sorted-set) initial)
             previous (zipmap starts (repeat nil))
             best (zipmap starts (repeat 0.0))]
        (when-let [[_ negative-cost node :as entry] (first pending)]
          (let [cost (- negative-cost)]
            (cond
              (goals node)
                (loop [node node
                       path ()]
                  (if node (recur (previous node) (conj path node)) (vec path)))
              (> cost (best node)) (recur (disj pending entry) previous best)
              :else (let [cost (+ cost cell)
                          next-nodes (filter #(and (< cost (get best % ##Inf))
                                                   (straight? room node %))
                                       (adjacent node))]
                      (recur
                        (into (disj pending entry)
                              (map (fn [next-node] [(+ cost
                                                       (heuristic next-node))
                                                    (- cost) next-node]))
                              next-nodes)
                        (reduce #(assoc %1 %2 node) previous next-nodes)
                        (reduce #(assoc %1 %2 cost) best next-nodes))))))))))

(defn route
  "Find a clear route between two points inside the room."
  [room from to]
  (let [[x y] from
        [tx ty] to
        span [(min x tx) (min y ty) (max x tx) (max y ty)]]
    (if (and (straight? room from to)
             (not-any? #(overlap? % span) (:obstacles room)))
      [to]
      (let [starts (filter #(straight? room from %) (nearby-nodes room from))
            goals
              (into #{} (filter #(straight? room to %)) (nearby-nodes room to))]
        (when-let [path (search room starts goals)]
          (if (zero? (horizontal-distance (peek path) to))
            (conj (pop path) to)
            (conj path to)))))))

(defn- seats
  [[x y]]
  (concat [[[(- x 1.5) y] [(- x 2.5) y]] [[(+ x 1.5) y] [(+ x 2.5) y]]]
          (for [dx [-0.5 0.5]
                dy [-1.0 1.0]]
            [[(+ x dx) (+ y dy)] [(+ x dx) (+ y (* 2 dy))]])))

(defn- usable?
  [owner fixture]
  (or (nil? (:owner fixture)) (= owner (:owner fixture))))

(defn- tables
  [room owner]
  (filter #(and (= :table (:kind %)) (usable? owner %)) (:fixtures room)))

(defn access-points
  "Return the grid points where a citizen can stand to use a fixture."
  [room {:keys [kind bounds position]}]
  (let [[left top right bottom] bounds
        points
          (case kind
            :bed (for [x [(- left clearance) (+ right clearance)]
                       y (range (+ top clearance)
                                (+ (- bottom clearance) cell)
                                cell)]
                   [x y])
            :chest [[(/ (+ left right) 2.0) (+ bottom clearance)]]
            :chair (or (seq (for [table (:fixtures room)
                                  :when (= :table (:kind table))
                                  [seat access] (seats (:position table))
                                  :when (= seat position)]
                              access))
                       (let [[x y] position]
                         [[(dec x) y] [(inc x) y] [x (dec y)] [x (inc y)]]))
            :table (concat (for [x (range (+ left clearance) right cell)]
                             [x (- top clearance)])
                           (for [x (range (+ left clearance) right cell)]
                             [x (+ bottom clearance)])
                           (for [y (range (+ top clearance) bottom cell)]
                             [(- left clearance) y])
                           (for [y (range (+ top clearance) bottom cell)]
                             [(+ right clearance) y]))
            :wardrobe
              (for [y (range (+ top clearance) (- bottom clearance) cell)]
                [(+ right clearance) y])
            :loom (for [x (range (+ left clearance) (- right clearance) cell)]
                    [x (+ bottom clearance)]))]
    (filter #(walkable? room %) points)))

(defn- fits?
  [{[left top right bottom] :bounds, :keys [fixtures]} [x y] candidate]
  (let [[x1 y1 x2 y2] (:bounds candidate)]
    (and (every? #(== (Math/floor %) %)
                 [(/ (- x left) cell) (/ (- y top) cell)])
         (<= left x1 x2 right)
         (<= top y1 y2 bottom)
         (not-any? #(overlap? (:bounds %) (:bounds candidate)) fixtures))))

(defn- accessible-furniture?
  [{:keys [fixtures], :as room}]
  (let [entry (inner-door room)]
    (and (>= (:door-width room) door-width)
         (walkable? room entry)
         (every? (fn [{[x y] :at}]
                   (or (= [x y] (:door room))
                       (route room entry [x (+ y clearance)])))
                 (:doors room))
         (every? #(some (partial route room entry) (access-points room %))
                 fixtures))))

(defn- positioned-fixture
  [kind position]
  {:kind kind, :position position, :bounds (furniture-bounds kind position)})

(defn with-object
  [room kind position]
  (with-furniture
    (update room :fixtures conj (positioned-fixture kind position))))

(defn fits-object?
  [room kind position]
  (let [fixture (positioned-fixture kind position)]
    (and (:bounds fixture)
         (fits? room position fixture)
         (or (not= kind :chair)
             (some #(some #{position} (map first (seats (:position %))))
                   (tables room (:owner room))))
         (accessible-furniture? (with-object room kind position)))))

(defn- table-site?
  [room position]
  (when (fits-object? room :table position)
    (let [layout (with-object room :table position)
          spots (map first (seats position))]
      (some (fn [seat]
              (when (fits-object? layout :chair seat)
                (let [with-chair (with-object layout :chair seat)]
                  (some #(fits-object? with-chair :chair %) spots))))
            spots))))

(defn- find-site
  [{[left top right bottom] :bounds, :as room} kind]
  (when (accessible-furniture? room)
    (let [candidates (if (= kind :chair)
                       (for [table (tables room (:owner room))
                             [seat _] (seats (:position table))]
                         seat)
                       (for [y (range (+ top cell) bottom cell)
                             x (range (+ left cell) right cell)]
                         [x y]))]
      (first (filter #(if (= kind :table)
                        (table-site? room %)
                        (fits-object? room kind %))
               candidates)))))

(def ^:private last-sites (atom {}))

(defn object-site
  [room kind]
  ;; Repeated decisions while saving or fetching planks see the same
  ;; layout.
  (let [k [(:id room) kind]
        [previous site] (get @last-sites k)]
    (if (= room previous)
      site
      (let [site (find-site room kind)]
        (swap! last-sites assoc k [room site])
        site))))

(defn with-bed [room position] (with-object room :bed position))
(defn bed-fits? [room position] (fits-object? room :bed position))
(defn bed-site [room] (object-site room :bed))

(defn dining-options
  [room household-id reachable?]
  (let [chairs (into {}
                     (for [f (:fixtures room)
                           :when (and (= :chair (:kind f))
                                      (usable? household-id f))]
                       [(:position f) (:id f)]))
        places (fn [table]
                 (let [seated
                         (for [[seat access] (seats (:position table))
                               :let [chair (chairs seat)]
                               :when (and chair (reachable? access))]
                           {:position access, :table (:id table), :chair chair})
                       standing (for [point (access-points room table)
                                      :when (reachable? point)]
                                  {:position point, :table (:id table)})]
                   (vec (concat seated standing))))]
    (remove empty? (map places (tables room household-id)))))

(defn dining-spots
  [room household-id n]
  (let [options
          (dining-options room household-id #(route room (inner-door room) %))]
    (vec (take n (first (sort-by #(- (count (keep :chair %))) options))))))

(defn- floor-points
  [{[left top right bottom] :bounds, :as room} position]
  (->> (for [x (range (+ left cell) right cell)
             y (range (+ top cell) bottom cell)
             :let [point [x y]]
             :when (walkable? room point)]
         point)
       (sort-by #(horizontal-distance position %))))

(defn nearest-walkable [room position] (first (floor-points room position)))

(defn exterior-position
  [{:keys [bounds]} [x y :as position]]
  (let [[left top right bottom] (outset bounds)]
    (min-key (partial horizontal-distance position)
             [left y]
             [right y]
             [x top]
             [x bottom])))

(defn work-position
  [room position]
  (let [entry (inner-door room)]
    (if (route room entry position)
      position
      (first (filter (partial route room entry)
               (floor-points room position))))))
