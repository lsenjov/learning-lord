(ns learning-lord.desktop.cartography
  "The survey uses 100 drawing units per metre inside each architectural plan."
  (:require [learning-lord.desktop.camera :as camera]
            [learning-lord.desktop.heraldry :as heraldry]
            [clojure.java.io :as io]
            [learning-lord.town.interface :as town])
  (:import (java.awt BasicStroke Color Graphics2D Font RenderingHints)
           (java.awt.geom Arc2D$Double
                          Ellipse2D$Double
                          Line2D$Double
                          Rectangle2D$Double)
           (java.awt.image BufferedImage)
           (java.util Random)
           (javax.imageio ImageIO)))

(def ^:private ink (Color. 67 41 19))
(def ^:private faint (Color. 95 63 30 115))

(defn- line [^Graphics2D g x y u v] (.draw g (Line2D$Double. x y u v)))

(defn- survey-marks
  [^Graphics2D g w h]
  (.setStroke g (BasicStroke. 0.9))
  (.setColor g faint)
  (doseq [x [0 w]
          y [0 h]]
    (let [dx (if (zero? x) -1 1)
          dy (if (zero? y) -1 1)
          cx (+ x (* dx 102))
          cy (+ y (* dy 45))]
      (line g x y x (+ y (* dy 85)))
      (line g x cy cx cy)
      (line g cx cy cx (+ y (* dy -110)))
      (.draw g (Ellipse2D$Double. (- cx 3) (- cy 3) 6 6))
      (.draw g
             (Arc2D$Double. (- cx 73)
                            (- cy 73)
                            146
                            146 (if (pos? dy) 20 200)
                            140 Arc2D$Double/OPEN))))
  (doseq [y [-45 (+ h 45)]]
    (line g -35 y (+ w 35) y)
    (doseq [x [0 (/ w 2) w]] (line g (- x 4) (+ y 5) (+ x 4) (- y 5))))
  (doseq [x [-102 (+ w 102)]]
    (line g x -45 x (+ h 45))
    (doseq [y (range 0 (inc h) 20)]
      (let [tick (if (zero? (mod y 100)) 7 2)]
        (line g (- x tick) y (+ x tick) y)))))

(defn- floorboards
  [^Graphics2D g w h]
  (let [rng (Random. 47)]
    (.setStroke g (BasicStroke. 0.9))
    (doseq [y (range 0 h 20)]
      (.setColor g (Color. 255 (+ 211 (.nextInt rng 13)) 159))
      (.fillRect g 0 y w 20)
      (.setColor g (Color. 148 85 31 115))
      (line g 0 y w y)
      (doseq [x (range (.nextInt rng 245) w 245)] (line g x y x (+ y 20)))
      (.setColor g (Color. 154 82 21 50))
      (dotimes [_ 18]
        (let [x (.nextInt rng w)
              cy (+ y 2 (.nextInt rng 16))]
          (line g x cy (min w (+ x 6 (.nextInt rng 63))) cy))))))

(defn- wall
  [^Graphics2D g x y width height]
  (let [rect (Rectangle2D$Double. x y width height)
        clip (.getClip g)]
    (.setColor g (Color. 238 173 100))
    (.fill g rect)
    (.clip g rect)
    (.setColor g ink)
    (.setStroke g (BasicStroke. 1.4))
    (doseq [a (range x (+ x width height) 6)]
      (line g a y (- a height) (+ y height)))
    (.setClip g clip)
    (.setStroke g (BasicStroke. 2.7))
    (.draw g rect)
    (.setStroke g (BasicStroke. 0.9))
    (.draw g (Rectangle2D$Double. (+ x 4) (+ y 4) (- width 8) (- height 8)))))

(defn- tiles
  [file]
  (let [sheet (ImageIO/read (io/resource
                              (str "learning_lord/art/" file ".png")))]
    (vec (for [y [0 512] x [0 512 1024]] (.getSubimage sheet x y 512 512)))))

(def ^:private furniture (delay (tiles "furniture")))
(def ^:private terrain (delay (tiles "places")))

(defn- sprite
  [^Graphics2D g ^BufferedImage tile x y size]
  (.drawImage g
              tile
              (int (- x (/ size 2)))
              (int (- y (/ size 2)))
              (int size)
              (int size)
              nil))

(defn- edge
  [^Graphics2D g w y doors]
  (loop [start -28
         [[x gap] & more] (sort doors)]
    (if x
      (let [hinge (- x (/ gap 2))
            jamb (+ hinge gap)]
        (wall g start y (- hinge start) 28)
        (when (pos? y)
          (.setColor g ink)
          (.setStroke g (BasicStroke. 2))
          (.draw g (Rectangle2D$Double. hinge (- y gap) 5 gap))
          (.setStroke g (BasicStroke. 1.1))
          (.draw g
                 (Arc2D$Double. (- hinge gap)
                                (- y gap)
                                (* 2 gap)
                                (* 2 gap)
                                0
                                90
                                Arc2D$Double/OPEN))
          (line g hinge y jamb y)
          (line g hinge (+ y 28) jamb (+ y 28)))
        (recur jamb more))
      (wall g start y (- (+ w 28) start) 28))))

(defn- wardrobe
  [^Graphics2D g x y]
  (.setColor g (Color. 188 117 58))
  (.fillRect g (- x 50) (- y 100) 100 200)
  (.setColor g ink)
  (.setStroke g (BasicStroke. 3))
  (.drawRect g (- x 50) (- y 100) 100 200)
  (doseq [dy [-92 4]]
    (.drawRect g (- x 42) (+ y dy) 84 88)
    (.fillOval g (+ x 23) (+ y dy 38) 9 9)))

(defn- architecture
  [^Graphics2D g {:keys [bounds doors fixtures]} marks?]
  (let [[l t r b] bounds
        w (int (* 100 (- r l)))
        h (int (* 100 (- b t)))
        gaps (fn [edge-y]
               (for [{[x y] :at, :keys [width]} doors
                     :when (== y edge-y)]
                 [(* 100 (- x l)) (* 100 width)]))
        table-x (some #(when (= :table (:kind %)) (first (:position %)))
                      fixtures)]
    (when marks? (survey-marks g w h))
    (floorboards g w h)
    (edge g w -28 (gaps t))
    (edge g w h (gaps b))
    (wall g -28 0 28 h)
    (wall g w 0 28 h)
    (doseq [{[x y] :position, :keys [kind]} fixtures
            :let [[index size] (case kind
                                 :bed [0 250]
                                 :loom [1 250]
                                 :chest [2 160]
                                 :table [3 250]
                                 :chair [(if (and table-x (< x table-x)) 4 5)
                                         200]
                                 nil)]
            :let [px (* 100 (- x l))
                  py (* 100 (- y t))]]
      (if (= :wardrobe kind)
        (wardrobe g px py)
        (when index (sprite g (@furniture index) px py size))))))

(def ^:private parchment
  (delay (let [rng (Random. 16)
               tile (BufferedImage. 200 200 BufferedImage/TYPE_INT_RGB)]
           (dotimes [x 200]
             (dotimes [y 200]
               (let [v (.nextInt rng 10)]
                 (.setRGB tile
                          x
                          y
                          (.getRGB (Color. (+ 246 v) (+ 233 v) (+ 199 v)))))))
           (java.awt.TexturePaint. tile (java.awt.Rectangle. 200 200)))))

(defn- field
  [^Graphics2D g x y scale crop]
  (let [s (* 8 scale)
        l (- x (/ s 2))
        t (- y (/ s 2))
        rect (Rectangle2D$Double. l t s s)]
    (.setColor g
               (Color. (case crop
                         :potatoes 0xDDA961
                         :wheat 0xC99032
                         :onions 0xB8BF73
                         :flax 0x9BAFAC
                         0xE7C58B)))
    (.fill g rect)
    (.setColor g faint)
    (.setStroke g (BasicStroke. (float (min 2 (* 0.12 scale)))))
    (doseq [a (range 0.5 8 1)]
      (line g (+ l (* a scale)) t (+ l (* a scale)) (+ t s)))
    (.draw g rect)))

(defn- registration
  [^Graphics2D g project [width height] scale]
  (.setColor g faint)
  (.setStroke g (BasicStroke. 0.85))
  (let [spacing (* 48 (Math/ceil (/ 1.0 scale)))]
    (doseq [x (range 24 width spacing)
            y (range 24 height spacing)
            :let [[px py] (project [x y])]]
      (line g (- px 6) py (+ px 6) py)
      (line g px (- py 6) px (+ py 6))
      (.draw g (Ellipse2D$Double. (- px 1.8) (- py 1.8) 3.6 3.6)))))

(defn- compass
  [^Graphics2D g]
  (let [^Graphics2D c (.create g)]
    (try
      (.translate c 64 64)
      (.setStroke c (BasicStroke. 0.85))
      (.setColor c faint)
      (.draw c (Ellipse2D$Double. -42 -42 84 84))
      (dotimes [i 8]
        (let [r (if (even? i) 49 28)]
          (.setColor c (Color. 203 154 85))
          (.fillPolygon c (int-array [0 5 0]) (int-array [0 -5 (- r)]) 3)
          (.setColor c ink)
          (.drawPolygon c (int-array [0 5 0 -5]) (int-array [0 -5 (- r) -5]) 4)
          (.rotate c (/ Math/PI 4))))
      (.fill c (Ellipse2D$Double. -3 -3 6 6))
      (finally (.dispose c)))))

(defn- woodland
  [^Graphics2D g x y size]
  (let [patch (java.awt.geom.Area.)
        trees [[-1.85 0.27] [-1.35 -0.41] [-1.1 0.51] [-0.6 -0.77] [-0.38 0.2]
               [0.26 -0.62] [0.48 0.48] [1 -0.24] [1.27 0.51] [1.8 0.02]]]
    (doseq [[dx dy] trees]
      (.add patch
            (java.awt.geom.Area. (Ellipse2D$Double. (+ x (* size (- dx 0.79)))
                                                    (+ y (* size (- dy 0.79)))
                                                    (* size 1.58)
                                                    (* size 1.58)))))
    (.setColor g (Color. 153 158 66 59))
    (.fill g patch)
    (.setColor g (Color. 128 113 49 120))
    (.setStroke g (BasicStroke. 0.8))
    (.draw g patch)
    (doseq [[dx dy] trees]
      (sprite g (@terrain 0) (+ x (* size dx)) (+ y (* size dy)) size))))

(defn- bounded-woodland
  [^Graphics2D g [l t r b] project scale]
  (let [[x y] (project [l t])
        width (* scale (- r l))
        height (* scale (- b t))
        area (Rectangle2D$Double. x y width height)
        size (min (* scale 3) (* height 0.52))]
    (.setColor g (Color. 153 158 66 59))
    (.fill g area)
    (.setColor g (Color. 128 113 49 120))
    (.setStroke g (BasicStroke. 0.8))
    (.draw g area)
    (doseq [row [0.32 0.68]
            column [0.1 0.3 0.5 0.7 0.9]]
      (sprite g
              (@terrain 0)
              (+ x (* width column))
              (+ y (* height row))
              size))))

(defn- landmark
  [^Graphics2D g {:keys [kind position crop has-water? bounds]} project scale]
  (let [[x y] (project position)
        size (max 40 (* 3 scale))]
    (case kind
      :home (sprite g (@terrain 5) x y (max 44 (* scale 8)))
      :field (field g x y scale crop)
      :market-square
        (let [r (max 3 (int (* scale 4)))]
          (.setColor g (Color. 196 176 142))
          (.fillRect g (int (- x r)) (int (- y r)) (* 2 r) (* 2 r))
          (.setColor g ink)
          (.drawRect g (int (- x r)) (int (- y r)) (* 2 r) (* 2 r)))
      :forest (if bounds
                (bounded-woodland g bounds project scale)
                (woodland g x y size))
      :tree (sprite g (@terrain 0) x y size)
      :well (sprite g (@terrain (if has-water? 1 2)) x y size)
      :rock (sprite g (@terrain 3) x y size)
      :sawbench (sprite g (@terrain 4) x y size)
      (:kiln :oven) (do (.setColor g (Color. 133 77 48))
                        (.fillRect g
                                   (int (- x (* size 0.55)))
                                   (int (- y (* size 0.4)))
                                   (int (* size 1.1))
                                   (int (* size 0.8)))
                        (.setColor g (Color. 74 45 34))
                        (.drawOval g
                                   (int (- x (* size 0.25)))
                                   (int (- y (* size 0.2)))
                                   (int (* size 0.5))
                                   (int (* size 0.5))))
      :clay-deposit (do (.setColor g (Color. 151 99 73))
                        (.fillOval g
                                   (int (- x (* size 0.8)))
                                   (int (- y (* size 0.35)))
                                   (int (* size 1.6))
                                   (int (* size 0.7)))
                        (.setColor g (Color. 104 67 52))
                        (.drawOval g
                                   (int (- x (* size 0.8)))
                                   (int (- y (* size 0.35)))
                                   (int (* size 1.6))
                                   (int (* size 0.7))))
      :fishing-spot (do
                      (.setColor g (Color. 63 132 164))
                      (.setStroke g (BasicStroke. 1.5))
                      (.drawOval g (int (- x 5)) (int (- y 5)) 10 10)
                      (.drawLine g (int (- x 3)) (int y) (int (+ x 3)) (int y)))
      (:mine :quarry)
        (do (.setColor
              g
              (if (= kind :mine) (Color. 92 86 79) (Color. 151 139 119)))
            (.fillPolygon
              g
              (int-array [(int (- x size)) (int (- x (* size 0.4)))
                          (int (+ x (* size 0.2))) (int (+ x size))
                          (int (+ x (* size 0.45))) (int (- x (* size 0.35)))])
              (int-array [(int (+ y (* size 0.3))) (int (- y size))
                          (int (+ y (* size 0.1))) (int (- y (* size 0.35)))
                          (int (+ y size)) (int (+ y (* size 0.5)))])
              6)
            (.setColor g ink)
            (.drawPolygon
              g
              (int-array [(int (- x size)) (int (- x (* size 0.4)))
                          (int (+ x (* size 0.2))) (int (+ x size))
                          (int (+ x (* size 0.45))) (int (- x (* size 0.35)))])
              (int-array [(int (+ y (* size 0.3))) (int (- y size))
                          (int (+ y (* size 0.1))) (int (- y (* size 0.35)))
                          (int (+ y size)) (int (+ y (* size 0.5)))])
              6))
      (when (town/stations kind)
        (.setColor g (Color. 168 125 78))
        (let [r (max 3 (int (* 0.75 scale)))]
          (.fillRect g (int (- x r)) (int (- y r)) (* 2 r) (* 2 r))
          (.setColor g ink)
          (.drawRect g (int (- x r)) (int (- y r)) (* 2 r) (* 2 r))
          (.drawLine g
                     (int (- x r))
                     (int (- y r))
                     (int (+ x r))
                     (int (+ y r))))))
    (when (and (>= scale 1)
               (or (and (>= scale 6) (town/stations kind))
                   (#{:market-square :forest :well :sawbench :kiln :clay-deposit
                      :fishing-spot :mine :quarry}
                    kind)))
      (let [label (case kind
                    :market-square "Market square"
                    :forest "Woodland"
                    :well (if has-water? "Well" "Dry well")
                    :sawbench "Sawbench"
                    :kiln "Kiln"
                    :clay-deposit "Clay"
                    :fishing-spot "Fishing spot"
                    :mine "Mine"
                    :quarry "Quarry"
                    (town/label kind))]
        (.setFont g (Font. Font/SERIF Font/ITALIC 16))
        (.setColor g ink)
        (.drawString
          g
          ^String label
          (float (- x (/ (.stringWidth (.getFontMetrics g) label) 2)))
          (float (if (and (= :forest kind) bounds)
                   (+ (second (project [(first position) (nth bounds 3)])) 15)
                   (+ y 15 (* size (if (= :forest kind) 1.08 0.45))))))))))

(defn rooms [home] (or (:rooms home) [home]))

(defn house-marker
  [project scale {:keys [bounds]}]
  (let [[l t r b] bounds
        [x y] (project [(/ (+ l r) 2) (/ (+ t b) 2)])
        w (* scale (- r l))
        h (* scale (- b t))]
    [x y w h (+ y (/ h 2) 13)]))

(defn- draw-home
  [^Graphics2D g project scale local? home arms]
  (doseq [{[l t r b] :bounds, :as room} (rooms home)
          :let [[x y] (project [l t])]
          :when (.hitClip g
                          (int (- x 150))
                          (int (- y 150))
                          (int (+ 300 (* scale (- r l))))
                          (int (+ 300 (* scale (- b t)))))]
    (if local?
      (let [^Graphics2D plan (.create g)]
        (try (.translate plan (double x) (double y))
             (.scale plan (/ scale 100.0) (/ scale 100.0))
             (architecture plan room (>= scale 24))
             (finally (.dispose plan))))
      (let [[cx cy w h] (house-marker project scale room)]
        ;; A solid backing joins the irregular ink edges at shared walls.
        (.setColor g (Color. 185 104 62))
        (.fill g (Rectangle2D$Double. x y w h))
        (.drawImage g
                    ^BufferedImage (@terrain 5)
                    (int (- cx (/ w 2)))
                    (int (- cy (/ h 2)))
                    (int (+ cx (/ w 2)))
                    (int (+ cy (/ h 2)))
                    78
                    106 430
                    395 nil))))
  (when-not local?
    (let [[x _ _ _ shield-y] (house-marker project scale home)]
      (heraldry/shield g (arms (:owner home)) x shield-y 22))))

(defn landscape
  [db]
  (let [homes (town/room-layouts db)
        modelled (set (map :home homes))
        people (town/peasants db)
        owners (into {} (map (juxt :home :household)) people)
        ids (distinct (concat (map :owner homes) (keep :household people)))]
    {:dimensions (town/dimensions db),
     :homes homes,
     :arms (heraldry/arms ids),
     :places (mapv (fn [{:keys [id kind], :as place}]
                     (cond-> (select-keys place
                                          [:kind :position :crop :has-water?
                                           :bounds])
                       (= kind :home) (assoc :owner (owners id))))
               (remove #(modelled (:id %)) (town/places db)))}))

(defn view
  [camera dimensions size]
  (let [scale (camera/scale camera dimensions size)]
    {:project #(camera/project camera dimensions size %),
     :scale scale,
     :local? (>= scale 10),
     :size size}))

(defn draw
  [^Graphics2D g {:keys [homes places arms dimensions]}
   {:keys [project scale local? size]}]
  (let [[w h] size]
    (.setRenderingHint g
                       RenderingHints/KEY_ANTIALIASING
                       RenderingHints/VALUE_ANTIALIAS_ON)
    (.setRenderingHint g
                       RenderingHints/KEY_INTERPOLATION
                       RenderingHints/VALUE_INTERPOLATION_BILINEAR)
    (.setPaint g @parchment)
    (.fillRect g 0 0 w h)
    (when-not local? (registration g project dimensions scale))
    (when-let [spots (seq (filter #(= :fishing-spot (:kind %)) places))]
      (let [points (mapv (comp project :position)
                     (sort-by (comp second :position) spots))]
        (.setStroke g
                    (BasicStroke. (float (max 4 (* scale 1.8)))
                                  BasicStroke/CAP_ROUND
                                  BasicStroke/JOIN_ROUND))
        (.setColor g (Color. 113 168 190 180))
        (doseq [[[x y] [u v]] (partition 2 1 points)] (line g x y u v))))
    (doseq [{:keys [owner position], :as place} places]
      (landmark g place project scale)
      (when (and owner (not local?))
        (let [[x y] (project position)]
          (heraldry/shield g (arms owner) x (+ y (max 22 (* scale 4)) 13) 22))))
    (doseq [home homes] (draw-home g project scale local? home arms))
    (when (and (not local?) (> w 380) (> h 300)) (compass g))))

(defn background
  [cache db camera [w h :as size]]
  (let [scene (landscape db)
        key [scene camera size]]
    (when-not (= key (:key @cache))
      (let [image (BufferedImage. w h BufferedImage/TYPE_INT_RGB)
            g (.createGraphics image)
            viewport (view camera (:dimensions scene) size)]
        (try (draw g scene viewport) (finally (.dispose g)))
        (vreset! cache {:key key, :image image, :scene scene, :view viewport})))
    @cache))

(defn- preview-addition
  [home {:keys [parent door], :as shell}]
  (let [passage {:at door, :width 1.0}
        existing (mapv #(if (= parent (:id %)) (update % :doors conj passage) %)
                   (rooms home))]
    (assoc home :rooms (conj existing (assoc shell :doors [passage])))))

(defn home-preview
  ([g home width height] (home-preview g home width height nil))
  ([^Graphics2D g home width height {:keys [shell kind position], :as site}]
   (let [home (cond-> home shell (preview-addition shell))
         bounds (map :bounds (rooms home))
         [l t r b] (mapv (fn [f i] (apply f (map #(nth % i) bounds)))
                     [min min max max]
                     (range 4))
         scale (min (/ width (+ 2 (- r l))) (/ height (+ 2 (- b t))))
         project (fn [[x y]] [(+ (/ width 2) (* scale (- x (/ (+ l r) 2))))
                              (+ (/ height 2) (* scale (- y (/ (+ t b) 2))))])]
     (draw g
           {:homes [home]}
           {:project project, :scale scale, :local? true, :size [width height]})
     (when site
       (let [[x y u v] (or (:bounds site)
                           (:bounds shell)
                           (town/furniture-bounds kind position))
             [px py] (project [x y])
             area
               (Rectangle2D$Double. px py (* scale (- u x)) (* scale (- v y)))]
         (.setColor g (Color. 28 122 92 100))
         (.fill g area)
         (.setColor g (Color. 14 86 64))
         (.setStroke g (BasicStroke. 2.0))
         (.draw g area)
         (when-let [door (:door shell)]
           (let [[dx dy] (project door)]
             (.fill g (Ellipse2D$Double. (- dx 4) (- dy 4) 8 8)))))))))
