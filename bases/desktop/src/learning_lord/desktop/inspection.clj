(ns learning-lord.desktop.inspection
  (:require [clojure.string :as str]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Color Dimension Graphics2D RenderingHints)
           (java.awt.event ActionListener WindowAdapter)
           (java.util.concurrent ExecutionException)
           (javax.swing BorderFactory
                        JComboBox
                        JDialog
                        JLabel
                        JOptionPane
                        JPanel
                        JScrollPane
                        JTable
                        JTextArea
                        SwingWorker
                        Timer
                        WindowConstants)
           (javax.swing.table AbstractTableModel)))

(defn- label [id] (str/capitalize (str/replace (name id) "-" " ")))

(defn clock-text
  [elapsed-ms]
  (let [second (quot (town/civil-time-ms elapsed-ms) 1000)]
    (format "Day %d %02d:%02d:%02d"
            (town/calendar-day elapsed-ms)
            (mod (quot second 3600) 24)
            (mod (quot second 60) 60)
            (mod second 60))))

(defn- live-dialog
  [frame title panel ^JComboBox selector refresh]
  (let [listener (reify
                   ActionListener
                     (actionPerformed [_ _] (refresh)))
        timer (Timer. 250 listener)]
    (.addActionListener selector listener)
    (refresh)
    (let [dialog (JDialog. frame title false)]
      (doto dialog
        (.setDefaultCloseOperation WindowConstants/DISPOSE_ON_CLOSE)
        (.setContentPane panel)
        (.addWindowListener (proxy [WindowAdapter] []
                              (windowClosed [_] (.stop timer))))
        (.pack)
        (.setMinimumSize (.getSize dialog))
        (.setLocationRelativeTo frame)
        (.setVisible true)))
    (.start timer)))

(defn- picker
  [text ^JComboBox selector]
  (doto (JPanel.)
    (.add (doto (JLabel. text) (.setLabelFor selector)))
    (.add selector)))

(defn- table-model
  [columns rows]
  (proxy [AbstractTableModel] []
    (getColumnCount [] (count columns))
    (getColumnName [column] (nth columns column))
    (getRowCount [] (count @rows))
    (getValueAt [row column] (get-in @rows [row column]))))

(def ^:private failures
  [[:rejected "No agreement on price"] [:out-of-stock "Out of stock"]
   [:unaffordable "Unaffordable"] [:lost-contact "Lost contact"]
   [:unavailable-at-settlement "Unavailable at settlement"]])

(def ^:private range-color (Color. 44 98 147))
(def ^:private average-color (Color. 151 57 32))
(def ^:private volume-color (Color. 69 131 93))
(def ^:private plot-left 84)
(def ^:private plot-right 18)

(defn- day-label [day today?] (str "Day " day (when today? " (today)")))

(defn- slot-width [width] (/ (- width plot-left plot-right) 7.0))

(defn- draw-market
  [^Graphics2D g days width height]
  (let [slot (slot-width width)
        x-end (- width plot-right)
        price-top 54
        price-base (int (* height 0.56))
        units-top (+ price-base 34)
        units-base (- height 28)
        max-price (reduce max 0 (keep :high days))
        max-units (reduce max 0 (keep :units days))
        y-value (fn [top base value maximum]
                  (- base
                     (Math/round (if (pos? maximum)
                                   (* (- base top) (double (/ value maximum)))
                                   0.0))))]
    (.setRenderingHint g
                       RenderingHints/KEY_ANTIALIASING
                       RenderingHints/VALUE_ANTIALIAS_ON)
    (.setColor g Color/DARK_GRAY)
    (.drawString g "Price (coins per unit)" plot-left 20)
    (.setColor g range-color)
    (.drawString g "Min to max" plot-left 40)
    (.setColor g average-color)
    (.drawString g "Weighted average" (+ plot-left 91) 40)
    (.setColor g Color/DARK_GRAY)
    (.drawString g "Units sold" plot-left (- units-top 12))
    (doseq [[top base maximum] [[price-top price-base max-price]
                                [units-top units-base max-units]]]
      (.setColor g Color/LIGHT_GRAY)
      (.drawLine g plot-left base x-end base)
      (.drawLine g plot-left top plot-left base)
      (.setColor g Color/DARK_GRAY)
      (.drawString g "0" (- plot-left 17) base)
      (when (pos? maximum)
        (.setColor g Color/LIGHT_GRAY)
        (.drawLine g plot-left top x-end top)
        (.setColor g Color/DARK_GRAY)
        (let [text (if (= top price-top)
                     (format "%.3g" (double maximum))
                     (str maximum))]
          (.drawString g
                       text
                       (- plot-left (.stringWidth (.getFontMetrics g) text) 7)
                       (+ top 4)))))
    (doseq [[index {:keys [day low high average units]}] (map-indexed vector
                                                                      days)
            :when day
            :let [x (int (+ plot-left (* (+ index 0.5) slot)))
                  text (day-label day (= index 6))]]
      (when average
        (let [y-low (y-value price-top price-base low max-price)
              y-high (y-value price-top price-base high max-price)
              y-avg (y-value price-top price-base average max-price)]
          (.setColor g range-color)
          (.drawLine g x y-low x y-high)
          (.drawLine g (- x 6) y-low (+ x 6) y-low)
          (.drawLine g (- x 6) y-high (+ x 6) y-high)
          (.setColor g average-color)
          (.fillOval g (- x 3) (- y-avg 3) 7 7)))
      (when (pos? units)
        (let [y (y-value units-top units-base units max-units)
              bar-width (int (* slot 0.45))]
          (.setColor g volume-color)
          (.fillRect g (- x (quot bar-width 2)) y bar-width (- units-base y))))
      (.setColor g Color/DARK_GRAY)
      (.drawString g
                   text
                   (- x (quot (.stringWidth (.getFontMetrics g) text) 2))
                   (+ units-base 17)))))

(defn- market-chart
  [days]
  (doto (proxy [JPanel] []
          (paintComponent [graphics]
            (proxy-super paintComponent graphics)
            (let [g (.create ^Graphics2D graphics)]
              (try (draw-market g @days (.getWidth this) (.getHeight this))
                   (finally (.dispose ^Graphics2D g)))))
          (getToolTipText
            ([] (proxy-super getToolTipText))
            ([event]
             (let [index (int (Math/floor (/ (- (.getX event) plot-left)
                                             (slot-width (.getWidth this)))))
                   {:keys [day low high average units]} (get @days index)]
               (when day
                 (str (day-label day (= index 6))
                      " | Units sold: "
                      units
                      (if average
                        (str " | Min: "
                             low
                             " | Max: "
                             high
                             " | Weighted average: "
                             average
                             " coins per unit")
                        " | No sales")))))))
    (.setToolTipText "")
    (.setBackground Color/WHITE)
    (.setPreferredSize (Dimension. 850 324))))

(defn show-market
  [frame current-town]
  (let [goods town/market-goods
        selector (JComboBox. (into-array String (map label goods)))
        market (volatile! nil)
        days (volatile! [])
        rows (volatile! [])
        chart (market-chart days)
        model (table-model (into ["Day" "Units sold"] (map second failures))
                           rows)
        table (doto (JTable. model)
                (.setPreferredScrollableViewportSize (Dimension. 850 112)))
        panel (doto (JPanel. (BorderLayout. 0 8))
                (.setBorder (BorderFactory/createEmptyBorder 10 10 10 10))
                (.add (picker "Good" selector) BorderLayout/NORTH)
                (.add chart BorderLayout/CENTER)
                (.add (JScrollPane. table) BorderLayout/SOUTH))
        refresh
          (fn []
            (let [good (get goods (.getSelectedIndex selector))
                  summary (vswap! market #(town/refresh-market @current-town %))
                  next-days (town/market-days summary good)]
              (when (not= @days next-days)
                (vreset! days next-days)
                (vreset! rows
                         (into []
                               (keep-indexed
                                 (fn [index
                                      {:keys [day units],
                                       counts :failures,
                                       :as summary}]
                                   (when summary
                                     (into [(day-label day (= index 6)) units]
                                           (map #(get counts (first %) 0))
                                           failures))))
                               next-days))
                (.fireTableDataChanged model)
                (.repaint chart))))]
    (.setPreferredWidth (.getColumn (.getColumnModel table) 2) 148)
    (.setPreferredWidth (.getColumn (.getColumnModel table) 6) 166)
    (live-dialog frame "Market" panel selector refresh)))

(def ^:private need-labels
  [[:thirst "Thirst"] [:hunger "Hunger"] [:clothing "Clothing"]
   [:sleep "Sleep"]])

(defn- need-text
  [{:keys [status due-ms wake-ms]}]
  (case status
    :thirsty "Thirsty"
    :hungry "Hungry"
    :needs-clothes "Needs clothes"
    :needs-sleep "Needs sleep"
    :sleeping (str "Sleeping until " (clock-text wake-ms))
    (str "Due " (clock-text due-ms))))

(defn show-citizens
  [frame current-town]
  (let [names (mapv :name (sort-by :name (town/peasants @current-town)))
        selector (JComboBox. (into-array String (map label names)))
        details (doto (JTextArea. 6 35) (.setEditable false))
        stock (volatile! [])
        model (table-model ["Good" "On hand"] stock)
        inventory (doto (JTable. model)
                    (.setPreferredScrollableViewportSize (Dimension. 360 136)))
        inventory-panel (doto (JPanel. (BorderLayout.))
                          (.setBorder (BorderFactory/createTitledBorder
                                        "Inventory"))
                          (.add (JScrollPane. inventory) BorderLayout/CENTER))
        panel (doto (JPanel. (BorderLayout. 0 8))
                (.setBorder (BorderFactory/createEmptyBorder 10 10 10 10))
                (.add (picker "Citizen" selector) BorderLayout/NORTH)
                (.add details BorderLayout/CENTER)
                (.add inventory-panel BorderLayout/SOUTH))
        previous (volatile! nil)
        refresh
          (fn []
            (let [name (get names (.getSelectedIndex selector))
                  {:keys [profession needs inventory], :as citizen}
                    (when name (town/inspect-citizen @current-town name))]
              (when (and citizen (not= @previous citizen))
                (vreset! previous citizen)
                (.setText
                  details
                  (str "Profession: " (if profession (label profession) "None")
                       "\n" (str/join
                              "\n"
                              (for [[need text] need-labels]
                                (str text ": " (need-text (needs need)))))))
                (vreset! stock
                         (mapv (fn [[good units]] [(label good) units])
                           (sort-by key inventory)))
                (.fireTableDataChanged model))))]
    (live-dialog frame "Citizen inspector" panel selector refresh)))

(defn dump-town
  [frame button snapshot]
  (.setEnabled button false)
  (.execute
    (proxy [SwingWorker] []
      (doInBackground [] (town/dump-town! snapshot))
      (done []
        (.setEnabled button true)
        (try (JOptionPane/showMessageDialog frame (str "Saved " (.get this)))
             (catch ExecutionException error
               (JOptionPane/showMessageDialog frame
                                              (.getMessage (.getCause error))
                                              "Town dump failed"
                                              JOptionPane/ERROR_MESSAGE)))))))
