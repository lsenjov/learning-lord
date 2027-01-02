(ns learning-lord.desktop.staff
  (:require [clojure.string :as str]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Dimension FlowLayout)
           (java.awt.event ActionListener)
           (javax.swing Box BoxLayout JComboBox JPanel JTextField)))

(def ^:private priorities [:high :low :off])
(def ^:private duty-keys [:hiring :water])

(defn- title
  [value]
  (if value
    (-> (name value)
        (str/replace #"-" " ")
        str/capitalize)
    "None"))

(defn- label [text] (doto (theme/label text) (.setForeground theme/ink)))

(defn- row
  [& components]
  (let [panel (JPanel. (FlowLayout. FlowLayout/LEFT 5 2))]
    (.setOpaque panel false)
    (doseq [component components] (.add panel ^java.awt.Component component))
    panel))

(defn- stack
  [& components]
  (let [panel (JPanel.)]
    (.setLayout panel (BoxLayout. panel BoxLayout/Y_AXIS))
    (.setOpaque panel false)
    (.setMaximumSize panel (Dimension. 600 Integer/MAX_VALUE))
    (doseq [component components]
      (.setAlignmentX ^java.awt.Component component 0.0)
      (.add panel ^java.awt.Component component)
      (.add panel (Box/createVerticalStrut 4)))
    panel))

(defn- duty-control [] (JComboBox. (into-array String (map title priorities))))

(defn- duties-from
  [controls]
  (into {}
        (for [[duty control] controls]
          [duty
           (keyword (str/lower-case (.getSelectedItem ^JComboBox control)))])))

(defn- select-duties!
  [controls duties]
  (doseq [[duty control] controls]
    (.setSelectedItem ^JComboBox control (title (get duties duty :off)))))

(defn- duty-lines
  [duties]
  (str/join ", "
            (map (fn [duty]
                   (str (title duty) " " (title (get duties duty :off))))
              duty-keys)))

(defn- request-lines
  [db request candidate]
  (if (and request (= candidate (:candidate request)))
    [(str "Hiring attempt: " (title (:status request))
          " · recruiter " (town/citizen-name db (:recruiter request)))
     (str "Wage cap: " (:cap request)
          " coins · duties " (duty-lines (:duties request)))]
    ["Hiring attempt: None for this candidate"]))

(defn- shift-lines
  [heading shift now]
  (if shift
    (let [{:keys [start-ms end-ms wage]} shift
          status (cond (< now start-ms) "Scheduled"
                       (< now end-ms) "On duty"
                       :else "Ended")]
      [(str heading
            ": " status
            " · " (inspection/clock-text start-ms)
            " to " (inspection/clock-text end-ms))
       (str "Agreed pay: " wage " coins")])
    [(str heading ": None")]))

(defn- request-hire!
  [current-town apply! show-error! candidates candidate-box cap controls]
  (let [index (.getSelectedIndex ^JComboBox candidate-box)
        wage (parse-long (str/trim (.getText ^JTextField cap)))
        duties (duties-from controls)]
    (cond (neg? index) (show-error! "Choose a resident to hire.")
          (or (nil? wage) (not (pos? wage)))
            (show-error!
              "Enter a whole number greater than zero for the wage cap.")
          (= duties {:hiring :off, :water :off})
            (show-error! "At least one duty must have a priority.")
          :else (apply! (fn [db]
                          (town/request-hire db
                                             (:name (nth candidates index))
                                             duties
                                             wage))))))

(defn- set-worker-duties!
  [current-town apply! worker-box workers controls]
  (let [index (.getSelectedIndex ^JComboBox worker-box)
        worker-id (when-not (neg? index) (:name (nth workers index)))
        worker (some #(when (= worker-id (:name %)) %)
                     (town/staff @current-town))]
    (when (and worker (or (:lord? worker) (:shift worker) (:next-shift worker)))
      (apply! (fn [db]
                (town/set-duties db worker-id (duties-from controls)))))))

(defn panel
  [current-town apply! show-error!]
  (let [workers (vec (sort-by (complement :lord?) (town/staff @current-town)))
        candidates (vec (remove :lord? workers))
        people-box #(JComboBox. (theme/named-choices (map :name %)
                                                     (partial town/citizen-name
                                                              @current-town)))
        candidate-box (people-box candidates)
        worker-box (people-box workers)
        cap (JTextField. "160" 5)
        hire-controls (into {}
                            (map (fn [duty] [duty (duty-control)]) duty-keys))
        worker-controls (into {}
                              (map (fn [duty] [duty (duty-control)]) duty-keys))
        candidate-details (stack)
        worker-details (stack)
        loaded-duties (volatile! nil)
        hire-action (fn []
                      (request-hire! current-town
                                     apply!
                                     show-error!
                                     candidates
                                     candidate-box
                                     cap
                                     hire-controls))
        worker-action (fn []
                        (set-worker-duties! current-town
                                            apply!
                                            worker-box
                                            workers
                                            worker-controls))
        hire-button (theme/button "Request hire" hire-action)
        duties-button (theme/button "Set duties" worker-action)
        root (stack (label "Request tomorrow's 8am to noon shift")
                    (row (label "Hire") candidate-box (label "Wage cap") cap)
                    (row (label "Hiring")
                         (get hire-controls :hiring)
                         (label "Water")
                         (get hire-controls :water)
                         hire-button)
                    candidate-details
                    (label "Inspect estate staff")
                    (row (label "Worker")
                         worker-box
                         (label "Hiring")
                         (get worker-controls :hiring)
                         (label "Water")
                         (get worker-controls :water)
                         duties-button)
                    worker-details)
        refresh-display
          (fn []
            (let [report (town/staff @current-town)
                  request (some :request report)
                  candidate (when (not (neg? (.getSelectedIndex candidate-box)))
                              (:name (nth candidates
                                          (.getSelectedIndex candidate-box))))
                  worker-id (when (not (neg? (.getSelectedIndex worker-box)))
                              (:name (nth workers
                                          (.getSelectedIndex worker-box))))
                  worker (some #(when (= worker-id (:name %)) %) report)
                  now (town/time-ms @current-town)]
              (when (and worker
                         (= worker-id (:worker @loaded-duties))
                         (not= (:duties worker) (:duties @loaded-duties)))
                (select-duties! worker-controls (:duties worker))
                (vreset! loaded-duties
                         {:worker worker-id, :duties (:duties worker)}))
              (.removeAll candidate-details)
              (doseq [text (request-lines @current-town request candidate)]
                (.add candidate-details (row (label text))))
              (.removeAll worker-details)
              (if worker
                (do (doseq [text (concat
                                   (shift-lines "Shift" (:shift worker) now)
                                   (when-let [shift (:next-shift worker)]
                                     (conj (shift-lines "Next shift" shift now)
                                           (str "Next shift duties: "
                                                (duty-lines (:duties shift)))))
                                   [(str "Current activity: "
                                         (title (:activity worker)))])]
                      (.add worker-details (row (label text))))
                    (.setEnabled duties-button
                                 (boolean (or (:lord? worker)
                                              (:shift worker)
                                              (:next-shift worker)))))
                (.setEnabled duties-button false))
              (.revalidate candidate-details)
              (.revalidate worker-details)
              (.repaint candidate-details)
              (.repaint worker-details)))
        select-worker (fn []
                        (let [index (.getSelectedIndex worker-box)]
                          (when-not (neg? index)
                            (let [worker-id (:name (nth workers index))
                                  worker (some #(when (= worker-id (:name %)) %)
                                               (town/staff @current-town))]
                              (select-duties! worker-controls (:duties worker))
                              (vreset! loaded-duties
                                       {:worker worker-id,
                                        :duties (:duties worker)})))
                          (refresh-display)))
        refresh (fn [] (refresh-display))]
    (select-duties! hire-controls {:hiring :high, :water :low})
    (when-let [candidate (:candidate (some :request workers))]
      (.setSelectedIndex candidate-box
                         (.indexOf (mapv :name candidates) candidate)))
    (.addActionListener candidate-box
                        (reify
                          ActionListener
                            (actionPerformed [_ _] (refresh-display))))
    (.addActionListener worker-box
                        (reify
                          ActionListener
                            (actionPerformed [_ _] (select-worker))))
    (select-worker)
    {:panel (theme/scroll (doto (JPanel. (BorderLayout.))
                            (.setOpaque false)
                            (.add root BorderLayout/NORTH))),
     :refresh refresh}))
