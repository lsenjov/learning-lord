(ns learning-lord.desktop.plans-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.desktop.plans :as plans]
            [learning-lord.town.interface :as town]))

(defn- components
  [root]
  (tree-seq #(instance? java.awt.Container %)
            #(.getComponents ^java.awt.Container %)
            root))

(deftest household-plans-show-task-history
  (let [db (volatile! :db)
        task {:id 7,
              :title "Repair loom",
              :reason "The loom is damaged",
              :citizen :alice,
              :status :in-progress,
              :created-ms 0,
              :deadline-ms 20,
              :progress "Replacing the beam",
              :outcome nil,
              :conversation 9,
              :lesson nil}
        {:keys [panel refresh]} (with-redefs [town/plans (fn [_ _] [task])
                                              town/citizen-plans (fn [_ _]
                                                                   [task])
                                              town/time-ms (constantly 0)
                                              town/calendar-day (constantly 1)
                                              town/conversation (fn [_ _] nil)]
                                  (plans/panel db :home nil))
        table (first (filter #(instance? javax.swing.JTable %)
                       (components panel)))]
    (is (= 4 (.getColumnCount table)))
    (is (= "Today" (.getValueAt table 0 0)))
    (is (= "Repair loom" (.getValueAt table 0 1)))
    (vreset! db :changed)
    (with-redefs [town/plans (fn [_ _] [(assoc task :status :fulfilled)])
                  town/time-ms (constantly 86400000)
                  town/conversation (fn [_ _] nil)]
      (refresh))
    (is (= "Day 1" (.getValueAt table 0 0)))
    (is (= "Fulfilled" (.getValueAt table 0 3)))))

(deftest citizen-plans-show-the-conversation-that-created-the-promise
  (with-redefs [town/citizen-plans (fn [_ id]
                                     (is (= :hugh id))
                                     [{:id 1,
                                       :conversation 4,
                                       :title "Fill the jug",
                                       :citizen id,
                                       :created-ms 10,
                                       :status :accepted}])
                town/conversation (fn [_ id]
                                    (is (= 4 id))
                                    {:start-ms 0,
                                     :participants [:alice :hugh],
                                     :turns [{:time-ms 10,
                                              :speaker :hugh,
                                              :text "I'll fetch water."}],
                                     :learned {}})]
    (let [view (plans/panel (atom (town/initial-town)) :alice :hugh)
          detail (first (filter #(instance? javax.swing.JTextArea %)
                          (components (:panel view))))]
      (is (re-find #"I'll fetch water" (.getText detail))))))
