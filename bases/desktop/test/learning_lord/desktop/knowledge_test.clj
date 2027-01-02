(ns learning-lord.desktop.knowledge-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [learning-lord.desktop.knowledge :as knowledge]
            [learning-lord.town.interface :as town]))

(defn- components
  [root]
  (tree-seq #(instance? java.awt.Container %)
            #(.getComponents ^java.awt.Container %)
            root))

(defn- recipe
  [id state source]
  {:recipe id,
   :name (str/capitalize (name id)),
   :state state,
   :source source,
   :progress-ms 7200000,
   :required-ms 14400000,
   :pending-ms 60000,
   :teacher :alice})

(deftest knowledge-refresh-preserves-selection-and-renders-detail
  (let [db (volatile! (town/initial-town))
        version (volatile! :first)
        first-recipes [(recipe :bread :known :background)
                       (recipe :cheese :learning :instruction)]
        second-recipes [(recipe :cheese :learning :instruction)
                        (recipe :bread :known :background)]
        data {:first first-recipes, :second second-recipes}
        {:keys [panel refresh]} (with-redefs [town/knowledge (fn [_ _]
                                                               (data @version))]
                                  (knowledge/panel db :alice))
        table (first (filter #(instance? javax.swing.JTable %)
                       (components panel)))]
    (is (= ["Recipe" "State" "Progress"]
           (mapv #(.getHeaderValue (.getColumn (.getColumnModel table) %))
             (range (.getColumnCount table)))))
    (is (= "Known" (.getValueAt table 0 1)))
    (is (= "2h / 4h" (.getValueAt table 1 2)))
    (.setRowSelectionInterval table 1 1)
    (vreset! version :second)
    (with-redefs [town/knowledge (fn [_ _] (data @version))] (refresh))
    (is (= 0 (.getSelectedRow table)))
    (is (= "Cheese" (.getValueAt table 0 0)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   "Source: Instruction"))
              (components panel)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   "Awaiting sleep: 1m"))
              (components panel)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   (str "Teacher: "
                                        (town/citizen-name @db :alice))))
              (components panel)))))
