(ns learning-lord.desktop.main
  (:require [clojure.string :as str]
            [learning-lord.desktop.camera :as camera]
            [learning-lord.desktop.inspection :as inspection]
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
   :sawbench ["Sawbench" (Color. 216 181 139)],
   :well ["Well" (Color. 201 228 250)],
   :dry-well ["Dry well" (Color. 223 213 193)],
   :tree ["Tree" (Color. 187 219 170)],
   :forest ["Forest" (Color. 136 185 122)],
   :rock ["Rock" (Color. 221 223 225)]})

(defn- citizen-name [citizen] (str/capitalize (name (:name citizen))))

(defn- place-name
  [label profession]
  (if profession (str (str/capitalize (name profession)) " home") label))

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

(defn- draw-fixture
  [^Graphics2D graphics [x y] kind]
  (case kind
    (:chair :table :loom :wardrobe)
      (let [[w h color] (case kind
                          :chair [4 4 (Color. 123 83 52)]
                          :table [10 6 (Color. 190 140 88)]
                          :loom [10 6 (Color. 115 88 153)]
                          :wardrobe [6 10 (Color. 128 91 66)])]
        (.setColor graphics color)
        (.fillRect graphics (- x (quot w 2)) (- y (quot h 2)) w h))
    :bed (do (.setColor graphics (Color. 111 151 180))
             (.fillRect graphics (- x 4) (- y 6) 9 13)
             (.setColor graphics Color/WHITE)
             (.fillRect graphics (- x 2) (- y 4) 5 3)
             (.setColor graphics Color/DARK_GRAY)
             (.drawRect graphics (- x 4) (- y 6) 8 12))
    :chest (do (.setColor graphics (Color. 177 123 71))
               (.fillRect graphics (- x 5) (- y 4) 11 9)
               (.setColor graphics Color/DARK_GRAY)
               (.drawRect graphics (- x 5) (- y 4) 10 8)
               (.drawLine graphics (- x 5) y (+ x 5) y)
               (.setColor graphics (Color. 250 221 110))
               (.fillRect graphics (dec x) y 3 2))))

(defn- draw-room
  [^Graphics2D graphics pixel {:keys [bounds doors fixtures]}]
  (let [[left top right bottom] bounds
        [x y] (pixel [left top])
        [right-x bottom-y] (pixel [right bottom])]
    (.setColor graphics (second (place-styles :home)))
    (.fillRect graphics x y (- right-x x) (- bottom-y y))
    (.setColor graphics Color/DARK_GRAY)
    (.drawRect graphics x y (- right-x x) (- bottom-y y))
    (.setColor graphics (second (place-styles :home)))
    (doseq [{[a b] :at} doors
            :let [[dx dy] (pixel [a b])]]
      (if (or (== b top) (== b bottom))
        (.drawLine graphics (- dx 1) dy (+ dx 1) dy)
        (.drawLine graphics dx (- dy 1) dx (+ dy 1))))
    (doseq [{:keys [kind position]} fixtures]
      (draw-fixture graphics (pixel position) kind))
    (Rectangle. x y (inc (- right-x x)) (inc (- bottom-y y)))))

(defn- draw-town
  [^Graphics2D graphics town camera-state panel-width panel-height]
  (let [[width height] (town/dimensions town)
        view-size [panel-width panel-height]
        project
          (fn [position]
            (camera/project @camera-state [width height] view-size position))
        pixel (fn [position] (mapv #(Math/round (double %)) (project position)))
        landmarks (town/places town)
        room (town/room-layout town)
        room-home (some #(when (= (:home room) (:id %)) %) landmarks)
        fields (filter #(= :field (:kind %)) landmarks)
        places (for [{:keys [id kind has-water? position profession]} landmarks
                     :when (and (place-styles kind) (not= (:home room) id))
                     :let [style (if (and (= kind :well) (not has-water?))
                                   :dry-well
                                   kind)
                           [x y] (pixel position)
                           [label color] (place-styles style)]]
                 [x y (place-name label profession) color])
        peasants (town/peasants town)
        citizens (group-by (comp pixel :position) peasants)]
    (.setRenderingHint graphics
                       RenderingHints/KEY_ANTIALIASING
                       RenderingHints/VALUE_ANTIALIAS_ON)
    (.setColor graphics grass)
    (let [[left top] (pixel [0 0])
          [right bottom] (pixel [width height])]
      (.fillRect graphics left top (- right left) (- bottom top)))
    (doseq [{:keys [position crop]} fields
            :let [[x y] (pixel position)
                  size (max 3
                            (int (* 7
                                    (camera/scale @camera-state
                                                  [width height]
                                                  view-size))))]]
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
    (let [markers (mapv #(draw-room graphics pixel %)
                    (or (:rooms room) (when room [room])))
          ^Rectangle room-marker (first markers)]
      (.setColor graphics Color/DARK_GRAY)
      (doseq [[x y] (into #{} (map (comp project :position)) peasants)]
        (.fill graphics (Ellipse2D$Double. (- x 4) (- y 4) 8 8)))
      (draw-labels
        graphics
        (Rectangle. (int panel-width) (int panel-height))
        (concat (for [[x y] places] (Rectangle. (- x 12) (- y 12) 25 25))
                markers
                (for [[x y] (keys citizens)] (Rectangle. (- x 4) (- y 4) 8 8)))
        (concat (for [[x y label] places] [label x (- y 17)])
                (when room-marker
                  [[(place-name "Home" (:profession room-home))
                    (+ (.-x room-marker) (quot (.-width room-marker) 2))
                    (- (.-y room-marker) 5)]])
                (for [[[x y] occupants] citizens]
                  [(str/join ", " (map citizen-name occupants)) x
                   (+ y 25)]))))))

(defn- town-map
  ^JPanel [current-town]
  (let [camera-state (camera/create)
        panel (proxy [JPanel] []
                (paintComponent [graphics]
                  (proxy-super paintComponent graphics)
                  (let [copy (.create ^Graphics2D graphics)]
                    (try (draw-town copy
                                    @current-town
                                    camera-state
                                    (.getWidth ^JPanel this)
                                    (.getHeight ^JPanel this))
                         (finally (.dispose ^Graphics2D copy))))))]
    (.setPreferredSize panel (Dimension. 789 302))
    (camera/install-listeners! panel
                               camera-state
                               (town/dimensions @current-town)
                               (fn [_]))
    panel))

(def ^:private activity-labels
  {:seeking-water "seeking water",
   :seeking-food "seeking food",
   :foraging "foraging",
   :shopping-for-home "shopping for home",
   :stocking-home "using storage",
   :building-bed "building a bed",
   :building-object "building an object",
   :extending-home "adding a room",
   :constructing-building "constructing a building",
   :weaving-cloth "weaving cloth",
   :gathering-for-breakfast "gathering for breakfast",
   :eating-breakfast "eating breakfast",
   :buying-planks "buying planks",
   :sawing-planks "sawing planks",
   :cutting-logs "cutting logs",
   :going-home "going home",
   :sleeping "sleeping",
   :idle "idle"})

(defn- civil-second [time-ms] (quot (town/civil-time-ms time-ms) 1000))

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

(defn- show-ledger
  [^JFrame frame town]
  (let [entries (vec (reverse (town/ledger town)))
        columns ["Time" "Buyer" "Seller" "Lot" "Outcome" "Coins"]
        rows
          (mapv (fn [{:keys [time-ms buyer seller quantity good outcome coins]}]
                  [(inspection/clock-text time-ms) (name buyer) (name seller)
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
                                    (str (inspection/clock-text time-ms)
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
        (update :pending-nanos
                +
                (* (if (number? rate) rate 0) (- now last-nanos))))))

(defn- advance-fastest
  [town]
  (let [started (System/nanoTime)]
    (loop [next-town (town/advance town 1000)]
      (if (< (- (System/nanoTime) started) 10000000)
        (recur (town/advance next-town 1000))
        next-town))))

(defn- refresh-town
  [^JLabel clock-label ^JLabel status ^JPanel map-panel displayed-town
   next-town]
  (let [previous-town @displayed-town
        second (civil-second (town/time-ms next-town))
        previous-second (civil-second (town/time-ms previous-town))
        previous-citizens (town/peasants previous-town)
        citizens (town/peasants next-town)]
    (vreset! displayed-town next-town)
    (when (not= second previous-second)
      (.setText clock-label (inspection/clock-text (town/time-ms next-town))))
    (when (not= (map :activity previous-citizens) (map :activity citizens))
      (show-activities status citizens))
    (when (or (not= (quot second 60) (quot previous-second 60))
              (not= (map :position previous-citizens) (map :position citizens)))
      (.repaint map-panel))))

(defn- show-town
  [initial-town]
  (let [current-town (volatile! initial-town)
        displayed-town (volatile! initial-town)
        last-refresh (volatile! (System/nanoTime))
        clock (volatile! {:rate 1, :pending-nanos 0})
        frame (JFrame. "Learning Lord")
        clock-label (JLabel. "" SwingConstants/CENTER)
        map-panel (town-map displayed-town)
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
                          paced? (number? rate)
                          ;; Limit catch-up work so delayed callbacks still
                          ;; leave room for input and painting.
                          due-ms (min (if paced? 2000 1000)
                                      (quot pending-nanos 1000000))]
                      (cond (pos? due-ms)
                              (do (vswap! clock
                                          update
                                          :pending-nanos
                                          -
                                          (* due-ms 1000000))
                                  (vswap! current-town town/advance due-ms))
                            (= rate :ff) (vswap! current-town town/advance 1000)
                            (= rate :fff) (vswap! current-town advance-fastest))
                      (let [now (System/nanoTime)]
                        (when (and (not (identical? @displayed-town
                                                    @current-town))
                                   (>= (- now @last-refresh) 16666667))
                          (vreset! last-refresh now)
                          (refresh-town clock-label
                                        status
                                        map-panel
                                        displayed-town
                                        @current-town))))))))
        speeds (ButtonGroup.)]
    (doseq [[label open]
              [["Trade ledger" #(show-ledger frame @current-town)]
               ["Market" #(inspection/show-market frame current-town)]
               ["Citizens" #(inspection/show-citizens frame current-town)]]
            :let [button (JButton. label)]]
      (.addActionListener button
                          (reify
                            ActionListener
                              (actionPerformed [_ _] (open))))
      (.add controls button))
    (let [button (JButton. "Dump town")]
      (.addActionListener
        button
        (reify
          ActionListener
            (actionPerformed [_ _]
              (inspection/dump-town frame button @current-town))))
      (.add controls button))
    (doseq [[label rate] [["1×" 1] ["5×" 5] ["10×" 10] ["FF" :ff] ["FFF" :fff]]]
      (let [button (JToggleButton. label (= rate 1))]
        (.addActionListener
          button
          (reify
            ActionListener
              (actionPerformed [_ _]
                (vswap! clock #(assoc (sample-clock %) :rate rate))
                (.setDelay timer (if (number? rate) paced-delay 1)))))
        (.add speeds button)
        (.add controls button)))
    (.setText clock-label (inspection/clock-text (town/time-ms initial-town)))
    (show-activities status (town/peasants initial-town))
    (doto frame
      (.setDefaultCloseOperation WindowConstants/DISPOSE_ON_CLOSE)
      (.addWindowListener (proxy [WindowAdapter] []
                            (windowClosed [_] (.stop timer))))
      (.setContentPane panel)
      (.pack)
      (.setMinimumSize (Dimension. (+ (.width (.getPreferredSize controls))
                                      (.left (.getInsets panel))
                                      (.right (.getInsets panel))
                                      (.left (.getInsets frame))
                                      (.right (.getInsets frame)))
                                   275))
      (.setVisible true))
    (vswap! clock assoc :last-nanos (System/nanoTime))
    (.start timer)))

(defn -main [& _] (SwingUtilities/invokeLater #(show-town (town/initial-town))))
