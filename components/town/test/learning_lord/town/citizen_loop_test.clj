(ns learning-lord.town.citizen-loop-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.files :as files]
            [learning-lord.town.simulation :as simulation])
  (:import (java.io File)))

(deftest advancing-time-resets-the-loop-limit
  (let [log (File/createTempFile "simulation-errors" ".log")
        action {:kind :craft, :good :garment}
        town (d/db-with (simulation/initial-town)
                        [{:citizen/id :edith, :citizen/action action}])
        calls (atom 0)
        step (fn [db _ _ time end _]
               (let [n (swap! calls inc)]
                 [db
                  (cond (= n 100) (inc time)
                        (> n 200) end
                        :else time)]))]
    (try
      (with-redefs [files/workspace-path (constantly (.toPath log))
                    economy/step step]
        (let [error
                (try
                  (#'simulation/advance-citizen town [:citizen/id :edith] 0 2)
                  (catch clojure.lang.ExceptionInfo error error))
              details (ex-data error)]
          (is (= 200 @calls))
          (is (:citizen-loop details))
          (is (= :edith (:citizen details)))
          (is (= 100 (:iterations details)))
          (is (= 1 (:time-ms details)))
          (is (= (repeat 10 action) (:recent-actions details)))
          (is (= details (edn/read-string (slurp log))))))
      (finally (.delete log)))))

(deftest only-unfinished-crafts-skip-the-end-pass
  (doseq [[complete-ms expected] [[11 [0]] [10 [0 10]]]]
    (let [times (atom [])
          town (d/db-with (simulation/initial-town)
                          [{:citizen/id :edith,
                            :citizen/action {:kind :craft,
                                             :good :garment,
                                             :complete-ms complete-ms}}])]
      (with-redefs [economy/step
                      (fn [db _ _ time end _] (swap! times conj time) [db end])]
        (#'simulation/advance-citizen town [:citizen/id :edith] 0 10))
      (is (= expected @times)))))
