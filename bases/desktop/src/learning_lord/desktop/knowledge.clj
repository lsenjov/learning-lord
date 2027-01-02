(ns learning-lord.desktop.knowledge
  (:require [clojure.string :as str]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt Dimension Insets)
           (javax.swing JSplitPane JTextArea)))

(defn- title
  [value]
  (if value
    (-> (name value)
        (str/replace #"-" " ")
        str/capitalize)
    "None"))

(defn- duration-text
  [milliseconds]
  (let [seconds (quot milliseconds 1000)
        parts (for [[amount unit] [[(quot seconds 3600) "h"]
                                   [(mod (quot seconds 60) 60) "m"]
                                   [(mod seconds 60) "s"]]
                    :when (pos? amount)]
                (str amount unit))]
    (if (seq parts) (str/join " " parts) "0s")))

(defn- progress-text
  [{:keys [state progress-ms required-ms]}]
  (case state
    :known "Known"
    :learning
      (str (duration-text progress-ms) " / " (duration-text required-ms))
    "-"))

(defn- row
  [{:keys [name state], :as knowledge}]
  [name (title state) (progress-text knowledge)])

(defn- detail-text
  [db {:keys [source state progress-ms required-ms pending-ms teacher]}]
  (str/join "\n"
            (concat [(str "Source: " (title source))]
                    (when (= state :learning)
                      [(str "Progress: " (duration-text progress-ms)
                            " / " (duration-text required-ms))])
                    (when (pos? (or pending-ms 0))
                      [(str "Awaiting sleep: " (duration-text pending-ms))])
                    (when teacher
                      [(str "Teacher: " (town/citizen-name db teacher))]))))

(defn panel
  [current-town citizen]
  (let [table (theme/table ["Recipe" "State" "Progress"])
        table-scroll (theme/scroll table)
        detail (doto (JTextArea.)
                 (.setEditable false)
                 (.setLineWrap true)
                 (.setWrapStyleWord true)
                 (.setMargin (Insets. 6 8 6 8))
                 (.setFont (theme/font 16))
                 (.setBackground theme/paper)
                 (.setForeground theme/ink))
        detail-scroll (theme/scroll detail)
        split (JSplitPane. JSplitPane/VERTICAL_SPLIT table-scroll detail-scroll)
        previous (volatile! [])
        render-detail (fn [reset?]
                        (when-let [recipe (get @previous
                                               (.getSelectedRow table))]
                          (let [viewport (.getViewport detail-scroll)
                                position (if reset?
                                           (java.awt.Point. 0 0)
                                           (.getViewPosition viewport))
                                text (detail-text @current-town recipe)]
                            (when (not= text (.getText detail))
                              (.setText detail text)
                              (.setCaretPosition detail 0)
                              (.setViewPosition viewport position)))))
        updating? (volatile! false)
        refresh (fn []
                  (let [recipes (town/knowledge @current-town citizen)
                        prior @previous
                        selected (:recipe (get prior (.getSelectedRow table)))]
                    (when (not= recipes prior)
                      (vreset! previous recipes)
                      (when (not= (mapv row prior) (mapv row recipes))
                        (vreset! updating? true)
                        (theme/rows! table (mapv row recipes))
                        (when (seq recipes)
                          (let [index (or (first (keep-indexed
                                                   #(when (= selected
                                                             (:recipe %2))
                                                      %1)
                                                   recipes))
                                          0)]
                            (.setRowSelectionInterval table index index)))
                        (vreset! updating? false))
                      (render-detail false))))]
    (.setFont table (theme/font 13))
    (.setFont (.getTableHeader table) (theme/font 13))
    (doseq [[column width] (map-indexed vector [126 72 102])]
      (.setPreferredWidth (.getColumn (.getColumnModel table) column) width))
    (.setPreferredSize table-scroll (Dimension. 350 175))
    (.setPreferredSize detail-scroll (Dimension. 350 315))
    (.setResizeWeight split 0.34)
    (.addListSelectionListener (.getSelectionModel table)
                               (reify
                                 javax.swing.event.ListSelectionListener
                                   (valueChanged [_ event]
                                     (when-not (or @updating?
                                                   (.getValueIsAdjusting event))
                                       (render-detail true)))))
    (refresh)
    {:panel split, :refresh refresh}))
