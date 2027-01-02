(ns learning-lord.desktop.conversations-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [learning-lord.desktop.conversations :as conversations]
            [learning-lord.town.interface :as town]))

(defn- components
  [root]
  (tree-seq #(instance? java.awt.Container %)
            #(.getComponents ^java.awt.Container %)
            root))

(defn- sample
  [id status end-ms]
  {:id id,
   :start-ms 0,
   :end-ms end-ms,
   :participants [:alice :bob],
   :location "The market square",
   :subject "A discussion about weaving",
   :status status,
   :end-reason (when (= status :finished) "They ran out of time"),
   :turns [{:speaker :alice, :time-ms 1000, :text "I learned a new pattern."}],
   :learned {:alice ["How to weave linen"], :bob ["Where to find flax"]}})

(deftest conversation-duration-is-readable
  (is (= "Ongoing · 1m 1s"
         (conversations/duration-text {:start-ms 0, :status :ongoing} 61000)))
  (is (= "2m 0s"
         (conversations/duration-text
           {:start-ms 0, :end-ms 120000, :status :finished}
           300000))))

(deftest live-conversation-refresh-preserves-selection
  (let [db (volatile! (town/initial-town))
        version (volatile! :first)
        summaries {:first [(sample 1 :ongoing nil)],
                   :second [(sample 2 :finished 120000)
                            (sample 1 :ongoing nil)]}
        details (atom {1 (sample 1 :ongoing nil),
                       2 (sample 2 :finished 120000)})
        {:keys [panel refresh]}
          (with-redefs [town/conversations (fn [_ _] (summaries @version))
                        town/conversation (fn [_ id] (get @details id))
                        town/time-ms (constantly 61000)]
            (conversations/panel db :alice))
        table (first (filter #(instance? javax.swing.JTable %)
                       (components panel)))]
    (is (= 4 (.getColumnCount table)))
    (is (= "Ongoing · 1m 1s" (.getValueAt table 0 3)))
    (with-redefs [town/conversation (fn [_ id] (get @details id))]
      (.setRowSelectionInterval table 0 0))
    (vreset! version :second)
    (with-redefs [town/conversations (fn [_ _] (summaries @version))
                  town/conversation (fn [_ id] (get @details id))
                  town/time-ms (constantly 61000)]
      (refresh))
    (is (= 1 (.getSelectedRow table)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   "Location: The market square"))
              (components panel)))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   "How to weave linen"))
              (components panel)))
    (swap! details update
      1 assoc
      :turns
        [{:speaker :alice, :time-ms 2000, :text "We finished the lesson."}])
    (with-redefs [town/conversations (fn [_ _] (summaries @version))
                  town/conversation (fn [_ id] (get @details id))
                  town/time-ms (constantly 62000)]
      (refresh))
    (is (some #(and (instance? javax.swing.JTextArea %)
                    (str/includes? (.getText ^javax.swing.JTextArea %)
                                   "We finished the lesson."))
              (components panel)))))

(deftest caravan-dialogue-names-both-speakers
  (let [db (town/initial-town)
        text (conversations/detail-content
               db
               (assoc (sample 1 :ongoing nil)
                 :participants [:caravan :alice]
                 :turns [{:speaker :caravan, :time-ms 0, :text "Any onions?"}
                         {:speaker :alice, :time-ms 1000, :text "None."}]))]
    (is (re-find #"Caravan · [^\n]+\nAny onions" text))
    (is (str/includes? text (str (town/citizen-name db :alice) " · ")))
    (is (str/includes? text "\nNone."))
    (is (not (str/includes? text "Nothing new.")))))
