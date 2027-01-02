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

(def ^:private stack-width 360)

(defn- information-line
  [text]
  (let [label (line text)]
    (when (> (.width (.getPreferredSize label)) stack-width)
      ;; Swing scales CSS pixels, but points match its layout units.
      (.setText label
                (str "<html><div style='width:"
                     stack-width
                     "pt'>"
                     (str/escape text {\& "&amp;", \< "&lt;", \> "&gt;"})
                     "</div></html>")))
    label))

(defn- stack
  [& contents]
  (let [panel (JPanel.)]
    (.setLayout panel (BoxLayout. panel BoxLayout/Y_AXIS))
    (.setOpaque panel false)
    (.setMaximumSize panel (Dimension. stack-width Integer/MAX_VALUE))
    (doseq [content contents
            :when content]
      (.setAlignmentX ^JComponent content 0.0)
      (.add panel ^JComponent content)
      (.add panel (Box/createVerticalStrut 5)))
    panel))

(defn- inventory-lines
  [items]
  (if (seq items)
    (map (fn [[good quantity]]
           (str
             (if (town/meal? good) (town/meal-label {:good good}) (title good))
             ": "
             (if (town/meal? good)
               (str (amount (/ quantity 600.0)) " portions (" quantity " kcal)")
               (amount quantity))))
      (sort-by key items))
    ["None"]))

(defn- lot-lines
  [lots]
  (for [[good batches] (sort-by key lots)
        lot batches]
    (str (town/meal-label lot)
         ": "
         (String/format Locale/ROOT
                        "%.2f"
                        (object-array [(/ (double (:kcal lot 0)) 600.0)]))
         " portions ("
         (:kcal lot 0)
         " kcal, "
         (:grams lot 0)
         " g)")))

(defn- duration-text
  [milliseconds]
  (let [seconds (quot (long (max 0 milliseconds)) 1000)
        hours (quot seconds 3600)
        minutes (mod (quot seconds 60) 60)
        seconds (mod seconds 60)]
    (str (when (pos? hours) (str hours "h "))
         (when (or (pos? hours) (pos? minutes)) (str minutes "m "))
         seconds
         "s")))

(defn- durable-item-lines
  [db items]
  (if (seq items)
    (map (fn [{:keys [good remaining unit life user holder owner cost]}]
           (str
             (title good)
             (when (some? remaining)
               (str ": " (amount remaining) (when unit (str " " (name unit)))))
             (when (some? life) (str " · life " (amount life)))
             (when user (str " · user " (town/citizen-name db user)))
             (when holder
               (str " · held by "
                    (if user
                      (town/citizen-name db holder)
                      (town/household-name db holder))))
             (when owner (str " · " (town/household-name db owner)))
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
   ["Revenue tax" :revenue-tax :coins] ["Export tariff" :export-tariff :coins]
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
  [db {:keys [kind carpenter coins]}]
  (str (title (or kind :bed))
       " ordered from "
       (town/citizen-name db carpenter)
       " for "
       coins
       " coins"))

(defn- shared-view
  [db house home]
  (let [{:keys [coins inventory items bowls water-ml needs needs-bed? bed-site
                order bed-order economy flock processing candles lit-until-ms]}
          house]
    (stack
      (line (str coins " shared coins"))
      (economy-view economy)
      (when needs-bed?
        (line (if bed-site "Needs another bed" "No room for another bed")))
      (lines (map #(str "Needs a " (name %)) (remove #{:bed} needs)))
      (lines (map #(order-text db %)
               (distinct (keep identity [order bed-order]))))
      (heading "Shared stock")
      (lines (inventory-lines inventory))
      (when (seq (:lots house))
        (stack (heading "Physical portions by batch")
               (lines (lot-lines (:lots house)))))
      (heading "Durable items")
      (lines (durable-item-lines db items))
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
                floor-sleep-nights traits motivation benefits resources meals
                techniques products ideas experiments project remaining-work-ms
                meal-history lots household]}
          (town/inspect-citizen db (:name person))
        seconds (quot (long (:social-ms motivation)) 1000)]
    (concat
      [(str "Profession: " (if profession (title profession) "None"))
       (str "Activity: " (title (:activity person)))]
      (map (fn [[key label]] (str label ": " (need-text (needs key) time)))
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
      (for [trait [:openness :conscientiousness :extraversion :agreeableness
                   :neuroticism]]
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
      (when (seq meal-history)
        (concat ["Meal history"]
                (for [{:keys [ingredients good kcal grams prepared-ms]}
                        meal-history]
                  (str (town/meal-label {:good good, :ingredients ingredients})
                       " · " kcal
                       " kcal · " grams
                       " g · " (inspection/clock-text prepared-ms)))))
      (when (seq techniques)
        (concat ["Techniques"]
                (for [[technique {:keys [state progress-ms required-ms]}]
                        (sort-by key techniques)]
                  (str (title technique)
                       ": "
                       (title state)
                       (when (= state :learning)
                         (str " · " (duration-text progress-ms)
                              " / " (duration-text required-ms)))))))
      (when (seq products)
        [(str "Recognised goods: "
              (str/join ", " (map title (sort products))))])
      (when (seq ideas)
        (concat ["Ideas and evidence"]
                (for [[method {:keys [missing evidence]}] (sort-by key ideas)]
                  (str (title method)
                       " · missing " (title (second missing))
                       " · evidence " (str/join ", "
                                                (map title (sort evidence)))))))
      (when (seq experiments)
        (concat ["Experiments"]
                (for [[method {:keys [success? failures]}]
                        (sort-by key experiments)]
                  (str (title method)
                       " · "
                       (if success? "succeeded" "failed")
                       (when failures (str " · " failures " failures"))))))
      (when project
        [(str "Project: " (title (:method project))
              " · stage " (inc (:index project 0))
              "/" (count (:stages project)))])
      (when remaining-work-ms
        [(str "Remaining work: " (duration-text remaining-work-ms))])
      (cons "Carried goods"
            (concat (inventory-lines inventory)
                    (when (seq lots)
                      (cons "Physical portions by batch" (lot-lines lots)))))
      (when (seq (:lots household))
        (cons "Shared portions by batch" (lot-lines (:lots household)))))))

(defn- badge
  [design]
  (doto (proxy [JPanel] []
          (paintComponent [g]
            (when design (heraldry/shield g design 24 23 32))))
    (.setOpaque false)
    (.setPreferredSize (Dimension. 46 47))))

(defn- member
  [db resident]
  (str (town/citizen-name db (:name resident))
       " · " (title (:profession resident))
       " · " (title (:activity resident))))

(defn- household-text
  [db id members]
  (str "<html><b>"
       (town/household-name db id)
       " household</b><br>"
       (str/join "<br>" (map #(member db %) members))
       "</html>"))

(defn- register-view
  [db groups arms navigate!]
  (let [buttons (into {}
                      (for [[id members] groups]
                        [id
                         (doto (theme/button (household-text db id members)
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
                  (.setText (buttons id) (household-text db id members))))}))

(defn- record-view
  [current-town db {:keys [person id members arms]} navigate!]
  (let [buttons (mapv (fn [resident]
                        (theme/button (member db resident)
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
                                      (town/citizen-name db (:name person))
                                      (str (town/household-name db id)
                                           " household")))
                           BorderLayout/CENTER))
                   (apply stack buttons)
                   tabs),
     :update! (fn [{:keys [house home members details]}]
                (doseq [[button resident] (map vector buttons members)]
                  (.setText button (member db resident)))
                (.removeAll body)
                (.add body
                      (if person
                        (apply stack (map information-line details))
                        (shared-view @current-town house home))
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
                  :details (vec (person-lines db person (town/time-ms db)))}
          id (let [house (:household
                           (town/inspect-citizen db (:name (first members))))]
               {:arms arms,
                :id id,
                :members members,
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
                                     (register-view @current-town
                                                    (:groups data)
                                                    (:arms data)
                                                    navigate!)
                                     (record-view current-town
                                                  @current-town
                                                  data
                                                  navigate!))]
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
