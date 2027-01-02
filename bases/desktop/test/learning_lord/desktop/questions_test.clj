(ns learning-lord.desktop.questions-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [learning-lord.desktop.questions :as questions]
            [learning-lord.town.interface :as town]))

(defn- components
  [root]
  (tree-seq #(instance? java.awt.Container %)
            #(.getComponents ^java.awt.Container %)
            root))

(defn- question
  [id text]
  {:id id, :subject text, :text text, :since-ms 0, :asked 2, :status :open})

(deftest questions-refresh-preserves-selection-and-renders-detail
  (let [db (volatile! (town/initial-town))
        version (volatile! :first)
        summaries {:first [(question 1 "Where is the mill?")],
                   :second [(question 2 "Who knows weaving?")
                            (question 1 "Where is the mill?")]}
        details {1 {:id 1,
                    :text "Where is the mill?",
                    :since-ms 0,
                    :reason "A mill was mentioned",
                    :importance 0.8,
                    :asked 2,
                    :status :open,
                    :attempts
                      [{:asked-ms 0,
                        :recipient :alice,
                        :conversation 11,
                        :answer-ms 1000,
                        :answer "By the river",
                        :source "A map",
                        :useful? true}
                       {:asked-ms 2000, :recipient :hugh, :conversation 12}]}}
        opened (atom [])
        {:keys [panel refresh]}
          (with-redefs [town/questions (fn [_ _] (summaries @version))
                        town/question (fn [_ id] (details id))]
            (questions/panel db :bob #(swap! opened conj %)))
        table (first (filter #(instance? javax.swing.JTable %)
                       (components panel)))]
    (is (= 4 (.getColumnCount table)))
    (is (= "Where is the mill?" (.getValueAt table 0 0)))
    (vreset! version :second)
    (with-redefs [town/questions (fn [_ _] (summaries @version))
                  town/question (fn [_ id] (details id))]
      (refresh))
    (is (= 1 (.getSelectedRow table)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   "A mill was mentioned"))
              (components panel)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   "By the river"))
              (components panel)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes?
                      (.getText ^javax.swing.JTextArea %)
                      (str "Asked " (town/citizen-name @db :alice) " at")))
              (components panel)))
    (is (some #(and (instance? javax.swing.JComboBox %)
                    (str/starts-with? (.getSelectedItem ^javax.swing.JComboBox
                                                        %)
                                      "Day"))
              (components panel)))
    (let [choice (first (filter #(instance? javax.swing.JComboBox %)
                          (components panel)))]
      (.setSelectedIndex choice 1)
      (with-redefs [town/questions (fn [_ _] (summaries @version))
                    town/question (fn [_ id]
                                    (assoc-in (details id)
                                      [:attempts 1 :answer]
                                      "I don't know."))]
        (refresh))
      (is (= 1 (.getSelectedIndex choice))))
    (when-let [button (first (filter #(and (instance? javax.swing.AbstractButton
                                                      %)
                                           (= "Open conversation"
                                              (.getText
                                                ^javax.swing.AbstractButton %)))
                               (components panel)))]
      (.doClick ^javax.swing.AbstractButton button))
    (is (= [12] @opened))))
