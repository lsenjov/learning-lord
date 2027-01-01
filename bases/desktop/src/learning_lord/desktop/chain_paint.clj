(ns learning-lord.desktop.chain-paint
  (:require [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BasicStroke Color Font Graphics2D RenderingHints)
           (java.awt.geom Path2D$Double)))

(def ^:private traded (set town/market-goods))
(def ^:private arrow-color (Color. 130 95 53))

(defn- centered-text
  [^Graphics2D g text x y width]
  (let [font (.getFont g)
        w (.stringWidth (.getFontMetrics g) text)]
    (when (> w width)
      (.setFont g (.deriveFont font (float (* (.getSize font) (/ width w))))))
    (.drawString g
                 ^String text
                 (int (- x (quot (.stringWidth (.getFontMetrics g) text) 2)))
                 (int y))
    (.setFont g font)))

(defn- draw-node
  [^Graphics2D g id [x y] root current]
  (let [junction? (and (vector? id) (= :or (first id)))
        method? (and (vector? id) (= :method (first id)))
        w (if junction? 40 148)
        h (if junction? 24 50)
        left (- x (quot w 2))
        top (- y (quot h 2))]
    (.setColor g (if junction? theme/gold theme/paper))
    (.fillRoundRect g left top w h 12 12)
    (.setColor g (if (= root id) theme/russet theme/rule))
    (.setStroke g (BasicStroke. (if (= root id) 2.0 1.2)))
    (.drawRoundRect g left top w h 12 12)
    (.setColor g theme/ink)
    (.setFont g
              (.deriveFont (theme/font (if junction? 13 16))
                           (int (if (= root id) Font/BOLD Font/PLAIN))))
    (cond junction? (centered-text g "OR" x (+ y 5) 34)
          method? (centered-text g (town/label (second id)) x (+ y 5) 136)
          :else
            (do (centered-text g (town/label id) x (- y 5) 136)
                (.setFont g (theme/font 15))
                (if (traded id)
                  (do (.setColor g theme/available-color)
                      (centered-text g
                                     (str (get-in current [:available id] 0))
                                     (- x 34)
                                     (+ y 15)
                                     65)
                      (.setColor g theme/unfulfilled-color)
                      (centered-text g
                                     (str (get-in current [:unfulfilled id] 0))
                                     (+ x 34)
                                     (+ y 15)
                                     65))
                  (centered-text g "Not traded" x (+ y 15) 136))))))

(defn- ports
  [paths junctions]
  (into {}
        (for [[[x _ :as point] group] (group-by first paths)
              :let [spacing (if (junctions point) 14 26)]
              [i path] (map-indexed vector (sort-by (comp first second) group))]
          [path
           [(+ x (* spacing (- i (/ (dec (count group)) 2))))
            (if (junctions point) 12 25)]])))

(defn- draw-edge
  [^Graphics2D g path [start-x start-h] [end-x end-h]]
  (let [line (Path2D$Double.)
        end-y (- (second (peek path)) end-h)
        points (-> path
                   (assoc-in [0 0] start-x)
                   (assoc-in [(dec (count path)) 0] end-x))]
    (.moveTo line start-x (+ (second (first path)) start-h))
    (doseq [[[x y] [next-x next-y]] (partition 2 1 points)]
      (let [mid (quot (+ y next-y) 2)]
        (.lineTo line x (+ y 25))
        (.curveTo line x mid next-x mid next-x (- next-y 25))))
    (.lineTo line end-x end-y)
    (.draw g line)
    (.fillPolygon g
                  (int-array [end-x (- end-x 4) (+ end-x 4)])
                  (int-array [end-y (- end-y 8) (- end-y 8)])
                  3)))

(defn draw
  [^Graphics2D g {:keys [root nodes edges]} current]
  (let [junctions (set (for [[id xy] nodes
                             :when (and (vector? id) (= :or (first id)))]
                         xy))
        starts (ports edges junctions)
        ends (ports (map reverse edges) junctions)]
    (.setRenderingHint g
                       RenderingHints/KEY_ANTIALIASING
                       RenderingHints/VALUE_ANTIALIAS_ON)
    (.setRenderingHint g
                       RenderingHints/KEY_TEXT_ANTIALIASING
                       RenderingHints/VALUE_TEXT_ANTIALIAS_ON)
    (.setColor g arrow-color)
    (.setStroke g (BasicStroke. 1.4))
    (doseq [edge edges] (draw-edge g edge (starts edge) (ends (reverse edge))))
    (doseq [[id point] nodes] (draw-node g id point root current))))
