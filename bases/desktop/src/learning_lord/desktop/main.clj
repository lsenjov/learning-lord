(ns learning-lord.desktop.main
  (:require [clojure.string :as str]
            [learning-lord.town.interface :as town])
  (:import
    (java.awt BorderLayout Color Dimension Graphics2D Rectangle RenderingHints)
    (java.awt.event ActionListener WindowAdapter)
    (java.awt.geom Ellipse2D$Double)
    (javax.swing BorderFactory
                 ButtonGroup
                 JButton
                 JDialog
                 JFrame
                 JLabel
                 JPanel
                 JScrollPane
                 JTable
                 JTextArea
                 JToggleButton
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
   :forest ["Forest" (Color. 136 185 122)],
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
        project (fn [[x y]] [(+ left (* x scale)) (+ top (* y scale))])
        pixel (fn [position] (mapv #(Math/round (double %)) (project position)))
        landmarks (town/places town)
        fields (filter #(= :field (:kind %)) landmarks)
        places (for [{:keys [kind has-water? position profession]} landmarks
                     :when (not= :field kind)
                     :let [style (if (and (= kind :well) (not has-water?))
                                   :dry-well
                                   kind)
                           [x y] (pixel position)
                           [label color] (place-styles style)]]
                 [x y
                  (if profession
                    (str (str/capitalize (name profession)) " home")
                    label) color])
        peasants (town/peasants town)
        citizens (group-by (comp pixel :position) peasants)]
    (.setRenderingHint graphics
                       RenderingHints/KEY_ANTIALIASING
                       RenderingHints/VALUE_ANTIALIAS_ON)
    (.setColor graphics grass)
    (.fillRect graphics left top map-width map-height)
    (doseq [{:keys [position crop]} fields
            :let [[x y] (pixel position)
                  size (max 3 (int (* 7 scale)))]]
      (.setColor graphics
                 (case crop
                   :potatoes (Color. 171 124 73)
                   :onions (Color. 126 149 75)
                   :flax (Color. 107 135 194)
                   (Color. 199 180 145)))
      (.fillRect graphics (- x (quot size 2)) (- y (quot size 2)) size size))
    (doseq [[x y _ color] places]
      (.setColor graphics color)
      (.fillRoundRect graphics (- x 12) (- y 12) 24 24 6 6)
      (.setColor graphics Color/DARK_GRAY)
      (.drawRoundRect graphics (- x 12) (- y 12) 24 24 6 6))
    (.setColor graphics Color/DARK_GRAY)
    (doseq [[x y] (into #{} (map (comp project :position)) peasants)]
      (.fill graphics (Ellipse2D$Double. (- x 4) (- y 4) 8 8)))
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

(def ^:private activity-labels
  {:seeking-water "seeking water",
   :seeking-food "seeking food",
   :foraging "foraging",
   :going-home "going home",
   :sleeping "sleeping",
   :idle "idle"})

(defn- show-clock
  [^JLabel clock-label minute]
  (.setText clock-label (format "%02d:%02d" (quot minute 60) (mod minute 60))))

(defn- show-activities
  [^JLabel status citizens]
  (let [labels (for [{:keys [activity], :as citizen} citizens]
                 (str (citizen-name citizen)
                      " ("
                      (or (activity-labels activity) (name activity))
                      ")"))]
    (.setText status
              (str "<html><center>"
                   (str/join "<br>"
                             (map #(str/join " &nbsp; " %)
                               (partition-all 3 labels)))
                   "</center></html>"))))

(defn- ledger-time
  [time]
  (let [minute (+ 360 (quot time 60000))]
    (format "Day %d %02d:%02d:%02d"
            (inc (quot minute 1440))
            (mod (quot minute 60) 24)
            (mod minute 60)
            (mod (quot time 1000) 60))))

(defn- show-ledger
  [^JFrame frame town]
  (let [entries (vec (reverse (town/ledger town)))
        columns ["Time" "Buyer" "Seller" "Lot" "Outcome" "Coins"]
        rows
          (mapv (fn [{:keys [time-ms buyer seller quantity good outcome coins]}]
                  [(ledger-time time-ms) (name buyer) (name seller)
                   (str quantity " " (name good)) (name outcome) (or coins "")])
            entries)
        table (proxy [JTable] [(to-array-2d rows) (to-array columns)]
                (isCellEditable [_ _] false))
        detail (doto (JTextArea. 6 50) (.setEditable false))
        panel (doto (JPanel. (BorderLayout.))
                (.add (JScrollPane. table) BorderLayout/CENTER)
                (.add (JScrollPane. detail) BorderLayout/SOUTH))]
    (.addListSelectionListener
      (.getSelectionModel table)
      (reify
        javax.swing.event.ListSelectionListener
          (valueChanged [_ _]
            (when-let [entry (get entries (.getSelectedRow table))]
              (.setText detail
                        (str/join "\n"
                                  (for [{:keys [time-ms side action coins
                                                final?]}
                                          (:turns entry)]
                                    (str (ledger-time time-ms)
                                         "   "
                                         (name side)
                                         "   "
                                         (name action)
                                         (when coins (str " " coins " coins"))
                                         (when final? " (final)")))))))))
    (when (seq rows) (.setRowSelectionInterval table 0 0))
    (doto (JDialog. frame "Trade ledger" false)
      (.setDefaultCloseOperation WindowConstants/DISPOSE_ON_CLOSE)
      (.setContentPane panel)
      (.pack)
      (.setLocationRelativeTo frame)
      (.setVisible true))))

(defn- sample-clock
  [{:keys [rate last-nanos], :as clock}]
  (let [now (System/nanoTime)]
    (-> clock
        (assoc :last-nanos now)
        (update :pending-nanos + (* (or rate 0) (- now last-nanos))))))

(defn- show-town
  [initial-town]
  (let [current-town (volatile! initial-town)
        clock (volatile! {:rate 1, :pending-nanos 0})
        frame (JFrame. "Learning Lord")
        clock-label (JLabel. "" SwingConstants/CENTER)
        map-panel (town-map current-town)
        status (JLabel. "" SwingConstants/CENTER)
        controls (JPanel.)
        footer (doto (JPanel. (BorderLayout.))
                 (.add status BorderLayout/NORTH)
                 (.add controls BorderLayout/SOUTH))
        panel (doto (JPanel. (BorderLayout. 0 10))
                (.setBorder (BorderFactory/createEmptyBorder 10 10 10 10))
                (.add clock-label BorderLayout/NORTH)
                (.add map-panel BorderLayout/CENTER)
                (.add footer BorderLayout/SOUTH))
        paced-delay 100
        timer
          (Timer.
            paced-delay
            (reify
              ActionListener
                (actionPerformed [_ _]
                  (when (.isDisplayable frame)
                    (let [{:keys [rate pending-nanos]} (vswap! clock
                                                               sample-clock)
                          ;; Limit catch-up work so delayed callbacks still
                          ;; leave room for input and painting.
                          due-ms (min (if rate 2000 1000)
                                      (quot pending-nanos 1000000))
                          ;; Settle elapsed paced time before running FF.
                          elapsed-ms (if (or rate (pos? due-ms)) due-ms 1000)]
                      (when (pos? elapsed-ms)
                        (vswap! clock
                                update
                                :pending-nanos
                                -
                                (* due-ms 1000000))
                        (let [previous-town @current-town
                              next-town (town/advance previous-town elapsed-ms)
                              minute (town/clock-minute next-town)
                              previous-citizens (town/peasants previous-town)
                              citizens (town/peasants next-town)]
                          (vreset! current-town next-town)
                          (when (not= minute (town/clock-minute previous-town))
                            (show-clock clock-label minute))
                          (when (not= (map :activity previous-citizens)
                                      (map :activity citizens))
                            (show-activities status citizens))
                          (when (or (not= minute
                                          (town/clock-minute previous-town))
                                    (not= (map :position previous-citizens)
                                          (map :position citizens)))
                            (.repaint map-panel)))))))))
        speeds (ButtonGroup.)]
    (let [ledger (JButton. "Trade ledger")]
      (.addActionListener ledger
                          (reify
                            ActionListener
                              (actionPerformed [_ _]
                                (show-ledger frame @current-town))))
      (.add controls ledger))
    (doseq [[label rate] [["1×" 1] ["5×" 5] ["10×" 10] ["FF" nil]]]
      (let [button (JToggleButton. label (= rate 1))]
        (.addActionListener button
                            (reify
                              ActionListener
                                (actionPerformed [_ _]
                                  (vswap! clock
                                          #(assoc (sample-clock %) :rate rate))
                                  (.setDelay timer (if rate paced-delay 1)))))
        (.add speeds button)
        (.add controls button)))
    (show-clock clock-label (town/clock-minute initial-town))
    (show-activities status (town/peasants initial-town))
    (doto frame
      (.setDefaultCloseOperation WindowConstants/DISPOSE_ON_CLOSE)
      (.addWindowListener (proxy [WindowAdapter] []
                            (windowClosed [_] (.stop timer))))
      (.setContentPane panel)
      (.setMinimumSize (Dimension. 420 275))
      (.pack)
      (.setVisible true))
    (vswap! clock assoc :last-nanos (System/nanoTime))
    (.start timer)))

(defn -main [& _] (SwingUtilities/invokeLater #(show-town (town/initial-town))))
