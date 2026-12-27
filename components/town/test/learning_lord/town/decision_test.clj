(ns learning-lord.town.decision-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.decision :as decision]
            [learning-lord.town.simulation :as simulation]
            [learning-lord.town.construction :as construction]))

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

(deftest shortage-and-work-choice-share-only-an-unchanged-snapshot
  (doseq [change [nil :shortage :commission]]
    (let [town (d/db-with (d/empty-db) [{:db/id 1, :citizen/id :joan}])
          calls (atom 0)
          compute (fn [_ _ _] (swap! calls inc))
          revise (fn [db stage]
                   (if (= change stage)
                     (d/db-with db [[:db/add 1 :citizen/activity stage]])
                     db))]
      (with-redefs [simulation/record-object-shortage
                      (fn [db c time]
                        (decision/reuse db c time compute)
                        (revise db :shortage))
                    construction/commission (fn [db c _]
                                              (is (identical? db
                                                              (d/entity-db c)))
                                              (revise db :commission))
                    simulation/work-choice
                      (fn [db c time]
                        (is (identical? db (d/entity-db c)))
                        (decision/reuse db c time compute)
                        (decision/reuse db c time compute))]
        (let [[db citizen result] (decision/within town
                                                   (d/entity town 1)
                                                   1000
                                                   #'simulation/prepare-work)]
          (is (identical? db (d/entity-db citizen)))
          (is (= change (:citizen/activity citizen)))
          (is (= (if change 2 1) result @calls)))))))
