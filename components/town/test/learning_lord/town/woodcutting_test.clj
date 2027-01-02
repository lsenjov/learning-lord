(ns learning-lord.town.woodcutting-test
  (:require [learning-lord.town.demand-fixture :as demand]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.domestic :as domestic]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]))

(defn- agnes [db] (d/entity db [:citizen/id :agnes]))
(defn- inventory [db good] (get (household/stock db (agnes db)) good 0))

(defn- ready
  []
  (d/db-with (town/initial-town)
             (concat [{:citizen/id :agnes,
                       :citizen/knowledge
                         (dissoc (knowledge/initial :woodcutter) :firewood),
                       :citizen/hydration [900 0],
                       :citizen/inventory {:salad 600},
                       :citizen/costs {:salad 40}}
                      {:place/id :agnes-chest,
                       :chest/inventory {:roots 4200},
                       :chest/costs {:roots 280}}]
                     (for [id [:joan :will :alice :hugh :thomas :edith :robert]]
                       {:citizen/id id, :citizen/wake-ms 10000000}))))

(defn- stocked
  []
  (let [db (ready)]
    (d/db-with db
               [{:citizen/id :agnes,
                 :citizen/inventory (assoc (:citizen/inventory (agnes db))
                                      :logs 1),
                 :citizen/costs (assoc (:citizen/costs (agnes db)) :logs 5)}])))

(deftest a-forest-work-block-produces-one-log
  (let [db (ready)
        forest {:id :forest, :kind :forest, :position [576.0 1005.0]}
        near-forest (d/db-with db
                               [{:citizen/id :agnes,
                                 :citizen/position [576.0 1003.0],
                                 :citizen/home-memory
                                   (household/home-memory db (agnes db)),
                                 :citizen/discovered-places
                                   (assoc (:citizen/discovered-places (agnes
                                                                        db))
                                     :forest forest)}])
        walking (town/advance near-forest 1000)
        cutting (town/advance walking 45000)
        finish (:complete-ms (:citizen/action (agnes cutting)))
        before (town/advance cutting (- finish (town/time-ms cutting) 1))
        log (town/advance before 1)
        planks (town/advance log 1200000)]
    (is (= :cutting-logs (:citizen/activity (agnes cutting))))
    (is (not= (:position forest) (:citizen/position (agnes walking))))
    (is (= (get-in (agnes walking) [:citizen/action :position])
           (:citizen/position (agnes cutting))))
    (is (= 0 (inventory walking :logs) (inventory before :logs)))
    (is (= 1 (inventory log :logs)))
    (is (= 5 (get (:citizen/costs (agnes log)) :logs)))
    (is (zero? (inventory planks :logs)))
    (is (= 2 (inventory planks :planks)))))

(deftest a-woodcutter-keeps-sawing-available-logs
  (let [initial (d/db-with (demand/sale (stocked) :agnes :planks 4)
                           [{:place/id :agnes-chest,
                             :chest/inventory {:logs 2, :roots 4200},
                             :chest/costs {:logs 10, :roots 280}}])
        bench (:place/position (d/entity initial [:place/id :agnes-sawbench]))
        walking (town/advance initial 1000)
        working (town/advance walking 29000)
        completed (town/advance working 900000)
        later (town/advance completed 1000000)]
    (is (= 3 (inventory initial :logs) (inventory walking :logs)))
    (is (= 0 (inventory initial :planks) (inventory working :planks)))
    (is (= :sawing-planks (:citizen/activity (agnes walking))))
    (is (not= bench (:citizen/position (agnes walking))))
    (is (= bench (:citizen/position (agnes working))))
    (is (= [2 2 1] (mapv #(inventory % :logs) [working completed later])))
    (is (= 2 (inventory completed :planks)))
    (is (= 4 (inventory later :planks)))
    (is (= 20
           (reduce +
             (vals (select-keys (household/stock-costs later (agnes later))
                                [:planks :bark])))))))

(defn- with-planks
  [db quantity]
  (d/db-with db
             (for [i (range 3)
                   :let [n (max 0 (min 11 (- quantity (* 11 i))))]]
               {:place/id (keyword (str "plank-chest-" i)),
                :place/kind :chest,
                :fixture/home :agnes-home,
                :place/owner :agnes,
                :place/position [573.5 961.5],
                :chest/inventory {:planks n},
                :chest/costs {:planks (* 5 n)}})))

(deftest remembered-sales-set-the-plank-target
  (let [full (town/advance
               (with-planks (demand/sale (stocked) :agnes :planks 32) 32)
               30000)]
    (is (= 1 (inventory full :logs)))
    (is (= :idle (:citizen/activity (agnes full))))
    (doseq [quantity [30 31]]
      (let [until (:citizen/idle-until-ms (agnes full))
            waiting (town/advance (with-planks full quantity)
                                  (- until (town/time-ms full) 1))
            working (town/advance waiting 20000)
            after (town/advance working 960000)]
        (is (= :idle (:citizen/activity (agnes waiting))))
        (is (= :sawing-planks (:citizen/activity (agnes working))))
        (is (= (+ quantity 2) (inventory after :planks)))
        (is (= 0 (inventory after :logs)))
        (is (#{:idle :stocking-home} (:citizen/activity (agnes after))))))))

(deftest a-log-without-recorded-cost-uses-its-baseline
  (let [initial (stocked)
        unpriced (d/db-with initial
                            [{:citizen/id :agnes,
                              :citizen/costs (dissoc (:citizen/costs (agnes
                                                                       initial))
                                               :logs)}])
        completed (town/advance unpriced 960000)]
    (is (= 15
           (reduce +
             (vals (select-keys (household/stock-costs completed
                                                       (agnes completed))
                                [:planks :bark])))))))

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
        (is (= (inventory db :logs) (inventory after :logs)))))
    (let [short (with-planks (demand/sale no-access :agnes :planks 32) 31)
          full (with-planks (demand/sale no-access :agnes :planks 32) 32)]
      (is (= :sawbench (economy/missing-workstation short (agnes short))))
      (is (nil? (economy/missing-workstation full (agnes full)))))))

(deftest firewood-and-planks-compete-for-the-same-logs
  (let [db (d/db-with (stocked)
                      [{:citizen/id :agnes,
                        :citizen/knowledge (knowledge/initial :woodcutter)}])
        planks (economy/decision db (agnes db) 0 false)
        stocked (with-planks db 12)
        splitting (town/advance stocked 30000)
        finish (:complete-ms (:citizen/action (agnes splitting)))
        done (town/advance splitting (- finish 30000))]
    (is (= :planks (:good planks)))
    (is (= :firewood (:good (:citizen/action (agnes splitting)))))
    (is (zero? (inventory splitting :logs)))
    (is (= 12 (inventory done :planks)))
    (is (= 10 (inventory done :firewood)))
    (is (= 25
           (reduce +
             (vals (select-keys (household/stock-costs done (agnes done))
                                [:firewood :bark])))))))

(deftest gathering-competes-with-purchasing-and-produces-usable-fuel
  (let [db (ready)
        forest {:id :forest, :kind :forest, :position [576.0 1005.0]}
        db (d/db-with db
                      [{:citizen/id :agnes,
                        :citizen/position (:position forest),
                        :citizen/knowledge (knowledge/initial :tailor),
                        :citizen/discovered-places
                          (assoc (:citizen/discovered-places (agnes db))
                            :forest forest)}
                       {:household/id :agnes, :household/coins 100}])
        plan (fn [db]
               (domestic/plan db
                              (agnes db)
                              :firewood
                              1
                              (constantly true)
                              (constantly {:quote 5})))
        rich (d/db-with db
                        [{:household/id :agnes,
                          :household/economy {:rolling {:effective-rate 20}}}])
        informed (d/db-with rich
                            [{:citizen/id :agnes,
                              :citizen/home-memory
                                (household/home-memory rich (agnes rich))}])
        gather (economy/domestic-action db (agnes db) 0 :firewood 1)
        done (town/advance (d/db-with db
                                      [{:citizen/id :agnes,
                                        :citizen/position (:position gather),
                                        :citizen/action gather}])
                           3600000)]
    (is (= :gather-firewood (get-in (plan db) [:step :good])))
    (is (= :gather-firewood (get-in (plan rich) [:step :good])))
    (is (= :buy (get-in (plan informed) [:step :kind])))
    (is (= :gather-firewood (:good gather)))
    (is (= 1 (inventory done :firewood)))
    (is (zero? (inventory done :gather-firewood)))))

(deftest unsold-firewood-leaves-space-for-planks
  (let [db (d/db-with (stocked)
                      [{:citizen/id :agnes,
                        :citizen/knowledge (knowledge/initial :woodcutter)}
                       {:place/id :agnes-chest, :chest/inventory {:planks 8}}])]
    (let [demanded (demand/sale db :agnes :planks 9)]
      (is (= :planks
             (:good (economy/decision demanded (agnes demanded) 0 false)))))))

(deftest food-only-triggers-a-logging-trip-home-when-the-log-would-not-fit
  (let [db (ready)
        forest {:id :forest, :kind :forest, :position [576.0 1005.0]}
        start (fn [salad]
                (town/advance (d/db-with db
                                         [{:citizen/id :agnes,
                                           :citizen/position (:position forest),
                                           :citizen/inventory {:salad salad},
                                           :citizen/discovered-places
                                             (assoc (:citizen/discovered-places
                                                      (agnes db))
                                               :forest forest)}])
                              1))
        full (start 5001)
        back (town/advance full 360000)]
    (is (= :cutting-logs (:citizen/activity (agnes (start 5000)))))
    (is (= :agnes-chest (get-in (agnes full) [:citizen/action :chest])))
    (is (= :cutting-logs (:citizen/activity (agnes back))))
    (is (= {:salad 600} (:citizen/inventory (agnes back))))))

(deftest a-chest-can-take-food-even-when-it-cannot-fit-the-pending-firewood
  (let [db (ready)
        forest {:id :forest, :kind :forest, :position [576.0 1005.0]}
        ready (d/db-with db
                         [{:citizen/id :agnes,
                           :citizen/position (:position forest),
                           :citizen/inventory {:salad 3500, :firewood 1},
                           :citizen/deposit :firewood,
                           :citizen/discovered-places
                             (assoc (:citizen/discovered-places (agnes db))
                               :forest forest)}
                          {:place/id :agnes-chest,
                           :chest/inventory {:roots 99000}}])
        working (town/advance ready 360000)]
    (is (= :cutting-logs (:citizen/activity (agnes working))))
    (is (= {:salad 2500, :firewood 1} (:citizen/inventory (agnes working))))
    (is (= :firewood (:citizen/deposit (agnes working))))
    (is (= {:roots 99000, :salad 1000}
           (:chest/inventory (d/entity working [:place/id :agnes-chest]))))))

(deftest splitting-needs-room-for-the-firewood-and-bark
  (let [db (d/db-with (ready)
                      [{:citizen/id :agnes,
                        :citizen/knowledge
                          (dissoc (knowledge/initial :woodcutter) :planks),
                        :citizen/inventory {:roots 600, :wool 4000}}
                       {:place/id :agnes-chest,
                        :chest/inventory {:logs 1, :roots 4200}}])
        held (d/db-with db
                        [{:citizen/id :agnes,
                          :citizen/inventory {:roots 600, :wool 4000, :logs 1}}
                         {:place/id :agnes-chest,
                          :chest/inventory {:roots 4200}}])]
    (doseq [b [db held]]
      (let [job (economy/decision b (agnes b) 0 false)]
        (is (= :wool (:store job)))
        (is (= 1 (:logs (:keep job))))))))
