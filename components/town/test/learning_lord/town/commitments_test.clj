(ns learning-lord.town.commitments-test
  (:require [learning-lord.town.planning :as planning]
            [learning-lord.town.household :as household]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.interface :as town]))

(defn person [db id] (d/entity db [:citizen/id id]))
(defn pair [db] (mapv #(person db %) [:alice :hugh]))
(def food
  {:goal :food,
   :target 9600,
   :title "Restock food",
   :intent "bring home food",
   :reason "Food is low.",
   :progress "One meal left."})
(defn promise-food
  [db]
  (let [id (:e (first (d/datoms db :aevt :conversation/start-ms)))]
    (plans/accept db (pair db) :hugh food id 20000)))

(deftest promises-survive-completion-and-are-personal
  (let [db (promise-food (d/db-with (town/initial-town)
                                    [{:conversation/start-ms 0}]))
        plan (first (plans/assigned db (person db :hugh)))
        working (-> db
                    (plans/begin plan 30000)
                    (plans/note plan "Walking to market."))
        done (plans/close working plan :fulfilled 60000 "Food delivered.")
        expired (plans/expire done 64800000)]
    (is (= :accepted (:status (first (town/plans db :alice)))))
    (is (identical? db (promise-food db)))
    (is (empty? (town/citizen-plans db :alice)))
    (is (= (town/citizen-plans db :hugh) (town/plans db :alice)))
    (is (= :in-progress (:status (first (town/plans working :alice)))))
    (is (= "Food delivered." (:outcome (first (town/plans done :alice)))))
    (is (identical? done
                    (plans/close done plan :failed 61000 "Duplicate closure.")))
    (is (plans/expecting (person done :alice) :food 61000))
    (is (nil? (plans/expecting (person done :hugh) :food 61000)))
    (is (empty? (:memory/_expecting (person expired :alice))))
    (is (= :expired
           (:status (first (town/plans (plans/expire working 64800000)
                                       :alice)))))
    (is (= 1 (count (town/plans expired :alice))))))

(deftest carried-surplus-must-be-unloaded-before-the-promise-is-fulfilled
  (let [db (promise-food
             (d/db-with (town/initial-town)
                        [{:conversation/start-ms 0}
                         {:citizen/id :alice, :citizen/inventory {:roots 600}}
                         {:citizen/id :hugh, :citizen/inventory {:roots 9600}}
                         {:place/id :alice-chest, :chest/inventory {}}]))
        plan (first (plans/assigned db (person db :hugh)))
        db (plans/begin db plan 30000)
        waiting (planning/reconcile db (person db :hugh) 40000)
        action (household/unload-food waiting (person waiting :hugh))
        at-chest (d/db-with waiting
                            [{:citizen/id :hugh,
                              :citizen/position (:position action)}])
        delivered (household/transfer at-chest (person at-chest :hugh) action)
        done (planning/complete-action at-chest
                                       delivered
                                       (person at-chest :hugh)
                                       50000)]
    (is (= :in-progress (:status (first (town/plans waiting :alice)))))
    (is (= :fulfilled (:status (first (town/plans done :alice)))))))

(deftest production-plans-are-remembered-by-listeners-for-the-current-day
  (let [db (town/initial-town)
        [alice hugh] (pair db)
        plan {:good :bread,
              :quantity 2,
              :inputs {:flour {1 4}},
              :conversation :breakfast,
              :occurred-ms 1000}
        announced (plans/announce-production db
                                             [alice hugh]
                                             :alice (select-keys
                                                      plan
                                                      [:good :quantity :inputs])
                                             :breakfast 1000)
        alice' (person announced :alice)
        hugh' (person announced :hugh)
        heard (first (plans/production-plans hugh' 1000))]
    (is (empty? (plans/production-plans alice' 1000)))
    (is (= {:good :bread,
            :quantity 2,
            :inputs {:flour {1 4}},
            :speaker :alice,
            :day (:day heard)}
           (select-keys heard [:good :quantity :inputs :speaker :day])))
    (is
      (plans/knows-production-plan?
        hugh'
        :alice
        1000
        {:good :bread, :quantity 2, :inputs {:flour {1 4}}, :occurred-ms -100}))
    (is (empty? (plans/production-plans hugh' (+ 1000 86400000))))
    (is (not (plans/knows-production-plan?
               hugh'
               :alice
               (+ 1000 86400000)
               {:good :bread, :quantity 2, :inputs {:flour {1 4}}})))))
