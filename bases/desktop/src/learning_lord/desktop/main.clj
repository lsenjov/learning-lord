(ns learning-lord.desktop.main
  (:require [clojure.string :as str]
            [learning-lord.town.interface :as town])
  (:import
    (java.awt BorderLayout Color Dimension Graphics2D Rectangle RenderingHints)
    (java.awt.event ActionListener WindowAdapter)
    (javax.swing BorderFactory
                 JFrame
                 JLabel
                 JPanel
                 SwingConstants
                 SwingUtilities
                 Timer
                 WindowConstants)))

(def ^:private grass (Color. 235 242 224))

(def ^:private place-styles
  {:home ["Home" (Color. 248 225 183)],
   :well ["Well" (Color. 201 228 250)],
   :dry-well ["Dry well" (Color. 223 213 193)],
   :tree ["Tree" (Color. 187 219 170)],
   :rock ["Rock" (Color. 221 223 225)]})

(defn- citizen-name [citizen] (str/capitalize (name (:name citizen))))

(defn- draw-label
  [^Graphics2D graphics ^String label x baseline]
  (let [width (.stringWidth (.getFontMetrics graphics) label)]
    (.setColor graphics Color/BLACK)
    (.drawString graphics label (int (- x (quot width 2))) (int baseline))))

(defn- draw-labels
  [^Graphics2D graphics ^Rectangle viewport markers labels]
  (let [metrics (.getFontMetrics graphics)
        line-height (.getHeight metrics)
        ascent (.getAscent metrics)
        offsets (cons 0
                      (mapcat (fn [pixels] [pixels (- pixels)])
                        (range 1 (.-height viewport))))]
    (reduce
      (fn [occupied [^String label x baseline]]
        (let [width (.stringWidth metrics label)
              left (- x (quot width 2))
              bounds (some (fn [offset]
                             (let [top (- (+ baseline offset) ascent)
                                   rect (Rectangle. left top width line-height)]
                               (when (and (.contains viewport rect)
                                          (not-any? #(.intersects rect
                                                                  ^Rectangle %)
                                                    occupied))
                                 rect)))
                           offsets)]
          (if bounds
            (do (draw-label graphics label x (+ (.-y ^Rectangle bounds) ascent))
                (conj occupied bounds))
            occupied)))
      markers
      labels)))

(defn- draw-town
  [^Graphics2D graphics town panel-width panel-height]
  (let [[width height] (town/dimensions town)
        margin 44
        scale (max 0.0
                   (min (/ (- panel-width (* 2 margin)) width)
                        (/ (- panel-height (* 2 margin)) height)))
        map-width (int (Math/round (double (* width scale))))
        map-height (int (Math/round (double (* height scale))))
        left (quot (- panel-width map-width) 2)
        top (quot (- panel-height map-height) 2)
        project (fn [[x y]] [(+ left (Math/round (double (* x scale))))
                             (+ top (Math/round (double (* y scale))))])
        places (for [{:keys [kind has-water? position]} (town/places town)
                     :let [style (if (and (= kind :well) (not has-water?))
                                   :dry-well
                                   kind)
                           [x y] (project position)
                           [label color] (place-styles style)]]
                 [x y label color])
        citizens (group-by (comp project :position) (town/peasants town))]
    (.setRenderingHint graphics
                       RenderingHints/KEY_ANTIALIASING
                       RenderingHints/VALUE_ANTIALIAS_ON)
    (.setColor graphics grass)
    (.fillRect graphics left top map-width map-height)
    (doseq [[x y _ color] places]
      (.setColor graphics color)
      (.fillRoundRect graphics (- x 12) (- y 12) 24 24 6 6)
      (.setColor graphics Color/DARK_GRAY)
      (.drawRoundRect graphics (- x 12) (- y 12) 24 24 6 6))
    (.setColor graphics Color/DARK_GRAY)
    (doseq [[x y] (keys citizens)] (.fillOval graphics (- x 4) (- y 4) 8 8))
    (draw-labels
      graphics
      (Rectangle. (int panel-width) (int panel-height))
      (into (mapv (fn [[x y]] (Rectangle. (- x 12) (- y 12) 25 25)) places)
            (map (fn [[x y]] (Rectangle. (- x 4) (- y 4) 8 8)))
            (keys citizens))
      (concat (for [[x y label] places] [label x (- y 17)])
              (for [[[x y] occupants] citizens]
                [(str/join ", " (map citizen-name occupants)) x (+ y 25)])))))

(defn- town-map
  ^JPanel [current-town]
  (doto (proxy [JPanel] []
          (paintComponent [graphics]
            (proxy-super paintComponent graphics)
            (let [copy (.create ^Graphics2D graphics)]
              (try (draw-town copy
                              @current-town
                              (.getWidth ^JPanel this)
                              (.getHeight ^JPanel this))
                   (finally (.dispose ^Graphics2D copy))))))
    (.setPreferredSize (Dimension. 789 302))))

(defn- render-town
  [town ^JPanel map-panel ^JLabel status]
  (.setText status
            (str/join "     "
                      (for [{:keys [thirsty?], :as citizen} (town/peasants
                                                              town)]
                        (str (citizen-name citizen)
                             " ("
                             (if thirsty? "thirsty" "satisfied")
                             ")"))))
  (.repaint map-panel))

(defn- show-town
  [initial-town]
  (let [current-town (volatile! initial-town)
        map-panel (town-map current-town)
        status (JLabel. "" SwingConstants/CENTER)
        panel (doto (JPanel. (BorderLayout. 0 10))
                (.setBorder (BorderFactory/createEmptyBorder 10 10 10 10))
                (.add map-panel BorderLayout/CENTER)
                (.add status BorderLayout/SOUTH))
        timer (Timer.
                500
                (reify
                  ActionListener
                    (actionPerformed [_ event]
                      (let [previous-town @current-town
                            next-town (town/tick previous-town)]
                        (if (identical? next-town previous-town)
                          (.stop ^Timer (.getSource event))
                          (do (vreset! current-town next-town)
                              (render-town next-town map-panel status)))))))]
    (render-town initial-town map-panel status)
    (doto (JFrame. "Learning Lord")
      (.setDefaultCloseOperation WindowConstants/DISPOSE_ON_CLOSE)
      (.addWindowListener (proxy [WindowAdapter] []
                            (windowClosed [_] (.stop timer))))
      (.setContentPane panel)
      (.setMinimumSize (Dimension. 420 275))
      (.pack)
      (.setVisible true))
    (.start timer)))

(defn -main [& _] (SwingUtilities/invokeLater #(show-town (town/initial-town))))
