(ns learning-lord.town.market-learning-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.market-learning :as learning]))

(deftest attendance-learns-from-unsold-trips-and-recovers
  (let [first (learning/record-trip nil
                                    {:started-ms 1000, :sales 0, :proceeds 0}
                                    11000)
        second (learning/record-trip first
                                     {:started-ms 2000, :sales 0, :proceeds 0}
                                     22000)
        recovered (learning/record-trip
                    second
                    {:started-ms 3000, :sales 2, :proceeds 40}
                    33000)]
    (is (= {:trips 2,
            :sales 0,
            :proceeds 0,
            :unsold 0,
            :misses 2,
            :last {:time-ms 22000,
                   :away-ms 20000,
                   :sales 0,
                   :proceeds 0,
                   :unsold {},
                   :unsold? true,
                   :unsuccessful? true}}
           (get-in second [:market :attendance])))
    (is (= 2 (get-in recovered [:market :attendance :sales])))
    (is (= 40 (get-in recovered [:market :attendance :proceeds])))
    (is (false? (get-in recovered [:market :attendance :last :unsold?])))
    (is (> (learning/attendance-score {:citizen/trade-memory first})
           (learning/attendance-score {:citizen/trade-memory second})))
    (is (> (learning/attendance-score {:citizen/trade-memory recovered})
           (learning/attendance-score {:citizen/trade-memory second})))
    (is (not (learning/attendance-eligible? {:citizen/trade-memory second}
                                            22001)))
    (is (learning/attendance-eligible? {:citizen/trade-memory second}
                                       (+ 22000 (* 3 86400000))))))

(deftest buyers-wait-for-a-reliable-market-source-but-switch-after-misses
  (let [target {:good :new-good, :seller :direct-source}
        memory {:citizen/trade-memory
                  {:market {:goods {:new-good {:purchase 2,
                                               :missed-market 1,
                                               :last {:time-ms 1000}}}}}}
        failed (update-in memory
                          [:citizen/trade-memory :market :goods :new-good
                           :missed-market]
                          inc)]
    (is (learning/prefer-market? memory 2000 target false))
    (is (not (learning/prefer-market? memory 2000 target true)))
    (is (not (learning/prefer-market? failed 2000 target false)))))

(deftest market-outcomes-retain-the-reason-for-a-miss
  (let [memory
          (-> nil
              (learning/record-buyer-outcome :grain :seller :rejected 1000)
              (learning/record-buyer-outcome :grain :seller :out-of-stock 2000)
              (learning/record-buyer-outcome :grain :seller :cancelled 3000))]
    (is (= {:attempts 3,
            :price-refusal 1,
            :stock-shortage 1,
            :missed-market 1,
            :suppliers {:seller {:price-refusal 1,
                                 :stock-shortage 1,
                                 :missed-market 1,
                                 :last {:time-ms 3000,
                                        :outcome :missed-market}}},
            :last {:time-ms 3000, :outcome :missed-market}}
           (get-in memory [:market :goods :grain])))))
