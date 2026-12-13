(ns learning-lord.town.quiet-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.food :as food]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]))

(defn- resting
  []
  (d/db-with (town/initial-town :exploration)
             [[:db/retractEntity [:citizen/id :will]]
              {:citizen/id :joan,
               :citizen/hydration [900 0],
               :citizen/inventory {:roots 4800},
               :citizen/activity :idle}]))

(defn- seconds [db n] (nth (iterate #(town/advance % 1000) db) n))

(defn- joan [db] (d/entity db [:citizen/id :joan]))

(deftest idle-residents-reconsider-every-five-minutes-unless-interrupted
  (let [start (resting)
        original household/stock-target
        calls (atom 0)]
    (with-redefs [household/stock-target
                    (fn [db person] (swap! calls inc) (original db person))]
      (let [first-step (town/advance start 1000)
            checked @calls
            later (town/advance first-step 298999)]
        (is (= 1 checked))
        (is (= 299999 (town/time-ms later)))
        (is (= checked @calls))
        (is (= :idle (:citizen/activity (joan (town/advance later 1)))))
        (is (= 2 @calls))
        (is (= :seeking-water
               (:citizen/activity (joan (town/advance (town/make-thirsty later
                                                                         :joan)
                                                      1000)))))))))

(deftest hunger-and-bedtime-interrupt-a-wait
  (let [hungry (d/db-with (resting)
                          [{:citizen/id :joan,
                            :citizen/energy-deadline-ms 2500}])
        bedtime (* 16 3600000)
        evening (d/db-with (resting)
                           [{:town/id :town, :town/time-ms (- bedtime 3000)}
                            {:citizen/id :joan,
                             :citizen/hydration [900 (- bedtime 3000)],
                             :citizen/energy-deadline-ms (+ bedtime 10000)}])]
    (is (= 4800
           (get-in (joan (town/advance hungry 2499))
                   [:citizen/inventory :roots])))
    (is (= 4200
           (get-in (joan (town/advance hungry 2500))
                   [:citizen/inventory :roots])))
    (is (= :idle (:citizen/activity (joan (seconds evening 2)))))
    (is (= :sleeping (:citizen/activity (joan (seconds evening 3)))))))

(deftest a-wait-across-midnight-counts-toward-both-workdays
  (let [midnight (* 18 3600000)
        start (- midnight 2000)
        ready (d/db-with (resting)
                         [{:town/id :town, :town/time-ms start}
                          {:citizen/id :joan,
                           :citizen/profession :carpenter,
                           :citizen/last-bedtime-ms (* 16 3600000),
                           :citizen/hydration [900 start],
                           :citizen/energy-deadline-ms (+ start 3600000)}])
        waiting (joan (seconds ready 5))
        workload (:citizen/workload waiting)]
    (is (= (+ start 300000) (:citizen/idle-until-ms waiting)))
    (is (= [{:idle 2000}] (:days workload)))
    (is (= :idle (:activity workload)))
    (is (= midnight (:since workload)))))

(deftest repeated-seconds-respect-deadlines
  (let [base (resting)
        bedtime (* 16 3600000)
        midnight (* 18 3600000)]
    (doseq [tx [[{:citizen/id :joan, :citizen/energy-deadline-ms 2500}]
                [{:citizen/id :joan,
                  :citizen/hydration [900 (- 3000 (* 6 3600000))]}]
                [{:citizen/id :joan,
                  :citizen/wake-ms 3000,
                  :citizen/activity :sleeping}]
                [{:citizen/id :joan,
                  :citizen/foraging [:forest 0],
                  :citizen/activity :foraging}
                 {:town/id :town, :town/time-ms (- food/batch-ms 3000)}]
                [{:town/id :town, :town/time-ms (- bedtime 3000)}
                 {:citizen/id :joan,
                  :citizen/hydration [900 (- bedtime 3000)],
                  :citizen/energy-deadline-ms (+ bedtime 10000)}]
                [{:town/id :town, :town/time-ms (- midnight 3000)}
                 {:citizen/id :joan,
                  :citizen/wake-ms (+ midnight 600000),
                  :citizen/activity :sleeping,
                  :citizen/workload {:since 0, :activity :idle}}]]]
      (let [start (d/db-with base tx)]
        (is (= (town/advance start 5000) (seconds start 5)) (pr-str tx))))))

(deftest worn-clothes-are-replaced-at-the-next-idle-check
  (let [ready (d/db-with (resting)
                         [{:town/id :town,
                           :town/scenario :economy,
                           :town/workstations? true}
                          {:household/id :joan, :household/coins 0}
                          {:citizen/id :joan,
                           :citizen/household :joan,
                           :citizen/inventory {:roots 4800, :garment 1},
                           :citizen/clothing-until-ms 4000}])
        before (seconds ready 299)
        dressed (town/advance before 1000)]
    (is (= 1 (get-in (joan before) [:citizen/inventory :garment])))
    (is (> (:citizen/clothing-until-ms (joan dressed)) 4000))
    (is (= (town/advance ready 300000) dressed))))

(deftest a-new-field-job-waits-for-the-next-idle-check
  (let [db (town/initial-town :farming)
        pos (:place/position (d/entity db [:place/id :joan-section-1]))
        state {:at 0,
               :growth (- farming/load-ms 3000),
               :water (* 2 farming/load-ms),
               :weeded? false,
               :crop :flax}
        start (d/db-with
                db
                (cons {:place/id :joan-section-1, :field/state state}
                      (for [{:keys [e v]} (d/datoms db :aevt :citizen/id)]
                        (if (= v :joan)
                          {:db/id e,
                           :citizen/position pos,
                           :citizen/activity :idle,
                           :citizen/hydration [900 0],
                           :citizen/inventory {:roots 4800},
                           :citizen/fields {:joan-section-1 {:position pos,
                                                             :state state}}}
                          [:db/retractEntity e]))))
        before (seconds start 299)
        working (town/advance before 1000)
        finish (get-in (joan working) [:citizen/action :complete-ms])]
    (is (= :idle (:citizen/activity (joan before))))
    (is (= :weed (get-in (joan working) [:citizen/action :job])))
    (is (= (+ 300000 farming/hour-ms) finish))
    (when finish
      (let [near (d/db-with working
                            [{:town/id :town, :town/time-ms (- finish 3000)}])]
        (is (= (town/advance near 3000) (seconds near 3)))
        (is (true? (get-in (joan (seconds near 3))
                           [:citizen/fields :joan-section-1 :state
                            :weeded?])))))))
