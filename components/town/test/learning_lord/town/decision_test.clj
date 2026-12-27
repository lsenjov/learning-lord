(ns learning-lord.town.decision-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.decision :as decision]))

(deftest only-the-original-snapshot-citizen-and-time-can-reuse-a-result
  (let [calls (atom 0)
        compute (fn [_ _ _] (swap! calls inc))
        town {:town/id :town}
        citizen {:citizen/id :joan}
        choose (fn [db person time]
                 [(decision/reuse db person time compute)
                  (decision/reuse (into {} db) person time compute)
                  (decision/reuse db (into {} person) time compute)
                  (decision/reuse db person (inc time) compute)
                  (decision/reuse db person time compute)])]
    (is (= [1 2 3 4 1] (decision/within town citizen 4 choose)))
    (is (= [5 6 7 8 5] (decision/within town citizen 4 choose)))
    (is (= 9 (decision/reuse town citizen 4 compute)))))

(deftest nested-calculations-keep-separate-results
  (let [calls (atom 0)
        demand (fn [_ _ _] (swap! calls inc))
        production (fn [db person time]
                     (inc (decision/reuse db person time demand)))
        choose (fn [db person time]
                 [(decision/reuse db person time production)
                  (decision/reuse db person time demand)
                  (decision/reuse db person time production)])]
    (is (= [2 1 2] (decision/within {} {} 4 choose)))
    (is (= 1 @calls))))
