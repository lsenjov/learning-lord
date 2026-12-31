(ns learning-lord.desktop.domain
  (:require [clojure.string :as str]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt GridLayout)
           (javax.swing DefaultComboBoxModel
                        JCheckBox
                        JComboBox
                        JTextField
                        JOptionPane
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

(defn treasury!
  [frame state]
  (let [db (:db @state)
        balances (town/treasury db)
        goods (vec (sort (keys balances)))
        owners (vec (sort (keys (town/household-balances db))))
        others (filterv #(not= town/estate-id %) owners)
        good (choice goods)
        item #(goods (.getSelectedIndex good))
        recipients #(if (= :coins (item)) others owners)
        recipient (choice (recipients))
        amount (JTextField. "1")
        rows (concat
               (for [item goods]
                 [(str/capitalize (name item)) (theme/label (balances item))])
               [["Household" recipient] ["Grant" good] ["Quantity" amount]])]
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
                             (form rows)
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

(defn- edit-policy!
  [frame state scope kind]
  (let [rule (town/policy (:db @state) scope kind)
        rate (JTextField. (some-> (:rate rule)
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
        title (str (scope-title scope) " - " (name kind))]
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
        kinds [:socage :wealth :revenue]
        scope (JComboBox. (to-array (map scope-title scopes)))
        kind (choice kinds)]
    (when (confirm frame "Taxes" (form [["Applies to" scope] ["Tax" kind]]))
      (edit-policy! frame
                    state
                    (scopes (.getSelectedIndex scope))
                    (kinds (.getSelectedIndex kind))))))
