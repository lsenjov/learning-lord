(ns learning-lord.desktop.plans
  (:require [clojure.string :as str]
            [learning-lord.desktop.conversations :as conversations]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt Dimension Insets)
           (javax.swing JTextArea JSplitPane)))

(defn- label
  [x]
  (-> (name x)
      (str/replace #"-" " ")
      str/capitalize))

(defn- detail-text
  [plan conversation]
  (str/join
    "\n\n"
    (concat [(str (:title plan)
                  "\n"
                  "Responsibility: "
                  (label (:citizen plan))
                  "\n"
                  "Status: "
                  (label (:status plan))
                  "\n"
                  "Reason: "
                  (:reason plan)
                  "\n"
                  "Progress: "
                  (:progress plan))]
            (when (seq (:outcome plan)) [(str "Outcome: " (:outcome plan))])
            (when (:lesson plan) [(str "Lesson: " (:lesson plan))])
            (when conversation [(conversations/detail-content conversation)]))))

(defn panel
  [current-town household citizen]
  (let [table (theme/table ["When" "Task" "Citizen" "Status"])
        scroll (theme/scroll table)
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
        rows (volatile! [])
        day (volatile! nil)
        render (fn []
                 (let [plan (get @rows (.getSelectedRow table))
                       text (if plan
                              (detail-text plan
                                           (town/conversation @current-town
                                                              (:conversation
                                                                plan)))
                              "")]
                   (when (not= (.getText detail) text)
                     (.setText detail text)
                     (.setCaretPosition detail 0))))
        refresh (fn []
                  (let [db @current-town
                        plans (if citizen
                                (town/citizen-plans db citizen)
                                (town/plans db household))
                        today (town/calendar-day (town/time-ms db))]
                    (when (or (not= @day today) (not= plans @rows))
                      (let [selected (:id (get @rows (.getSelectedRow table)))]
                        (vreset! day today)
                        (vreset! rows plans)
                        (theme/rows!
                          table
                          (for [p plans
                                :let [date (town/calendar-day (:created-ms p))]]
                            [(if (= today date) "Today" (str "Day " date))
                             (:title p) (label (:citizen p))
                             (label (:status p))]))
                        (when (seq plans)
                          (let [i (max 0 (.indexOf (mapv :id plans) selected))]
                            (.setRowSelectionInterval table i i)))))
                    (render)))
        listener (reify
                   javax.swing.event.ListSelectionListener
                     (valueChanged [_ e]
                       (when-not (.getValueIsAdjusting e) (render))))]
    (.setFont table (theme/font 13))
    (.setRowHeight table 30)
    (.setPreferredSize scroll (Dimension. 348 180))
    (.setPreferredSize detail-scroll (Dimension. 348 250))
    (.addListSelectionListener (.getSelectionModel table) listener)
    (refresh)
    {:panel split, :refresh refresh}))
