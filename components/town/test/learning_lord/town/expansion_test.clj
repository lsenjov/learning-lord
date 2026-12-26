(ns learning-lord.town.expansion-test
  (:require [learning-lord.town.equipment :as equipment]
            [learning-lord.town.household :as household]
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

(def fishing-town (delay (town/expanded-town 2)))

(defn- perform
  [db id method]
  (let [person #(d/entity % [:citizen/id id])
        action (economy/craft-location db (person db) method)
        at-site (d/db-with db
                           [{:citizen/id id,
                             :citizen/action action,
                             :citizen/position (:position action)}])
        work #(first (economy/step %
                                   (person %)
                                   (:citizen/action (person %))
                                   0
                                   36000000
                                   nil))]
    (work (work at-site))))

(deftest fishing-is-physical-and-the-net-wears-only-in-use
  (let [town @fishing-town
        fisher #(d/entity % [:citizen/id :cecily])
        db (d/db-with town [{:citizen/id :cecily, :citizen/inventory {:net 1}}])
        line (perform db :cecily :fish)
        equipped (equipment/equip db (fisher db) :net)
        caught (perform equipped :cecily :net-fishing)]
    (is (= 25 (count (town/peasants db))))
    (is (= 18 (count (town/plots db))))
    (is (nil? (economy/craft-location db (fisher db) :net-fishing)))
    (is (= {:net 1, :fish 1200} (:citizen/inventory (fisher line))))
    (is (= {:fish 3600} (:citizen/inventory (fisher caught))))
    (is (= 59 (:remaining (equipment/active caught (fisher caught) :net))))
    (is (= 1 (count (:citizen/resource-memory (fisher caught)))))))

(deftest a-pot-is-shared-and-raw-materials-are-not-meals
  (let [db (d/db-with @fishing-town
                      [{:citizen/id :gilbert,
                        :citizen/inventory {:coarse-meal 1550, :firewood 1}}
                       {:household/id :lucy, :household/production-water 3000}])
        cooked (perform db :gilbert :porridge)]
    (is
      (= :porridge
         (:good
           (economy/decision db (d/entity db [:citizen/id :gilbert]) 0 true))))
    (is (= 0 (food/carried-kcal {:coarse-meal 1550, :fish 1200})))
    (is (= 4800
           (food/carried-kcal (:citizen/inventory
                                (d/entity cooked [:citizen/id :gilbert])))))
    (is (= 600
           (:household/production-water (d/entity cooked
                                                  [:household/id :lucy]))))
    (is (= 79
           (:remaining (equipment/active cooked
                                         (d/entity cooked [:citizen/id :lucy])
                                         :cooking-pot))))))
