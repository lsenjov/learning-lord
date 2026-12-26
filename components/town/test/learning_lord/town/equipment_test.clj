(ns learning-lord.town.equipment-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.equipment :as equipment]))

(defn- fixture
  []
  (d/db-with (d/empty-db {:household/id {:db/unique :db.unique/identity},
                          :citizen/id {:db/unique :db.unique/identity}})
             [{:citizen/id :ada,
               :citizen/household :ada,
               :citizen/inventory {:axe 1, :bowl 1},
               :citizen/costs {:axe 40, :bowl 12}}
              {:household/id :ada, :household/bowls 0}]))

(deftest equip-consumes-stock-at-carried-average-cost
  (let [db (fixture)
        ada (d/entity db [:citizen/id :ada])
        equipped (equipment/equip db ada :axe)
        item (equipment/active equipped
                               (d/entity equipped [:citizen/id :ada])
                               :axe)]
    (is (zero? (get (:citizen/inventory (d/entity equipped [:citizen/id :ada]))
                    :axe
                    0)))
    (is (= 40 (:cost item)))
    (is (= 100 (:remaining item)))))

(deftest pottery-wears-out-and-legacy-count-is-mirrored
  (let [db (fixture)
        ada (d/entity db [:citizen/id :ada])
        equipped (equipment/equip db ada :bowl)
        ada2 (d/entity equipped [:citizen/id :ada])
        worn (equipment/wear equipped ada2 :bowl 120)
        house (d/entity worn [:household/id :ada])]
    (is (nil? (equipment/active worn (d/entity worn [:citizen/id :ada]) :bowl)))
    (is (zero? (:household/bowls house)))))
