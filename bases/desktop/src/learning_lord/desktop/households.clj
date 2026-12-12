(ns learning-lord.desktop.households
  (:require [clojure.string :as str]
            [learning-lord.desktop.cartography :as cart]
            [learning-lord.desktop.heraldry :as heraldry]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Dimension)
           (javax.swing Box BoxLayout JComponent JPanel)))

(defn- title
  [value]
  (if value
    (-> (name value)
        (str/replace #"-" " ")
        str/capitalize)
    "None"))

(defn- amount [n] (if (integer? n) (str n) (str (double n))))

(defn- line [text] (doto (theme/label text) (.setForeground theme/ink)))

(defn- stack
  [& contents]
  (let [panel (JPanel.)]
    (.setLayout panel (BoxLayout. panel BoxLayout/Y_AXIS))
    (.setOpaque panel false)
    (.setMaximumSize panel (Dimension. 360 Integer/MAX_VALUE))
    (doseq [content contents
            :when content]
      (.setAlignmentX ^JComponent content 0.0)
      (.add panel ^JComponent content)
      (.add panel (Box/createVerticalStrut 5)))
    panel))

(defn- inventory-lines
  [items]
  (if (seq items)
    (map (fn [[good quantity]] (str (title good) ": " (amount quantity)))
      (sort-by key items))
    ["None"]))

(defn- need-text
  [{:keys [status due-ms wake-ms]} time]
  (case status
    :thirsty "Thirsty"
    :hungry "Hungry"
    :needs-clothes "Needs clothes"
    :needs-sleep "Needs sleep"
    :sleeping (str "Sleeping until " (inspection/clock-text wake-ms))
    (if due-ms
      (let [minutes (max 0 (quot (- due-ms time) 60000))]
        (str "Due in "
             (when (>= minutes 1440) (str (quot minutes 1440) "d "))
             (when (>= minutes 60) (str (mod (quot minutes 60) 24) "h "))
             (mod minutes 60)
             "m"))
      "-")))

(defn- heading
  [text]
  (doto (theme/label text)
    (.setForeground theme/russet)
    (.setFont (.deriveFont (theme/font 19) (int java.awt.Font/BOLD)))))

(defn- lines [strings] (apply stack (map line strings)))

(defn- order-text
  [{:keys [kind carpenter coins]}]
  (str (title (or kind :bed))
       " ordered from "
       (title carpenter)
       " for "
       coins
       " coins"))

(defn- shared-view
  [house home]
  (let [{:keys [coins inventory needs needs-bed? bed-site order bed-order]}
          house]
    (stack
      (line (str coins " shared coins"))
      (when needs-bed?
        (line (if bed-site "Needs another bed" "No room for another bed")))
      (lines (map #(str "Needs a " (name %)) (remove #{:bed} needs)))
      (lines (map order-text (distinct (keep identity [order bed-order]))))
      (heading "Shared stock")
      (lines (inventory-lines inventory))
      (when home
        (stack
          (heading "Property")
          (doto
            (proxy [JPanel] []
              (paintComponent [g]
                (cart/home-preview g home (.getWidth this) (.getHeight this))))
            (.setPreferredSize (Dimension. 348 211))
            (.setMaximumSize (Dimension. 348 211)))
          (line (str (count (cart/rooms home))
                     (if (:rooms home) " rooms" " room")))
          (lines (for [[kind n] (sort-by key
                                         (frequencies (map :kind
                                                        (mapcat :fixtures
                                                          (cart/rooms home)))))]
                   (str (title kind) "  " n))))))))

(defn- person-lines
  [db person time]
  (let [{:keys [profession inventory needs breakfast sleep-outcome
                floor-sleep-nights]}
          (town/inspect-citizen db (:name person))]
    (concat [(str "Profession: " (if profession (title profession) "None"))
             (str "Activity: " (title (:activity person)))]
            (map (fn [[key label]]
                   (str label ": " (need-text (needs key) time)))
              [[:thirst "Thirst"] [:hunger "Hunger"] [:clothing "Clothing"]
               [:sleep "Sleep"]])
            (when breakfast
              [(if (:chair breakfast)
                 "Eating breakfast seated"
                 "Eating breakfast standing")])
            (when-let [{:keys [surface reason night-ms]} sleep-outcome]
              [(str "Last sleep: "
                    (title surface)
                    (when reason (str " (" (title reason) ")"))
                    " at "
                    (inspection/clock-text night-ms))])
            (when (some? floor-sleep-nights)
              [(str "Floor nights: " floor-sleep-nights)])
            (cons "Carried goods" (inventory-lines inventory)))))

(defn- badge
  [design]
  (doto (proxy [JPanel] []
          (paintComponent [g]
            (when design (heraldry/shield g design 24 23 32))))
    (.setOpaque false)
    (.setPreferredSize (Dimension. 46 47))))

(defn- member
  [resident]
  (str (title (:name resident))
       " · " (title (:profession resident))
       " · " (title (:activity resident))))

(defn- household-text
  [id members]
  (str "<html><b>"
       (title id)
       " household</b><br>"
       (str/join "<br>" (map member members))
       "</html>"))

(defn- register-view
  [groups arms navigate!]
  (let [buttons (into {}
                      (for [[id members] groups]
                        [id
                         (doto (theme/button (household-text id members)
                                             #(navigate! {:household id}))
                           (.setHorizontalAlignment
                             javax.swing.SwingConstants/LEFT))]))]
    {:panel (apply stack
              (for [[id members] groups]
                (doto (JPanel. (BorderLayout. 4 0))
                  (.setOpaque false)
                  (.setMaximumSize (Dimension. 362
                                               (+ 44 (* 21 (count members)))))
                  (.add (badge (arms id)) BorderLayout/WEST)
                  (.add (buttons id) BorderLayout/CENTER)))),
     :update! (fn [data]
                (doseq [[id members] (:groups data)]
                  (.setText (buttons id) (household-text id members))))}))

(defn- record-view
  [{:keys [person id members arms]} navigate!]
  (let [buttons (mapv (fn [resident]
                        (theme/button (member resident)
                                      #(navigate! {:household id,
                                                   :name (:name resident)})))
                  members)
        body (doto (JPanel. (BorderLayout.)) (.setOpaque false))]
    {:panel (stack (if person
                     (theme/button "Household" #(navigate! {:household id}))
                     (theme/button "Household register" #(navigate! {})))
                   (doto (JPanel. (BorderLayout.))
                     (.setOpaque false)
                     (.setMaximumSize (Dimension. 355 50))
                     (.add (badge (arms id)) BorderLayout/WEST)
                     (.add (heading (if person
                                      (title (:name person))
                                      (str (title id) " household")))
                           BorderLayout/CENTER))
                   (apply stack buttons)
                   body),
     :update! (fn [{:keys [house home members details]}]
                (doseq [[button resident] (map vector buttons members)]
                  (.setText button (member resident)))
                (.removeAll body)
                (.add body
                      (if person (lines details) (shared-view house home))
                      BorderLayout/CENTER)
                (.revalidate body)
                (.repaint body))}))

(defn- display
  [db {id :household, citizen :name}]
  (let [people (sort-by
                 :name
                 (map #(select-keys % [:name :profession :activity :household])
                   (town/peasants db)))
        groups (group-by :household people)
        arms (:arms (cart/landscape db))
        members (groups id)
        person (some #(when (= citizen (:name %)) %) members)]
    (cond person {:arms arms,
                  :id id,
                  :person person,
                  :details (vec (person-lines db person (town/time-ms db)))}
          id (let [house (:household
                           (town/inspect-citizen db (:name (first members))))]
               {:arms arms,
                :id id,
                :members members,
                :house (or house
                           {:coins (get (town/household-balances db) id 0)}),
                :home (when (:home house) (town/room-layout db (:home house)))})
          :else {:arms arms, :groups (sort-by key groups)})))

(defn record
  [current-town selection navigate!]
  (let [pane (theme/scroll (JPanel.))
        previous (volatile! nil)
        update-view (volatile! nil)
        refresh (fn []
                  (let [data (display @current-town selection)]
                    (when (not= @previous data)
                      (when (or (nil? @previous)
                                (not= (:arms @previous) (:arms data))
                                (not= (map :name (:members data))
                                      (map :name (:members @previous))))
                        (let [view (if (:groups data)
                                     (register-view (:groups data)
                                                    (:arms data)
                                                    navigate!)
                                     (record-view data navigate!))]
                          (.setViewportView pane (:panel view))
                          (vreset! update-view (:update! view))))
                      (@update-view data)
                      (vreset! previous data)
                      nil)))]
    (refresh)
    {:panel (doto (JPanel. (BorderLayout.))
              (.setPreferredSize (Dimension. 390 560))
              (.add pane BorderLayout/CENTER)),
     :refresh refresh}))
