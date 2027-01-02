(ns learning-lord.desktop.main
  (:require [learning-lord.desktop.domain :as domain]
            [learning-lord.desktop.ledger :as ledger]
            [learning-lord.desktop.atlas :as atlas]
            [learning-lord.desktop.households :as households]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.playback :as playback]
            [learning-lord.desktop.staff :as staff]
            [learning-lord.desktop.taxes :as taxes]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Dimension FlowLayout)
           (java.awt.event ActionListener ComponentAdapter WindowAdapter)
           (javax.swing BorderFactory
                        ButtonGroup
                        JFrame
                        JPanel
                        JToggleButton
                        JOptionPane
                        SwingUtilities
                        Timer
                        WindowConstants)))

(defn- strip
  []
  (doto (JPanel. (FlowLayout. FlowLayout/LEFT 4 5)) (.setBackground theme/ink)))

(defn workspace
  [frame state restart!]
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
        navigate (volatile! nil)
        pause-button (volatile! nil)
        shown-failure (volatile! nil)
        drawing (atom {})
        land (doto (JToggleButton. "Land")
               (.setEnabled (boolean (seq (town/plots @current)))))
        map-panel (atlas/panel current selected #(@navigate %) drawing)
        root (doto (JPanel. (BorderLayout.))
               (.add toolbar BorderLayout/NORTH)
               (.add body BorderLayout/CENTER)
               (.setPreferredSize (Dimension. 1220 780)))]
    (letfn
      [(show! [title page sidebar?]
         (when-not sidebar? (vreset! selected {}))
         (when page (.setSelected land false) (reset! drawing {}))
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
       (open! [selection]
         (vreset! selected selection)
         (show! (cond (:name selection) "Citizen"
                      (:household selection) "Household"
                      :else "Households")
                (households/record current selection open!)
                true))
       (refresh! []
         (let [{:keys [db failure rate]} @state
               now (System/nanoTime)]
           (when (and failure (not (identical? failure @shown-failure)))
             (vreset! shown-failure failure)
             (when (= :pause rate)
               (when-let [button @pause-button] (.setSelected button true)))
             (JOptionPane/showMessageDialog frame
                                            (:message failure)
                                            (:title failure)
                                            JOptionPane/ERROR_MESSAGE))
           (when-not (identical? db @current)
             (vreset! current db)
             (.setText clock (inspection/clock-text (town/time-ms db)))
             (when (.isShowing map-panel)
               (let [next-markers [(town/plots db) (town/caravan-position db)
                                   (quot (town/time-ms db) 60000)
                                   (mapv (juxt :name :position :activity)
                                     (town/peasants db))]]
                 (when (not= next-markers @markers)
                   (vreset! markers next-markers)
                   (.repaint map-panel)))))
           (when (> (- now @last-refresh) 250000000)
             (vreset! last-refresh now)
             (when-let [refresh (:refresh @record)] (refresh)))))]
      (vreset! navigate #(if (seq %) (open! %) (show! nil nil false)))
      (doseq [[title open sidebar?]
                [["Trade ledger" #(hash-map :panel (ledger/panel (:db @state)))
                  false] ["Market" #(inspection/market current) false]]]
        (.add pages (theme/button title #(show! title (open) sidebar?))))
      (.add pages (theme/button "Households" #(open! {})))
      (.add pages
            (theme/control
              land
              (fn []
                (show! nil nil false)
                (reset! drawing (if (.isSelected land)
                                  {:finish #(domain/grant! frame state %)}
                                  {}))
                (.repaint map-panel))))
      (.add pages (theme/button "Treasury" #(domain/treasury! frame state)))
      (.add pages (theme/button "Estate" #(domain/estate! frame state)))
      (.add pages
            (theme/button "Estate staff"
                          (fn []
                            (show! "Estate staff"
                                   (staff/panel
                                     current
                                     (fn [update-db]
                                       (try (locking state
                                              (swap! state update :db update-db)
                                              (vreset! current (:db @state)))
                                            (catch clojure.lang.ExceptionInfo ex
                                              (JOptionPane/showMessageDialog
                                                frame
                                                (.getMessage ex)
                                                "Estate staff"
                                                JOptionPane/WARNING_MESSAGE))))
                                     (fn [message]
                                       (JOptionPane/showMessageDialog
                                         frame
                                         message
                                         "Estate staff"
                                         JOptionPane/WARNING_MESSAGE)))
                                   false))))
      (.add pages
            (theme/button "Taxes" #(show! "Taxes" (taxes/panel state) false)))
      (.add pages
            (theme/button "Caravan trade"
                          #(domain/caravan-permissions! frame state)))
      (let [button (javax.swing.JButton. "Dump town")]
        (.add pages
              (theme/control button
                             #(inspection/dump-town
                                frame
                                button
                                (fn [] (playback/snapshot! state))))))
      (.add pages (theme/button "Restart" restart!))
      (doseq [[text rate] [["Pause" :pause] ["1×" 1] ["5×" 5] ["10×" 10]
                           ["FF" :ff] ["FFF" :fff]]]
        (let [button (theme/control (JToggleButton. text (= rate 1))
                                    #(playback/rate! state rate))]
          (when (= rate :pause) (vreset! pause-button button))
          (.add group button)
          (.add speeds button))) (.add toolbar pages BorderLayout/WEST)
      (.add toolbar clock BorderLayout/CENTER)
      (.add toolbar speeds BorderLayout/EAST)
      (.addComponentListener
        root
        (proxy [ComponentAdapter] []
          (componentResized [_]
            (let [minimum (+ 32
                             (reduce +
                               (map #(.width (.getPreferredSize %))
                                 [pages clock speeds])))
                  location (if (< (.getWidth root) minimum)
                             BorderLayout/NORTH
                             BorderLayout/WEST)]
              (when-not (= location
                           (.getConstraints (.getLayout toolbar) pages))
                (.add toolbar pages location)
                (.revalidate toolbar)))))) (show! nil nil false)
      {:panel root, :refresh refresh!})))

(defn- new-town [] (town/expanded-town 4 0 (rand-int Integer/MAX_VALUE)))

(defn- show-town
  [initial-town]
  (let [frame (JFrame. "Learning Lord")
        restarting? (volatile! false)
        {:keys [state stop]} (playback/start! initial-town)
        {:keys [panel refresh]} (workspace frame
                                           state
                                           #(do (vreset! restarting? true)
                                                (.dispose frame)))
        timer (Timer. 33
                      (reify
                        ActionListener
                          (actionPerformed [_ _] (refresh))))]
    (doto frame
      (.setDefaultCloseOperation WindowConstants/DISPOSE_ON_CLOSE)
      (.addWindowListener (proxy [WindowAdapter] []
                            (windowClosed [_]
                              (.stop timer)
                              (stop)
                              (when @restarting? (show-town (new-town))))))
      (.setContentPane panel)
      (.pack)
      (.setMinimumSize (Dimension. 990 550))
      (.setVisible true))
    (.start timer)))

(defn -main [& _] (SwingUtilities/invokeLater #(show-town (new-town))))
