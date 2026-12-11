(ns learning-lord.town.woodcutting-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]))

(defn- agnes [db] (d/entity db [:citizen/id :agnes]))
(defn- inventory [db good] (get (:citizen/inventory (agnes db)) good 0))

(defn- ready
  []
  (d/db-with (town/initial-town)
             [{:citizen/id :agnes, :citizen/hydration [900 0]}]))

(deftest a-log-is-sawn-at-the-bench-into-one-batch
  (let [initial (ready)
        bench (:place/position (d/entity initial [:place/id :agnes-sawbench]))
        walking (town/advance initial 1000)
        working (town/advance walking 29000)
        completed (town/advance working 900000)
        later (town/advance completed 1800000)]
    (is (= 6 (inventory initial :logs) (inventory walking :logs)))
    (is (= 0 (inventory initial :planks) (inventory working :planks)))
    (is (= :sawing-planks (:citizen/activity (agnes walking))))
    (is (not= bench (:citizen/position (agnes walking))))
    (is (= bench (:citizen/position (agnes working))))
    (is (= 5 (inventory working :logs) (inventory later :logs)))
    (is (= 2 (inventory completed :planks) (inventory later :planks)))
    (is (= 10 (get (:citizen/costs (agnes completed)) :planks)))))

(deftest a-log-without-recorded-cost-uses-its-baseline
  (let [initial (ready)
        unpriced (d/db-with initial
                            [{:citizen/id :agnes,
                              :citizen/costs (dissoc (:citizen/costs (agnes
                                                                       initial))
                                               :logs)}])
        completed (town/advance unpriced 960000)]
    (is (= 15 (get (:citizen/costs (agnes completed)) :planks)))))

(deftest a-woodcutter-needs-a-usable-bench-and-a-log
  (let [initial (ready)
        no-access (d/db-with initial
                             [{:place/id :agnes-sawbench, :place/owner :will}])
        no-logs (d/db-with initial
                           [{:citizen/id :agnes,
                             :citizen/inventory {:roots 8000}}])
        en-route (town/advance initial 1000)
        lost-access (d/db-with en-route
                               [{:place/id :agnes-sawbench,
                                 :place/owner :will}])]
    (doseq [db [no-access no-logs lost-access]]
      (let [after (town/advance db 960000)]
        (is (zero? (inventory after :planks)))
        (is (= (inventory db :logs) (inventory after :logs)))))))
