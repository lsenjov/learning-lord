(ns learning-lord.survey
  "Local map study of the weavers' starting home, in a 1600 by 1000 viewport."
  (:require [clojure.java.io :as io]
            [learning-lord.town.interface :as town])
  (:import (java.awt BasicStroke
                     Color
                     Graphics2D
                     Image
                     RadialGradientPaint
                     RenderingHints)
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

(defn- draw-room
  [^Graphics2D g w h door-x gap]
  (survey-marks g w h)
  (floorboards g w h)
  (let [hinge (- door-x (quot gap 2))
        jamb (+ hinge gap)]
    (wall g -28 -28 (+ w 56) 28)
    (wall g -28 0 28 h)
    (wall g w 0 28 h)
    (wall g -28 h (+ hinge 28) 28)
    (wall g jamb h (- (+ w 28) jamb) 28)
    (.setColor g ink)
    (.setStroke g (BasicStroke. 2))
    (.draw g (Rectangle2D$Double. hinge (- h gap) 5 gap))
    (.setStroke g (BasicStroke. 1.1))
    (.draw g
           (Arc2D$Double. (- hinge gap)
                          (- h gap)
                          (* 2 gap)
                          (* 2 gap)
                          0
                          90
                          Arc2D$Double/OPEN))
    (line g hinge h jamb h)
    (line g hinge (+ h 28) jamb (+ h 28))))

(defn- artwork
  ^BufferedImage [file]
  (ImageIO/read (io/resource (str "learning_lord/art/" file ".png"))))

(defn- sprite
  [^Graphics2D g ^BufferedImage image x y size]
  (let [scaled (.getScaledInstance image size size Image/SCALE_AREA_AVERAGING)]
    (.drawImage g scaled (int (- x (/ size 2))) (int (- y (/ size 2))) nil)))

(defn- draw-fixtures
  [g fixtures project scale]
  (let [sheet (artwork "furniture")
        table-x (some #(when (= :table (:kind %)) (first (:position %)))
                      fixtures)]
    (doseq [{:keys [kind position]} fixtures]
      (let [[x y] (project position)
            [col row size] (case kind
                             :bed [0 0 (max 170 (* 2.5 scale))]
                             :loom [1 0 (max 170 (* 2.5 scale))]
                             :chest [2 0 (max 120 (* 1.6 scale))]
                             :table [0 1 (* 2.5 scale)]
                             :chair [(if (< (first position) table-x) 1 2) 1
                                     (* 2 scale)])
            tile (.getSubimage sheet (* col 512) (* row 512) 512 512)]
        (sprite g tile x y (int size))))))

(defn- weaver
  [^Graphics2D g piece [x y] size]
  (let [^Graphics2D shadow (.create g)
        radius (float (* 0.44 size))
        ^"[Ljava.awt.Color;" colours
          (into-array Color [(Color. 58 27 11 158) (Color. 58 27 11 0)])]
    (try (.translate shadow
                     (double (+ x (* size 0.11)))
                     (double (- y (* size 0.05))))
         (.scale shadow 1.0 0.48)
         (.setPaint shadow
                    (RadialGradientPaint. (float 0)
                                          (float 0)
                                          radius
                                          (float-array [0 1])
                                          colours))
         (.fill
           shadow
           (Ellipse2D$Double. (- radius) (- radius) (* 2 radius) (* 2 radius)))
         (finally (.dispose shadow))))
  (sprite g piece x (- y (* size 0.395)) size))

(defn- paper
  [^Graphics2D g]
  (let [rng (Random. 16)
        tile (BufferedImage. 200 200 BufferedImage/TYPE_INT_RGB)]
    (dotimes [x 200]
      (dotimes [y 200]
        (let [v (.nextInt rng 10)]
          (.setRGB tile x y (.getRGB (Color. (+ 246 v) (+ 233 v) (+ 199 v)))))))
    (.setPaint g (java.awt.TexturePaint. tile (java.awt.Rectangle. 200 200)))
    (.fillRect g 0 0 1600 1000)))

(defn- study-layout
  [room]
  (let [positions {:alice-bed [2 2],
                   :alice-chest [2 5.5],
                   :alice-loom [9 2],
                   :alice-table [7 5],
                   :alice-chair [5.5 5],
                   :hugh-chair [8.5 5]}]
    (assoc room
      :bounds [0 0 12 8]
      :door [6 8]
      :fixtures (mapv #(assoc % :position (positions (:id %)))
                  (:fixtures room)))))

(defn render
  "Draw the current home or a compact layout study without changing the town."
  [compact?]
  (let [town (town/initial-town)
        {:keys [bounds fixtures owner door]} (cond-> (town/room-layout town)
                                               compact? study-layout)
        [l t r b] bounds
        scale (if compact? 100 20)
        project (fn [[x y]] [(int (* scale (- x l))) (int (* scale (- y t)))])
        [w h] (project [r b])
        image (BufferedImage. 1600 1000 BufferedImage/TYPE_INT_RGB)
        g (.createGraphics image)
        piece (artwork "weaver")]
    (try (.setRenderingHint g
                            RenderingHints/KEY_ANTIALIASING
                            RenderingHints/VALUE_ANTIALIAS_ON)
         (paper g)
         (.translate g (int (- 800 (/ w 2))) (int (- 500 (/ h 2))))
         (draw-room g w h (first (project door)) (max 40 scale))
         (draw-fixtures g fixtures project scale)
         (doseq [{:keys [name position household]} (town/peasants town)
                 :when (= owner household)]
           (weaver g
                   piece
                   (project (if compact?
                              ({:alice [4 3.5], :hugh [10.5 6.5]} name)
                              position))
                   (if compact? 190 120)))
         image
         (finally (.dispose g)))))
