(ns learning-lord.desktop.skills
  (:require [clojure.string :as str]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt Dimension Insets Point)
           (javax.swing JSplitPane JTextArea)))

(defn- title [value] (str/capitalize (name value)))

(defn- duration-text
  [milliseconds]
  (let [seconds (quot milliseconds 1000)
        parts (for [[amount unit] [[(quot seconds 3600) "h"]
                                   [(mod (quot seconds 60) 60) "m"]
                                   [(mod seconds 60) "s"]]
                    :when (pos? amount)]
                (str amount unit))]
    (if (seq parts) (str/join " " parts) "0s")))

(defn- gain-text [ms] (if (pos? ms) (str "+" (duration-text ms)) "-"))

(defn- detail-text
  [{:keys [skill experience-ms starting-ms acquired-ms pending-ms proficiency
           multiplier last-gain-ms next-proficiency to-next-ms recent]}]
  (str/join
    "\n"
    (concat
      [(title skill) (str "Starting experience: " (duration-text starting-ms))
       (str "Lifetime acquired: " (duration-text acquired-ms))
       (str "Awaiting sleep: " (duration-text pending-ms))
       (str "Total experience: " (duration-text experience-ms))
       (str "Proficiency: " (title proficiency))
       (str "Labour multiplier: " (theme/amount multiplier) "x")
       (str "Last sleep: " (gain-text last-gain-ms))]
      (when next-proficiency
        [(str "To " (title next-proficiency) ": " (duration-text to-next-ms))])
      ["" "Recent experiences"]
      (if (seq recent)
        (for [{:keys [day activity duration-ms experience-ms pending?]} recent]
          (str "Day " day
               " · " activity
               " · " (duration-text duration-ms)
               " · " (if pending? "Pending" (gain-text experience-ms))))
        ["None"]))))

(defn- row
  [{:keys [skill experience-ms proficiency multiplier last-gain-ms]}]
  [(title skill)
   (theme/amount (/ (Math/round (/ (double experience-ms) 36000)) 100))
   (title proficiency)
   (str (theme/amount (/ (Math/round (* 1000.0 multiplier)) 10)) "%")
   (if (pos? last-gain-ms)
     (str "+"
          (theme/amount (/ (Math/round (/ (double last-gain-ms) 36000)) 100))
          "h")
     "-")])

(defn panel
  [current-town citizen]
  (let [table (theme/table ["Skill" "Hours" "Level" "Labour" "Last sleep"])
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
        render-detail
          (fn [reset?]
            (when-let [skill (get @previous (.getSelectedRow table))]
              (let [viewport (.getViewport detail-scroll)
                    position
                      (if reset? (Point. 0 0) (.getViewPosition viewport))
                    text (detail-text skill)]
                (when (not= text (.getText detail))
                  (.setText detail text)
                  (.setCaretPosition detail 0)
                  (.setViewPosition viewport position)))))
        updating? (volatile! false)
        refresh (fn []
                  (let [skills (town/skills @current-town citizen)
                        prior @previous
                        selected (:skill (get prior (.getSelectedRow table)))]
                    (when (not= skills prior)
                      (vreset! previous skills)
                      (when (not= (mapv row prior) (mapv row skills))
                        (vreset! updating? true)
                        (theme/rows! table (mapv row skills))
                        (let [index (or (first (keep-indexed
                                                 #(when (= selected (:skill %2))
                                                    %1)
                                                 skills))
                                        0)]
                          (.setRowSelectionInterval table index index))
                        (vreset! updating? false))
                      (render-detail false))))]
    (.setFont table (theme/font 13))
    (.setFont (.getTableHeader table) (theme/font 13))
    (doseq [[column width] (map-indexed vector [98 53 76 56 69])]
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
