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

(defn- stocked
  []
  (let [db (ready)]
    (d/db-with
      db
      [{:citizen/id :agnes,
        :citizen/inventory (assoc (:citizen/inventory (agnes db)) :logs 6),
        :citizen/costs (assoc (:citizen/costs (agnes db)) :logs 30)}])))

(deftest a-forest-work-block-produces-one-log
  (let [db (ready)
        forest {:id :forest, :kind :forest, :position [275.0 246.0]}
        near-forest (d/db-with db
                               [{:citizen/id :agnes,
                                 :citizen/position [275.0 244.0],
                                 :citizen/discovered-places
                                   (assoc (:citizen/discovered-places (agnes
                                                                        db))
                                     :forest forest)}])
        walking (town/advance near-forest 1000)
        cutting (town/advance walking 1000)
        finish (:complete-ms (:citizen/action (agnes cutting)))
        before (town/advance cutting (- finish (town/time-ms cutting) 1))
        log (town/advance before 1)
        planks (town/advance log 1200000)]
    (is (= :cutting-logs (:citizen/activity (agnes cutting))))
    (is (not= (:position forest) (:citizen/position (agnes walking))))
    (is (= (:position forest) (:citizen/position (agnes cutting))))
    (is (= 0 (inventory walking :logs) (inventory before :logs)))
    (is (= 1 (inventory log :logs)))
    (is (= 5 (get (:citizen/costs (agnes log)) :logs)))
    (is (zero? (inventory planks :logs)))
    (is (= 2 (inventory planks :planks)))))

(deftest a-log-is-sawn-at-the-bench-into-one-batch
  (let [initial (stocked)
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
  (let [initial (stocked)
        unpriced (d/db-with initial
                            [{:citizen/id :agnes,
                              :citizen/costs (dissoc (:citizen/costs (agnes
                                                                       initial))
                                               :logs)}])
        completed (town/advance unpriced 960000)]
    (is (= 15 (get (:citizen/costs (agnes completed)) :planks)))))

(deftest a-woodcutter-needs-a-usable-bench
  (let [initial (stocked)
        no-access (d/db-with initial
                             [{:place/id :agnes-sawbench, :place/owner :will}])
        en-route (town/advance initial 1000)
        lost-access (d/db-with en-route
                               [{:place/id :agnes-sawbench,
                                 :place/owner :will}])]
    (doseq [db [no-access lost-access]]
      (let [after (town/advance db 960000)]
        (is (zero? (inventory after :planks)))
        (is (= (inventory db :logs) (inventory after :logs)))))))
