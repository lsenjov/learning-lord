(ns learning-lord.desktop.taxes-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.desktop.tax-rules :as rules]
            [learning-lord.desktop.taxes :as taxes]
            [learning-lord.town.interface :as town])
  (:import (java.awt Container)
           (javax.swing AbstractButton
                        JComboBox
                        JTable
                        JTextArea
                        JTextField
                        SwingUtilities)))

(defn- example
  []
  (-> (town/initial-town)
      (town/set-policy :domain :revenue {:rate 10})
      (town/set-policy [:profession :weaver] :revenue {:rate 6})
      (town/set-policy [:household :alice] :revenue {:rate 0})
      (town/set-policy :domain :import-tariff {:rate 2})))

(deftest rules-and-effective-coverage
  (let [data (town/tax-register (d/db-with (example)
                                           [{:household/id :lord,
                                             :household/profession :lord}
                                            {:household/id :helen,
                                             :household/profession :weaver}]))
        town-keys (rules/entries data nil)
        alice [[:household :alice] :revenue]
        weavers [[:profession :weaver] :revenue]
        weaver (rules/household-name data :alice)
        n (count (:households data))]
    (is (not (contains? (:households data) :lord)))
    (is (= [[:domain :revenue] weavers alice [:domain :import-tariff]]
           town-keys))
    (is (= [(- n 2) 1 1 n] (map #(last (rules/row data nil %)) town-keys)))
    (is (= [alice [:domain :import-tariff]] (rules/entries data :alice)))
    (is (= weavers (first (rules/entries data :helen))))
    (is (= [:domain :revenue] (first (rules/entries data :joan))))
    (is (= "0% exempt" (nth (rules/row data :alice alice) 2)))
    (is (str/includes? (rules/details data :alice alice)
                       (str "Whole town 10% → Weavers 6% → " weaver " 0%")))
    (is (str/includes? (rules/details data nil weavers)
                       (str weaver " is exempt")))
    (is (= (str weaver " · 0% → Weavers 6%") (rules/impact data alice nil)))
    (is (= "Helen · 6% → 7.5%" (rules/impact data weavers {:rate 7.5M})))
    (is (str/ends-with? (rules/impact data [:domain :revenue] nil)
                        "→ No tax"))))

(deftest draft-validation
  (let [data (town/tax-register (example))
        draft #(rules/draft data false [:domain :socage] %1 %2)]
    (doseq [invalid ["-1" "" "1e1" "100.01" "."]]
      (is (:error (draft invalid :all))))
    (doseq [valid ["0" "100" ".25" "12.5"]]
      (is (= {:rate (bigdec valid), :goods :all} (:rule (draft valid :all)))))
    (is (:error (draft "5" #{})))
    (let [key [:domain :socage]
          existing (assoc-in data [:rules key] {:rate 1/3, :goods #{}})]
      (is (= "1/3%" (nth (rules/row existing nil key) 2)))
      (is (= {:rate 1/3, :goods #{:flax}}
             (:rule (rules/draft existing true key "1/3" #{:flax}))))
      (is (= {:rate 2M, :goods #{}}
             (:rule (rules/draft existing true key "2" #{})))))
    (is (:error (rules/draft data false [:domain :revenue] "7" :all)))
    (is (:error (rules/draft data false [nil :revenue] "7" :all)))
    (is (= {:rate 7M}
           (:rule (rules/draft data true [:domain :revenue] "7" :all))))))

(defn- controls
  [panel klass]
  (filter #(instance? klass %)
    (tree-seq #(instance? Container %) #(.getComponents %) panel)))

(defn- button
  [panel s]
  (some #(when (= s (.getText %)) %) (controls panel AbstractButton)))

(defn- click! [panel s] (.doClick (button panel s) 0))

(defn- table [panel] (first (controls panel JTable)))

(defn- preview [panel] (.getText (first (controls panel JTextArea))))

(deftest household-editor-and-refresh
  (SwingUtilities/invokeAndWait
    (bound-fn
      []
      (let [state (atom {:db (example)})
            weaver (town/household-name (:db @state) :alice)
            farmer (town/household-name (:db @state) :joan)
            {:keys [panel refresh]} (taxes/panel state)
            search (first (controls panel JTextField))
            rule #(town/policy (:db @state) [:household :alice] :revenue)]
        (.setText search "WEAV")
        (is (nil? (button panel (str farmer " · Farmer"))))
        (click! panel (str weaver " · Weaver"))
        (is (= 2 (.getRowCount (table panel))))
        (click! panel "Remove…")
        (is (str/includes? (preview panel) "Weavers 6%"))
        (click! panel "Cancel")
        (is (= {:rate 0} (rule)))
        (click! panel "Remove…")
        (click! panel "Remove rule")
        (is (nil? (rule)))
        (is (= "6%" (.getValueAt (table panel) 0 2)))
        (click! panel (str "Set for " weaver))
        (let [rate (second (controls panel JTextField))
              [kind scope _ owner] (controls panel JComboBox)]
          (.setText rate "2.75")
          (.setSelectedItem kind "Export tariff")
          (is (= "Whole town" (.getSelectedItem scope)))
          (.setSelectedItem kind "Revenue tax")
          (is (= "Household" (.getSelectedItem scope)))
          (swap! state update
            :db
            d/db-with
            [{:town/id :town, :town/time-ms (* 14 86400000)}
             {:household/id :ada, :household/profession :farmer}])
          (refresh)
          (is (identical? search (first (controls panel JTextField))))
          (is (= "WEAV" (.getText search)))
          (is (nil? (button panel "Ada · Farmer")))
          (is (= "2.75" (.getText rate)))
          (is (= weaver (str (.getSelectedItem owner))))
          (is (= "Ada" (str (.getItemAt owner 0))))
          (is (str/includes? (preview panel) "Weavers 6% → 2.75%")))
        (swap! state update
          :db
          d/db-with
          [{:household/id :helen, :household/profession :weaver}])
        (click! panel "Create tax")
        (refresh)
        (is (button panel "Helen · Weaver"))
        (is (nil? (button panel "Ada · Farmer")))
        (is (= {:rate 2.75M} (rule)))
        (click! panel "Edit rule")
        (.setText (second (controls panel JTextField)) "0")
        (click! panel "Save changes")
        (is (= {:rate 0M} (rule)))
        (click! panel "Whole town")
        (is (button panel (str farmer " · Farmer")))
        (swap! state update :db town/set-policy :domain :wealth {:rate 1})
        (refresh)
        (is (= 5 (.getRowCount (table panel))))
        (.setRowSelectionInterval (table panel) 3 3)
        (is (str/includes? (preview panel) "day 28"))))))

(deftest create-tariffs-and-filter-goods
  (SwingUtilities/invokeAndWait
    (bound-fn
      []
      (let [state (atom {:db (town/initial-town)})
            {:keys [panel]} (taxes/panel state)]
        (is (nil? (table panel)))
        (doseq [[label key] [["Import tariff" :import-tariff]
                             ["Export tariff" :export-tariff]]]
          (click! panel "+ New tax")
          (let [[kind scope] (controls panel JComboBox)]
            (.setSelectedItem scope "Profession")
            (.setSelectedItem kind label)
            (is (= "Whole town" (.getSelectedItem scope)))
            (is (not (.isEnabled scope)))
            (.setSelectedItem kind "Revenue tax")
            (is (.isEnabled scope))
            (is (= "Profession" (.getSelectedItem scope)))
            (.setSelectedItem kind label)
            (.setText (second (controls panel JTextField)) "12.5")
            (click! panel "Create tax")
            (is (= {:rate 12.5M} (town/policy (:db @state) :domain key)))))
        (click! panel "+ New tax")
        (let [[kind scope job] (controls panel JComboBox)
              [_ rate search] (controls panel JTextField)]
          (.setText rate "5")
          (.setSelectedItem kind "Import tariff")
          (is (not (.isEnabled (button panel "Create tax"))))
          (.setSelectedItem kind "Socage")
          (.setSelectedItem scope "Profession")
          (.setSelectedItem job "Farmer")
          (click! panel "All goods")
          (is (not (.isEnabled (button panel "Create tax"))))
          (doseq [good ["Flax" "Wheat"]]
            (.setText search good)
            (click! panel good))
          (is (nil? (button panel "Flax")))
          (click! panel "Create tax")
          (is (= {:rate 5M, :goods #{:wheat :flax}}
                 (town/policy (:db @state) [:profession :farmer] :socage))))))))
