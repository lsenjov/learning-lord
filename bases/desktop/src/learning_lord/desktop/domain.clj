(ns learning-lord.desktop.domain
  (:require [clojure.string :as str]
            [learning-lord.desktop.cartography :as cart]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Dimension GridLayout)
           (java.awt.event ActionListener)
           (javax.swing DefaultComboBoxModel
                        JCheckBox
                        JComboBox
                        JTextField
                        JOptionPane
                        Timer
                        JPanel)))

(defn- choices
  [items]
  (DefaultComboBoxModel. (to-array (map (comp str/capitalize name) items))))

(defn- choice [items] (JComboBox. (choices items)))

(defn- form
  [rows]
  (let [panel (JPanel. (GridLayout. 0 2 8 6))]
    (doseq [[label field] rows]
      (.add panel (theme/label label))
      (.add panel field))
    panel))

(defn- confirm
  [parent title panel]
  (= JOptionPane/OK_OPTION
     (JOptionPane/showConfirmDialog parent
                                    panel
                                    title
                                    JOptionPane/OK_CANCEL_OPTION
                                    JOptionPane/PLAIN_MESSAGE)))

(defn- change!
  [parent state f & args]
  (try (locking state (apply swap! state update :db f args))
       (catch clojure.lang.ExceptionInfo ex
         (JOptionPane/showMessageDialog parent
                                        (.getMessage ex)
                                        "Domain"
                                        JOptionPane/WARNING_MESSAGE))))

(defn- quantity
  [parent title panel input limit]
  (when (confirm parent title panel)
    (let [n (parse-long (str/trim (.getText input)))]
      (if (and n (<= 1 n limit))
        n
        (do (JOptionPane/showMessageDialog
              parent
              (str "Enter a whole number from 1 to " limit "."))
            (recur parent title panel input limit))))))

(defn grant!
  [frame state rect]
  (let [households (vec (sort (keys (town/household-balances (:db @state)))))
        owner (choice households)
        profession (choice town/professions)
        size (JTextField. "1")]
    (.addItem owner "New household")
    (when (confirm frame "Grant land" (form [["Household" owner]]))
      (if-let [id (get households (.getSelectedIndex owner))]
        (change! frame state town/grant id rect)
        (when-let [n (quantity frame
                               "New household"
                               (form [["Profession" profession]
                                      ["Members" size]])
                               size
                               town/max-members)]
          (change! frame
                   state
                   town/settle
                   rect
                   (nth town/professions (.getSelectedIndex profession))
                   n))))))

(defn- room-name
  [home id]
  (if id (str "Room " (inc (.indexOf (mapv :id (cart/rooms home)) id))) "None"))

(defn- warehouse-rows
  [db]
  (when-let [home (first (filter #(= town/estate-id (:owner %))
                           (town/room-layouts db)))]
    (let [{:keys [room capacity-grams used-grams reserved-grams pending]}
            (town/warehouse db)]
      (concat [["Warehouse" (theme/label (room-name home room))]
               ["Used / capacity"
                (theme/label (str used-grams " / " capacity-grams " g"))]
               ["Reserved" (theme/label (str reserved-grams " g"))]]
              (for [[payer goods] (sort-by key pending)
                    [good n] (sort-by key goods)]
                [(str "Pending · " (str/capitalize (name payer)))
                 (theme/label (str n " " (name good)))])))))

(defn- treasury-form
  [rows]
  (let [panel (form rows)]
    (if (> (count rows) 15)
      (doto (theme/scroll panel) (.setPreferredSize (Dimension. 540 470)))
      panel)))

(defn treasury!
  [frame state]
  (let [db (:db @state)
        balances (town/treasury db)
        {:keys [imports exports]} (town/tariff-receipts db)
        goods (vec (sort (keys balances)))
        owners (vec (sort (keys (town/household-balances db))))
        others (filterv #(not= town/estate-id %) owners)
        good (choice goods)
        item #(goods (.getSelectedIndex good))
        recipients #(if (= :coins (item)) others owners)
        recipient (choice (recipients))
        amount (JTextField. "1")
        rows (concat
               (warehouse-rows db)
               (for [item goods]
                 [(str/capitalize (name item)) (theme/label (balances item))])
               [["Import tariffs collected" (theme/label imports)]
                ["Export tariffs collected" (theme/label exports)]
                ["Household" recipient] ["Grant" good] ["Quantity" amount]])]
    (.addActionListener good
                        (reify
                          java.awt.event.ActionListener
                            (actionPerformed [_ _]
                              (let [selected (.getSelectedItem recipient)]
                                (.setModel recipient (choices (recipients)))
                                (.setSelectedItem recipient selected)))))
    (when (seq owners)
      (when-let [n (quantity frame
                             "Treasury and warehouse"
                             (treasury-form rows)
                             amount
                             Long/MAX_VALUE)]
        (change! frame
                 state
                 town/give
                 ((recipients) (.getSelectedIndex recipient))
                 (item)
                 n)))))

(defn- scope-title
  [scope]
  (if (= :domain scope)
    "Domain"
    (str/join " - " (map (comp str/capitalize name) scope))))

(defn- display-name
  [id]
  (-> id
      name
      (str/replace "-" " ")
      str/capitalize))

(defn caravan-permissions!
  [frame state]
  (let [goods town/caravan-goods
        choice (JComboBox. (to-array (map display-name goods)))]
    (when (confirm frame "Citizen caravan trade" (form [["Good" choice]]))
      (let [good (goods (.getSelectedIndex choice))
            db (:db @state)
            imports (JCheckBox. "Allow imports"
                                (town/caravan-allowed? db nil good :import))
            exports (JCheckBox. "Allow exports"
                                (town/caravan-allowed? db nil good :export))]
        (when (confirm frame
                       (str "Citizen caravan trade - " (display-name good))
                       (form [["Caravan sells" imports]
                              ["Caravan buys" exports]]))
          (change! frame
                   state
                   town/set-caravan-permissions
                   good
                   (.isSelected imports)
                   (.isSelected exports)))))))

(def ^:private tariffs #{:import-tariff :export-tariff})

(defn- edit-policy!
  [frame state scope kind]
  (let [rule (town/policy (:db @state) scope kind)
        rate (JTextField. (some-> (:rate rule (when (tariffs kind) 0))
                                  bigdec
                                  .toPlainString)
                          10)
        goods (:goods rule :all)
        all (JCheckBox. "" (= :all goods))
        items (for [good town/taxable-goods]
                [good
                 (JCheckBox. "" (and (set? goods) (contains? goods good)))])
        panel (form (concat [["Rate (%)" rate]]
                            (when (= kind :socage)
                              (cons ["All goods" all]
                                    (for [[good box] items]
                                      [(str/capitalize (name good)) box])))))
        options (to-array ["Apply" (if (= scope :domain) "Remove" "Inherit")
                           "Cancel"])
        title (str (scope-title scope) " - " (display-name kind))]
    (when (= kind :socage)
      (let [refresh #(doseq [[_ box] items]
                       (.setEnabled box (not (.isSelected all))))]
        (refresh)
        (.addActionListener all
                            (reify
                              java.awt.event.ActionListener
                                (actionPerformed [_ _] (refresh))))))
    (loop []
      (case (JOptionPane/showOptionDialog frame
                                          panel
                                          title
                                          JOptionPane/DEFAULT_OPTION
                                          JOptionPane/PLAIN_MESSAGE
                                          nil
                                          options
                                          (first options))
        0 (let [s (str/trim (.getText rate))
                n (when (re-matches #"(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)" s)
                    (bigdec s))]
            (if (and n (<= 0 n 100))
              (change! frame
                       state
                       town/set-policy
                       scope
                       kind
                       (cond-> {:rate n}
                         (= kind :socage) (assoc :goods
                                            (if (.isSelected all)
                                              :all
                                              (set (for
                                                     [[good box] items
                                                      :when (.isSelected box)]
                                                     good))))))
              (do (JOptionPane/showMessageDialog
                    frame
                    "Enter a percentage between 0 and 100.")
                  (recur))))
        1 (change! frame state town/set-policy scope kind nil)
        nil))))

(defn taxes!
  [frame state]
  (let [owners (sort (keys (dissoc (town/household-balances (:db @state))
                             town/estate-id)))
        scopes (vec (concat [:domain]
                            (map #(vector :profession %) town/professions)
                            (map #(vector :household %) owners)))
        kinds [:socage :wealth :revenue :import-tariff :export-tariff]
        scope (JComboBox. (to-array (map scope-title scopes)))
        kind (JComboBox. (to-array (map display-name kinds)))
        selected #(kinds (.getSelectedIndex kind))]
    (.addActionListener kind
                        (reify
                          ActionListener
                            (actionPerformed [_ _]
                              (let [tariff? (tariffs (selected))]
                                (when tariff? (.setSelectedIndex scope 0))
                                (.setEnabled scope (not tariff?))))))
    (when (confirm frame "Taxes" (form [["Applies to" scope] ["Tax" kind]]))
      (edit-policy! frame
                    state
                    (scopes (.getSelectedIndex scope))
                    (selected)))))

(defn- quantities
  [materials]
  (str/join ", "
            (for [[good quantity] (sort-by key materials)]
              (str quantity " " (name good)))))

(defn- site-label
  [home {:keys [shell position room]}]
  (str (if shell "Door" (room-name home room))
       " at "
       (str/join ", " (map theme/amount (or (:door shell) position)))))

(defn- preview
  [home selected]
  (doto (proxy [JPanel] []
          (paintComponent [g]
            (cart/home-preview g
                               home
                               (.getWidth this)
                               (.getHeight this)
                               @selected)))
    (.setPreferredSize (Dimension. 440 290))))

(defn- order-details
  [home order state]
  (let [{:keys [kind carpenter materials coins]} order
        delivery (theme/label "")
        work (theme/label "")
        panel (doto (JPanel. (BorderLayout. 8 8))
                (.add (preview home (volatile! order)) BorderLayout/CENTER)
                (.add (form [["Order"
                              (theme/label (str (display-name kind)
                                                " - "
                                                (site-label home order)))]
                             ["Carpenter"
                              (theme/label (display-name carpenter))]
                             ["Reserved" (theme/label (str coins " coins"))]
                             ["Materials required"
                              (theme/label (quantities materials))]
                             ["Stockpiled" delivery] ["Work remaining" work]])
                      BorderLayout/SOUTH))
        refresh
          (fn []
            (let [{:keys [delivered remaining-ms object failure]}
                    (town/estate-status (:db @state))]
              (if (= (:object order) object)
                (let [minutes (long (Math/ceil (/ remaining-ms 60000.0)))]
                  (.setText delivery
                            (if (seq delivered) (quantities delivered) "None"))
                  (.setText
                    work
                    (str (quot minutes 60) " h " (mod minutes 60) " min"))
                  true)
                (do (.removeAll panel)
                    (.add panel (theme/label (or failure "Order completed.")))
                    (.revalidate panel)
                    (.repaint panel)
                    false))))]
    (refresh)
    {:panel panel, :refresh refresh}))

(defn- quote-text
  [{:keys [carpenter materials hours material-coins labour-coins coins]}]
  (str "<html>"
       (display-name carpenter)
       "<br>"
       (quantities materials)
       " for "
       material-coins
       " coins"
       "<br>"
       hours
       " hours of labour for "
       labour-coins
       " coins"
       "<br><b>"
       coins
       " coins including tax</b></html>"))

(defn- estate-form
  [db home]
  (let [kind (choice town/estate-kinds)
        site (JComboBox.)
        sites (volatile! [])
        selected (volatile! nil)
        quote (volatile! nil)
        plan (preview home selected)
        details (doto (theme/label "") (.setPreferredSize (Dimension. 460 94)))
        show-quote (fn []
                     (let [candidate (get @sites (.getSelectedIndex site))]
                       (vreset! selected candidate)
                       (vreset! quote nil)
                       (.setText
                         details
                         (if candidate
                           (try (quote-text (vreset!
                                              quote
                                              (town/estate-quote db candidate)))
                                (catch clojure.lang.ExceptionInfo e
                                  (str "<html>" (.getMessage e) "</html>")))
                           "No valid sites for this project."))
                       (.repaint plan)))
        show-sites
          (fn []
            (let [choices (town/estate-sites db
                                             (town/estate-kinds
                                               (.getSelectedIndex kind)))]
              (vreset! sites choices)
              (.setModel site
                         (DefaultComboBoxModel.
                           (to-array (map #(site-label home %) choices))))
              (show-quote)))
        panel (doto (JPanel. (BorderLayout. 8 8))
                (.add (form [["Project" kind] ["Site" site]])
                      BorderLayout/NORTH)
                (.add plan BorderLayout/CENTER)
                (.add details BorderLayout/SOUTH))]
    (.addActionListener kind
                        (reify
                          ActionListener
                            (actionPerformed [_ _] (show-sites))))
    (.addActionListener site
                        (reify
                          ActionListener
                            (actionPerformed [_ _] (show-quote))))
    (show-sites)
    {:panel panel, :quote quote}))

(defn- estate-choice
  [frame title {:keys [panel refresh quote]} action]
  (let [pane (JOptionPane. panel
                           JOptionPane/PLAIN_MESSAGE
                           JOptionPane/DEFAULT_OPTION
                           nil
                           (to-array (if quote
                                       [action "Designate warehouse" "Close"]
                                       [action "Close"]))
                           "Close")
        dialog (.createDialog pane frame title)
        timer (when refresh
                (Timer. 250
                        (reify
                          ActionListener
                            (actionPerformed [_ event]
                              (when-not (refresh)
                                (.stop (.getSource event))
                                (.setOptions pane (to-array ["Close"])))))))]
    (try (when timer (.start timer))
         (.setVisible dialog true)
         (if (= "Designate warehouse" (.getValue pane))
           :warehouse
           (= action (.getValue pane)))
         (finally (when timer (.stop timer)) (.dispose dialog)))))

(defn- designate-warehouse!
  [frame state home]
  (let [rooms (vec (cart/rooms home))
        current (:room (town/warehouse (:db @state)))
        box (JComboBox. (to-array (for [{:keys [id door]} rooms]
                                    (site-label home
                                                {:room id, :position door}))))
        selected (volatile! nil)
        plan (preview home selected)
        update! (fn []
                  (vreset! selected
                           (select-keys (rooms (.getSelectedIndex box))
                                        [:bounds]))
                  (.repaint plan))
        panel (doto (JPanel. (BorderLayout. 8 8))
                (.add (form [["Current warehouse"
                              (theme/label (room-name home current))]
                             ["Room" box]])
                      BorderLayout/NORTH)
                (.add plan BorderLayout/CENTER))]
    (.addActionListener box
                        (reify
                          ActionListener
                            (actionPerformed [_ _] (update!))))
    (update!)
    (when (confirm frame "Designate warehouse" panel)
      (change! frame
               state
               town/designate-warehouse
               (:id (rooms (.getSelectedIndex box)))))))

(defn estate!
  [frame state]
  (let [db (:db @state)
        home (first (filter #(= town/estate-id (:owner %))
                      (town/room-layouts db)))
        status (town/estate-status db)]
    (cond
      (nil? home) (JOptionPane/showMessageDialog frame
                                                 "This town has no estate.")
      (:carpenter status) (when (estate-choice frame
                                               "Estate order"
                                               (order-details home status state)
                                               "Cancel order")
                            (change! frame state town/cancel-estate-order))
      :else
        (let [{:keys [quote], :as selection} (estate-form db home)]
          (when-let [failure (:failure status)]
            (JOptionPane/showMessageDialog frame
                                           failure
                                           "Estate order failed"
                                           JOptionPane/WARNING_MESSAGE))
          (case
            (estate-choice frame "Estate construction" selection "Accept quote")
            :warehouse (designate-warehouse! frame state home)
            true (when @quote
                   (change! frame state town/accept-estate-quote @quote))
            nil)))))
