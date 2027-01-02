(ns learning-lord.town.discovery-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.discovery :as discovery]
            [learning-lord.town.interface :as town]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.study :as study]
            [learning-lord.town.techniques :as tech]))

(deftest one-association-per-bedtime-snapshot
  (let [p {:db/id 1,
           :citizen/id :p,
           :citizen/knowledge {},
           :citizen/products #{:thread :garment :clothing-block},
           :citizen/witnessed {:garment 1000},
           :citizen/traits {:openness 1}}
        ideas (fn [p t]
                (some #(when (= :citizen/ideas (nth % 2)) (last %))
                      (discovery/remember p t)))
        tries (map #(ideas p %) (range 1001 1021))]
    (is (some :garment tries))
    (is (every? #(<= (count %) 1) tries))
    (is (= (ideas p 1234) (ideas p 1234)))
    (is (not-any? :garment
                  (map #(ideas (assoc p :citizen/products #{}) %)
                    (range 1001 1021))))
    (is (nil? (discovery/investigation p 1002)))))

(deftest prerequisite-knowledge-and-practical-speed-are-independent
  (is (= {} (tech/credit {} :pastry-making 100 :observation)))
  (let [prior (tech/credit {}
                           :dough-making
                           (tech/required-ms :dough-making)
                           :instruction)
        half (tech/credit prior
                          :pastry-making
                          (/ (tech/required-ms :pastry-making) 2)
                          :instruction)]
    (is (= 10 (tech/experiment-multiplier prior :pastry-making)))
    (is (= 13/2 (tech/experiment-multiplier half :pastry-making)))
    (is (= 1/2 (tech/experiment-chance half :pastry-making 0)))
    (is (= 9/10 (tech/experiment-chance {} nil 5)))))

(deftest practice-applies-after-sleep-and-does-not-grant-unseen-methods
  (let [db (town/initial-town)
        person #(d/entity % [:citizen/id :alice])
        db (d/db-with db
                      (study/practice (person db)
                                      :garment
                                      :sewing
                                      :instruction
                                      0
                                      (tech/required-ms :sewing)
                                      :edith))
        after (d/db-with db (study/learn db :alice))]
    (is (not (knowledge/known? (person db) :garment)))
    (is (knowledge/known? (person after) :garment))
    (is (not (knowledge/known? (person after) :woollen-garment)))
    (is (tech/knows? (:citizen/techniques (person after)) :sewing))))
