(ns learning-lord.desktop.taxes
  (:require [clojure.string :as str]
            [learning-lord.desktop.cartography :as cart]
            [learning-lord.desktop.heraldry :as heraldry]
            [learning-lord.desktop.tax-rules :as rules]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Dimension FlowLayout GridLayout)
           (java.awt.event ActionListener)
           (javax.swing DefaultComboBoxModel
                        Icon
                        JCheckBox
                        JComboBox
                        JOptionPane
                        JPanel
                        JTextArea
                        JTextField
                        SwingConstants)
           (javax.swing.event DocumentListener ListSelectionListener)))

(defn- pane [] (doto (JPanel. (BorderLayout. 10 8)) (.setOpaque false)))

(defn- line
  [& components]
  (let [row (doto (JPanel. (FlowLayout. FlowLayout/LEFT 6 0))
              (.setOpaque false))]
    (doseq [c components] (.add row c))
    row))

(defn- replace!
  [container child]
  (.removeAll container)
  (.add container child BorderLayout/CENTER)
  (.revalidate container)
  (.repaint container))

(defn- heading [s] (doto (theme/label s) (.setFont (theme/font 19))))

(defn- themed
  [c]
  (doto c
    (.setFont (theme/font 16))
    (.setForeground theme/ink)
    (.setBackground theme/paper)))

(defn- notes
  []
  (doto (themed (JTextArea. 3 20))
    (.setEditable false)
    (.setLineWrap true)
    (.setWrapStyleWord true)))

(defn- listen!
  [control f]
  (.addActionListener control
                      (reify
                        ActionListener
                          (actionPerformed [_ _] (f)))))

(defn- changed!
  [field f]
  (.addDocumentListener (.getDocument field)
                        (reify
                          DocumentListener
                            (insertUpdate [_ _] (f))
                            (removeUpdate [_ _] (f))
                            (changedUpdate [_ _] (f)))))

(defn- search!
  [field grid items]
  (let [filter!
          (fn []
            (let [q (str/lower-case (str/trim (.getText field)))]
              (.removeAll grid)
              (doseq [item (items)
                      :when (str/includes? (str/lower-case (.getText item)) q)]
                (.add grid item))
              (.revalidate grid)
              (.repaint grid)))]
    (changed! field filter!)
    (filter!)
    filter!))

(defn- goods-picker
  [goods]
  (let [all (themed (JCheckBox. "All goods" (= :all goods)))
        search (themed (JTextField. 12))
        grid (doto (JPanel. (GridLayout. 0 3 3 2)) (.setOpaque false))
        boxes (for [good town/taxable-goods]
                [good
                 (themed (JCheckBox. (rules/title good)
                                     (boolean (and (set? goods)
                                                   (goods good)))))])
        filter-row (line (theme/label "Find goods") search)
        choices (theme/scroll (doto (pane) (.add grid BorderLayout/NORTH)))
        update! (fn []
                  (doseq [c [choices filter-row]]
                    (.setVisible c (not (.isSelected all)))))]
    (listen! all update!)
    (update!)
    (search! search grid #(map second boxes))
    {:panel (doto (pane)
              (.add (line all filter-row) BorderLayout/NORTH)
              (.add choices BorderLayout/CENTER)),
     :listen! (fn [change!]
                (listen! all change!)
                (doseq [[_ box] boxes] (listen! box change!))),
     :read #(if (.isSelected all)
              :all
              (set (for [[good box] boxes :when (.isSelected box)] good)))}))

(defn- combo [labels] (themed (JComboBox. (into-array String labels))))

(defn- editor
  [data id [scope kind :as initial] editing? save! cancel!]
  (let [original (when editing? (get-in @data [:rules initial]))
        households (volatile! (vec (keys (:households @data))))
        jobs (vec (sort town/professions))
        kind-box (combo (map rules/titles rules/kinds))
        scope-box (combo ["Whole town" "Profession" "Household"])
        scopes (.getModel scope-box)
        town-only (DefaultComboBoxModel. (into-array String ["Whole town"]))
        job (combo (map rules/title jobs))
        owner-model
          #(DefaultComboBoxModel.
             (theme/named-choices % (partial rules/household-name @data)))
        owner (themed (JComboBox. (owner-model @households)))
        rate (themed (JTextField. (some-> original
                                          :rate
                                          rules/rate-text)
                                  10))
        preview (doto (notes) (.setRows 2))
        selected-kind #(rules/kinds (.getSelectedIndex kind-box))
        selected-scope #(if (rules/tariffs (selected-kind))
                          :domain
                          (case (.getSelectedIndex scope-box)
                            0 :domain
                            1 (when-let [j (get jobs (.getSelectedIndex job))]
                                [:profession j])
                            2 (when-let [h (get @households
                                                (.getSelectedIndex owner))]
                                [:household h])))
        inherited (when id
                    (get-in @data
                            [:rules (rules/effective-key @data id :socage)]))
        goods (goods-picker (:goods (or original inherited) :all))
        draft
          #(let [key [(selected-scope) (selected-kind)]]
             (assoc
               (rules/draft @data editing? key (.getText rate) ((:read goods)))
               :key key))
        save (theme/button (if editing? "Save changes" "Create tax")
                           #(let [{:keys [key rule]} (draft)]
                              (when rule (save! key rule))))
        refresh! (fn []
                   (let [{:keys [key rule error]} (draft)]
                     (.setEnabled save (boolean rule))
                     (.setText preview (or error (rules/impact @data key rule)))
                     (.setCaretPosition preview 0)))
        configure! (fn []
                     (let [tariff? (rules/tariffs (selected-kind))]
                       (.setModel scope-box (if tariff? town-only scopes))
                       (.setEnabled scope-box (not (or editing? tariff?)))
                       (.setVisible job (= 1 (.getSelectedIndex scope-box)))
                       (.setVisible owner (= 2 (.getSelectedIndex scope-box)))
                       (.setVisible (:panel goods) (= :socage (selected-kind)))
                       (refresh!)))
        fields
          (doto (JPanel. (GridLayout. 0 1 0 6))
            (.setOpaque false)
            (.add (heading (if editing? "Edit rule" "New tax")))
            (.add
              (line (theme/label "Tax") kind-box (theme/label "Rate (%)") rate))
            (.add (line (theme/label "Scope") scope-box job owner)))]
    (.setSelectedIndex kind-box (.indexOf rules/kinds kind))
    (.setSelectedIndex scope-box
                       (cond (= :domain scope) 0
                             (= :profession (first scope)) 1
                             :else 2))
    (.setSelectedIndex job
                       (.indexOf jobs
                                 (if (= :domain scope) nil (second scope))))
    (.setSelectedIndex owner
                       (.indexOf @households
                                 (if (= :domain scope) nil (second scope))))
    (doseq [control [kind-box job owner]] (.setEnabled control (not editing?)))
    (doseq [control [scope-box kind-box job owner]]
      (listen! control configure!))
    (changed! rate refresh!)
    ((:listen! goods) refresh!)
    (configure!)
    {:panel (doto (pane)
              (.add fields BorderLayout/NORTH)
              (.add (:panel goods) BorderLayout/CENTER)
              (.add (doto (pane)
                      (.add (theme/scroll preview) BorderLayout/CENTER)
                      (.add (line save (theme/button "Cancel" cancel!))
                            BorderLayout/SOUTH))
                    BorderLayout/SOUTH)),
     :refresh (fn []
                (let [ids (vec (keys (:households @data)))]
                  (when (not= ids @households)
                    (let [chosen (get @households (.getSelectedIndex owner))]
                      (vreset! households ids)
                      (.setModel owner (owner-model ids))
                      (.setSelectedIndex owner (.indexOf ids chosen)))))
                (refresh!))}))

(defn- shield
  [design]
  (reify
    Icon
      (getIconWidth [_] 28)
      (getIconHeight [_] 26)
      (paintIcon [_ _ g x y]
        (let [copy (.create g)]
          (try (heraldry/shield copy design (+ x 13) (+ y 13) 22)
               (finally (.dispose copy)))))))

(defn- sidebar
  []
  (let [search (themed (JTextField. 12))
        grid (doto (JPanel. (GridLayout. 0 1 0 1)) (.setOpaque false))
        town (theme/button "Whole town" #(.setText search ""))
        buttons (volatile! nil)
        filter! (search! search grid #(vals @buttons))]
    {:panel (doto (pane)
              (.setPreferredSize (Dimension. 284 400))
              (.add (doto (pane)
                      (.add town BorderLayout/NORTH)
                      (.add (line (theme/label "Find") search)
                            BorderLayout/SOUTH))
                    BorderLayout/NORTH)
              (.add (theme/scroll (doto (pane) (.add grid BorderLayout/NORTH)))
                    BorderLayout/CENTER)),
     :town town,
     :update! (fn [db households choose!]
                (let [arms (:arms (cart/landscape db))]
                  (vreset! buttons
                           (into (sorted-map)
                                 (for [[id job] households]
                                   [id
                                    (doto (theme/button
                                            (str (town/household-name db id)
                                                 " · "
                                                 (rules/title job))
                                            #(choose! id))
                                      (.setHorizontalAlignment
                                        SwingConstants/LEFT)
                                      (.setIcon (when-let [design (arms id)]
                                                  (shield design))))]))))
                (filter!)),
     :select! (fn [id]
                (.setSelected town (nil? id))
                (doseq [[h b] @buttons] (.setSelected b (= h id))))}))

(defn- details
  [data id [scope kind :as key] edit! save! source!]
  (let [panel (pane)
        shared? (and id (not= scope [:household id]))
        label (str (rules/titles kind) " · " (rules/target data scope))
        title (heading label)
        text (notes)
        actions (pane)]
    (letfn
      [(show! [remove?]
         (.setText title (if remove? (str "Remove " label "?") label))
         (.setText
           text
           (if remove? (rules/impact data key nil) (rules/details data id key)))
         (.setCaretPosition text 0)
         (replace! actions
                   (cond
                     remove? (line (theme/button "Remove rule" #(save! key nil))
                                   (theme/button "Cancel" #(show! false)))
                     shared? (let [view (theme/button (if (= scope :domain)
                                                        "View town rule"
                                                        "View profession rule")
                                                      source!)]
                               (if (rules/tariffs kind)
                                 (line view)
                                 (line (theme/button
                                         (str "Set for "
                                              (rules/household-name data id))
                                         #(edit! [[:household id] kind] false))
                                       view)))
                     :else (line (theme/button "Edit rule" #(edit! key true))
                                 (theme/button "Remove…" #(show! true))))))]
      (show! false) (doto panel
                      (.add title BorderLayout/NORTH)
                      (.add (theme/scroll text) BorderLayout/CENTER)
                      (.add actions BorderLayout/SOUTH)))))

(defn- register
  [data id selected show-detail!]
  (let [keys (vec (rules/entries data id))
        table (theme/table ["Tax" "Set for" "Rate"
                            (if id "Charged on" "Households")])
        detail (pane)
        index (max 0 (.indexOf keys selected))]
    (if (empty? keys)
      (theme/label
        (if id "No taxes apply to this household." "No taxes have been set."))
      (do (theme/rows! table (map #(rules/row data id %) keys))
          (doseq [[i width] (map-indexed vector [270 160 115 (if id 215 130)])]
            (.setPreferredWidth (.getColumn (.getColumnModel table) i) width))
          (.addListSelectionListener
            (.getSelectionModel table)
            (reify
              ListSelectionListener
                (valueChanged [_ event]
                  (when-not (.getValueIsAdjusting event)
                    (when-let [key (get keys (.getSelectedRow table))]
                      (replace! detail (show-detail! key)))))))
          (.setRowSelectionInterval table index index)
          (let [scroll (theme/scroll table)]
            (javax.swing.SwingUtilities/invokeLater
              #(.scrollRectToVisible table (.getCellRect table index 0 true)))
            (doto (pane)
              (.add scroll BorderLayout/CENTER)
              (.add detail BorderLayout/SOUTH)))))))

(defn- new-key
  [{:keys [rules]} id]
  (let [scope (if id [:household id] :domain)]
    (or (first (for [kind rules/kinds
                     :when (and (not (and id (rules/tariffs kind)))
                                (not (rules [scope kind])))]
                 [scope kind]))
        [[:profession nil] :revenue])))

(defn panel
  [state]
  (let [data (volatile! nil)
        id (volatile! nil)
        selected (volatile! nil)
        side (sidebar)
        editor-refresh (volatile! nil)
        caption (heading "")
        content (pane)
        header (doto (pane) (.add caption BorderLayout/WEST))
        root (doto (pane)
               (.add (:panel side) BorderLayout/WEST)
               (.add (doto (pane)
                       (.add header BorderLayout/NORTH)
                       (.add content BorderLayout/CENTER))
                     BorderLayout/CENTER))]
    (letfn
      [(browse! [household key]
         (vreset! id household)
         (vreset! selected key)
         (vreset! editor-refresh nil)
         (.setVisible header true)
         ((:select! side) household)
         (.setText caption
                   (if household
                     (str (rules/household-name @data household)
                          " · "
                          (rules/title (get-in @data [:households household])))
                     (str (rules/quantity (count (:rules @data)) "rule")
                          " · "
                          (rules/quantity (count (:households @data))
                                          "household"))))
         (replace!
           content
           (register
             @data
             household
             key
             (fn [k]
               (vreset! selected k)
               (details @data household k edit! save! #(browse! nil k))))))
       (edit! [key editing?]
         (let [form
                 (editor data @id key editing? save! #(browse! @id @selected))]
           (.setVisible header false)
           (vreset! editor-refresh (:refresh form))
           (replace! content (:panel form))))
       (save! [[scope kind :as key] rule]
         (try (let [db (locking state
                         (:db (swap! state update
                                :db
                                town/set-policy
                                scope
                                kind
                                rule)))]
                (sync! db)
                (let [effective (when @id (rules/effective-key @data @id kind))]
                  (if (and @id (or (nil? rule) (= key effective)))
                    (browse! @id effective)
                    (browse! nil key))))
              (catch clojure.lang.ExceptionInfo ex
                (JOptionPane/showMessageDialog root
                                               (.getMessage ex)
                                               "Taxes"
                                               JOptionPane/WARNING_MESSAGE))))
       (choose! [h]
         (browse! h (rules/effective-key @data h (second @selected))))
       (sync! [db]
         (let [next (town/tax-register db)
               changed? (not= (:households next) (:households @data))]
           (when (not= next @data)
             (vreset! data next)
             (when changed?
               ((:update! side) db (:households next) choose!)
               ((:select! side) @id))
             true)))
       (refresh! []
         (when (sync! (:db @state))
           (if-let [refresh @editor-refresh]
             (refresh)
             (browse! @id @selected))))]
      (listen! (:town side) #(browse! nil @selected))
      (.add header
            (theme/button "+ New tax" #(edit! (new-key @data @id) false))
            BorderLayout/EAST) (refresh!) {:panel root, :refresh refresh!})))
