(ns learning-lord.town.restock-estimate-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.demand-fixture :as demand]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.tax :as tax]))

(defn- estimate
  [db seller good]
  (economy/restock-estimate db (d/entity db [:citizen/id seller]) good 0))

(deftest existing-and-intended-work
  (let [db (sim/initial-town)
        ready (d/db-with db
                         [{:citizen/id :alice, :citizen/inventory {:thread 6}}])
        crafting (d/db-with db
                            [{:citizen/id :alice,
                              :citizen/action {:kind :craft,
                                               :good :cloth,
                                               :complete-ms 123456}}])]
    (is (= 123456 (estimate crafting :alice :cloth)))
    (is (pos? (estimate ready :alice :cloth)))
    (is (nil? (estimate db :alice :cloth)))
    (is (nil? (estimate db :will :berries)))
    (is (nil? (estimate (tax/set-policy crafting
                                        :domain
                                        :socage
                                        {:rate 100, :goods #{:cloth}})
                        :alice
                        :cloth)))))

(deftest harvest-estimates-depend-on-saleable-surplus
  (let [section {:position [155.0 534.0],
                 :state {:crop :potatoes,
                         :growth (* 60 farming/hour-ms),
                         :at 0,
                         :water (* 24 farming/hour-ms),
                         :weeded? true}}
        db (d/db-with (sim/initial-town)
                      [{:citizen/id :joan,
                        :citizen/fields {:joan-section-1 section},
                        :citizen/inventory {:roots 4800}}])
        at (estimate db :joan :potatoes)
        hungry (d/db-with db [{:citizen/id :joan, :citizen/inventory {}}])
        dry (d/db-with db
                       [{:citizen/id :joan,
                         :citizen/fields {:joan-section-1 (assoc-in section
                                                            [:state :water]
                                                            0)},
                         :citizen/discovered-places {}}])]
    (is (< (* 12 farming/hour-ms) at (* 14 farming/hour-ms)))
    (is (nil? (estimate dry :joan :potatoes)))
    (is (nil? (estimate hungry :joan :potatoes)))
    (is (nil?
          (estimate
            (tax/set-policy db :domain :socage {:rate 100, :goods #{:potatoes}})
            :joan
            :potatoes)))))

(deftest higher-priority-inputs-are-unavailable-for-the-estimate
  (let [db (d/db-with (sim/initial-town)
                      [{:citizen/id :alice, :citizen/inventory {:thread 6}}])
        reserved (demand/sale db :alice :thread 3)]
    (is (pos? (estimate db :alice :cloth)))
    (is (nil? (estimate reserved :alice :cloth)))))
