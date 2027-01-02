(ns learning-lord.desktop.plans
  (:require [clojure.string :as str]
            [learning-lord.desktop.conversations :as conversations]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Dimension Insets)
           (javax.swing Box JPanel JTextArea JSplitPane)))

(defn- label
  [x]
  (-> (name x)
      (str/replace #"-" " ")
      str/capitalize))

(defn- detail-text
  [db plan conversation]
  (str/join "\n\n"
            (concat [(str (:title plan)
                          "\n"
                          "Responsibility: "
                          (town/citizen-name db (:citizen plan))
                          "\n"
                          "Status: "
                          (label (:status plan))
                          "\n"
                          "Reason: "
                          (:reason plan)
                          "\n"
                          "Progress: "
                          (:progress plan))]
                    (when (seq (:outcome plan))
                      [(str "Outcome: " (:outcome plan))])
                    (when (:lesson plan) [(str "Lesson: " (:lesson plan))])
                    (when conversation
                      [(conversations/detail-content db conversation)]))))

(defn- goods
  [{:keys [good quantity]}]
  (str quantity " " (str/replace (name good) "-" " ")))

(defn- order-detail
  [db
   {:keys [buyer seller fulfilled collected seen coins paid reserved chest
           deadline-ms ended-ms status final? unreachable?],
    :as order}]
  (str/join
    "\n"
    [(str (town/citizen-name db buyer)
          " ordered " (goods order)
          " from " (town/citizen-name db seller))
     (str (label status)
          (cond unreachable? " · collection point unreachable"
                (and (not= :active status) (not final?))
                  " · awaiting buyer check"
                (and final? (> fulfilled collected)) " · awaiting collection"))
     (str "Due "
          (inspection/clock-text deadline-ms)
          (when ended-ms (str "\nEnded " (inspection/clock-text ended-ms)))) ""
     (str fulfilled " fulfilled, " collected " collected")
     (str "Ready for collection: " (- fulfilled collected))
     (str "Known to buyer as ready: " (- seen collected))
     (str "Collection point: " (town/place-name db chest))
     (str "Agreed price: " coins " coins")
     (str paid " coins paid, " reserved " reserved")]))

(defn- order-row
  [db fulfil? citizen
   {:keys [buyer seller fulfilled collected quantity deadline-ms], :as o}]
  (concat (when-not citizen [(town/citizen-name db (if fulfil? seller buyer))])
          [(town/citizen-name db (if fulfil? buyer seller)) (goods o)
           (str (if fulfil? fulfilled collected) "/" quantity)
           (str "Day " (town/calendar-day deadline-ms))]))

(defn- history-row
  [db {:keys [buyer seller fulfilled quantity status], :as order}]
  [(town/citizen-name db buyer) (town/citizen-name db seller) (goods order)
   (str fulfilled "/" quantity) (label status)])

(defn- task-row
  [db today plan]
  (let [date (town/calendar-day (:created-ms plan))]
    [(if (= today date) "Today" (str "Day " date)) (:title plan)
     (town/citizen-name db (:citizen plan)) (label (:status plan))]))

(defn- section
  [heading columns]
  (let [table (theme/table columns)
        header (.getTableHeader table)
        box (Box/createVerticalBox)
        title (doto (theme/label heading) (.setAlignmentX 0.0))]
    (.setFont table (theme/font 13))
    (.setRowHeight table 30)
    (.setFont header (.deriveFont (.getFont header) (float 13)))
    (.add box title)
    (doseq [component [header table]]
      (.setAlignmentX component 0.0)
      (.add box component))
    {:table table, :box box, :title title}))

(defn- size-order-columns!
  [table]
  (let [header (.getTableHeader table)
        titles (.getFontMetrics header (.getFont header))
        cells (.getFontMetrics table (.getFont table))]
    (doseq [column (enumeration-seq (.getColumns (.getColumnModel table)))
            :let [i (.getModelIndex column)
                  width (reduce max
                          (.stringWidth titles (.getColumnName table i))
                          (for [r (range (.getRowCount table))]
                            (.stringWidth cells (.getValueAt table r i))))]]
      (.setPreferredWidth column (+ 8 width)))))

(defn- selection
  [sections data]
  (some (fn [[group {:keys [table]}]]
          (when-let [item (get (data group) (.getSelectedRow table))]
            [group item]))
        sections))

(defn- update-sections!
  [sections scroll heading citizen db data [group item]]
  (let [open? (or (seq (:fulfil data)) (seq (:placed data)))
        orders? (boolean (or open? (seq (:history data))))
        {:keys [table box title]} (:tasks sections)
        header (.getTableHeader table)
        target (some (fn [k]
                       (let [i (.indexOf (mapv :id (get data k)) (:id item))]
                         (when (>= i 0) [k i])))
                     (if (#{:placed :fulfil} group) [group :history] [group]))
        [selected index]
          (or target (some #(when (seq (data %)) [% 0]) (keys sections)))]
    (.setVisible heading (boolean open?))
    (.setVisible title orders?)
    (when (not= orders? (= box (.getParent header)))
      (.setColumnHeaderView scroll (when-not orders? header))
      (when orders? (.setComponentZOrder box header 1)))
    (doseq [[k {:keys [box table]}] sections
            :let [items (data k)
                  row (case k
                        :tasks (partial task-row db (:today data))
                        :history (partial history-row db)
                        (partial order-row db (= k :fulfil) citizen))]]
      (.setVisible box
                   (boolean (or (seq items) (and (= k :tasks) (not orders?)))))
      (theme/rows! table (map row items))
      (when (and (seq items) (not= k :tasks)) (size-order-columns! table)))
    (when selected
      (.setRowSelectionInterval (get-in sections [selected :table])
                                index
                                index))))

(defn panel
  [current-town household citizen]
  (let [columns (fn [cols] (if citizen cols (cons "Citizen" cols)))
        sections
          (array-map
            :fulfil (section "Orders to fulfil"
                             (columns ["Buyer" "Goods" "Fulfilled" "Due"]))
            :placed (section "Orders placed"
                             (columns ["Seller" "Goods" "Collected" "Due"]))
            :tasks (section "Other plans" ["When" "Task" "Citizen" "Status"])
            :history (section "Order history"
                              ["Buyer" "Seller" "Goods" "Fulfilled" "Outcome"]))
        heading (doto (theme/label "Advance orders")
                  (.setForeground theme/russet)
                  (.setAlignmentX 0.0))
        stack (Box/createVerticalBox)
        scroll (theme/scroll (doto (JPanel. (BorderLayout.))
                               (.setBackground theme/paper)
                               (.add stack BorderLayout/NORTH)))
        detail (doto (JTextArea.)
                 (.setEditable false)
                 (.setLineWrap true)
                 (.setWrapStyleWord true)
                 (.setMargin (Insets. 6 8 6 8))
                 (.setFont (theme/font 16))
                 (.setBackground theme/paper)
                 (.setForeground theme/ink))
        detail-scroll (theme/scroll detail)
        split (JSplitPane. JSplitPane/VERTICAL_SPLIT scroll detail-scroll)
        rows (volatile! {})
        render (fn []
                 (let [[group item] (selection sections @rows)
                       text (cond (nil? item) ""
                                  (= group :tasks) (detail-text
                                                     @current-town
                                                     item
                                                     (town/conversation
                                                       @current-town
                                                       (:conversation item)))
                                  :else (order-detail @current-town item))]
                   (when (not= (.getText detail) text)
                     (.setText detail text)
                     (.setCaretPosition detail 0))))
        refresh (fn []
                  (let [db @current-town
                        today (town/calendar-day (town/time-ms db))
                        data (assoc (town/planned-orders db household citizen)
                               :today today
                               :tasks (if citizen
                                        (town/citizen-plans db citizen)
                                        (town/plans db household)))]
                    (when (not= data @rows)
                      (let [selected (selection sections @rows)]
                        (vreset! rows data)
                        (update-sections! sections
                                          scroll
                                          heading
                                          citizen
                                          db
                                          data
                                          selected))
                      (.revalidate stack)
                      (.repaint stack))
                    (render)))]
    (.add stack heading)
    (doseq [[group {:keys [box table]}] sections]
      (.setAlignmentX box 0.0)
      (.add stack box)
      (.addListSelectionListener (.getSelectionModel table)
                                 (reify
                                   javax.swing.event.ListSelectionListener
                                     (valueChanged [_ e]
                                       (when-not (.getValueIsAdjusting e)
                                         (when (>= (.getSelectedRow table) 0)
                                           (doseq [[other view] sections
                                                   :when (not= group other)]
                                             (.clearSelection (:table view))))
                                         (render))))))
    (.setPreferredSize scroll (Dimension. 348 210))
    (.setPreferredSize detail-scroll (Dimension. 348 250))
    (refresh)
    {:panel split, :refresh refresh}))
