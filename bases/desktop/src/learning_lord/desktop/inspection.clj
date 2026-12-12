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

(defn- slot-width
  [width days]
  (/ (- width plot-left plot-right) (double (count days))))

(defn- slot-center [slot index] (+ plot-left (* (+ index 0.5) slot)))

(defn- y-position
  [top base minimum maximum value]
  (if (= minimum maximum)
    (+ top (quot (- base top) 2))
    (- base
       (Math/round (* (- base top)
                      (double (/ (- value minimum) (- maximum minimum))))))))

(defn- draw-grid-line
  [^Graphics2D g x-end y value]
  (let [text (str value)]
    (.setColor g Color/LIGHT_GRAY)
    (.drawLine g plot-left y x-end y)
    (.setColor g Color/DARK_GRAY)
    (.drawString g
                 text
                 (- plot-left (.stringWidth (.getFontMetrics g) text) 7)
                 (+ y 4))))

(defn- draw-day-labels
  [^Graphics2D g days width slot base]
  (let [metrics (.getFontMetrics g)
        today-index (dec (count days))]
    (loop [index today-index
           next-left width]
      (when (>= index 0)
        (let [text (day-label (:day (days index)) (= index today-index))
              text-width (.stringWidth metrics text)
              x (int (slot-center slot index))
              left (int (max 0
                             (min (- width text-width)
                                  (- x (quot text-width 2)))))]
          (if (<= (+ left text-width) next-left)
            (do (.drawLine g x base x (+ base 4))
                (.drawString g text left (+ base 17))
                (recur (dec index) (- left 8)))
            (recur (dec index) next-left)))))))

(defn- draw-market
  [^Graphics2D g days width height]
  (when (seq days)
    (let [slot (slot-width width days)
          x-end (- width plot-right)
          price-top 54
          price-base (int (* height 0.56))
          units-top (+ price-base 34)
          units-base (- height 28)
          lows (keep :low days)
          min-price (when (seq lows) (reduce min lows))
          max-price (when min-price (reduce max (keep :high days)))
          max-units (reduce max 0 (map :units days))
          cap (int (min 6 (max 1 (* slot 0.25))))
          dot-radius (int (min 3 (max 1 (* slot 0.20))))
          bar-width (int (max 1 (* slot 0.45)))]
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
      (when min-price
        (if (= min-price max-price)
          (draw-grid-line
            g
            x-end
            (y-position price-top price-base min-price max-price min-price)
            min-price)
          (do (.setColor g Color/LIGHT_GRAY)
              (.drawLine g plot-left price-top plot-left price-base)
              (draw-grid-line g x-end price-top max-price)
              (draw-grid-line g x-end price-base min-price))))
      (.setColor g Color/LIGHT_GRAY)
      (.drawLine g plot-left units-top plot-left units-base)
      (draw-grid-line g x-end units-base 0)
      (when (pos? max-units) (draw-grid-line g x-end units-top max-units))
      (doseq [[index {:keys [low high average units]}] (map-indexed vector days)
              :let [x (int (slot-center slot index))]]
        (when average
          (let [price-y
                  (partial y-position price-top price-base min-price max-price)
                y-low (price-y low)
                y-high (price-y high)
                y-avg (price-y average)
                dot-size (inc (* 2 dot-radius))]
            (.setColor g range-color)
            (.drawLine g x y-low x y-high)
            (.drawLine g (- x cap) y-low (+ x cap) y-low)
            (.drawLine g (- x cap) y-high (+ x cap) y-high)
            (.setColor g average-color)
            (.fillOval g
                       (- x dot-radius)
                       (- y-avg dot-radius)
                       dot-size
                       dot-size)))
        (when (pos? units)
          (let [y (y-position units-top units-base 0 max-units units)]
            (.setColor g volume-color)
            (.fillRect g
                       (- x (quot bar-width 2))
                       y
                       bar-width
                       (- units-base y)))))
      (.setColor g Color/DARK_GRAY)
      (draw-day-labels g days width slot units-base))))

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
             (when (seq @days)
               (let [index (int (Math/floor (/ (- (.getX event) plot-left)
                                               (slot-width (.getWidth this)
                                                           @days))))
                     {:keys [day low high average units]} (get @days index)]
                 (when day
                   (str (day-label day (= index (dec (count @days))))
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
                          " | No sales"))))))))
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
                         (mapv (fn [{:keys [day units], counts :failures}]
                                 (into [(day-label day (= day (:today summary)))
                                        units]
                                       (map #(get counts (first %) 0))
                                       failures))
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

(defn- citizen-details
  [{:keys [profession needs household sleep-outcome floor-sleep-nights
           breakfast]}]
  (let [{:keys [coins members needs-bed? bed-site bed-order]} household
        {:keys [night-ms surface reason]} sleep-outcome]
    (str/join
      "\n"
      (concat
        [(str "Profession: " (if profession (label profession) "None"))]
        (for [[need text] need-labels] (str text ": " (need-text (needs need))))
        (when (seq members)
          [(str "Household: " (str/join ", " (map label members)))
           (str "Household purse: " coins " coins")])
        (when breakfast
          [(if (:chair breakfast)
             "Eating breakfast seated."
             "Eating breakfast standing.")])
        (when needs-bed?
          [(str "Needs another bed."
                (when-not bed-site " No room for it.")
                " Someone slept on the floor on two of three nights.")])
        (for [kind (remove #{:bed} (:needs household))]
          (str "Needs a " (name kind) "."))
        (when-let [order (:order household)]
          [(str (label (:kind order))
                " ordered from "
                (label (:carpenter order))
                " for "
                (:coins order)
                " coins.")])
        (when bed-order
          [(str "Bed ordered from "
                (label (:carpenter bed-order))
                " for "
                (:coins bed-order)
                " coins.")])
        (when surface
          [(str "Last sleep: "
                (label surface)
                (when reason (str " (" (str/lower-case (label reason)) ")"))
                ", "
                (clock-text night-ms))])
        (when (some? floor-sleep-nights)
          [(str "Floor nights: " floor-sleep-nights)])))))

(defn show-citizens
  [frame current-town]
  (let [names (mapv :name (sort-by :name (town/peasants @current-town)))
        selector (JComboBox. (into-array String (map label names)))
        shared-home? (some? (town/room-layout @current-town))
        details (doto (JTextArea. (if shared-home? 12 6) 35)
                  (.setLineWrap true)
                  (.setWrapStyleWord true)
                  (.setEditable false))
        stock (volatile! [])
        model (table-model (if shared-home?
                             ["Good" "Carried" "In chest"]
                             ["Good" "On hand"])
                           stock)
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
        refresh (fn []
                  (let [name (get names (.getSelectedIndex selector))
                        {:keys [inventory household], :as citizen}
                          (when name (town/inspect-citizen @current-town name))
                        chest (:inventory household)]
                    (when (and citizen (not= @previous citizen))
                      (vreset! previous citizen)
                      (.setText details (citizen-details citizen))
                      (vreset! stock
                               (mapv (fn [good] [(label good)
                                                 (get inventory good 0)
                                                 (get chest good)])
                                 (into (sorted-set)
                                       (concat (keys inventory) (keys chest)))))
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
