(ns learning-lord.desktop.questions
  (:require [clojure.string :as str]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Dimension Insets Point)
           (javax.swing JComboBox JPanel JSplitPane JTextArea)))

(defn- status-text
  [status]
  (-> (name status)
      (str/replace #"-" " ")
      str/capitalize))

(defn- row
  [question]
  [(:subject question) (inspection/clock-text (:since-ms question))
   (:asked question) (status-text (:status question))])

(defn- person-text
  [person]
  (-> (name person)
      (str/replace #"-" " ")
      str/capitalize))

(defn- detail-text
  [{:keys [text since-ms reason importance asked attempts closed-reason]}]
  (str text
       "\nSince "
       (inspection/clock-text since-ms)
       "\n\nWhy it arose\n"
       reason
       "\n\nImportance\n"
       importance
       "\n\nAsked "
       asked
       " time"
       (when (not= asked 1) "s")
       (when closed-reason (str "\n\nWhy it closed\n" closed-reason))
       (when (seq attempts)
         (str "\n\nAttempts\n"
              (str/join "\n\n"
                        (map (fn [{:keys [asked-ms recipient answer-ms answer
                                          source useful?]}]
                               (str "Asked "
                                    (person-text recipient)
                                    " at "
                                    (inspection/clock-text asked-ms)
                                    (when answer-ms
                                      (str "\nAnswered "
                                           (inspection/clock-text answer-ms)))
                                    (when answer (str "\nAnswer: " answer))
                                    (when source (str "\nSource: " source))
                                    (when (some? useful?)
                                      (str "\nUseful: "
                                           (if useful? "Yes" "No")))))
                          attempts))))))

(defn panel
  [current-town citizen open-conversation!]
  (let [table (theme/table ["Question" "Since" "Asked" "Status"])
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
        conversation-choice (JComboBox.)
        previous (volatile! nil)
        open-button (theme/button
                      "Open conversation"
                      #(when-let [attempt (get (:attempts @previous)
                                               (.getSelectedIndex
                                                 conversation-choice))]
                         (open-conversation! (:conversation attempt))))
        links (doto (JPanel.)
                (.setOpaque false)
                (.setVisible false)
                (.add conversation-choice)
                (.add open-button))
        lower (doto (JPanel. (BorderLayout.))
                (.setOpaque false)
                (.add detail-scroll BorderLayout/CENTER)
                (.add links BorderLayout/SOUTH))
        split (JSplitPane. JSplitPane/VERTICAL_SPLIT table-scroll lower)
        summaries (volatile! [])
        render-detail
          (fn []
            (let [id (:id (get @summaries (.getSelectedRow table)))
                  question (when id (town/question @current-town id))]
              (when (not= question @previous)
                (let [viewport (.getViewport detail-scroll)
                      same? (= id (:id @previous))
                      selected (when same?
                                 (.getSelectedIndex conversation-choice))
                      position
                        (if same? (.getViewPosition viewport) (Point. 0 0))]
                  (.setText detail (if question (detail-text question) ""))
                  (.setCaretPosition detail 0)
                  (.setViewPosition viewport position)
                  (.removeAllItems conversation-choice)
                  (doseq [{:keys [asked-ms]} (:attempts question)]
                    (.addItem conversation-choice
                              (inspection/clock-text asked-ms)))
                  (when (and
                          selected
                          (< -1 selected (.getItemCount conversation-choice)))
                    (.setSelectedIndex conversation-choice selected))
                  (.setVisible links (boolean (seq (:attempts question))))
                  (vreset! previous question)))))
        refresh
          (fn []
            (let [questions (town/questions @current-town citizen)]
              (when (not= @summaries questions)
                (let [selected (:id (get @summaries (.getSelectedRow table)))]
                  (vreset! summaries questions)
                  (theme/rows! table (map row questions))
                  (when (seq questions)
                    (let [index (max 0
                                     (.indexOf (mapv :id questions) selected))]
                      (.setRowSelectionInterval table index index)))))
              (render-detail)))
        selection-listener (reify
                             javax.swing.event.ListSelectionListener
                               (valueChanged [_ event]
                                 (when (and (not (.getValueIsAdjusting event))
                                            (>= (.getSelectedRow table) 0))
                                   (render-detail))))]
    (.setFont table (theme/font 14))
    (.setRowHeight table 38)
    (doseq [[column width] (map-indexed vector [130 80 52 72])]
      (.setPreferredWidth (.getColumn (.getColumnModel table) column) width))
    (.setPreferredSize table-scroll (Dimension. 360 175))
    (.setPreferredSize detail-scroll (Dimension. 360 250))
    (.setResizeWeight split 0.38)
    (.addListSelectionListener (.getSelectionModel table) selection-listener)
    (refresh)
    {:panel split, :refresh refresh}))
