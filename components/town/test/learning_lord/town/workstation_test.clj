(ns learning-lord.town.workstation-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.interface :as town]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(defn- loom-town
  [known?]
  (let [db (town/initial-town)
        loom (d/entity db [:place/id :alice-loom])
        alice (citizen db :alice)
        knowledge (:citizen/discovered-places alice)
        knowledge (if known?
                    (assoc knowledge
                      :alice-loom {:id :alice-loom,
                                   :kind :loom,
                                   :position (:place/position loom)})
                    (dissoc knowledge :alice-loom))]
    (d/db-with db
               [{:citizen/id :alice,
                 :citizen/hydration [900 0],
                 :citizen/inventory {:thread 6, :roots 4800},
                 :citizen/costs {:thread 12, :roots 400},
                 :citizen/discovered-places knowledge}])))

(deftest cloth-work-uses-a-reachable-loom-approach
  (let [db (loom-town true)
        loom (d/entity db [:place/id :alice-loom])
        action (economy/decision db (citizen db :alice) 0 false)
        moved (town/advance db 1000)]
    (is (= :alice-loom (:workstation action)))
    (is (= :loom (:place/kind loom)))
    (is (not= (:place/position loom) (:position action)))
    (is (not= (:citizen/position (citizen db :alice))
              (:citizen/position (citizen moved :alice))))))

(deftest unknown-and-unauthorized-looms-are-not-used
  (let [unknown (loom-town false)
        unauthorized (d/db-with (loom-town true)
                                [{:place/id :alice-loom, :place/owner :will}])
        unknown-action
          (economy/decision unknown (citizen unknown :alice) 0 false)
        unauthorized-action
          (economy/decision unauthorized (citizen unauthorized :alice) 0 false)]
    (is (not= :alice-loom (:workstation unknown-action)))
    (is (not= :alice-loom (:workstation unauthorized-action)))
    (is (= :loom
           (economy/missing-workstation unauthorized
                                        (citizen unauthorized :alice))))))

(deftest a-known-old-position-does-not-grant-remote-use
  (let [db (d/db-with (loom-town true)
                      [{:place/id :alice-loom, :place/position [400.0 200.0]}])
        action (economy/decision db (citizen db :alice) 0 false)]
    (is (not= :alice-loom (:workstation action)))
    (is (= :loom (economy/missing-workstation db (citizen db :alice))))))

(deftest access-is-rechecked-before-cloth-inputs-are-taken
  (let [db (loom-town true)
        chosen (town/advance db 1)
        walking (town/advance chosen 1000)
        lost-access (d/db-with walking
                               [{:place/id :alice-loom, :place/owner :will}])
        after (town/advance lost-access 30000)]
    (is (= :alice-loom
           (:workstation (:citizen/action (citizen chosen :alice)))))
    (is (= 6 (:thread (:citizen/inventory (citizen lost-access :alice)))))
    (is (= 6 (:thread (:citizen/inventory (citizen after :alice)))))
    (is (zero? (:cloth (:citizen/inventory (citizen after :alice)) 0)))))

(deftest weaving-commits-thread-at-the-loom-and-delivers-cloth-after-work
  (let [started (town/advance (loom-town true) 60000)
        alice (citizen started :alice)
        {:keys [complete-ms position]} (:citizen/action alice)
        finished (town/advance started (- complete-ms 60000))]
    (is (= :weaving-cloth (:citizen/activity alice)))
    (is (= position (:citizen/position alice)))
    (is (= {:roots 4800} (:citizen/inventory alice)))
    (is (= 2 (:cloth (:citizen/inventory (citizen finished :alice)))))
    (is (= 32 (:cloth (:citizen/costs (citizen finished :alice)))))))

(deftest private-well-can-only-be-used-by-its-owners
  (let [db (town/add-object (town/initial-town)
                            :alice :garden-well
                            :well [228.0 126.0])
        db (d/db-with db
                      (for [id [:alice :hugh :will]]
                        {:citizen/id id, :citizen/position [228.0 126.0]}))
        public
          (d/db-with db [[:db/retract [:place/id :garden-well] :place/owner]])]
    (is (identical? db (town/observe-well db :will)))
    (is (not (identical? public (town/observe-well public :will))))
    (doseq [id [:alice :hugh]]
      (is (not (identical? db (town/observe-well db id))))
      (is (= :well
             (get-in (:citizen/discovered-places (citizen db id))
                     [:garden-well :kind]))))))

(deftest recurring-equipment-shortages-reach-the-household
  (doseq [[kind db] [[:loom
                      (d/db-with (loom-town true)
                                 [[:db/retractEntity [:place/id :alice-loom]]])]
                     [:chest
                      (d/db-with (loom-town true)
                                 [[:db/retractEntity [:place/id :alice-chest]]
                                  {:citizen/id :alice,
                                   :citizen/inventory {:roots 5000}}])]
                     [:well
                      (d/db-with (town/initial-town)
                                 [[:db/retractEntity [:place/id :chapel-well]]
                                  [:db/retractEntity [:place/id :dry-well]]])]]]
    (let [ready (d/db-with db
                           [{:household/id :alice,
                             :household/shortages {kind (dec (town/calendar-day
                                                               0))}}])
          result (town/advance ready 1)]
      (is (some #{kind}
                (get-in (town/inspect-citizen result :alice)
                        [:household :needs]))
          (name kind)))))

(deftest legacy-economy-gets-its-looms-only-once
  (let [db (town/initial-town :economy)
        old (d/db-with db
                       [[:db/retract [:town/id :town] :town/workstations?]
                        [:db/retractEntity [:place/id :alice-loom]]
                        {:citizen/id :alice, :citizen/discovered-places {}}])
        migrated (town/advance old 1)
        removed (d/db-with migrated
                           [[:db/retractEntity [:place/id :alice-loom]]])]
    (is (= :alice (:place/owner (d/entity migrated [:place/id :alice-loom]))))
    (is (= :loom
           (get-in (:citizen/discovered-places (citizen migrated :alice))
                   [:alice-loom :kind])))
    (is (nil? (d/entity (town/advance removed 1) [:place/id :alice-loom])))))
