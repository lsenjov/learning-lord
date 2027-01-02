(ns learning-lord.desktop.conversations
  (:require [clojure.string :as str]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt Dimension Point Insets)
           (javax.swing JTextArea JSplitPane)))

(defn- participants-text
  [db participants]
  (str/join ", " (map #(town/citizen-name db %) participants)))

(defn- with-text
  [db citizen participants]
  (participants-text db (remove #{citizen} participants)))

(defn duration-text
  [{:keys [start-ms end-ms status]} now]
  (let [duration (max 0 (- (or end-ms now) start-ms))
        hours (quot duration 3600000)
        minutes (quot (mod duration 3600000) 60000)
        seconds (quot (mod duration 60000) 1000)
        value (str (when (pos? hours) (str hours "h "))
                   (when (pos? minutes) (str minutes "m "))
                   seconds
                   "s")]
    (str (when (= status :ongoing) "Ongoing · ") value)))

(defn- summary-row
  [db citizen now conversation]
  [(str "<html>"
        (str/replace (inspection/clock-text (:start-ms conversation))
                     #" (\d\d:)"
                     "<br>$1")
        "</html>") (with-text db citizen (:participants conversation))
   (:subject conversation) (duration-text conversation now)])

(defn detail-content
  [db
   {:keys [start-ms end-ms participants location subject status end-reason turns
           learned]}]
  (let [heading (str (inspection/clock-text start-ms)
                     (when end-ms (str " to " (inspection/clock-text end-ms)))
                     "\n"
                     (participants-text db participants)
                     " · "
                     subject
                     "\nLocation: "
                     location
                     (when (= status :ongoing) "\nOngoing"))
        dialogue (for [{:keys [speaker time-ms text]} turns]
                   (str (town/citizen-name db speaker)
                        " · " (inspection/clock-text time-ms)
                        "\n" text))
        memories
          (for [person participants]
            (str (town/citizen-name db person)
                 "\n"
                 (str/join "\n" (or (seq (learned person)) ["Nothing new."]))))]
    (str/join "\n\n"
              (concat [heading]
                      dialogue
                      (when end-reason [end-reason])
                      (when-not (some #{:caravan} participants)
                        (cons "What they learned" memories))))))

(defn- rows!
  [table db summaries citizen now row-ids]
  (let [ids (mapv :id summaries)
        existing @row-ids]
    (if (= ids existing)
      (when-let [latest (first summaries)]
        (let [duration (duration-text latest now)]
          (when-not (= duration (.getValueAt table 0 3))
            (.setValueAt table duration 0 3))))
      (let [selected (get existing (.getSelectedRow table))
            top (get existing
                     (.rowAtPoint table
                                  (.getLocation (.getVisibleRect table))))]
        (vreset! row-ids ids)
        (theme/rows! table (map #(summary-row db citizen now %) summaries))
        (when (seq ids)
          (let [index (max 0 (.indexOf ids selected))]
            (.setRowSelectionInterval table index index))
          (when top
            (.scrollRectToVisible
              table
              (.getCellRect table (max 0 (.indexOf ids top)) 0 true))))))))

(defn panel
  [current-town citizen]
  (let [table (theme/table ["When" "With" "Subject" "Duration"])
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
        previous (volatile! nil)
        row-ids (volatile! [])
        render-detail
          (fn []
            (let [id (get @row-ids (.getSelectedRow table))
                  selected (when id (town/conversation @current-town id))]
              (when (not= selected @previous)
                (let [viewport (.getViewport detail-scroll)
                      position (if (= id (:id @previous))
                                 (.getViewPosition viewport)
                                 (Point. 0 0))]
                  (.setText
                    detail
                    (if selected (detail-content @current-town selected) ""))
                  (.setCaretPosition detail 0)
                  (.setViewPosition viewport position)
                  (vreset! previous selected)))))
        refresh (fn []
                  (let [db @current-town]
                    (rows! table
                           db
                           (town/conversations db citizen)
                           citizen
                           (town/time-ms db)
                           row-ids)
                    (render-detail)))
        select! (fn [id]
                  (refresh)
                  (let [index (.indexOf ^java.util.List @row-ids id)]
                    (when (>= index 0)
                      (.setRowSelectionInterval table index index)
                      (.scrollRectToVisible
                        table
                        (.getCellRect table index 0 true)))))
        selection-listener (reify
                             javax.swing.event.ListSelectionListener
                               (valueChanged [_ event]
                                 (when (and (not (.getValueIsAdjusting event))
                                            (>= (.getSelectedRow table) 0))
                                   (render-detail))))]
    (.setFont table (theme/font 14))
    (.setRowHeight table 40)
    (doseq [[column width] (map-indexed vector [77 140 111 108])]
      (.setPreferredWidth (.getColumn (.getColumnModel table) column) width))
    (.setPreferredSize table-scroll (Dimension. 440 175))
    (.setPreferredSize detail-scroll (Dimension. 360 315))
    (.setResizeWeight split 0.34)
    (.addListSelectionListener (.getSelectionModel table) selection-listener)
    (refresh)
    {:panel split, :refresh refresh, :select! select!}))
