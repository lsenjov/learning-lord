(ns learning-lord.town.workload-test
  (:require [learning-lord.town.construction-fixture :as fixture]
            [learning-lord.town.knowledge :as knowledge]
            [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.interface :as town]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.workload :as workload]))

(def ^:private hour-ms 3600000)
(def ^:private day-ms (* 24 hour-ms))
(def ^:private midnight-ms (* 18 hour-ms))

(defn- world
  ([rate]
   (let [town (d/db-with (d/empty-db {:citizen/id {:db/unique
                                                     :db.unique/identity}})
                         [(cond-> {:citizen/id :worker}
                            rate (assoc :citizen/carpentry-rate rate))])]
     [town (d/entity town [:citizen/id :worker])]))
  ([] (world nil)))

(defn- record
  [town citizen start end status]
  (let [town (cond-> (workload/record-time town citizen start end status)
               (zero? (mod (town/civil-time-ms end) day-ms))
                 (workload/finish-day end))]
    [town (d/entity town [:citizen/id :worker])]))

(defn- rate [citizen] (workload/hourly-rate citizen))

(defn- complete-day
  [town citizen day busy-ms]
  (let [start (+ (* -6 hour-ms) (* day day-ms))
        end (+ start day-ms)
        busy-end (+ start busy-ms)
        [town citizen] (if (pos? busy-ms)
                         (record town citizen start busy-end :busy)
                         [town citizen])
        [town citizen] (if (< busy-ms day-ms)
                         (record town citizen busy-end end :idle)
                         [town citizen])]
    [town citizen]))

(deftest hourly-rate-has-default-and-floor
  (let [[_ citizen] (world)]
    (is (= pricing/baseline-hourly-return (rate citizen)))
    (is (= 20 (rate {:citizen/carpentry-rate 10})))
    (is (= 35 (rate {:citizen/carpentry-rate 35})))))

(deftest daily-utilization-boundaries
  (doseq [[utilization expected] [[0 90] [1/4 95] [1/2 100] [3/4 100] [4/5 105]
                                  [9/10 110]]]
    (testing (str "utilization " utilization)
      (let [[town citizen] (world 100)
            [town citizen] (complete-day town citizen 0 (* day-ms utilization))]
        (is (= expected (rate (d/entity town [:citizen/id :worker]))))))))

(deftest rates-can-fall-to-floor-and-grow-without-a-cap
  (let [[town citizen] (world 21)
        [town citizen] (complete-day town citizen 0 0)
        [town citizen] (complete-day town citizen 1 0)
        floor-rate (rate (d/entity town [:citizen/id :worker]))
        [town citizen] (world 1000)
        [town citizen] (complete-day town citizen 0 day-ms)]
    (is (= 20 floor-rate))
    (is (= 1100 (rate (d/entity town [:citizen/id :worker]))))))

(deftest rolling-utilization-drops-days-older-than-seven
  (let [[town citizen] (world 100)
        [town citizen] (complete-day town citizen 0 day-ms)
        [town citizen] (reduce (fn [[town citizen] day]
                                 (complete-day town citizen day 0))
                         [town citizen]
                         (range 1 7))
        [town citizen] (complete-day town citizen 7 day-ms)]
    ;; The first busy day has left the seven-day window, so the last week
    ;; is 1/7 busy. Including older history would produce exactly 25%
    ;; instead.
    (is (= 66 (rate (d/entity town [:citizen/id :worker]))))))

(deftest personal-time-does-not-create-availability
  (let [[town citizen] (world 100)
        [town citizen]
          (record town citizen (* -6 hour-ms) midnight-ms :personal)]
    (is (= 100 (rate (d/entity town [:citizen/id :worker]))))))

(deftest splitting-an-unchanged-interval-does-not-change-its-result
  (let [[whole-town whole-citizen] (world 100)
        [whole-town whole-citizen]
          (record whole-town whole-citizen (* -6 hour-ms) midnight-ms :busy)
        [split-town split-citizen] (world 100)
        start (* -6 hour-ms)
        middle (+ start (/ day-ms 3))
        [split-town split-citizen]
          (record split-town split-citizen start middle :busy)
        [split-town split-citizen]
          (record split-town split-citizen middle midnight-ms :busy)]
    (is (= (rate (d/entity whole-town [:citizen/id :worker]))
           (rate (d/entity split-town [:citizen/id :worker]))))))

(deftest a-job-across-midnight-changes-the-next-quote-only
  (let [start (- midnight-ms 500)
        db (d/db-with (town/initial-town)
                      [{:town/id :town, :town/time-ms start}
                       {:citizen/id :thomas,
                        :citizen/inventory {:planks 6, :roots 4800},
                        :citizen/costs {:planks 60}}
                       {:household/id :alice, :household/needs-bed? true}])
        ordered (fixture/commission db (d/entity db [:citizen/id :alice]) start)
        working (d/db-with ordered
                           [{:citizen/id :thomas,
                             :citizen/action {:kind :build-bed,
                                              :customer :alice,
                                              :complete-ms (+ midnight-ms
                                                              60000)}}])
        after (town/advance working 1000)
        carpenter (d/entity after [:citizen/id :thomas])]
    (is (= 44 (workload/hourly-rate carpenter)))
    (is (= 940 (construction/quote-project carpenter :bed)))
    (is (= 860
           (:coins (:household/bed-order (d/entity after
                                                   [:household/id :alice])))))))

(deftest midnight-orders-use-the-new-rate-in-either-citizen-order
  (doseq [[buyer carpenter] [[:alice :thomas] [:thomas :alice]]]
    (let [start (- midnight-ms 500)
          db (d/db-with
               (d/db-with (town/initial-town)
                          (for [id [:joan :will :robert :edith :agnes]]
                            {:citizen/id id,
                             :citizen/wake-ms (+ midnight-ms hour-ms)}))
               [{:town/id :town, :town/time-ms start}
                {:place/id :alice-chest, :chest/inventory {:salad 10000}}
                {:citizen/id :hugh, :citizen/wake-ms (+ midnight-ms hour-ms)}
                {:citizen/id buyer,
                 :citizen/home :alice-home,
                 :citizen/position [539.0 506.5],
                 :citizen/last-bedtime-ms start,
                 :citizen/energy-deadline-ms (+ midnight-ms hour-ms),
                 :citizen/inventory {:salad 600},
                 :citizen/household :alice,
                 :citizen/profession :weaver,
                 :citizen/knowledge (knowledge/initial :weaver),
                 :citizen/skills (skills/initial :weaver),
                 :citizen/wake-ms midnight-ms,
                 :citizen/hydration [900 start]}
                {:citizen/id carpenter,
                 :citizen/home :thomas-home,
                 :citizen/position [539.0 506.5],
                 :citizen/hydration [900 start],
                 :citizen/last-bedtime-ms start,
                 :citizen/energy-deadline-ms (+ midnight-ms hour-ms),
                 :citizen/idle-until-ms (+ midnight-ms hour-ms),
                 :citizen/household :thomas,
                 :citizen/profession :carpenter,
                 :citizen/knowledge (knowledge/initial :carpenter),
                 :citizen/skills (skills/initial :carpenter),
                 :citizen/inventory {:planks 6, :roots 4800},
                 :citizen/costs {:planks 60},
                 :citizen/workload {:since (- start hour-ms), :activity :idle}}
                {:household/id :alice, :household/needs-bed? true}])
          after (town/advance db 1000)
          order (:household/bed-order (d/entity after [:household/id :alice]))]
      (is (= 780 (:coins order)))
      (is (= midnight-ms (:ordered-ms order))))))
