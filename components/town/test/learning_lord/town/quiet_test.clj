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

(deftest unchanged-seconds-reuse-decisions-until-the-town-is-edited
  (let [start (resting)
        original household/stock-target
        calls (atom 0)]
    (with-redefs [household/stock-target
                    (fn [db person] (swap! calls inc) (original db person))]
      (let [first-step (town/advance start 1000)
            checked @calls
            later (seconds first-step 10)]
        (is (pos? checked))
        (is (= 11000 (town/time-ms later)))
        (is (= checked @calls))
        (is (= :seeking-water
               (:citizen/activity (joan (town/advance (town/make-thirsty later
                                                                         :joan)
                                                      1000)))))))))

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

(deftest worn-clothes-interrupt-idle-seconds
  (let [ready (d/db-with (resting)
                         [{:town/id :town,
                           :town/scenario :economy,
                           :town/workstations? true}
                          {:household/id :joan, :household/coins 0}
                          {:citizen/id :joan,
                           :citizen/household :joan,
                           :citizen/inventory {:roots 4800, :garment 1},
                           :citizen/clothing-until-ms 4000}])
        before (seconds ready 3)
        dressed (town/advance before 1000)]
    (is (= 1 (get-in (joan before) [:citizen/inventory :garment])))
    (is (> (:citizen/clothing-until-ms (joan dressed)) 4000))
    (is (= (town/advance ready 4000) dressed))))

(deftest idle-field-becomes-ready-and-work-finishes-at-the-same-time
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
        working (seconds start 3)
        finish (get-in (joan working) [:citizen/action :complete-ms])]
    (is (= :weed (get-in (joan working) [:citizen/action :job])))
    (is (= (+ 3000 farming/hour-ms) finish))
    (when finish
      (let [near (d/db-with working
                            [{:town/id :town, :town/time-ms (- finish 3000)}])]
        (is (= (town/advance near 3000) (seconds near 3)))
        (is (true? (get-in (joan (seconds near 3))
                           [:citizen/fields :joan-section-1 :state
                            :weeded?])))))))
