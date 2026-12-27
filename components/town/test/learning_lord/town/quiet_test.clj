(ns learning-lord.town.quiet-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.food :as food]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.simulation :as simulation]))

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

(defn- away
  []
  (d/db-with (resting) [{:citizen/id :joan, :citizen/position [104.0 144.0]}]))

(defn- heading-home
  []
  (d/db-with (away) [{:citizen/id :joan, :citizen/activity :going-home}]))

(deftest a-walk-home-keeps-observing-without-reconsidering-on-every-step
  (let [ready (d/db-with (heading-home)
                         [{:place/id :tree,
                           :place/kind :tree,
                           :place/position [19.0 144.0]}])
        original @#'simulation/work-choice
        calls (atom [])]
    (with-redefs [simulation/work-choice (fn [db citizen time]
                                           (swap! calls conj time)
                                           (original db citizen time))]
      (let [walking (town/advance ready 1000)]
        (is (= [0] @calls))
        (is (= [102.6 144.0] (:citizen/position (joan walking))))
        (is (get-in (joan walking) [:citizen/discovered-places :tree]))
        (is (pos? (get-in (town/inspect-citizen walking :joan)
                          [:motivation :social-ms])))
        (town/advance walking 1000)
        (is (= [0] @calls))))
    (let [home (joan (town/advance ready 10000))]
      (is (= [90.0 144.0] (:citizen/position home)))
      (is (= :idle (:citizen/activity home)))
      (is (= 10000 (:citizen/idle-since-ms home))))))

(deftest walking-past-a-doorway-on-the-way-to-sleep
  (let [bedtime (* 16 3600000)
        ready (d/db-with (heading-home)
                         [{:town/id :town, :town/time-ms bedtime}
                          {:citizen/id :joan,
                           :citizen/hydration [900 bedtime],
                           :citizen/energy-deadline-ms (+ bedtime 60000)}
                          {:place/id :inn,
                           :place/kind :home,
                           :place/position [100.0 138.0],
                           :home/room {:bounds [94.0 134.0 106.0 142.0],
                                       :door [100.0 142.0]}}
                          {:place/id :public-bed,
                           :place/kind :bed,
                           :place/position [100.0 138.0],
                           :fixture/home :inn}])
        steps (iterate #(town/advance % 500) ready)
        outside (joan (nth steps 4))
        passing-door (joan (nth steps 6))
        taken (d/db-with ready
                         [{:citizen/id :sleeper,
                           :citizen/sleep-outcome {:surface :bed,
                                                   :fixture :public-bed},
                           :citizen/wake-ms (+ bedtime 50000)}])
        occupied-steps (iterate #(town/advance % 500) taken)
        vacated (d/db-with (nth occupied-steps 6)
                           [[:db/retractEntity [:citizen/id :sleeper]]])
        asleep (joan (nth occupied-steps 21))]
    (is (= :sleeping (:citizen/activity asleep)))
    (is (= [90.0 144.0] (:citizen/position asleep)))
    (is (nil? (:citizen/occupied-beds asleep)))
    (is (= :public-bed
           (get-in (joan (town/advance vacated 100))
                   [:citizen/walk :target :outcome :fixture])))
    (is (= :home (get-in outside [:citizen/walk :target :kind])))
    (is (nil? (get-in outside [:citizen/discovered-places :public-bed])))
    (is (= :public-bed
           (get-in passing-door [:citizen/walk :target :outcome :fixture])))))

(deftest needs-at-the-end-of-a-walking-step-are-immediate
  (let [walk (fn [attributes]
               (joan (town/advance (d/db-with (heading-home)
                                              [(assoc attributes
                                                 :citizen/id :joan)])
                                   1000)))
        hungry (walk {:citizen/energy-deadline-ms 1000})
        thirsty (walk {:citizen/hydration [900 (- 1000 (* 6 3600000))]})
        bedtime (* 16 3600000)
        start (- bedtime 1000)
        evening (d/db-with (away)
                           [{:town/id :town, :town/time-ms start}
                            {:citizen/id :joan,
                             :citizen/inventory {},
                             :citizen/hydration [900 start],
                             :citizen/energy-deadline-ms (+ bedtime 60000)}])]
    (is (= 4200 (get-in hungry [:citizen/inventory :roots])))
    (is (= :seeking-water (:citizen/activity thirsty)))
    (is (= :seeking-food (:citizen/activity (joan (town/advance evening 999)))))
    (is (= :going-home
           (:citizen/activity (joan (town/advance evening 1000)))))))

(deftest idle-residents-walk-home-after-a-full-wait-and-stay-awake
  (let [start (away)
        before (town/advance start 299999)
        walking (town/advance before 5001)
        home (town/advance walking 6000)
        later (town/advance home 300000)]
    (is (= [104.0 144.0] (:citizen/position (joan before))))
    (is (= :going-home (:citizen/activity (joan walking))))
    (is (< 90.0 (first (:citizen/position (joan walking))) 104.0))
    (doseq [db [home later]]
      (is (= [90.0 144.0] (:citizen/position (joan db))))
      (is (= :idle (:citizen/activity (joan db))))
      (is (nil? (:citizen/wake-ms (joan db))))
      (is (> (:citizen/idle-until-ms (joan db)) (town/time-ms db))))
    (is (= home (seconds start 311)))
    (is (= :seeking-water
           (:citizen/activity
             (joan (town/advance (town/make-thirsty walking :joan) 1)))))))

(deftest an-interrupted-wait-does-not-send-someone-home-early
  (let [start (d/db-with (away)
                         [{:citizen/id :joan,
                           :citizen/energy-deadline-ms 2500}])
        before (town/advance start 302499)
        walking (town/advance before 1001)]
    (is (= [104.0 144.0] (:citizen/position (joan before))))
    (is (= :idle (:citizen/activity (joan before))))
    (is (= :going-home (:citizen/activity (joan walking))))))

(deftest bedtime-on-the-way-home-leads-to-sleep
  (let [bedtime (* 16 3600000)
        start (- bedtime 305000)
        ready (d/db-with (away)
                         [{:town/id :town, :town/time-ms start}
                          {:citizen/id :joan,
                           :citizen/hydration [900 start],
                           :citizen/energy-deadline-ms (+ bedtime 3600000)}])
        walking (town/advance ready 304000)
        asleep (joan (town/advance walking 7000))]
    (is (= :going-home (:citizen/activity (joan walking))))
    (is (= :sleeping (:citizen/activity asleep)))
    (is (= bedtime (:citizen/last-bedtime-ms asleep)))))

(deftest a-resident-without-a-known-home-waits-in-place
  (let [start (d/db-with (away)
                         [{:citizen/id :joan, :citizen/discovered-places {}}])
        later (joan (town/advance start 601000))]
    (is (= :idle (:citizen/activity later)))
    (is (= [104.0 144.0] (:citizen/position later)))
    (is (= 900000 (:citizen/idle-until-ms later)))))

(deftest a-resident-already-inside-a-furnished-home-stays-put
  (let [db (d/db-with (resting)
                      (household/furnish :joan :joan-home [90.0 144.0] :farmer))
        wait-at (fn [position]
                  (-> db
                      (d/db-with [{:citizen/id :joan,
                                   :citizen/position position}])
                      (town/advance 320000)
                      joan))
        inside (wait-at [90.0 146.0])
        arrived (wait-at [90.0 150.0])]
    (is (= [90.0 146.0] (:citizen/position inside)))
    (is (= :joan-home
           (:home (household/room-at db (:citizen/position arrived)))))
    (is (= :idle (:citizen/activity inside) (:citizen/activity arrived)))))

(deftest idle-residents-reconsider-every-five-minutes-unless-interrupted
  (let [start (resting)
        original household/stock-target
        calls (atom 0)]
    (with-redefs [household/stock-target
                    (fn [& args] (swap! calls inc) (apply original args))]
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
        (is (= (town/finish-learning (town/advance start 5000))
               (town/finish-learning (seconds start 5)))
            (pr-str tx))))))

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

(deftest discovering-a-forest-interrupts-the-search-for-food
  (let [db (d/db-with (away)
                      [{:citizen/id :joan,
                        :citizen/inventory {},
                        :citizen/explored-regions #{}}
                       {:place/id :forest, :place/position [191.0 144.0]}])
        work @#'simulation/work-choice
        calls (atom [])]
    (with-redefs [simulation/work-choice (fn [db citizen time]
                                           (swap! calls conj time)
                                           (work db citizen time))]
      (let [walking (town/advance db 4000)
            c (joan walking)]
        (is (= [0 3000] @calls))
        (is (= :seeking-food (:citizen/activity c)))
        (is (= :forest (get-in c [:citizen/walk :target :id])))))))

(deftest an-impassable-route-ends-the-walk-before-moving-again
  (let [walking (town/advance (heading-home) 1000)
        c (joan walking)
        route navigation/route
        destination (get-in c [:citizen/walk :target :position])]
    (is (= [90.0 144.0] destination))
    (with-redefs [navigation/route (fn [room from to]
                                     (when (not= destination to)
                                       (route room from to)))]
      (let [stopped (joan (town/advance walking 1000))]
        (is (= (:citizen/position c) (:citizen/position stopped)))
        (is (nil? (:citizen/walk stopped)))
        (is (= :idle (:citizen/activity stopped)))))))
