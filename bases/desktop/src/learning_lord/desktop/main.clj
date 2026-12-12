(ns learning-lord.desktop.main
  (:require [clojure.string :as str]
            [learning-lord.desktop.cartography :as cart]
            [learning-lord.desktop.camera :as camera]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Color Dimension Graphics2D)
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

(defn- citizen-name [citizen] (str/capitalize (name (:name citizen))))

(defn- town-map
  ^JPanel [current-town]
  (let [camera-state (camera/create)
        cache (volatile! nil)
        panel (proxy [JPanel] []
                (paintComponent [^Graphics2D g]
                  (let [size [(.getWidth ^JPanel this)
                              (.getHeight ^JPanel this)]
                        db @current-town
                        {:keys [image view]}
                          (cart/background cache db @camera-state size)]
                    (.drawImage g image 0 0 nil)
                    (.setColor g Color/DARK_GRAY)
                    (doseq [{:keys [position]} (town/peasants db)
                            :let [[x y] ((:project view) position)]]
                      (.fill g (Ellipse2D$Double. (- x 4) (- y 4) 8 8))))))]
    (.setPreferredSize panel (Dimension. 1152 710))
    (camera/install-listeners! panel
                               camera-state
                               (town/dimensions @current-town)
                               (fn [_]))))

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
