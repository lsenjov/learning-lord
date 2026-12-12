(ns learning-lord.desktop.domain
  (:require [clojure.string :as str]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import
    (java.awt GridLayout)
    (javax.swing JComboBox JOptionPane JPanel JSpinner SpinnerNumberModel)))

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

(defn grant!
  [frame state rect]
  (let [households (vec (sort (keys (town/household-balances (:db @state)))))
        owner (choice households)
        profession (choice town/professions)
        size (JSpinner. (SpinnerNumberModel. (int 1)
                                             (int 1)
                                             (int town/max-members)
                                             (int 1)))]
    (.addItem owner "New household")
    (when (confirm frame "Grant land" (form [["Household" owner]]))
      (if-let [id (get households (.getSelectedIndex owner))]
        (change! frame state town/grant id rect)
        (when (confirm frame
                       "New household"
                       (form [["Profession" profession] ["Members" size]]))
          (change! frame
                   state
                   town/settle
                   rect
                   (nth town/professions (.getSelectedIndex profession))
                   (.getValue size)))))))
