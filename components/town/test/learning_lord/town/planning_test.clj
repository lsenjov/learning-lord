(ns learning-lord.town.planning-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.interface :as town]
            [learning-lord.town.household :as household]
            [learning-lord.town.planning :as planning]))

(defn person [db id] (d/entity db [:citizen/id id]))
(defn pair [db] (mapv #(person db %) [:alice :hugh]))
(defn- dry-home
  []
  (d/db-with
    (town/initial-town)
    [{:household/id :alice, :household/jug? true, :household/water-ml 0}
     {:citizen/id :alice,
      :citizen/position [228.0 102.0],
      :citizen/inventory {:flax 200, :roots 600},
      :citizen/costs {:flax 16}}
     {:citizen/id :hugh,
      :citizen/position [228.0 102.0],
      :citizen/inventory {:flax 200, :roots 600},
      :citizen/costs {:flax 16},
      :citizen/skills {}}]))

(deftest leave-the-productive-worker-at-home
  (let [db (dry-home)
        [alice hugh] (pair db)
        volunteer (planning/topic db [alice hugh] 0)
        no-well
          (d/db-with db [{:citizen/id :hugh, :citizen/discovered-places {}}])]
    (is (> (economy/opportunity-rate db alice 0)
           (economy/opportunity-rate db hugh 0)))
    (is (= :water (:goal (:spec volunteer))))
    (is (= :hugh (:owner volunteer)))
    (is (= :alice (:owner (planning/topic no-well (pair no-well) 0))))))

(deftest a-known-food-supplier-beats-an-uncertain-search
  (let [db (d/db-with (dry-home)
                      [{:household/id :alice, :household/water-ml 3000}
                       {:citizen/id :alice,
                        :citizen/trade-memory
                          {:people {:will {:position [375.0 144.0],
                                           :profession :farmer}}}}])
        ask (planning/topic db (pair db) 0)]
    (is (= :food (:goal (:spec ask))))
    (is (= :alice (:owner ask)))))

(deftest an-existing-commitment-frees-up-the-other-volunteer
  (let [db (d/db-with (dry-home) [{:conversation/start-ms 0}])
        talk (:e (first (d/datoms db :aevt :conversation/start-ms)))
        db (plans/accept db
                         (pair db)
                         :hugh
                         {:goal :food, :intent "buy food"}
                         talk
                         10000)]
    (is (= :alice (:owner (planning/topic db (pair db) 20000))))))

(deftest a-blocked-commission-is-not-productive-time
  (let [base (town/initial-town)
        site (household/object-site base
                                    (household/purse base (person base :alice))
                                    :bed)
        db (d/db-with base
                      [{:household/id :alice,
                        :household/needs-bed? true,
                        :household/bed-order {:carpenter :thomas,
                                              :position site,
                                              :ordered-ms 0,
                                              :bed :extra}}])
        supplied (d/db-with db
                            [{:citizen/id :thomas,
                              :citizen/inventory {:planks 2}}])]
    (is (zero? (economy/opportunity-rate db (person db :thomas) 0)))
    (let [obsolete (d/db-with supplied
                              [{:household/id :alice,
                                :household/needs-bed? false}])]
      (is (zero?
            (economy/opportunity-rate obsolete (person obsolete :thomas) 0))))
    (is (pos?
          (economy/opportunity-rate supplied (person supplied :thomas) 0)))))

(deftest an-unreachable-cheap-lead-does-not-hide-a-usable-one
  (let [db (d/db-with
             (dry-home)
             [{:citizen/id :alice,
               :citizen/trade-memory
                 {:people {:will {:position [500.0 285.0], :profession :farmer},
                           :joan {:position [90.0 144.0], :profession :farmer}},
                  :quotes {[:will :potatoes] 1/100, [:joan :potatoes] 1/20}}}])
        route learning-lord.town.navigation/route]
    (with-redefs [learning-lord.town.navigation/route
                    (fn [room start finish]
                      (when (not= [500.0 285.0] finish)
                        (route room start finish)))]
      (is (= :joan
             (:seller (learning-lord.town.trade/decision db
                                                         (person db :alice)
                                                         0
                                                         :potatoes
                                                         100)))))))

(deftest a-full-pack-rules-out-harvesting-and-foraging
  (let [db (d/db-with (dry-home)
                      [{:household/id :alice, :household/water-ml 3000}
                       {:citizen/id :alice,
                        :citizen/inventory {:flax 24399, :roots 601},
                        :citizen/knowledge {:potatoes {:state :known},
                                            :forage {:state :known}},
                        :citizen/fields {:crop {:position [228.0 102.0],
                                                :state {:crop :potatoes,
                                                        :growth 259200000,
                                                        :water 0,
                                                        :at 0,
                                                        :weeded? true}}}}])]
    (is (= :hugh (:owner (planning/topic db (pair db) 0))))))
