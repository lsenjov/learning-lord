(ns learning-lord.desktop.main
  (:require [clojure.string :as str]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Color Dimension GridLayout)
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

(defn- cell
  []
  (let [place (JLabel. "" SwingConstants/CENTER)
        occupants (JLabel. "" SwingConstants/CENTER)
        panel (doto (JPanel. (GridLayout. 2 1))
                (.setPreferredSize (Dimension. 85 58))
                (.add place)
                (.add occupants))]
    {:panel panel, :place place, :occupants occupants}))

(defn- citizen-name [citizen] (str/capitalize (name (:name citizen))))

(defn- render-town
  [town cells status]
  (let [citizens (town/peasants town)
        occupants-by-position (group-by :position citizens)
        places-by-position
          (into {} (map (juxt :position identity)) (town/places town))]
    (doseq [[position {:keys [panel place occupants]}] cells]
      (let [{:keys [kind has-water?]} (places-by-position position)
            style (if (and (= kind :well) (not has-water?)) :dry-well kind)
            [label color] (get place-styles style ["" grass])]
        (.setBackground panel color)
        (.setText place label)
        (.setText
          occupants
          (str/join ", " (map citizen-name (occupants-by-position position))))))
    (.setText status
              (str/join "     "
                        (for [{:keys [thirsty?], :as citizen} citizens]
                          (str (citizen-name citizen)
                               " ("
                               (if thirsty? "thirsty" "satisfied")
                               ")"))))))

(defn- show-town
  [initial-town]
  (let [[width height] (town/dimensions initial-town)
        grid (JPanel. (GridLayout. height width 3 3))
        cells (for [y (range height) x (range width)] [[x y] (cell)])
        status (JLabel. "" SwingConstants/CENTER)
        panel (doto (JPanel. (BorderLayout. 0 10))
                (.setBorder (BorderFactory/createEmptyBorder 10 10 10 10))
                (.add grid BorderLayout/CENTER)
                (.add status BorderLayout/SOUTH))
        current-town (volatile! initial-town)
        timer (Timer. 500
                      (reify
                        ActionListener
                          (actionPerformed [_ event]
                            (let [previous-town @current-town
                                  next-town (town/tick previous-town)]
                              (if (identical? next-town previous-town)
                                (.stop ^Timer (.getSource event))
                                (do (vreset! current-town next-town)
                                    (render-town next-town cells status)))))))]
    (doseq [[_ {:keys [panel]}] cells] (.add grid panel))
    (render-town initial-town cells status)
    (doto (JFrame. "Learning Lord")
      (.setDefaultCloseOperation WindowConstants/DISPOSE_ON_CLOSE)
      (.addWindowListener (proxy [WindowAdapter] []
                            (windowClosed [_] (.stop timer))))
      (.setContentPane panel)
      (.pack)
      (.setVisible true))
    (.start timer)))

(defn -main [& _] (SwingUtilities/invokeLater #(show-town (town/initial-town))))
