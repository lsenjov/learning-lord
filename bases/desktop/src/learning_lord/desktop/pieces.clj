(ns learning-lord.desktop.pieces
  (:require [clojure.java.io :as io]
            [learning-lord.desktop.heraldry :as heraldry])
  (:import (java.awt BasicStroke Color Graphics2D RenderingHints)
           (java.awt.image BufferedImage)
           (javax.imageio ImageIO)))

(def ^:private sheet
  (delay (ImageIO/read (io/resource "learning_lord/art/figures.png"))))
(def ^:private weaver
  (delay (ImageIO/read (io/resource "learning_lord/art/weaver.png"))))

(defn- blank [size] (BufferedImage. size size BufferedImage/TYPE_INT_ARGB))

(defn- figure
  [profession]
  (let [source (if (= profession :weaver)
                 @weaver
                 (let [^BufferedImage img @sheet
                       [x y] (case profession
                               :tailor [1 0]
                               :carpenter [0 1]
                               :woodcutter [1 1]
                               [0 0])
                       side (quot (.getWidth img) 2)]
                   (.getSubimage img (* x side) (* y side) side side)))
        img (blank 192)
        g (.createGraphics img)]
    (try (.setRenderingHint g
                            RenderingHints/KEY_INTERPOLATION
                            RenderingHints/VALUE_INTERPOLATION_BICUBIC)
         (.drawImage g ^BufferedImage source 0 0 192 192 nil)
         (finally (.dispose g)))
    img))

(defn- tint
  [^BufferedImage image profession {:keys [pattern field light]}]
  (let [dark (Color. (int field))
        pale (Color. (int light))]
    (doseq [y (range 62 163)
            x (range 35 159)]
      (let [argb (.getRGB image x y)
            r (bit-and (bit-shift-right argb 16) 255)
            g (bit-and (bit-shift-right argb 8) 255)
            b (bit-and argb 255)]
        ;; The weaver study has red and teal panels. The other costumes
        ;; use magenta to separate the fabric from the carved wood.
        (when (if (= profession :weaver)
                (or (and (> r (* 1.6 g)) (> b (* 0.62 g)) (> r (* 1.35 b)))
                    (and (> b (* 1.1 r)) (> g (* 1.1 r))))
                (and (> r (* 1.2 g)) (> b (* 1.13 g)) (> b (* 0.32 r))))
          (let [^Color cloth (if (heraldry/pale-at? pattern
                                                    (/ (- x 96) 78.0)
                                                    (/ (- y 119) 86.0))
                               pale
                               dark)
                shade (min 1.15 (+ 0.32 (/ (max r g b) 280.0)))
                channel #(min 255 (int (* % shade)))]
            (.setRGB image
                     x
                     y
                     (unchecked-int
                       (bit-or (bit-and argb 0xff000000)
                               (bit-shift-left (channel (.getRed cloth)) 16)
                               (bit-shift-left (channel (.getGreen cloth)) 8)
                               (channel (.getBlue cloth)))))))))
    image))

(def ^:private carved
  (memoize (fn [profession design]
             (tint (figure profession) profession design))))

(defn- icon
  [^Graphics2D g profession]
  (case profession
    :lord (.drawPolygon g
                        (int-array [-7 -3 0 3 7 5 -5])
                        (int-array [-4 0 -6 0 -4 5 5])
                        7)
    :farmer (do (.drawLine g 0 -7 0 7)
                (doseq [y [-4 0 4]]
                  (.drawLine g -4 (- y 3) 0 y)
                  (.drawLine g 4 (- y 3) 0 y)))
    :tailor (do (.drawOval g -6 2 5 5)
                (.drawOval g 1 2 5 5)
                (.drawLine g -2 2 5 -7)
                (.drawLine g 2 2 -5 -7))
    :carpenter (do (.drawRect g -7 -6 14 5) (.drawLine g 0 -1 0 7))
    :miller (do (.drawOval g -6 -6 12 12)
                (.drawLine g -5 -5 5 5)
                (.drawLine g -5 5 5 -5))
    :baker (do (.drawOval g -7 -4 14 8)
               (doseq [x [-4 0 4]] (.drawLine g x -3 (inc x) 0)))
    :potter (do (.drawArc g -5 -6 10 12 0 360) (.drawLine g -4 -2 4 -2))
    :woodcutter (do (.drawLine g -6 6 6 -6)
                    (doseq [d [-3 0 3]]
                      (.drawLine g d (- (- d) 1) (+ d 3) (+ (- d) 2))))
    :weaver (do (.drawLine g -6 -6 6 -6)
                (.drawLine g -6 6 6 6)
                (.drawRect g -4 -5 8 10)
                (.drawLine g -4 3 4 -2))
    :fisher (do (.drawArc g -6 -7 12 12 180 180)
                (.drawLine g -6 -1 6 -1)
                (.drawLine g 0 -1 0 7)
                (.drawLine g 0 6 5 2))
    :cook (do (.drawOval g -6 -6 12 12)
              (.drawLine g -7 0 7 0)
              (.drawLine g -4 1 -4 6)
              (.drawLine g 4 1 4 6))
    :ropemaker (do (.drawLine g -6 -6 -6 6)
                   (.drawLine g 0 -6 0 6)
                   (.drawLine g 6 -6 6 6)
                   (.drawLine g -6 -3 6 3)
                   (.drawLine g -6 3 6 -3))
    :shepherd (do (.drawLine g 4 -7 4 5)
                  (.drawArc g 0 -8 8 8 0 180)
                  (.drawLine g -5 5 5 5))
    :butcher (do (.drawRect g -5 -5 10 10)
                 (.drawLine g -7 -7 7 7)
                 (.drawLine g -2 -7 7 2))
    :tanner (do (.drawRect g -6 -6 12 12) (.drawArc g -4 -3 8 8 0 180))
    :shoemaker (do (.drawLine g -7 1 -2 1)
                   (.drawLine g -2 1 1 -4)
                   (.drawLine g 1 -4 4 0)
                   (.drawLine g 4 0 7 0)
                   (.drawLine g -6 4 6 4))
    :chandler
      (do (.drawLine g 0 -7 0 5) (.drawOval g -3 -7 6 5) (.drawLine g -5 6 5 6))
    :miner (do (.drawLine g -7 -2 0 -7)
               (.drawLine g 0 -7 7 -2)
               (.drawLine g -4 -2 4 -2)
               (.drawLine g -3 -2 -3 4)
               (.drawLine g 3 -2 3 4)
               (.drawLine g -5 5 5 5))
    :charcoal-burner (do (.drawOval g -6 -5 12 10)
                         (.drawLine g -5 2 5 2)
                         (.drawLine g -2 -3 2 2))
    :smelter (do (.drawRect g -6 -5 12 10)
                 (.drawLine g -3 -5 -3 -8)
                 (.drawLine g 3 -5 3 -8)
                 (.drawLine g -3 1 3 1))
    :blacksmith (do (.drawLine g -5 -6 5 -6)
                    (.drawLine g -3 -6 -3 0)
                    (.drawLine g 3 -6 3 0)
                    (.drawLine g -6 1 6 1)
                    (.drawLine g -4 1 0 6)
                    (.drawLine g 4 1 0 6))
    nil))

(defn- counter
  [design profession]
  (let [image (blank 64)
        g (.createGraphics image)]
    (try (.setRenderingHint g
                            RenderingHints/KEY_ANTIALIASING
                            RenderingHints/VALUE_ANTIALIAS_ON)
         (.scale g 2.0 2.0)
         (.translate g 16 16)
         (heraldry/paint-pattern g
                                 (java.awt.geom.Ellipse2D$Double. -15 -15 30 30)
                                 design
                                 0
                                 0
                                 30)
         (doseq [[width color] [[3.9 0x271C10] [1.75 0xFFF5DA]]]
           (.setColor g (Color. (int color)))
           (.setStroke g
                       (BasicStroke. (float width)
                                     BasicStroke/CAP_ROUND
                                     BasicStroke/JOIN_ROUND))
           (icon g profession))
         (finally (.dispose g)))
    image))

(def ^:private counters (memoize counter))

(defn draw
  [^Graphics2D g design profession x y size local?]
  (.setRenderingHint g
                     RenderingHints/KEY_INTERPOLATION
                     RenderingHints/VALUE_INTERPOLATION_BILINEAR)
  (when local?
    (.setColor g (Color. 51 29 7 58))
    (.fillOval g
               (int (- x (* size 0.22)))
               (int (+ y (* size 0.29)))
               (int (* size 0.59))
               (int (* size 0.18))))
  (.drawImage
    g
    ^BufferedImage
    (if local? (carved profession design) (counters design profession))
    (int (- x (/ size 2)))
    (int (- y (/ size 2)))
    (int size)
    (int size)
    nil))
