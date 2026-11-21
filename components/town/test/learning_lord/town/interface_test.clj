(ns learning-lord.town.interface-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]))

(defn- remembered-water
  [db citizen]
  (town/remembered-sources db citizen :water))

(defn- observation-ids
  [db citizen]
  (into #{}
        (map :db/id)
        (:observation/_citizen (d/entity db [:citizen/id citizen]))))

(deftest well-memory
  (let [initial (town/initial-town)
        both-observed (-> initial
                          (town/observe-well :joan 1)
                          (town/observe-well :will 1))
        well-dry (town/set-well-water both-observed false)
        joan-observed (town/observe-well well-dry :joan 2)
        joan-slept (town/sleep joan-observed :joan)]
    (is (= #{} (remembered-water initial :joan)))
    (is (= #{:chapel-well} (remembered-water both-observed :joan)))
    (is (= #{:chapel-well} (remembered-water both-observed :will)))
    (is (= #{:chapel-well} (remembered-water well-dry :joan)))
    (is (= #{:chapel-well} (remembered-water well-dry :will)))
    (is (= #{} (remembered-water joan-observed :joan)))
    (is (= #{:chapel-well} (remembered-water joan-observed :will)))
    (is (= #{} (town/remembered-sources joan-observed :will :grain)))
    (is (= #{} (remembered-water joan-slept :joan)))
    (is (= #{:chapel-well} (remembered-water joan-slept :will)))
    (is (= 2 (count (observation-ids joan-observed :joan))))
    (is (= 1 (count (observation-ids joan-slept :joan))))
    (is (empty? (filter (observation-ids joan-slept :joan)
                  (observation-ids both-observed :joan))))
    (is (= (observation-ids both-observed :will)
           (observation-ids joan-slept :will)))))

(deftest latest-observation
  (let [wet (town/observe-well (town/initial-town) :joan 2)
        dry (town/set-well-water wet false)
        older (town/observe-well dry :joan 1)
        same-tick (town/observe-well older :joan 2)
        refilled (town/set-well-water same-tick true)]
    (is (= #{:chapel-well} (remembered-water older :joan)))
    (is (= #{} (remembered-water same-tick :joan)))
    (is (= #{:chapel-well}
           (remembered-water (town/observe-well refilled :joan 2) :joan)))))

(deftest independent-memories
  (let [initial (-> (town/initial-town)
                    (town/observe-well :joan 1)
                    (town/observe-well :will 1))
        other-observation {:observation/citizen [:citizen/id :joan],
                           :observation/activity :draw,
                           :observation/place [:place/id :chapel-well],
                           :observation/good :water,
                           :observation/available? true,
                           :observation/tick 2}
        observed (-> initial
                     (town/set-well-water false)
                     (town/observe-well :joan 2)
                     (town/observe-well :will 2)
                     (d/db-with
                       [{:db/id -1, :place/id :other-well}
                        (assoc other-observation :observation/place -1)
                        (assoc other-observation :observation/activity :trade)
                        (assoc other-observation :observation/good :grain)]))
        slept (town/sleep observed :joan)]
    (is (= #{:other-well} (remembered-water slept :joan)))
    (is (= #{:chapel-well} (town/remembered-sources slept :joan :grain)))
    (is (= (apply disj
             (observation-ids observed :joan)
             (observation-ids initial :joan))
           (observation-ids slept :joan)))
    (is (= 2 (count (observation-ids slept :will))))))
