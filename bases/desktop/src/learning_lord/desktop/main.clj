(ns learning-lord.desktop.main
  (:require [clojure.string :as str]
            [learning-lord.desktop.atlas :as atlas]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.playback :as playback]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Dimension FlowLayout)
           (java.awt.event ActionListener WindowAdapter)
           (javax.swing BorderFactory
                        ButtonGroup
                        JFrame
                        JPanel
                        JScrollPane
                        JTable
                        JTextArea
                        JToggleButton
                        SwingUtilities
                        Timer
                        WindowConstants)))

(defn- trade-record
  [town]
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
    {:panel panel}))

(defn- strip
  []
  (doto (JPanel. (FlowLayout. FlowLayout/LEFT 4 5)) (.setBackground theme/ink)))

(defn workspace
  [frame state]
  (let [current (volatile! (:db @state))
        selected (volatile! {})
        record (volatile! nil)
        body (JPanel. (BorderLayout.))
        toolbar (doto (JPanel. (BorderLayout.)) (.setBackground theme/ink))
        pages (strip)
        speeds (strip)
        clock (doto (theme/label (inspection/clock-text (town/time-ms
                                                          @current)))
                (.setHorizontalAlignment javax.swing.SwingConstants/CENTER)
                (.setForeground theme/paper))
        group (ButtonGroup.)
        last-refresh (volatile! 0)
        markers (volatile! nil)
        map-panel (atlas/panel current selected #(vreset! selected %))
        root (doto (JPanel. (BorderLayout.))
               (.add toolbar BorderLayout/NORTH)
               (.add body BorderLayout/CENTER)
               (.setPreferredSize (Dimension. 1220 780)))]
    (letfn
      [(show! [title page sidebar?]
         (vreset! record page)
         (.removeAll body)
         (when (or sidebar? (nil? page))
           (.add body map-panel BorderLayout/CENTER))
         (when page
           (let [heading (doto (theme/label title) (.setFont (theme/font 25)))
                 bar (doto (JPanel. (BorderLayout.))
                       (.setOpaque false)
                       (.add heading BorderLayout/WEST)
                       (.add (theme/button "Close" #(show! nil nil false))
                             BorderLayout/EAST))
                 panel (doto (JPanel. (BorderLayout. 0 8))
                         (.setBackground theme/paper)
                         (.setBorder (BorderFactory/createEmptyBorder 10 12
                                                                      12 12))
                         (.add bar BorderLayout/NORTH)
                         (.add (:panel page) BorderLayout/CENTER))]
             (.add body
                   panel
                   (if sidebar? BorderLayout/EAST BorderLayout/CENTER))))
         (.revalidate body)
         (.repaint body))
       (refresh! []
         (let [db (:db @state)
               now (System/nanoTime)]
           (when-not (identical? db @current)
             (vreset! current db)
             (.setText clock (inspection/clock-text (town/time-ms db)))
             (when (.isShowing map-panel)
               (let [next-markers [(quot (town/time-ms db) 60000)
                                   (mapv (juxt :name :position :activity)
                                     (town/peasants db))]]
                 (when (not= next-markers @markers)
                   (vreset! markers next-markers)
                   (.repaint map-panel)))))
           (when (> (- now @last-refresh) 250000000)
             (vreset! last-refresh now)
             (when-let [refresh (:refresh @record)] (refresh)))))]
      (doseq [[title open sidebar?]
                [["Trade ledger" #(trade-record (:db @state)) false]
                 ["Market" #(inspection/market current) false]
                 ["Citizens" #(inspection/citizens current) true]]]
        (.add pages (theme/button title #(show! title (open) sidebar?))))
      (let [button (javax.swing.JButton. "Dump town")]
        (.add pages
              (theme/control
                button
                #(inspection/dump-town frame button (:db @state)))))
      (doseq [[text rate] [["Pause" :pause] ["1×" 1] ["5×" 5] ["10×" 10]
                           ["FF" :ff] ["FFF" :fff]]]
        (let [button (theme/control (JToggleButton. text (= rate 1))
                                    #(playback/rate! state rate))]
          (.add group button)
          (.add speeds button))) (.add toolbar pages BorderLayout/WEST)
      (.add toolbar clock BorderLayout/CENTER)
      (.add toolbar speeds BorderLayout/EAST) (show! nil nil false)
      {:panel root, :refresh refresh!})))

(defn- show-town
  [initial-town]
  (let [frame (JFrame. "Learning Lord")
        {:keys [state stop]} (playback/start! initial-town)
        {:keys [panel refresh]} (workspace frame state)
        timer (Timer. 33
                      (reify
                        ActionListener
                          (actionPerformed [_ _] (refresh))))]
    (doto frame
      (.setDefaultCloseOperation WindowConstants/DISPOSE_ON_CLOSE)
      (.addWindowListener (proxy [WindowAdapter] []
                            (windowClosed [_] (.stop timer) (stop))))
      (.setContentPane panel)
      (.pack)
      (.setMinimumSize (Dimension. 990 550))
      (.setVisible true))
    (.start timer)))

(defn -main [& _] (SwingUtilities/invokeLater #(show-town (town/initial-town))))
