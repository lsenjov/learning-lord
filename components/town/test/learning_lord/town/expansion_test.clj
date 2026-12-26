(ns learning-lord.town.expansion-test
  (:require [learning-lord.town.household :as household]
            [clojure.test :refer [is deftest]]
            [datascript.core :as d]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.food :as food]
            [learning-lord.town.interface :as town]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.production :as production]))

(def grain-town (delay (town/expanded-town 1)))

(deftest grain-settlement
  (let [db @grain-town]
    (is (= 8 (count (town/peasants (town/initial-town)))))
    (is (= 17 (count (town/peasants db))))
    (is (= 13 (count (town/plots db))))
    (is (= 170000 (reduce + (map :v (d/datoms db :aevt :household/coins)))))
    (is (= 225 (* 8 (pricing/baseline :bread))))
    (is (= 4800 (food/carried-kcal {:bread 8, :flour 1400, :wheat 1600})))
    (is (= #{:hand-grind :coarse-meal}
           (set (production/methods-by-good :coarse-meal))))
    (is (= [[{:bread 7} {:bread 7}] 0]
           (food/portion [{:bread 8} {:bread 8}] 600)))))

(deftest baking-commits-water-and-reserves-the-oven
  (let [db @grain-town
        baker #(d/entity % [:citizen/id :matilda])
        purse #(d/entity % [:household/id :matilda])
        action (economy/craft-location db (baker db) :bread)
        ready (d/db-with db
                         [{:citizen/id :matilda,
                           :citizen/action action,
                           :citizen/position (:position action),
                           :citizen/inventory {:flour 1400, :firewood 1},
                           :citizen/costs {:flour 170, :firewood 5}}])
        bake #(first (economy/step %
                                   (baker %)
                                   (:citizen/action (baker %))
                                   0
                                   7200000
                                   nil))
        started (bake (d/db-with ready
                                 [{:household/id :matilda,
                                   :household/production-water 900}]))
        result (bake started)]
    (is (= :craft (:kind action)))
    (is (nil? (:citizen/action (baker (bake ready)))))
    (is (= 100 (:household/production-water (purse started))))
    (is (empty? (:citizen/inventory (baker started))))
    (is (nil? (economy/craft-location started
                                      (d/entity started [:citizen/id :simon])
                                      :bread)))
    (is (= {:bread 8} (:citizen/inventory (baker result))))
    (is (pos? (:place/released-ms
                (d/entity result [:place/id (:workstation action)]))))))

(deftest breakfast-allocates-whole-loaves-before-dividing-roots
  (let [meal (household/breakfast-food [{:citizen/inventory {:bread 2}}
                                        {:citizen/inventory {:roots 200}}])]
    (is (= [600 600] (:served meal)))
    (is (= [{} {:roots 200}] (mapv :citizen/inventory (:changes meal))))))
