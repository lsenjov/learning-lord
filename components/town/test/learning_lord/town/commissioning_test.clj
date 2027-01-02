(ns learning-lord.town.commissioning-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.commissioning :as visit]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.hiring :as hiring]
            [learning-lord.town.household :as household]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.interface :as town]))

(defn- person [db id] (d/entity db [:citizen/id id]))
(defn- site [db] (first (town/estate-sites db :building)))
(defn- coins [db] (:coins (town/treasury db)))
(defn- request [db limit] (town/request-estate db (site db) limit))

(defn- prepared
  []
  (d/db-with (town/expanded-town 0)
             [{:citizen/id :lord, :citizen/hydration [900 0]}
              {:citizen/id :thomas,
               :citizen/hydration [900 0],
               :citizen/idle-until-ms 600000}]))

(deftest the-lord-estimates-before-meeting-anyone
  (let [db (prepared)
        terms #(town/estate-estimate % (site %))
        dear (d/db-with db [{:citizen/id :thomas, :citizen/carpentry-rate 100}])
        pending (request dear 1000)
        rejected (town/advance pending 70000)]
    (is (= {:estimate 3560, :limit 4094} (terms db) (terms dear)))
    (is (= 1000 (:limit (town/estate-status pending))))
    (is (= :declined (:status (town/estate-status rejected))))
    (is (= 8360 (:estimate (terms rejected))))
    (is (= 3560 (:estimate (town/estate-status rejected))))
    (is (= 10000 (coins pending) (coins rejected)))
    (is (nil? (town/estate-status (town/cancel-estate-order rejected))))))

(deftest visits-a-discovered-workshop-and-reserves-only-the-agreed-price
  (let [db (prepared)
        pending (request db 3300)
        walking (town/advance pending 30000)
        cancelled (town/cancel-estate-order walking)
        agreed (town/advance walking 40000)
        order (town/estate-status agreed)
        talk (first (town/conversations agreed :lord))]
    (is (nil? (visit/target pending (person pending :lord) 0)))
    (is (= :thomas-home
           (get-in (person walking :lord) [:citizen/action :target])))
    (is (= :seeking (:status (town/estate-status walking))))
    (is (= 10000 (coins walking) (coins cancelled)))
    (is (nil? (town/estate-status (town/advance cancelled 40000))))
    (is (= :thomas (:carpenter order)))
    (is (= 3300 (:coins order)))
    (is (= 6700 (coins agreed)))
    (is (= "Construction" (:subject talk)))
    (is (= [:lord :thomas] (:participants talk)))
    (is (= 4 (count (:turns (town/conversation agreed (:id talk))))))
    (is (= 10000 (coins (town/cancel-estate-order agreed))))))

(deftest only-the-lords-hiring-duty-can-pursue-estate-construction
  (let [db (-> (prepared)
               (hiring/set-duties :lord {:hiring :off})
               (request 4094))
        staff (d/db-with db
                         [{:citizen/id :alice,
                           :citizen/shift {:start-ms 0, :end-ms 80000},
                           :citizen/duties {:hiring :high},
                           :citizen/position (:citizen/position
                                               (person db :lord))}])
        read-db (hiring/read-orders staff (person staff :alice) 0)]
    (is (nil? (get-in (person read-db :alice)
                      [:citizen/estate-orders :construction])))
    (is (= :pending (:status (town/estate-status (town/advance db 70000)))))))

(deftest rechecks-the-estate-on-arrival
  (let [walking (town/advance (request (prepared) 4094) 30000)
        blocked (d/db-with walking
                           [{:place/id :rock,
                             :place/kind :rock,
                             :place/position (get-in (town/estate-status
                                                       walking)
                                                     [:shell :door])}])
        poor (d/db-with walking [{:household/id :lord, :household/coins 100}])
        busy (d/db-with walking
                        [{:household/id :alice,
                          :household/needs-bed? true,
                          :household/bed-order {:kind :bed,
                                                :bed :future,
                                                :carpenter :thomas,
                                                :ordered-ms 900000,
                                                :coins 20}}])]
    (doseq [[before status] [[blocked :blocked] [poor :unfunded] [busy :busy]]]
      (let [after (town/advance before 40000)]
        (is (= status (:status (town/estate-status after))))
        (is (= (coins before) (coins after)))))))

(deftest a-missed-supplier-does-not-block-an-agreement
  (let [db (prepared)
        isolated (d/db-with db
                            [{:citizen/id :thomas,
                              :citizen/discovered-places {},
                              :citizen/explored-regions
                                (set (map :center (exploration/regions db))),
                              :citizen/trade-memory
                                {:missed #{[:agnes :planks]},
                                 :people {:agnes {:profession :woodcutter,
                                                  :position [1.0 1.0]}}}}])
        after (town/advance (request isolated 4094) 70000)]
    (is (= :thomas (:carpenter (town/estate-status after))))
    (is (nil? (construction/decision after (person after :thomas))))))

(deftest a-personal-lead-can-replace-a-failed-visit
  (let [db (request (prepared) 4094)
        db (hiring/read-orders db (person db :lord) 0)
        here (:citizen/position (person db :lord))
        known {:position [200.0 100.0], :profession :carpenter}
        isolated (d/db-with db
                            [{:citizen/id :lord,
                              :citizen/discovered-places {},
                              :citizen/trade-memory
                                {:people {:thomas {:goods #{:salad}}}}}
                             {:citizen/id :thomas,
                              :citizen/position [5.0 5.0]}])
        stranger (d/db-with isolated
                            [{:citizen/id :alice,
                              :citizen/position here,
                              :citizen/trade-memory {:people {:thomas known}}}])
        target #(visit/target % (person % :lord) 0)
        ask (target stranger)
        referred (visit/progress (d/db-with stranger
                                            [{:citizen/id :lord,
                                              :citizen/action
                                                (assoc ask :arrived? true)}])
                                 0
                                 (constantly false))
        missed (d/db-with referred
                          [{:citizen/id :lord,
                            :citizen/position (:position known),
                            :citizen/action (assoc (target referred)
                                              :arrived? true)}])
        waiting (visit/progress missed 0 (constantly false))]
    (is (nil? (target isolated)))
    (is (= :alice (:target ask)))
    (is (= (:position known) (:position (target referred))))
    (is (= #{:salad}
           (get-in (person referred :lord)
                   [:citizen/trade-memory :people :thomas :goods])))
    (is (nil? (target waiting)))
    (is (= :thomas
           (:target (visit/target waiting (person waiting :lord) 3600000))))))

(deftest a-household-sends-one-person-and-can-try-another-carpenter
  (let [db (town/initial-town)
        here (:citizen/position (person db :alice))
        db (d/db-with db
                      [{:household/id :alice, :household/needs-bed? true}
                       {:citizen/id :thomas, :citizen/position here}
                       {:citizen/id :edith,
                        :citizen/position here,
                        :citizen/profession :carpenter}])
        target (visit/target db (person db :alice) 0)
        visiting (d/db-with db
                            [{:citizen/id :alice,
                              :citizen/action (assoc target :arrived? true)}])
        refused (visit/progress visiting 0 (constantly false))]
    (is (= :edith (:target target)))
    (is (nil? (visit/target visiting (person visiting :hugh) 0)))
    (is (= :thomas
           (:target (visit/target refused (person refused :alice) 0))))))

(deftest a-visit-cannot-spend-the-food-reserve-when-storage-changes
  (let [walking (town/advance (request (prepared) 4094) 30000)
        db (d/db-with walking
                      [{:household/id :lord, :household/coins 3600}
                       {:place/id :lord-chest, :chest/inventory {}}])
        after (town/advance db 40000)]
    (is (= :unfunded (:status (town/estate-status after))))
    (is (= 3600 (coins after)))))

(deftest an-unseen-change-can-prevent-agreement-but-not-the-visit
  (let [db (request (prepared) 4094)
        informed (hiring/read-orders db (person db :lord) 0)
        away (d/db-with informed
                        [{:citizen/id :lord, :citizen/position [300.0 300.0]}
                         {:place/id :rock,
                          :place/kind :rock,
                          :place/position (get-in (site db) [:shell :door])}])]
    (is (= :thomas-home (:target (visit/target away (person away :lord) 0))))
    (is (= :blocked (:status (town/estate-status away)))))
  (let [db (d/db-with (town/initial-town)
                      [{:household/id :alice, :household/needs-bed? true}])
        informed (construction/remember-plan db (person db :alice))
        here [400.0 400.0]
        away (d/db-with informed
                        [{:citizen/id :alice, :citizen/position here}
                         {:citizen/id :thomas, :citizen/position here}
                         [:db/retract [:household/id :alice]
                          :household/needs-bed?]])
        visit (visit/target away (person away :alice) 0)
        arrived (d/db-with away
                           [{:citizen/id :alice,
                             :citizen/action (assoc visit :arrived? true)}])
        after (visit/progress arrived 0 (constantly false))]
    (is (= :thomas (:target visit)))
    (is (nil? (construction/assigned-order after (person after :thomas))))
    (is (nil? (visit/target after (person after :alice) 0)))))

(deftest a-builder-must-still-be-able-to-finance-the-job
  (let [db (prepared)
        pending (request db 4094)
        informed (hiring/read-orders pending (person pending :lord) 0)
        here (:citizen/position (person db :lord))
        visiting (d/db-with informed
                            [{:citizen/id :thomas,
                              :citizen/position here,
                              :citizen/home-memory
                                (household/home-memory db (person db :thomas))}
                             {:household/id :thomas, :household/coins 359}])
        action (visit/target visiting (person visiting :lord) 0)
        arrived (d/db-with visiting
                           [{:citizen/id :lord,
                             :citizen/action (assoc action :arrived? true)}])
        after (visit/progress arrived 0 (constantly false))]
    (is (= 10000 (household/known-balance visiting (person visiting :thomas))))
    (is (= :unavailable (:status (town/estate-status after))))
    (is (= 10000 (coins after)))))

(deftest remembered-stock-cannot-finance-a-commission
  (let [db (d/db-with (prepared)
                      [{:place/id :thomas-chest, :chest/inventory {:planks 6}}
                       {:household/id :thomas, :household/coins 0}])
        site (first (town/estate-sites db :bed))
        pending (town/request-estate db site 1000)
        visiting (d/db-with pending
                            [{:citizen/id :thomas,
                              :citizen/home-memory
                                (household/home-memory db (person db :thomas)),
                              :citizen/position (:citizen/position
                                                  (person db :lord))}
                             {:place/id :thomas-chest, :chest/inventory {}}])
        buyer (person visiting :lord)
        builder (person visiting :thomas)
        request (:household/construction-request (household/purse visiting
                                                                  buyer))
        [db answer] (construction/commission visiting buyer builder request 0)]
    (is (= 6 (:planks (household/stock visiting builder))))
    (is (= :unavailable (:status answer)))
    (is (= 10000 (coins db)))))

(deftest a-refused-bed-does-not-prevent-an-affordable-chair
  (let [db (town/initial-town)
        here (:citizen/position (person db :alice))
        db (d/db-with db
                      [[:db/retractEntity [:place/id :hugh-chair]]
                       {:household/id :alice,
                        :household/coins 400,
                        :household/needs-bed? true,
                        :household/needs #{:chair}}
                       {:citizen/id :thomas,
                        :citizen/position here,
                        :citizen/inventory {:planks 6}}])
        visit #(visit/target % (person % :alice) 0)
        meet #(visit/progress (d/db-with %
                                         [{:citizen/id :alice,
                                           :citizen/action (assoc (visit %)
                                                             :arrived? true)}])
                              0
                              (constantly false))
        rejected (meet db)
        agreed (meet rejected)]
    (is (= :bed (get-in (visit db) [:request :kind])))
    (is (= :chair (get-in (visit rejected) [:request :kind])))
    (is (= :chair
           (:kind (construction/assigned-order agreed
                                               (person agreed :thomas)))))))

(deftest a-busy-carpenter-reports-the-time-left-on-the-current-job
  (let [db (request (prepared) 4094)
        informed (hiring/read-orders db (person db :lord) 0)
        here (:citizen/position (person db :lord))
        busy (d/db-with informed
                        [{:household/id :alice,
                          :household/order
                            {:carpenter :thomas, :kind :building, :hours 80}}
                         {:citizen/id :thomas,
                          :citizen/position here,
                          :citizen/action {:kind :build-object,
                                           :customer :alice,
                                           :complete-ms 7200000}}])
        action (visit/target busy (person busy :lord) 5400000)
        arrived (d/db-with busy
                           [{:citizen/id :lord,
                             :citizen/action (assoc action :arrived? true)}])
        after (visit/progress arrived 5400000 (constantly false))]
    (is (= :busy (:status (town/estate-status after))))
    (is (= 9000000
           (get-in (person after :lord)
                   [:citizen/construction-retries :thomas])))))
