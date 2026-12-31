(ns learning-lord.desktop.atlas
  (:require [clojure.string :as str]
            [learning-lord.desktop.camera :as camera]
            [learning-lord.desktop.cartography :as cart]
            [learning-lord.desktop.pieces :as pieces]
            [learning-lord.town.interface :as town])
  (:import (java.awt BasicStroke Color Dimension Graphics2D RenderingHints)
           (java.awt.geom Rectangle2D$Double)
           (java.awt.event MouseAdapter)
           (javax.swing JPanel)))

(defn- house-zones
  [{:keys [project scale local?]} homes]
  (vec (for [home homes
             room (cart/rooms home)
             :let [[x y w h] (cart/house-marker project scale room)
                   width (max w 22)
                   base? (and (not local?) (= (:home room) (:id room)))]]
         {:household (:owner home),
          :box (Rectangle2D$Double. (- x (/ width 2))
                                    (- y (/ h 2))
                                    width
                                    (if base? (+ h 25) h))})))

(defn- placements
  [x y step]
  (cons [x y]
        (for [n (iterate inc 1)
              i (range (* 6 n))
              :let [a (* Math/PI (/ i (* 3.0 n)))]]
          [(+ x (* n step (Math/cos a))) (+ y (* n step (Math/sin a)))])))

(defn- wagon-zone
  [{:keys [project size caravan-position]}]
  (when caravan-position
    (let [[x y] (project caravan-position)
          [w h] size
          cx (if (< (+ x 72) w) (+ x 45) (- x 45))
          cy (if (< y 44) (+ y 22) (- y 22))]
      (when (and (<= 0 x w) (<= 0 y h))
        {:wagon? true,
         :center [cx cy],
         :box (Rectangle2D$Double. (- cx 25) (- cy 20) 50 40)}))))

(defn- draw-wagon
  [^Graphics2D g [x y]]
  (let [^Graphics2D g (.create g)
        ink (Color. 0x462C19)]
    (try (.translate g (double x) (double y))
         (.setStroke g (BasicStroke. 1.6))
         (.setColor g (Color. 0xFFF0BF))
         (.fillRoundRect g -20 -16 35 23 17 17)
         (.setColor g ink)
         (.drawRoundRect g -20 -16 35 23 17 17)
         (.setColor g (Color. 0xA77A47))
         (doseq [u [-13 -3]] (.drawArc g u -16 13 30 86 95))
         (.setColor g ink)
         (.fillRoundRect g 4 -12 10 21 10 15)
         (.drawLine g 11 6 23 3)
         (.setColor g (Color. 0xB9562B))
         (.fillRect g -20 0 36 8)
         (.setColor g ink)
         (.drawRect g -20 0 36 8)
         (.drawLine g -20 4 16 4)
         (doseq [u [-12 9]]
           (.setColor g (Color. 0xE4B361))
           (.fillOval g (- u 6) 4 12 12)
           (.setColor g ink)
           (.drawOval g (- u 6) 4 12 12)
           (.drawLine g u 4 u 16)
           (.drawLine g (- u 5) 13 (+ u 5) 7)
           (.drawLine g (- u 5) 7 (+ u 5) 13))
         (finally (.dispose g)))))

(defn- crowded-position
  [x y ^Rectangle2D$Double resident ^Rectangle2D$Double wagon width]
  ;; In a full viewport figures may share space, but never with the wagon.
  (if (and wagon (.intersects wagon resident))
    (let [gap (inc (/ (.getWidth resident) 2))]
      [(if (< (.getCenterX wagon) (/ width 2))
         (+ (.getMaxX wagon) gap)
         (- (.getMinX wagon) gap)) y])
    [x y]))

(defn layout
  [{:keys [project scale local? size], :as view} homes citizens]
  (let [wagon (wagon-zone view)
        houses (cond-> (house-zones view homes) wagon (conj wagon))
        diameter (if local? (max 42 (* scale 1.9)) 32)
        w (if local? (* diameter 0.74) diameter)
        h diameter
        [width height] size]
    (reduce
      (fn [zones {:keys [position], :as citizen}]
        (let [[x y] (project position)
              y (if local? (- y (* 0.395 diameter)) y)
              box (fn [x y]
                    (Rectangle2D$Double. (- x (/ w 2)) (- y (/ h 2)) w h))
              occupied? (fn [rect]
                          (some #(and (or (:name %) (:wagon? %) (not local?))
                                      (.intersects ^Rectangle2D$Double (:box %)
                                                   ^Rectangle2D$Double rect))
                                zones))]
          (if (not (.intersects ^Rectangle2D$Double (box x y)
                                0.0
                                0.0
                                (double width)
                                (double height)))
            zones
            (let [[cx cy]
                    (or (first (for [[u v] (take
                                             (+ 24 (* 12 (count zones)))
                                             (placements x y (inc diameter)))
                                     :when (and (<= 0 u width)
                                                (<= 0 v height)
                                                (not (occupied? (box u v))))]
                                 [u v]))
                        (crowded-position x y (box x y) (:box wagon) width))]
              (conj zones
                    (assoc citizen
                      :center [cx cy]
                      :box (box cx cy)
                      :size diameter))))))
      houses
      citizens)))

(defn hit
  [zones [x y]]
  (some #(when (and
                 (not (:wagon? %))
                 (.contains ^Rectangle2D$Double (:box %) (double x) (double y)))
           %)
        (rseq zones)))

(defn- tooltip
  [{:keys [household name activity]}]
  (cond name (str (str/capitalize (clojure.core/name name))
                  " - "
                  (str/replace (clojure.core/name activity) "-" " "))
        household (str (str/capitalize (clojure.core/name household))
                       " household")))

(defn draw
  [^Graphics2D g {:keys [view image scene]} citizens selected]
  (.drawImage g ^java.awt.image.BufferedImage image 0 0 nil)
  (.setRenderingHint g
                     RenderingHints/KEY_ANTIALIASING
                     RenderingHints/VALUE_ANTIALIAS_ON)
  (let [zones (layout view (:homes scene) citizens)]
    (doseq [{:keys [household name profession center box size]} zones]
      (when (and household (= household (:household selected)))
        (.setStroke g
                    (BasicStroke.
                      (if (and name (= name (:name selected))) 3.5 1.8)))
        (.setColor g (Color. 139 61 25))
        (.draw g ^Rectangle2D$Double box))
      (when name
        (pieces/draw g
                     (get-in
                       scene
                       [:arms household]
                       {:pattern :vertical, :field 0x725032, :light 0xE7CA8A})
                     profession
                     (first center)
                     (second center)
                     size
                     (:local? view))))
    (when-let [wagon (first (filter :wagon? zones))]
      (draw-wagon g (:center wagon)))
    zones))

(defn- hover
  [^Graphics2D g [width height] zones [x y :as point]]
  (when-let [text (and point (tooltip (hit zones point)))]
    (let [w (+ 20 (.stringWidth (.getFontMetrics g) text))
          left (max 0 (min (- width w) (+ 12 x)))
          top (if (< (+ y 40) height) (+ y 14) (- y 30))]
      (.setColor g (Color. 65 40 19))
      (.fillRoundRect g left top w 26 6 6)
      (.setColor g (Color. 255 243 212))
      (.drawString g ^String text (int (+ left 10)) (int (+ top 18))))))

(defn- boundary
  [^Graphics2D g [x y] [u v] ^Color color]
  (let [rect
          (Rectangle2D$Double. (min x u) (min y v) (abs (- x u)) (abs (- y v)))]
    (.setColor g (Color. (.getRed color) (.getGreen color) (.getBlue color) 32))
    (.fill g rect)
    (.setColor g color)
    (.setStroke g (BasicStroke. 1.6))
    (.draw g rect)))

(defn- draw-land
  [^Graphics2D g db {:keys [view scene]} {:keys [start end finish]} selected]
  (when (or finish (:household selected))
    (let [project (:project view)]
      (doseq [[owner plots] (town/plots db)
              :when (or finish (= owner (:household selected)))
              [l t r b] plots]
        (let [[x y :as corner] (project [l t])]
          (boundary g
                    corner
                    (project [r b])
                    (Color. (int (get-in scene [:arms owner :field] 0x422B19))))
          (when finish
            (.drawString g
                         ^String (str/capitalize (name owner))
                         (float (+ x 3))
                         (float (+ y 14))))))
      (when (and start end) (boundary g start end (Color. 0x883F28))))))

(defn panel
  [current-town selected select! & [drawing]]
  (let [camera (camera/create)
        cache (volatile! nil)
        painted (volatile! nil)
        zones (volatile! [])
        pointer (volatile! nil)
        panel (proxy [JPanel] []
                (paintComponent [^Graphics2D g]
                  (let [size [(.getWidth ^JPanel this)
                              (.getHeight ^JPanel this)]
                        db @current-town
                        snapshot [db @camera size]]
                    (when-not (and (identical? db (first @painted))
                                   (= @camera (second @painted))
                                   (= size (last @painted)))
                      (cart/background cache db @camera size)
                      (vreset! painted snapshot))
                    (vreset! zones
                             (draw g
                                   (assoc-in @cache
                                     [:view :caravan-position]
                                     (town/caravan-position db))
                                   (town/peasants db)
                                   @selected))
                    (when drawing (draw-land g db @cache @drawing @selected))
                    (hover g size @zones @pointer))))
        motion (proxy [MouseAdapter] []
                 (mouseMoved [e]
                   (vreset! pointer [(.getX e) (.getY e)])
                   (.repaint panel))
                 (mouseExited [_] (vreset! pointer nil) (.repaint panel))
                 (mouseDragged [_] (vreset! pointer nil)))]
    (.setPreferredSize panel (Dimension. 1152 710))
    (.addMouseListener panel motion)
    (.addMouseMotionListener panel motion)
    (camera/install-listeners! panel
                               camera
                               (town/dimensions @current-town)
                               (fn [point]
                                 (select! (select-keys (hit @zones point)
                                                       [:household :name]))
                                 (.repaint panel))
                               drawing)))
