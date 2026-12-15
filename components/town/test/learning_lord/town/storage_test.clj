(ns learning-lord.town.storage-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.simulation :as simulation]
            [learning-lord.town.trade :as trade]))

(defn- person [db id] (d/entity db [:citizen/id id]))

(deftest paid-stock-is-reserved-until-physical-collection
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :joan,
                        :citizen/position [200.0 124.0],
                        :citizen/inventory {:flax 500}}
                       {:citizen/id :alice,
                        :citizen/position [200.0 125.0],
                        :citizen/inventory {:roots 24300, :flax 100},
                        :citizen/costs {:roots 20}}
                       {:place/id :joan-chest,
                        :chest/inventory {:flax 600},
                        :chest/costs {:flax 20}}])
        db (town/set-policy db [:profession :farmer] :revenue {:rate 10})
        paid (loop [db db
                    time 0
                    action
                      {:kind :trade, :seller :joan, :good :flax, :wanted 1200}]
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
    (is (= :collect (:kind action)))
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
