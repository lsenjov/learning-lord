(ns learning-lord.town.commitments-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.interface :as town]))

(defn person [db id] (d/entity db [:citizen/id id]))
(defn pair [db] (mapv #(person db %) [:alice :hugh]))
(def food
  {:goal :food,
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
