(ns learning-lord.town.motivation-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.interface :as town]))

(defn- resting
  []
  (d/db-with (town/initial-town :exploration)
             [[:db/retractEntity [:citizen/id :will]]
              {:citizen/id :joan,
               :citizen/hydration [900 0],
               :citizen/traits {:extraversion 0.5},
               :citizen/inventory {:roots 4800},
               :citizen/activity :idle}]))

(defn- motivation [db] (:motivation (town/inspect-citizen db :joan)))

(deftest unchanged-intervals-are-projected-on-demand
  (let [db (resting)
        start (town/advance db 1)
        fast (town/advance db 60000)
        normal (nth (iterate town/tick db) 600)
        stored #(:citizen/needs (d/entity % [:citizen/id :joan]))]
    (is (= (stored start) (stored fast)))
    (is (= 0 (:at-ms (stored fast))))
    (is (= (motivation normal) (motivation fast)))
    (is (= 1000.0 (:social-ms (motivation fast))))
    (is (= 0.5 (:boredom (motivation fast))))))

(deftest sleep-closes-the-day-before-learning
  (let [night (* 16 3600000)
        ready (d/db-with (resting)
                         [{:town/id :town, :town/time-ms (dec night)}
                          {:citizen/id :joan,
                           :citizen/hydration [900 night],
                           :citizen/energy-deadline-ms (+ night 36000000),
                           :citizen/needs {:at-ms (dec night),
                                           :activity :bowl,
                                           :exposure-ms {:bowl 3000},
                                           :partners #{},
                                           :sleeping? false,
                                           :social-ms 10000.0,
                                           :boredom 40.0}}])
        asleep (town/advance ready 1)
        later (town/advance asleep 30000)]
    (is (:sleeping? (motivation asleep)))
    (is (empty? (:exposure-ms (motivation asleep))))
    (is (< 19.99 (:boredom (motivation asleep)) 20.01))
    (is (= (select-keys (motivation asleep) [:boredom :social-ms])
           (select-keys (motivation later) [:boredom :social-ms])))))

(deftest passive-waits-have-no-activity-stimulation
  (doseq [action [{:kind :drink, :queued-ms 0}
                  {:kind :build-object, :waiting-for-site? true}]]
    (let [db (d/db-with (resting) [{:citizen/id :joan, :citizen/action action}])
          after (#'sim/track-time
                 db
                 (d/entity db [:citizen/id :joan])
                 0
                 60000
                 (:kind action))]
      (is (zero? (:stimulation (motivation after)))))))
