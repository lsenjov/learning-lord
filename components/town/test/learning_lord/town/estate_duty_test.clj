(ns learning-lord.town.estate-duty-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.hiring :as hiring]
            [learning-lord.town.interface :as town]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.water :as water]))

(defn- person [db name] (d/entity db [:citizen/id name]))
(defn- purse [db name] (d/entity db [:household/id name]))
(defn- action [db name] (:citizen/action (person db name)))

(defn- staffed
  [ids]
  (let [db (town/expanded-town 0)
        home (hiring/estate-position db)
        well (first (filter #(= :chapel-well (:id %)) (town/places db)))
        shift {:start-ms 0, :end-ms 14400000, :wage 160, :estate-position home}]
    (d/db-with
      db
      (concat
        [{:household/id :lord, :household/jug? true, :household/water-ml 0}
         {:household/id :alice, :household/jug? true, :household/water-ml 1700}]
        (for [{:keys [e v]} (d/datoms db :aevt :citizen/id)]
          (if (ids v)
            (cond-> {:db/id e,
                     :citizen/position home,
                     :citizen/hydration [900 0],
                     :citizen/discovered-places {:chapel-well well},
                     :citizen/energy-deadline-ms 25000000}
              (= :alice v) (assoc :citizen/shift
                             shift :citizen/duties
                             {:hiring :off, :water :high}))
            {:db/id e, :citizen/wake-ms 30000000}))))))

(deftest one-carrier-refills-only-the-estate-jug
  (doseq [workers [#{:lord} #{:alice} #{:lord :alice}]]
    (let [db (staffed workers)
          moving (town/advance db 1000)
          carriers (filter #(= :lord (:jug-owner (action moving %))) workers)
          delivered (town/advance moving 500000)]
      (is (= 1 (count carriers)))
      (is (:household/jug-away? (purse moving :lord)))
      (is (not (:household/jug-away? (purse moving :alice))))
      (is (= water/capacity (:household/water-ml (purse delivered :lord))))
      (is (not (:household/jug-away? (purse delivered :lord))))
      (is (= 99
             (:remaining (first (vals (:household/items (purse delivered
                                                               :lord)))))))
      (is (= 1700 (:household/water-ml (purse delivered :alice)))))))

(deftest workers-only-use-visible-orders-and-known-permitted-wells
  (let [db (staffed #{:alice})
        read (hiring/read-orders db (person db :alice) 0)
        choose #(second (#'sim/duty % (person % :alice) 0 :high))
        disabled (town/set-duties read :alice {:water :off, :hiring :off})
        unknown
          (d/db-with read [{:citizen/id :alice, :citizen/discovered-places {}}])
        private (d/db-with read [{:place/id :chapel-well, :place/owner :joan}])]
    (is (= :water-run (:kind (choose read))))
    (is (nil? (choose unknown)))
    (is (nil? (choose private)))
    (is (nil? (choose
                (hiring/read-orders disabled (person disabled :alice) 0))))))

(deftest thirst-interrupts-an-estate-run-and-the-worker-resumes
  (let [moving (town/advance (staffed #{:alice}) 1000)
        thirsty (town/advance (sim/make-thirsty moving :alice) 1)
        delivered (town/advance thirsty 600000)]
    (is (= :seeking-water (:citizen/activity (person thirsty :alice))))
    (is (= :lord (:jug-owner (:citizen/paused-jug (person thirsty :alice)))))
    (is (:household/jug-away? (purse thirsty :lord)))
    (is (nil? (:citizen/paused-jug (person delivered :alice))))
    (is (= water/capacity (:household/water-ml (purse delivered :lord))))))

(deftest a-shift-ending-on-the-way-to-the-well-only-allows-return
  (let [db (staffed #{:alice})
        short (d/db-with db
                         [{:citizen/id :alice,
                           :citizen/shift (assoc (:citizen/shift
                                                   (person db :alice))
                                            :end-ms 10000)}])
        returning (town/advance short 10001)
        done (town/advance returning 20000)]
    (is (= :return-empty (:stage (action returning :alice))))
    (is (not (:household/jug-away? (purse done :lord))))
    (is (zero? (:household/water-ml (purse done :lord))))
    (is (not (hiring/on-duty? (person done :alice) 30001)))
    (is (not= :fetching-water (:citizen/activity (person done :alice))))))

(deftest the-worker-reports-from-outside-before-taking-the-jug
  (let [db (staffed #{:alice})
        away (d/db-with db
                        [{:citizen/id :alice, :citizen/position [624.5 485.0]}])
        walking (town/advance away 200)
        arrived (town/advance walking 30000)]
    (is (= :reporting-for-work (:citizen/activity (person walking :alice))))
    (is (nil? (:citizen/reported-ms (person walking :alice))))
    (is (pos? (:citizen/reported-ms (person arrived :alice))))
    (is (= :lord (:jug-owner (action arrived :alice))))))

(deftest dry-well-returns-the-jug-before-reading-the-new-orders
  (let [drawing (town/advance (staffed #{:alice}) 100000)
        dry (-> drawing
                (town/set-duties :alice {:water :off})
                (town/set-well-water false)
                (town/advance 1000))
        returned (town/advance dry 120000)]
    (is (:complete-ms (action drawing :alice)))
    (is (= :return-empty (:stage (action dry :alice))))
    (is (:household/jug-away? (purse dry :lord)))
    (is (not (:household/jug-away? (purse returned :lord))))
    (is (zero? (:household/water-ml (purse returned :lord))))))
