(ns learning-lord.town.restock-estimate-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.demand-fixture :as demand]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.equipment :as equipment]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.household :as household]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.settlement :as settlement]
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
                        :citizen/inventory {:salad 4800}}])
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

(deftest expected-sales-leave-profitable-inputs-available-for-the-estimate
  (let [db (d/db-with (sim/initial-town)
                      [{:citizen/id :alice, :citizen/inventory {:thread 6}}])
        forecast (demand/sale db :alice :thread 3)]
    (is (pos? (estimate db :alice :cloth)))
    (is (= (estimate db :alice :cloth) (estimate forecast :alice :cloth)))))

(deftest cutting-a-log-counts-towards-the-next-planks
  (let [town (sim/initial-town)
        agnes (d/entity town [:citizen/id :agnes])
        planks-at #(estimate % :agnes :planks)
        stocked (d/db-with town
                           [{:citizen/id :agnes, :citizen/inventory {:logs 1}}])
        equipped (d/db-with town
                            [{:citizen/id :agnes, :citizen/inventory {:axe 1}}])
        unknown (d/db-with town
                           [{:citizen/id :agnes,
                             :citizen/knowledge
                               (dissoc (:citizen/knowledge agnes) :logs)}])
        no-bench (d/db-with town
                            [{:citizen/id :agnes,
                              :citizen/discovered-places
                                (dissoc (:citizen/discovered-places agnes)
                                  :agnes-sawbench)}])]
    (is (= 1800000 (planks-at town)))
    (is (= 900000 (planks-at stocked)))
    (is (= 1440000
           (planks-at (equipment/equip equipped
                                       (d/entity equipped [:citizen/id :agnes])
                                       :axe))))
    (is (nil? (planks-at unknown)))
    (is (nil? (planks-at no-bench)))
    (is (nil? (planks-at (tax/set-policy town
                                         :domain
                                         :socage
                                         {:goods #{:logs}, :rate 100}))))
    (is (nil? (economy/restock-estimate town agnes :firewood 0)))))

(deftest intermediate-batches-share-the-sellers-stock
  (let [town (sim/initial-town)
        alice (d/entity town [:citizen/id :alice])
        block-at (fn [stock]
                   (let [db (d/db-with town
                                       [{:citizen/id :alice,
                                         :citizen/inventory stock,
                                         :citizen/knowledge
                                           (merge (:citizen/knowledge alice)
                                                  (knowledge/initial :tailor)),
                                         :citizen/skills
                                           (merge (:citizen/skills alice)
                                                  (skills/initial :tailor)),
                                         :citizen/demand-sales-started
                                           {:thread 0, :cloth 0, :garment 0}}])]
                     (estimate db :alice :clothing-block)))]
    (is (= (* 4 3600000) (block-at {:flax 400})))
    (is (= (* 3 3600000) (block-at {:thread 2, :flax 200})))
    (is (nil? (block-at {:thread 1, :flax 200})))))

(deftest a-started-input-only-costs-its-remaining-time
  (let [db (d/db-with (sim/initial-town)
                      [{:citizen/id :agnes,
                        :citizen/action {:kind :craft,
                                         :good :logs,
                                         :production-target :planks,
                                         :complete-ms 450000}}])]
    (is (= 1350000 (estimate db :agnes :planks)))))

(deftest workshop-estimates-use-available-stations-and-light
  (let [db (d/db-with (sim/initial-town)
                      [{:town/id :town, :town/expansion 3}
                       {:citizen/id :alice,
                        :citizen/inventory {:flax 400},
                        :citizen/demand-sales-started {:thread 0}}])
        busy (d/db-with db
                        [{:citizen/id :hugh,
                          :citizen/action {:kind :craft,
                                           :good :cloth,
                                           :workstation :alice-loom,
                                           :complete-ms 9999999}}])
        lit (d/db-with db [{:household/id :alice, :household/candles 1}])
        evening (* 12 3600000)
        at-night #(economy/restock-estimate %
                                            (d/entity % [:citizen/id :alice])
                                            :cloth
                                            evening)]
    (is (nil? (estimate busy :alice :cloth)))
    (is (= (+ evening 16200000) (at-night db)))
    (is (= (+ evening 10800000) (at-night lit)))
    (is (= 1 (:household/candles (d/entity lit [:household/id :alice]))))))

(deftest a-seller-must-be-able-to-supply-the-entire-batch
  (let [db (settlement/expanded 4)
        baker (d/entity db [:citizen/id :matilda])
        dry (d/db-with
              db
              [{:citizen/id :matilda,
                :citizen/inventory {:flour 1400, :firewood 1, :salad 8000},
                :citizen/discovered-places
                  (dissoc (:citizen/discovered-places baker) :dry-well)}])
        wet (d/db-with dry
                       [{:household/id :matilda,
                         :household/production-water 800}])
        smelter (d/entity db [:citizen/id :elinor])
        mine (get-in (d/entity db [:citizen/id :james])
                     [:citizen/discovered-places :north-mine])
        iron-at (fn [ore clay & [chest]]
                  (let [home (d/db-with db
                                        [{:place/id :elinor-chest,
                                          :chest/inventory (or chest {})}])]
                    (estimate
                      (d/db-with
                        home
                        [{:citizen/id :elinor,
                          :citizen/home-memory
                            (household/home-memory
                              home
                              (d/entity home [:citizen/id :elinor])),
                          :citizen/knowledge (assoc (:citizen/knowledge smelter)
                                               :ore {:state :known}),
                          :citizen/inventory {:charcoal 3, :clay clay},
                          :citizen/discovered-places
                            (assoc (:citizen/discovered-places smelter)
                              :north-mine mine),
                          :citizen/resource-memory
                            (if ore {:north-mine {:stock ore, :yield 4000}} {}),
                          :citizen/demand-sales-started {:ore 0,
                                                         :small-smelt 0}}])
                      :elinor
                      :iron)))]
    (is (nil? (estimate dry :matilda :bread)))
    (is (= 4500000 (estimate wet :matilda :bread)))
    (is (nil? (iron-at nil 0)))
    (is (nil? (iron-at 4000 0)))
    (is (nil? (iron-at 8000 22000 {:salad 100000})))
    (is (nil? (iron-at 8000 16000 {:salad 100000})))
    (is (= (* 14 3600000) (iron-at 8000 22000)))
    (is (= (* 14 3600000) (iron-at 8000 0)))))

(deftest water-collection-counts-only-actual-loads
  (let [town (settlement/expanded 4)
        bread-at (fn [provisions]
                   (estimate (d/db-with town
                                        [{:citizen/id :matilda,
                                          :citizen/inventory {:flour 1400,
                                                              :firewood 1,
                                                              :salad
                                                                provisions}}])
                             :matilda
                             :bread))]
    (is (= (+ 4500000 (* 3 120000)) (bread-at 21300)))
    (is (nil? (bread-at 21600)))))

(deftest a-workshop-uses-the-same-input-recipe-as-its-estimate
  (let [town (d/db-with (settlement/expanded 4)
                        [{:citizen/id :francis,
                          :citizen/inventory {:firewood 1, :net 1, :salad 8000},
                          :citizen/demand-sales-started {:fish 0,
                                                         :net-fishing 0}}])
        db (equipment/equip town (d/entity town [:citizen/id :francis]) :net)
        fisher (d/entity db [:citizen/id :francis])]
    (is (= :fish (:good (economy/decision db fisher 0 false))))
    (is (= 9000000 (estimate db :francis :smoked-meat)))))

(deftest one-shearing-cannot-supply-two-batches
  (let [db (settlement/expanded 4)
        shepherd (d/entity db [:citizen/id :william])
        pen (d/entity db [:place/id :william-sheep-pen])
        ready (d/db-with
                db
                [{:citizen/id :william,
                  :citizen/knowledge (assoc (:citizen/knowledge shepherd)
                                       :yarn {:state :known}),
                  :citizen/skills (merge (:citizen/skills shepherd)
                                         (skills/initial :weaver)),
                  :citizen/demand-sales-started {:wool 0}}
                 {:db/id (:db/id pen),
                  :flock/state (assoc (:flock/state pen) :wool-g 1200)}])
        taxed
          (tax/set-policy ready :domain :socage {:goods #{:wool}, :rate 75})]
    (is (= 7200000 (estimate ready :william :yarn)))
    (is (nil? (estimate taxed :william :yarn)))))
