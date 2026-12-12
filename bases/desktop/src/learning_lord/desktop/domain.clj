(ns learning-lord.desktop.domain
  (:require [clojure.string :as str]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt GridLayout)
           (javax.swing JComboBox JOptionPane JPanel)))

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
  (try (apply swap! state update :db f args)
       (catch clojure.lang.ExceptionInfo ex
         (JOptionPane/showMessageDialog parent
                                        (.getMessage ex)
                                        "Domain"
                                        JOptionPane/WARNING_MESSAGE))))

(defn grant!
  [frame state rect]
  (let [households (sort (keys (town/household-balances (:db @state))))
        owner (choice households)]
    (when (and (seq households)
               (confirm frame "Grant land" (form [["Household" owner]])))
      (change! frame
               state
               town/grant
               (nth households (.getSelectedIndex owner))
               rect))))
