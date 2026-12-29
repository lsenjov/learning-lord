(ns learning-lord.desktop.households
  (:require [clojure.string :as str]
            [learning-lord.desktop.cartography :as cart]
            [learning-lord.desktop.conversations :as conversations]
            [learning-lord.desktop.heraldry :as heraldry]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.knowledge :as knowledge]
            [learning-lord.desktop.plans :as plans]
            [learning-lord.desktop.questions :as questions]
            [learning-lord.desktop.skills :as skills]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import
    (java.awt BorderLayout Dimension GridBagConstraints GridBagLayout Insets)
    (java.util Locale)
    (javax.swing Box BoxLayout JComponent JPanel JTabbedPane SwingConstants)))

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

(defn- agreement-lines
  [db residents]
  (let [orders (town/advance-orders db residents)]
    (when (seq orders)
      (mapcat (fn [{:keys [buyer seller good quantity fulfilled collected paid
                           reserved deadline-ms status]}]
                [(str (title buyer)
                      " ordered " quantity
                      " " (str/replace (name good) "-" " ")
                      " from " (title seller))
                 (str fulfilled " fulfilled, " collected " collected")
                 (str paid " coins paid, " reserved " reserved")
                 (str (title status)
                      " · due "
                      (inspection/clock-text deadline-ms))])
        (reverse (sort-by (juxt :accepted-ms :id) orders))))))

(defn- durable-item-lines
  [items]
  (if (seq items)
    (map (fn [{:keys [good remaining unit life user holder owner cost]}]
           (str
             (title good)
             (when (some? remaining)
               (str ": " (amount remaining) (when unit (str " " (name unit)))))
             (when (some? life) (str " · life " (amount life)))
             (when user (str " · user " (title user)))
             (when holder (str " · held by " (title holder)))
             (when owner (str " · " (title owner)))
             (when (some? cost) (str " · " (amount cost) " coins"))))
      (sort-by (juxt :good :id) items))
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

(def ^:private economy-rows
  [["Coins"] ["Goods sold" :sales :coins] ["Commissions" :commissions :coins]
   ["Revenue tax" :revenue-tax :coins]
   ["Production materials" :materials :coins]
   ["Net production income" :production-income :coins] ["Food" :food :coins]
   ["Clothing" :clothing :coins] ["Tuition" :tuition :coins]
   ["Housewares" :housewares :coins] ["Construction" :construction :coins]
   ["Wealth tax" :wealth-tax :coins] ["Net cash flow" :cash-flow :coins]
   ["Hours"] ["Production" :production] ["Travel and shopping" :travel]
   ["Blocked" :blocked] ["Idle" :idle] ["Available" :available]
   ["Utilisation" :utilisation :percent] ["Hourly return (coins)"]
   ["Productive" :productive-rate] ["Effective" :effective-rate]])

(defn- percent
  [fraction]
  (String/format Locale/ROOT
                 "%.1f%%"
                 (object-array [(* 100.0 (double fraction))])))

(defn- economy-value
  [value kind]
  (if (nil? value)
    "-"
    (case kind
      :coins (amount value)
      :percent (percent value)
      (String/format Locale/ROOT "%.2f" (object-array [(double value)])))))

(defn- economy-view
  [{:keys [days yesterday rolling]}]
  (let [table (doto (JPanel. (GridBagLayout.)) (.setOpaque false))
        period (str days (if (= days 1) " day" " days"))
        rows (for [[label key kind] economy-rows]
               (if key
                 [label (economy-value (key yesterday) kind)
                  (economy-value (key rolling) kind)]
                 [label]))
        rows (cons ["Household economy" "Yesterday" period] rows)]
    (doseq [[row cells] (map-indexed vector rows)
            :let [header? (or (zero? row) (= 1 (count cells)))]
            [column text] (map-indexed vector cells)]
      (let [constraints (GridBagConstraints.)
            cell (line text)]
        (set! (.gridx constraints) column)
        (set! (.gridy constraints) row)
        (set! (.weightx constraints) (if (zero? column) 1.0 0.0))
        (set! (.fill constraints) GridBagConstraints/HORIZONTAL)
        (set! (.insets constraints) (Insets. (if header? 5 0) 0 0 8))
        (when header?
          (.setForeground cell theme/russet)
          (.setFont cell
                    (.deriveFont (theme/font 14) (int java.awt.Font/BOLD))))
        (when (pos? column) (.setHorizontalAlignment cell SwingConstants/RIGHT))
        (.add table cell constraints)))
    (.setMaximumSize table (Dimension. 360 (.height (.getPreferredSize table))))
    table))

(defn- order-text
  [{:keys [kind carpenter coins]}]
  (str (title (or kind :bed))
       " ordered from "
       (title carpenter)
       " for "
       coins
       " coins"))

(defn- shared-view
  [house home agreements]
  (let [{:keys [coins inventory items bowls water-ml needs needs-bed? bed-site
                order bed-order economy flock processing candles lit-until-ms]}
          house]
    (stack
      (line (str coins " shared coins"))
      (economy-view economy)
      (when (seq agreements) (heading "Advance agreements"))
      (when (seq agreements) (lines agreements))
      (when needs-bed?
        (line (if bed-site "Needs another bed" "No room for another bed")))
      (lines (map #(str "Needs a " (name %)) (remove #{:bed} needs)))
      (lines (map order-text (distinct (keep identity [order bed-order]))))
      (heading "Shared stock")
      (heading "Durable items")
      (lines (durable-item-lines items))
      (when-let [ml (:production-water house)]
        (line (str "Workshop water " ml " ml")))
      (when water-ml (line (str "Water jug: " water-ml " ml")))
      (when bowls (line (str "Bowls: " bowls)))
      (when flock
        (stack (line (str "Flock: " (:sheep flock 0)
                          " sheep · " (:wool-g flock 0)
                          " g wool · capacity " (:capacity flock 0)))
               (when-let [tended (:tended-ms flock)]
                 (line (str "Last tended: " (inspection/clock-text tended))))
               (when-let [reproduction (:reproduction-ms flock)]
                 (line (str "Breeding progress "
                            (quot reproduction 3600000)
                            " hours")))))
      (when (seq processing)
        (lines
          (map (fn [{:keys [good ready-ms]}]
                 (str (title good) " ready " (inspection/clock-text ready-ms)))
            processing)))
      (when (some? candles)
        (line (str "Candles: "
                   candles
                   (when (and lit-until-ms (pos? lit-until-ms))
                     (str " · lit until "
                          (inspection/clock-text lit-until-ms))))))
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
  [db person time agreements]
  (let [{:keys [profession inventory needs breakfast sleep-outcome
                floor-sleep-nights traits motivation benefits resources meals]}
          (town/inspect-citizen db (:name person))
        seconds (quot (long (:social-ms motivation)) 1000)]
    (concat [(str "Profession: " (if profession (title profession) "None"))
             (str "Activity: " (title (:activity person)))]
            (map (fn [[key label]]
                   (str label ": " (need-text (needs key) time)))
              [[:thirst "Thirst"] [:hunger "Hunger"] [:clothing "Clothing"]
               [:sleep "Sleep"]])
            [(str "Social need: " (quot seconds 60) "m " (mod seconds 60) "s")
             (str "Boredom: " (percent (/ (:boredom motivation) 100.0)))
             (str "Stimulation: " (percent (:stimulation motivation)))]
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
            ["Personality"]
            (for [trait [:openness :conscientiousness :extraversion
                         :agreeableness :neuroticism]]
              (str (title trait) ": " (percent (traits trait))))
            (for [[good {:keys [purpose expected-hours-saved uses]}]
                    (sort-by key benefits)]
              (str (title good)
                   (if purpose
                     (str " · "
                          (title purpose)
                          " · "
                          (Math/round (double expected-hours-saved))
                          " h saved over lifetime · "
                          uses
                          " uses")
                     " · purpose unknown")))
            (for [[site {:keys [stock time-ms]}] (sort-by key resources)]
              (str (title site)
                   " · " (long stock)
                   " at " (inspection/clock-text time-ms)))
            (when (seq meals)
              [(str "Recent meals: " (str/join ", " (map title meals)))])
            (when (seq agreements) ["Advance agreements"])
            agreements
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
  [current-town {:keys [person id members arms]} navigate!]
  (let [buttons (mapv (fn [resident]
                        (theme/button (member resident)
                                      #(navigate! {:household id,
                                                   :name (:name resident)})))
                  members)
        body (doto (JPanel. (BorderLayout.)) (.setOpaque false))
        tabs (JTabbedPane.)
        conversations-view (when person
                             (conversations/panel current-town (:name person)))
        questions-view (when person
                         (questions/panel current-town
                                          (:name person)
                                          (fn [id]
                                            (.setSelectedIndex tabs 1)
                                            ((:select! conversations-view)
                                              id))))
        skills-view (when person (skills/panel current-town (:name person)))
        knowledge-view (when person
                         (knowledge/panel current-town (:name person)))
        plans-view (plans/panel current-town id (:name person))]
    (.addTab tabs "Information" body)
    (when person
      (.addTab tabs "Conversations" (:panel conversations-view))
      (.addTab tabs "Questions" (:panel questions-view))
      (.addTab tabs "Skills" (:panel skills-view))
      (.addTab tabs "Knowledge" (:panel knowledge-view)))
    (.addTab tabs "Plans" (:panel plans-view))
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
                   tabs),
     :update!
       (fn [{:keys [house home members details agreements]}]
         (doseq [[button resident] (map vector buttons members)]
           (.setText button (member resident)))
         (.removeAll body)
         (.add body
               (if person (lines details) (shared-view house home agreements))
               BorderLayout/CENTER)
         (.revalidate body)
         (.repaint body)),
     :refresh! #(if (= (.getSelectedComponent tabs) (:panel plans-view))
                  ((:refresh plans-view))
                  (case (.getSelectedIndex tabs)
                    1 ((:refresh conversations-view))
                    2 ((:refresh questions-view))
                    3 ((:refresh skills-view))
                    4 ((:refresh knowledge-view))
                    nil))}))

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
                  :details (vec (person-lines db
                                              person
                                              (town/time-ms db)
                                              (agreement-lines db [citizen])))}
          id (let [house (:household
                           (town/inspect-citizen db (:name (first members))))]
               {:arms arms,
                :id id,
                :members members,
                :agreements (agreement-lines db (map :name members)),
                :house (assoc (or house
                                  {:coins
                                     (get (town/household-balances db) id 0)})
                         :economy (town/household-economy db id)),
                :home (when (:home house) (town/room-layout db (:home house)))})
          :else {:arms arms, :groups (sort-by key groups)})))

(defn record
  [current-town selection navigate!]
  (let [pane (theme/scroll (JPanel.))
        previous (volatile! nil)
        update-view (volatile! nil)
        refresh-view (volatile! nil)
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
                                     (record-view current-town data navigate!))]
                          (.setViewportView pane (:panel view))
                          (vreset! update-view (:update! view))
                          (vreset! refresh-view (:refresh! view))))
                      (@update-view data)
                      (vreset! previous data)
                      nil)
                    (when @refresh-view (@refresh-view))))]
    (refresh)
    {:panel (doto (JPanel. (BorderLayout.))
              (.setPreferredSize (Dimension. 390 560))
              (.add pane BorderLayout/CENTER)),
     :refresh refresh}))
