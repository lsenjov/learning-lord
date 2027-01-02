(ns learning-lord.town.storage-test
  (:require [learning-lord.town.demand-fixture :as demand]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.simulation :as simulation]
            [learning-lord.town.trade :as trade]))

(defn- person [db id] (d/entity db [:citizen/id id]))

(defn- edith-storage-db
  []
  (d/db-with (town/initial-town)
             [{:citizen/id :edith,
               :citizen/hydration [900 0],
               :citizen/inventory {:onions 2998,
                                   :potatoes 1,
                                   :berries 18672,
                                   :salad 1200,
                                   :thread 8,
                                   :clothing-block 4,
                                   :cloth 8},
               :citizen/deposit :clothing-block}
              {:place/id :edith-chest,
               :chest/inventory {:garment 4,
                                 :clothing-block 4,
                                 :roots 77830,
                                 :berries 17529,
                                 :onions 1}}]))

(deftest paid-stock-is-reserved-until-physical-collection
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :joan,
                        :citizen/position [270.0 530.0],
                        :citizen/inventory {:flax 500}}
                       {:citizen/id :alice,
                        :citizen/position [270.0 531.0],
                        :citizen/inventory {:roots 24300, :flax 100},
                        :citizen/costs {:roots 20}}
                       {:place/id :joan-chest,
                        :chest/inventory {:flax 600},
                        :chest/costs {:flax 20}}])
        db (d/db-with db
                      [{:citizen/id :joan,
                        :citizen/home-memory
                          (household/home-memory db (person db :joan))}])
        db (town/set-policy db [:profession :farmer] :revenue {:rate 10})
        paid (loop [db db
                    time 0
                    action {:kind :trade,
                            :seller :joan,
                            :good :flax,
                            :wanted 1200,
                            :recipe :thread,
                            :production-target :cloth}]
               (if (= :trade (:kind action))
                 (let [[db time] (trade/step db
                                             (person db :alice)
                                             action
                                             time
                                             60000
                                             (constantly 1000))]
                   (recur db time (:citizen/action (person db :alice))))
                 db))
        buyer (person paid :alice)
        action (:citizen/action buyer)
        store (d/entity paid [:place/id :joan-chest])
        [walked t]
          (trade/collect paid buyer action 60000 300000 simulation/move-towards)
        [done] (trade/collect walked
                              (person walked :alice)
                              action
                              t
                              300000
                              simulation/move-towards)]
    (is (= [:collect :thread :cloth]
           ((juxt :kind :recipe :production-target) action)))
    (let [purchase (:citizen/collection-memory buyer)
          after (person done :alice)
          memory (d/entity done (:db/id purchase))]
      (is (= [1200 600 600 600]
             ((juxt :memory/wanted :memory/offered
                    :memory/negotiated :memory/purchased)
               purchase)))
      (is (nil? (:memory/collection-ms purchase)))
      (is (= (- t (:memory/occurred-ms purchase))
             (:memory/collection-ms memory)))
      (is (pos? (:memory/collection-ms memory)))
      (is (nil? (:citizen/collection-memory after)))
      (is (= 1 (count (:memory/_citizen after)))))
    (let [gross (:coins (first (town/ledger paid)))
          tax (quot gross 10)]
      (is (pos? tax))
      (is (= tax (:coins (town/treasury paid)) (:coins (town/treasury done))))
      (is (= (- 20000 gross) (:alice (town/household-balances done))))
      (is (= (+ 10000 (- gross tax)) (:joan (town/household-balances done)))))
    (is (= 100 (:flax (:citizen/inventory buyer))))
    (is (not (:sold-out? (first (town/ledger paid)))))
    (is (empty? (:chest/inventory store)))
    (is (= 99400 (household/storage-space store :roots)))
    (is (= 700 (:flax (:citizen/inventory (person done :alice)))))
    (is (= 25000 (goods/weight (:citizen/inventory (person done :alice)))))
    (is (= 100000
           (household/storage-space (d/entity done [:place/id :joan-chest])
                                    :roots)))
    (is (= (+ 14 (:coins (first (town/ledger paid))))
           (:flax (:citizen/costs (person done :alice)))))))

(deftest storage-fills-without-losing-surplus
  (let [db (d/db-with (town/initial-town)
                      [{:place/id :joan-chest, :chest/inventory {:roots 99700}}
                       {:citizen/id :joan,
                        :citizen/inventory {:roots 4800, :flax 800},
                        :citizen/deposit :flax,
                        :citizen/costs {:flax 80}}])
        action (household/stock-target db (person db :joan))
        ready (d/db-with db
                         [{:citizen/id :joan,
                           :citizen/position (:position action)}])
        result (household/transfer ready (person ready :joan) action)
        joan (person result :joan)]
    (is (= :flax (:store action)))
    (is (= 500 (:flax (:citizen/inventory joan))))
    (is (= 800 (:flax (household/stock result joan))))
    (is (= 80 (:flax (household/stock-costs result joan))))
    (is (household/missing-storage? result joan))))

(deftest fetching-the-deposited-good-clears-the-deposit
  (let [db (demand/sale (edith-storage-db) :edith :garment 5)
        edith (person db :edith)
        action (household/fetch db edith :clothing-block 2)
        ready (d/db-with db
                         [{:citizen/id :edith,
                           :citizen/position (:position action)}])
        result (household/transfer ready (person ready :edith) action)
        after (person result :edith)]
    (is (= 5 (:clothing-block (:citizen/inventory after))))
    ;; A stale deposit would send the simulation straight back into the
    ;; loop.
    (when (is (nil? (:citizen/deposit after)))
      (let [advanced (town/advance result 20000)
            tailor (person advanced :edith)
            action (:citizen/action tailor)]
        (is (zero? (household/storage-space (d/entity advanced
                                                      [:place/id :edith-chest])
                                            :berries)))
        (is (= :garment (:good action)))
        (is (:complete-ms action))))))

(deftest other-and-failed-fetches-preserve-the-deposit
  (let [db (edith-storage-db)
        edith (person db :edith)
        other (household/fetch db edith :onions 1)
        blocks (household/fetch db edith :clothing-block 1)
        ready (d/db-with db
                         [{:citizen/id :edith,
                           :citizen/position (:position other)}])
        empty-chest (d/db-with ready
                               [{:place/id :edith-chest, :chest/inventory {}}])
        fetch (fn [town action]
                (person (household/transfer town (person town :edith) action)
                        :edith))
        success (fetch ready other)
        failed (fetch empty-chest blocks)]
    (is (= 2999 (:onions (:citizen/inventory success))))
    (is (= :clothing-block (:citizen/deposit success)))
    (is (= 4 (:clothing-block (:citizen/inventory failed))))
    (is (= :clothing-block (:citizen/deposit failed)))))

(deftest food-is-unloaded-on-the-way-to-bed
  (let [bedtime (* 16 3600000)
        ready (d/db-with (town/initial-town)
                         [{:town/id :town, :town/time-ms bedtime}
                          {:citizen/id :edith,
                           :citizen/position [576.0 1005.0],
                           :citizen/hydration [900 bedtime],
                           :citizen/energy-deadline-ms (+ bedtime 3600000),
                           :citizen/inventory {:roots 2400},
                           :citizen/costs {:roots 160}}])
        walking (town/advance ready 1000)
        asleep (town/advance walking 360000)
        edith (person asleep :edith)
        chest (d/entity asleep [:place/id :edith-chest])]
    (is (= :edith-chest
           (get-in (person walking :edith) [:citizen/action :chest])))
    (is (= :sleeping (:citizen/activity edith)))
    (is (= {:roots 600} (:citizen/inventory edith)))
    (is (= {:roots 1800} (:chest/inventory chest)))
    (is (= {:roots 120} (:chest/costs chest)))))

(deftest hungry-residents-eat-and-pack-a-meal-before-leaving-for-the-well
  (let [db (town/initial-town)
        known (into {} (map (juxt :id identity)) (town/places db))
        ready (d/db-with db
                         [{:citizen/id :joan,
                           :citizen/discovered-places known,
                           :citizen/inventory {:salad 600},
                           :citizen/energy-deadline-ms 0}
                          {:place/id :joan-chest,
                           :chest/inventory {:roots 6000}}])
        away (town/advance ready 60000)
        joan (person away :joan)]
    (is (= :seeking-water (:citizen/activity joan)))
    (is (= (* 6 3600000) (:citizen/energy-deadline-ms joan)))
    (is (= {} (:citizen/inventory joan)))
    (is (= {:roots 6000}
           (:chest/inventory (d/entity away [:place/id :joan-chest]))))))

(deftest a-blocked-deposit-does-not-recall-a-fed-resident-for-a-refill
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :edith,
                        :citizen/position [576.0 1005.0],
                        :citizen/deposit :bowl,
                        :citizen/inventory {:bowl 1}}
                       {:place/id :edith-chest,
                        :chest/inventory {:salad 100000}}])
        db (d/db-with db
                      [{:citizen/id :edith,
                        :citizen/home-memory
                          (household/home-memory db (person db :edith))}])
        edith (person db :edith)]
    (is (household/missing-storage? db edith))
    (is (nil? (household/stock-target db edith false)))
    (is (= :edith-chest (:chest (household/stock-target db edith true))))))

(deftest general-unloading-keeps-job-inputs
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/inventory {:firewood 11, :flour 350},
                        :citizen/costs {:firewood 110}}])
        alice (person db :alice)
        action (household/unload db alice {:flour 350})]
    (is (= :firewood (:store action)))
    (is (= {:flour 350} (:keep action)))
    (is (nil? (:commission action)))
    (is (nil? (household/stow db alice {:firewood 11, :flour 350})))))

(deftest unloading-rechecks-keep-and-storage-capacity-at-arrival
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/inventory {:firewood 11},
                        :citizen/costs {:firewood 110}}])
        alice (person db :alice)
        action (household/unload db alice {:firewood 5})
        ready (d/db-with db
                         [{:citizen/id :alice,
                           :citizen/position (:position action),
                           :citizen/inventory {:firewood 3}}
                          {:place/id :alice-chest,
                           :chest/inventory {:roots 99900}}])
        result (household/transfer ready (person ready :alice) action)
        after (person result :alice)
        chest (d/entity result [:place/id :alice-chest])]
    (is (= 3 (:firewood (:citizen/inventory after))))
    (is (= 99900 (:roots (:chest/inventory chest))))
    (is (nil? (household/unload result after {:firewood 3})))
    (is (not (household/missing-storage? result after {:firewood 3})))
    (is (household/missing-storage? result after {}))))

(deftest projected-unloading-stores-the-pending-output-first
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :agnes,
                        :citizen/deposit :planks,
                        :citizen/inventory {:planks 2, :bark 1000}}
                       {:place/id :agnes-chest,
                        :chest/inventory {:roots 81700}}])
        agnes (person db :agnes)
        action (household/unload db agnes)
        pack (household/pack-after-unloading db agnes)]
    (is (= :planks (:store action)))
    (is (zero? (:planks pack 0)))
    (is (= 700 (:bark pack)))))

(deftest projected-unloading-includes-each-storage-stop
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :agnes,
                        :citizen/inventory {:charcoal 4, :flax 23000}}
                       {:place/id :agnes-chest, :chest/inventory {:roots 98000}}
                       {:place/id :second-chest,
                        :place/kind :chest,
                        :place/owner :agnes,
                        :fixture/home :agnes-home,
                        :place/position [573.5 961.5],
                        :chest/inventory {:roots 93000}}])
        [pack stops] (household/unloading-plan db (person db :agnes))]
    (is (= 2 (count stops)))
    (is (= 1 (goods/fits pack :pack :planks)))))
