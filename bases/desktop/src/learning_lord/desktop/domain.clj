(ns learning-lord.desktop.domain
  (:require [clojure.string :as str]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt GridLayout)
           (javax.swing JComboBox JTextField JOptionPane JPanel)))

(defn- choice
  [items]
  (JComboBox. (to-array (map (comp str/capitalize name) items))))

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
        recipient (choice owners)
        good (choice goods)
        amount (JTextField. "1")
        rows (concat
               (for [item goods]
                 [(str/capitalize (name item)) (theme/label (balances item))])
               [["Household" recipient] ["Grant" good] ["Quantity" amount]])]
    (when (seq owners)
      (when-let [n (quantity frame
                             "Treasury and warehouse"
                             (form rows)
                             amount
                             Long/MAX_VALUE)]
        (change! frame
                 state
                 town/give
                 (owners (.getSelectedIndex recipient))
                 (goods (.getSelectedIndex good))
                 n)))))
