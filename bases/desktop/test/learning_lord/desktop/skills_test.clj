(ns learning-lord.desktop.skills-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [learning-lord.desktop.skills :as skills]
            [learning-lord.town.interface :as town]))

(defn- components
  [root]
  (tree-seq #(instance? java.awt.Container %)
            #(.getComponents ^java.awt.Container %)
            root))

(defn- skill
  [skill]
  {:skill skill,
   :experience-ms 7200000,
   :starting-ms 3600000,
   :acquired-ms 3600000,
   :pending-ms 60000,
   :proficiency :skilled,
   :multiplier 0.8,
   :last-gain-ms 3600000,
   :next-proficiency :expert,
   :to-next-ms 120000,
   :recent [{:day 2,
             :activity "Spinning wool",
             :duration-ms 3600000,
             :experience-ms 60000,
             :pending? true}]})

(deftest skills-refresh-preserves-selection-and-renders-detail
  (let [db (volatile! :first)
        data {:first [(skill :spinning) (skill :weaving)],
              :second [(skill :weaving) (skill :spinning)]}
        {:keys [panel refresh]} (with-redefs [town/skills (fn [version _]
                                                            (data version))]
                                  (skills/panel db :alice))
        table (first (filter #(instance? javax.swing.JTable %)
                       (components panel)))]
    (is (= ["Skill" "Hours" "Level" "Labour" "Last sleep"]
           (mapv #(.getHeaderValue (.getColumn (.getColumnModel table) %))
             (range (.getColumnCount table)))))
    (.setRowSelectionInterval table 1 1)
    (vreset! db :second)
    (with-redefs [town/skills (fn [version _] (data version))] (refresh))
    (is (= 0 (.getSelectedRow table)))
    (is (= "Weaving" (.getValueAt table 0 0)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   "Awaiting sleep: 1m"))
              (components panel)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   "Day 2 · Spinning wool · 1h · Pending"))
              (components panel)))))
