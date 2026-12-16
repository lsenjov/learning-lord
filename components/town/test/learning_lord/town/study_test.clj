(ns learning-lord.town.study-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.study :as study]))

(def schema
  {:citizen/id {:db/unique :db.unique/identity},
   :memory/citizen {:db/valueType :db.type/ref},
   :study/pending-for {:db/valueType :db.type/ref},
   :practice/detail-for {:db/valueType :db.type/ref}})

(defn- db [] (d/empty-db schema))

(deftest study-records-awareness-and-instruction
  (let [base (d/db-with (db)
                        [{:citizen/id :learner,
                          :citizen/profession :farmer,
                          :citizen/knowledge (knowledge/initial :farmer)}])
        citizen (d/entity base [:citizen/id :learner])
        aware (d/db-with
                base
                (study/experience citizen :garment :conversation 0 1000 nil))
        aware-tx (study/learn aware :learner)
        aware (d/db-with aware aware-tx)
        pending (d/db-with aware
                           (study/experience (d/entity aware
                                                       [:citizen/id :learner])
                                             :garment
                                             :instruction 1000
                                             115201000 nil))
        learned (d/db-with pending (study/learn pending :learner))
        record (get (:citizen/knowledge (d/entity learned
                                                  [:citizen/id :learner]))
                    :garment)]
    (is (= :aware
           (:state (get (:citizen/knowledge (d/entity aware
                                                      [:citizen/id :learner]))
                        :garment))))
    (is (= :known (:state record)))
    (is (= 115200000 (:progress-ms record)))
    (is (= 115201000 (:learned-ms record)))
    (is (empty? (:study/_pending-for (d/entity learned
                                               [:citizen/id :learner]))))
    (is (empty? (study/learn learned :learner)))))

(deftest observation-and-experiment-add-fractional-progress
  (let [base (d/db-with (db)
                        [{:citizen/id :learner,
                          :citizen/profession :farmer,
                          :citizen/knowledge {}}])
        citizen (d/entity base [:citizen/id :learner])
        db (d/db-with
             base
             (study/experience citizen :garment :observation 0 3600000 nil))
        db (d/db-with db
                      (study/experience (d/entity db [:citizen/id :learner])
                                        :garment
                                        :experiment 3600000
                                        7200000 nil))
        db (d/db-with db (study/learn db :learner))
        record (get (:citizen/knowledge (d/entity db [:citizen/id :learner]))
                    :garment)]
    (is (= :learning (:state record)))
    (is (= 2700000 (:progress-ms record)))))
