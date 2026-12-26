(ns learning-lord.town.expansion-test
  (:require [learning-lord.town.supply :as supply]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.equipment :as equipment]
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

(def textile-town (delay (town/expanded-town 3)))

(deftest a-live-animal-needs-a-surplus-and-the-butchers-batch-is-indivisible
  (let [db @textile-town
        seller #(d/entity % [:citizen/id :hilda])
        pen (flock/pen-for db :hilda)
        grown (d/db-with db
                         [{:db/id (:db/id pen),
                           :flock/state (assoc (:flock/state pen) :sheep 3)}])
        stocked (d/db-with db
                           [{:citizen/id :robin,
                             :citizen/inventory {:sheep 1},
                             :citizen/costs {:sheep 100}}])
        after (perform stocked :robin :meat)
        butcher (d/entity after [:citizen/id :robin])]
    (is (= 35 (count (town/peasants db))))
    (is (= 26 (count (town/plots db))))
    (is (not (availability/on-sale? db (seller db) :sheep)))
    (is (availability/on-sale? grown (seller grown) :sheep))
    (is (nil? (availability/sale-stock grown (seller grown) :sheep :choose 0)))
    (is (= {:meat 12000, :hide 1, :tallow 2000} (:citizen/inventory butcher)))
    (is (= 140 (reduce + (vals (:citizen/costs butcher)))))))

(deftest unattended-tanning-survives-a-night-and-can-only-be-collected-once
  (let [db (d/db-with @textile-town
                      [{:citizen/id :martha,
                        :citizen/inventory {:hide 1, :bark 1000},
                        :citizen/costs {:hide 20, :bark 2}}
                       {:household/id :martha,
                        :household/production-water 3000}])
        person #(d/entity % [:citizen/id :martha])
        started (perform db :martha :leather)
        [vat batch] (first (supply/processing started (person started)))
        time (:ready-ms batch)
        collect (#'economy/collect-batch started (person started) time)
        pickup #(first (economy/step % (person %) collect time (inc time) nil))
        result (pickup started)]
    (is (empty? (:citizen/inventory (person started))))
    (is (nil? (:citizen/action (person started))))
    (is (= (* 37 3600000) time))
    (is (nil? (#'economy/collect-batch started (person started) (dec time))))
    (is (nil? (economy/craft-location started (person started) :leather)))
    (is (= 4
           (get-in
             (supply/forecast started (person started) [(person started)] 0)
             [:expected :leather])))
    (is (= {}
           (:tomorrow
             (supply/forecast started (person started) [(person started)] 0))))
    (is (= 4 (:leather (:citizen/inventory (person (pickup result))))))
    (is (nil? (:place/batch (d/entity result (:db/id vat)))))))
