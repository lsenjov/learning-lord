(ns learning-lord.desktop.inspection
  (:require [clojure.string :as str]
            [learning-lord.desktop.production-chain :as chain]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import
    (java.awt BorderLayout Color Dimension FlowLayout Graphics2D RenderingHints)
    (java.util.concurrent ExecutionException)
    (javax.swing ButtonGroup
                 JOptionPane
                 JPanel
                 JTabbedPane
                 JToggleButton
                 SwingWorker)
    (javax.swing.event ChangeListener ListSelectionListener)
    (javax.swing.table DefaultTableCellRenderer)))

(defn- label [id] (str/capitalize (str/replace (name id) "-" " ")))



(defn- good-label
  [good]
  (if (town/meal? good) (town/meal-label {:good good}) (label good)))

(defn clock-text
  [elapsed-ms]
  (let [second (quot (town/civil-time-ms elapsed-ms) 1000)]
    (format "Day %d %02d:%02d:%02d"
            (town/calendar-day elapsed-ms)
            (mod (quot second 3600) 24)
            (mod (quot second 60) 60)
            (mod second 60))))

(def ^:private failures
  [[:rejected "No agreement on price"] [:out-of-stock "Out of stock"]
   [:unaffordable "Unaffordable"] [:lost-contact "Lost contact"]
   [:unavailable-at-settlement "Unavailable at settlement"]
   [:cancelled "Cancelled"]])

(def ^:private range-color (Color. 48 92 101))
(def ^:private average-color theme/unfulfilled-color)
(def ^:private available-color theme/available-color)
(def ^:private sold-color range-color)
(def ^:private unfulfilled-color average-color)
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
  (let [text (theme/amount value)]
    (.setColor g theme/rule)
    (.drawLine g plot-left y x-end y)
    (.setColor g theme/ink)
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

(defn- draw-bar-segment
  [^Graphics2D g x width top bottom value color]
  (when (< top bottom)
    (let [height (- bottom top)
          metrics (.getFontMetrics g)
          text (str value)
          w (.stringWidth metrics text)]
      (.setColor g color)
      (.fillRect g (- x (quot width 2)) top width height)
      (when (and (<= (+ 4 w) width) (<= (+ 2 (.getHeight metrics)) height))
        (.setColor g Color/WHITE)
        (.drawString g
                     text
                     (- x (quot w 2))
                     (+ top
                        (quot (- height (.getHeight metrics)) 2)
                        (.getAscent metrics)))))))

(defn- draw-market
  [^Graphics2D g days width height]
  (when (seq days)
    (let [slot (slot-width width days)
          x-end (- width plot-right)
          price-top 54
          price-base (int (* height 0.52))
          units-top (+ price-base 39)
          units-base (- height 28)
          lows (keep :low days)
          min-price (when (seq lows) (reduce min lows))
          max-price (when min-price (reduce max (keep :high days)))
          max-available (reduce max 0 (keep :available days))
          max-below (reduce max 0 (map #(+ (:units %) (:unfulfilled % 0)) days))
          units-y (partial y-position
                           units-top
                           units-base
                           (- max-below)
                           max-available)
          zero-y (units-y 0)
          cap (int (min 6 (max 1 (* slot 0.25))))
          dot-radius (int (min 3 (max 1 (* slot 0.20))))
          bar-width (int (max 1 (* slot 0.58)))
          label-height (.getHeight (.getFontMetrics g))]
      (.setRenderingHint g
                         RenderingHints/KEY_ANTIALIASING
                         RenderingHints/VALUE_ANTIALIAS_ON)
      (.setColor g theme/ink)
      (.drawString g
                   (if (town/meal? (:good (first days)))
                     "Price (coins per 600 kcal)"
                     "Price (coins per unit)")
                   plot-left
                   20)
      (.setColor g range-color)
      (.drawString g "Min to max" plot-left 40)
      (.setColor g average-color)
      (.drawString g "Weighted average" (+ plot-left 105) 40)
      (.setColor g available-color)
      (.drawString g "Available" plot-left (- units-top 12))
      (.setColor g sold-color)
      (.drawString g "Sold" (+ plot-left 78) (- units-top 12))
      (.setColor g unfulfilled-color)
      (.drawString g "Unfulfilled" (+ plot-left 120) (- units-top 12))
      (when min-price
        (if (= min-price max-price)
          (draw-grid-line
            g
            x-end
            (y-position price-top price-base min-price max-price min-price)
            min-price)
          (do (.setColor g theme/rule)
              (.drawLine g plot-left price-top plot-left price-base)
              (draw-grid-line g x-end price-top max-price)
              (draw-grid-line g x-end price-base min-price))))
      (.setColor g theme/rule)
      (.drawLine g plot-left units-top plot-left units-base)
      (when (and (pos? max-available) (>= (- zero-y units-top) label-height))
        (draw-grid-line g x-end units-top max-available))
      (when (and (pos? max-below) (>= (- units-base zero-y) label-height))
        (draw-grid-line g x-end units-base max-below))
      (draw-grid-line g x-end zero-y 0)
      (doseq [[index {:keys [low high average units available unfulfilled]}]
                (map-indexed vector days)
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
        (let [bar (partial draw-bar-segment g x bar-width)
              sold-y (units-y (- units))]
          (when available
            (bar (units-y available) zero-y available available-color))
          (bar zero-y sold-y units sold-color)
          (when unfulfilled
            (bar sold-y
                 (units-y (- (+ units unfulfilled)))
                 unfulfilled
                 unfulfilled-color))))
      (.setColor g theme/ink)
      (.drawLine g plot-left zero-y x-end zero-y)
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
                     {:keys [day low high average units available unfulfilled]}
                       (get @days index)]
                 (when day
                   (str (day-label day (= index (dec (count @days))))
                        (when available
                          (str " | Available: "
                               available
                               (if (town/meal? (:good (first @days)))
                                 " portions"
                                 "")))
                        " | Sold: "
                        units
                        (when (town/meal? (:good (first @days))) " portions")
                        (when unfulfilled (str " | Unfulfilled: " unfulfilled))
                        (if average
                          (str " | Min: "
                               (theme/amount low)
                               " | Max: "
                               (theme/amount high)
                               " | Weighted average: "
                               (theme/amount average)
                               (if (town/meal? (:good (first @days)))
                                 " coins per 600 kcal"
                                 " coins per unit"))
                          " | No sales"))))))))
    (.setToolTipText "")
    (.setBackground theme/paper)
    (.setFont (theme/font 14))
    (.setPreferredSize (Dimension. 392 300))))

(defn- spark
  [^Graphics2D g summaries width height]
  (let [prices (keep :average summaries)]
    (when (seq prices)
      (let [low (reduce min prices)
            high (reduce max prices)
            compact? (< width (* 4 (count summaries)))
            point (fn [i price] [(int (* width (/ (+ i 0.5) (count summaries))))
                                 (y-position 6 (- height 6) low high price)])]
        (.setRenderingHint g
                           RenderingHints/KEY_ANTIALIASING
                           RenderingHints/VALUE_ANTIALIAS_ON)
        (.setColor g average-color)
        (when compact?
          (.setRenderingHint g
                             RenderingHints/KEY_ANTIALIASING
                             RenderingHints/VALUE_ANTIALIAS_OFF))
        (.setStroke g (java.awt.BasicStroke. (float (if compact? 1.0 1.6))))
        (doseq [[i {:keys [average]}] (map-indexed vector summaries)
                :when average
                :let [[x y] (point i average)]]
          (when-let [before (:average (get summaries (dec i)))]
            (let [[x0 y0] (point (dec i) before)] (.drawLine g x0 y0 x y)))
          (if compact?
            (.fillRect g x (dec y) 1 3)
            (.fillOval g (- x 2) (- y 2) 4 4)))))))

(defn- spark-renderer
  []
  (let [days (volatile! [])]
    (proxy [DefaultTableCellRenderer] []
      (setValue [value] (vreset! days value))
      (paintComponent [g]
        (proxy-super paintComponent g)
        (spark g @days (.getWidth this) (.getHeight this))))))

(defn- history
  [summary good length]
  (let [days (conj (town/completed-days summary good length)
                   (peek (town/market-days summary good)))
        units (reduce + (map :units days))
        failed (apply merge-with + (map :failures days))
        scale (if (town/meal? good) 600.0 1)
        days (mapv (fn [day]
                     (if (town/meal? good)
                       (-> day
                           (assoc :good good)
                           (update :units #(/ % 600.0))
                           (update :available
                                   #(some-> %
                                            (/ 600.0)))
                           (update :unfulfilled
                                   #(some-> %
                                            (/ 600.0)))
                           (update :low
                                   #(some-> %
                                            (* 600.0)))
                           (update :high
                                   #(some-> %
                                            (* 600.0)))
                           (update :average
                                   #(some-> %
                                            (* 600.0))))
                       (assoc day :good good)))
               days)]
    {:good good,
     :days days,
     :units (/ units scale),
     :failed failed,
     :average (when (pos? units)
                (* scale (/ (reduce + (map :coins days)) units))),
     :available (:available (peek days)),
     :unfulfilled (:unfulfilled (peek days))}))

(defn- overview-row
  [{:keys [good days units average available unfulfilled failed]}]
  [(good-label good) days (when average (theme/amount average)) units available
   unfulfilled (reduce + 0 (vals failed))])

(defn- sale-row
  [db good {:keys [time-ms quantity coins buyer seller]}]
  [(clock-text time-ms) (when buyer (town/citizen-name db buyer))
   (when seller (town/citizen-name db seller))
   (if (town/meal? good) (/ quantity 600.0) quantity)
   (theme/amount (* (if (town/meal? good) 600 1) (/ coins quantity))) coins])

(defn- market-detail
  [current-town days]
  (let [title (doto (theme/label "") (.setFont (theme/font 21)))
        trades (theme/table ["Time" "Buyer" "Seller" "Portions / units"
                             "Price per 600 kcal / unit" "Coins"])
        reasons (theme/table ["Failed haggles" "Count"])
        chart (market-chart days)
        lower (doto (JPanel. (BorderLayout. 8 0))
                (.setOpaque false)
                (.add (doto (theme/scroll reasons)
                        (.setPreferredSize (Dimension. 300 184)))
                      BorderLayout/WEST)
                (.add (theme/scroll trades) BorderLayout/CENTER)
                (.setPreferredSize (Dimension. 760 184)))
        panel (doto (JPanel. (BorderLayout. 0 4))
                (.setBackground theme/paper)
                (.add title BorderLayout/NORTH)
                (.add chart BorderLayout/CENTER))]
    (.setPreferredWidth (.getColumn (.getColumnModel reasons) 0) 225)
    (.setPreferredWidth (.getColumn (.getColumnModel reasons) 1) 68)
    (.setPreferredWidth (.getColumn (.getColumnModel trades) 0) 170)
    {:panel panel,
     :lower lower,
     :show (fn [{:keys [good failed], series :days} recent]
             (vreset! days series)
             (.setText title (good-label good))
             (theme/rows! reasons
                          (mapv (fn [[k text]] [text (get failed k 0)])
                            failures))
             (theme/rows! trades
                          (mapv #(sale-row @current-town good %)
                            (filter #(>= (town/calendar-day (:time-ms %))
                                         (:day (first series)))
                              recent)))
             (.repaint chart))}))

(defn market
  [current-town]
  (let [summary (volatile! nil)
        rows (volatile! [])
        period (volatile! 7)
        prior (volatile! nil)
        table (theme/table ["Good" "Price trend"
                            "Avg. price per 600 kcal / unit" "Portions / units"
                            "Available" "Unfulfilled" "Failed"])
        detail (market-detail current-town (volatile! []))
        production (chain/panel)
        tabs (doto (JTabbedPane.)
               (.setFont (theme/font 16))
               (.setBackground theme/paper)
               (.setForeground theme/ink)
               (.addTab "Market history" (:panel detail))
               (.addTab "Production chain" (:panel production)))
        controls (doto (JPanel. (FlowLayout. FlowLayout/LEFT 4 0))
                   (.setOpaque false))
        bottom (doto (JPanel. (BorderLayout. 0 4))
                 (.setOpaque false)
                 (.add (theme/label "Failed haggles and recent sales")
                       BorderLayout/NORTH)
                 (.add (:lower detail) BorderLayout/CENTER))
        centre (doto (JPanel. (BorderLayout. 10 0))
                 (.setOpaque false)
                 (.add (doto (theme/scroll table)
                         (.setPreferredSize (Dimension. 691 340)))
                       BorderLayout/WEST)
                 (.add tabs BorderLayout/CENTER))
        panel (doto (JPanel. (BorderLayout. 0 8))
                (.setBackground theme/paper)
                (.add controls BorderLayout/NORTH)
                (.add centre BorderLayout/CENTER)
                (.add bottom BorderLayout/SOUTH))
        show (fn []
               (when-let [row (get @rows (.getSelectedRow table))]
                 (if (zero? (.getSelectedIndex tabs))
                   ((:show detail) row (get-in @summary [:recent (:good row)]))
                   ((:show production) (:good row) (:current @summary)))))
        refresh
          (fn []
            (let [market (vswap! summary #(town/refresh-market @current-town %))
                  key [@period (:last-eid market) (:today market)
                       (:current market)]]
              (when (not= key @prior)
                (let [index (max 0 (.getSelectedRow table))]
                  (vreset! prior key)
                  (vreset! rows
                           (mapv #(history market % @period) town/market-goods))
                  (theme/rows! table (mapv overview-row @rows))
                  (.setRowSelectionInterval table index index)))))
        group (ButtonGroup.)]
    (.addChangeListener tabs
                        (reify
                          ChangeListener
                            (stateChanged [_ _]
                              (.setVisible bottom
                                           (zero? (.getSelectedIndex tabs)))
                              (show))))
    (doseq [n [7 30 90]]
      (let [button (theme/control (JToggleButton. (str n " days") (= n 7))
                                  #(do (vreset! period n) (refresh)))]
        (.add group button)
        (.add controls button)))
    (.add controls (theme/label "+ today"))
    (.setMinWidth (.getColumn (.getColumnModel table) 1) 80)
    (.setCellRenderer (.getColumn (.getColumnModel table) 1) (spark-renderer))
    (doseq [[i w] (map-indexed vector [149 110 105 65 93 101 65])]
      (.setPreferredWidth (.getColumn (.getColumnModel table) i) w))
    (.addListSelectionListener (.getSelectionModel table)
                               (reify
                                 ListSelectionListener
                                   (valueChanged [_ event]
                                     (when-not (.getValueIsAdjusting event)
                                       (show)))))
    (refresh)
    {:panel (theme/scroll panel), :refresh refresh}))

(defn dump-town
  [frame button snapshot]
  (.setEnabled button false)
  (.execute
    (proxy [SwingWorker] []
      (doInBackground [] (town/dump-town! (snapshot)))
      (done []
        (.setEnabled button true)
        (try (JOptionPane/showMessageDialog frame (str "Saved " (.get this)))
             (catch ExecutionException error
               (let [cause (.getCause error)]
                 (when-not (and (instance? clojure.lang.ExceptionInfo cause)
                                (:learning-failure (ex-data cause)))
                   (JOptionPane/showMessageDialog
                     frame
                     (.getMessage cause)
                     "Town dump failed"
                     JOptionPane/ERROR_MESSAGE)))))))))
