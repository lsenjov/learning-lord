(ns learning-lord.desktop.heraldry
  (:import (java.awt Color Graphics2D Polygon RenderingHints)))

(def ^:private dark-colors
  [0x183B56 0x6B2638 0x31572C 0x563A6B 0x7A3E18 0x174E4A])

(def ^:private light-colors [0xF2D492 0xE8E5D5 0xE6AFA3 0xA9D5C2])

(def ^:private patterns
  [:vertical :horizontal :diagonal-up :diagonal-down :quarters :vertical-stripes
   :horizontal-stripes :chevron])

(defn pale-at?
  "Returns whether normalized coordinates fall in a design's light region."
  [pattern u v]
  (case pattern
    :vertical (< u 0.0)
    :horizontal (< v 0.0)
    :diagonal-up (< v (- u))
    :diagonal-down (< v u)
    :quarters (or (and (< u 0.0) (< v 0.0)) (and (>= u 0.0) (>= v 0.0)))
    :vertical-stripes (< (mod (+ u 0.5) 0.5) 0.25)
    :horizontal-stripes (< (mod (+ v 0.5) 0.5) 0.25)
    :chevron (< v (- (* 0.72 (Math/abs u)) 0.03))
    false))

(defn arms
  "Assigns stable, distinct heraldic designs in input order."
  [ids]
  (into {}
        (map-indexed (fn [index id]
                       (let [slot (mod (* index 53) 192)]
                         [id
                          {:field (nth dark-colors (mod slot 6)),
                           :light (nth light-colors (mod (quot slot 6) 4)),
                           :pattern (nth patterns (quot slot 24))}]))
                     ids)))

(defn- rgb [value] (Color. (int value)))

(defn- shield-polygon
  [x y size]
  (let [half (/ size 2.0)
        top (- y half)
        left (- x half)
        right (+ x half)
        bottom (+ y half)]
    (Polygon. (int-array [(int left) (int right) (int right) (int x) (int left)
                          (int left)])
              (int-array [(int top) (int top) (int (+ top (* size 0.48)))
                          (int bottom) (int (+ top (* size 0.48))) (int top)])
              6)))

(defn- draw-pattern
  [^Graphics2D g shape design x y size]
  (let [left (int (- x (/ size 2.0)))
        top (int (- y (/ size 2.0)))
        step (max 1 (int (/ size 32.0)))]
    (.clip g shape)
    (.setColor g (rgb (:light design)))
    (doseq [py (range 0 size step)
            px (range 0 size step)
            :when (pale-at? (:pattern design)
                            (- (/ (+ px (/ step 2.0)) size) 0.5)
                            (- (/ (+ py (/ step 2.0)) size) 0.5))]
      (.fillRect g (+ left px) (+ top py) step step))
    nil))

(defn paint-pattern
  [^Graphics2D g shape design x y size]
  (let [old-clip (.getClip g)]
    (.setRenderingHint g
                       RenderingHints/KEY_ANTIALIASING
                       RenderingHints/VALUE_ANTIALIAS_ON)
    (.setColor g (rgb (:field design)))
    (.fill g shape)
    (draw-pattern g shape design x y size)
    (.setClip g old-clip)
    (.setColor g (Color. 29 26 24))
    (.setStroke g (java.awt.BasicStroke. (float (max 1.2 (/ size 18.0)))))
    (.draw g shape)))

(defn shield
  [g design x y size]
  (paint-pattern g (shield-polygon x y size) design x y size))
