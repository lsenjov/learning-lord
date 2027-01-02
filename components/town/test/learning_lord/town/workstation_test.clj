(ns learning-lord.town.workstation-test
  (:require [learning-lord.town.demand-fixture :as demand]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.report :as report]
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
               [{:place/id :alice-chest, :chest/inventory {:salad 9600}}
                {:citizen/id :alice,
                 :citizen/hydration [900 0],
                 :citizen/inventory {:thread 6, :salad 600},
                 :citizen/costs {:thread 12, :salad 50},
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
    (is (= 6
           (:thread (:chest/inventory (d/entity after
                                                [:place/id :alice-chest])))))
    (is (zero? (:cloth (:citizen/inventory (citizen after :alice)) 0)))))

(deftest weaving-commits-thread-at-the-loom-and-delivers-cloth-after-work
  (let [started (town/advance (loom-town true) 60000)
        alice (citizen started :alice)
        {:keys [complete-ms position]} (:citizen/action alice)
        finished (town/advance started (- complete-ms 60000))]
    (is (= :weaving-cloth (:citizen/activity alice)))
    (is (= position (:citizen/position alice)))
    (is (= {:salad 600} (:citizen/inventory alice)))
    (is (= 2 (:cloth (:citizen/inventory (citizen finished :alice)))))
    (is (= 32 (:cloth (:citizen/costs (citizen finished :alice)))))))

(deftest one-worker-at-a-time-uses-a-loom
  (let [db (demand/sale (loom-town true) :alice :cloth 4)
        loom (d/entity db [:place/id :alice-loom])
        db (d/db-with db [[:db/retract [:place/id :alice-loom] :place/owner]])
        alice (citizen db :alice)
        hugh (citizen db :hugh)
        action (economy/decision db alice 0 false)
        position (:position action)
        shared-action (assoc action :position position)
        hugh-knowledge (assoc (:citizen/discovered-places hugh)
                         :alice-loom {:id :alice-loom,
                                      :kind :loom,
                                      :position (:place/position loom)})
        ready (d/db-with db
                         [{:citizen/id :alice,
                           :citizen/position position,
                           :citizen/action shared-action}
                          {:citizen/id :hugh,
                           :citizen/position position,
                           :citizen/discovered-places hugh-knowledge,
                           :citizen/inventory {:thread 6, :salad 4800},
                           :citizen/costs {:thread 12, :salad 400},
                           :citizen/action shared-action}])
        after (town/advance ready 1)
        alice-action (:citizen/action (citizen after :alice))
        hugh-action (:citizen/action (citizen after :hugh))]
    (is (= :alice-loom (:workstation alice-action)))
    (is (some? (:complete-ms alice-action)))
    (is (zero? (get (:citizen/inventory (citizen after :alice)) :thread 0)))
    (is (= 6 (:thread (:citizen/inventory (citizen after :hugh)))))
    (is (nil? (:complete-ms hugh-action)))
    (is (nil? (economy/missing-workstation after (citizen after :hugh))))
    (let [finishing (d/db-with ready
                               [{:citizen/id :alice,
                                 :citizen/project (:citizen/project
                                                    (citizen after :alice)),
                                 :citizen/action (assoc alice-action
                                                   :complete-ms 500),
                                 :citizen/inventory {:salad 4800}}])
          result (town/advance finishing 1000)]
      (is (= 3600500
             (:complete-ms (:citizen/action (citizen result :hugh))))))))

(deftest a-busy-loom-is-skipped-when-another-is-available
  (let [db (d/db-with (demand/sale (loom-town true) :alice :cloth 4)
                      [[:db/retract [:place/id :alice-loom] :place/owner]])
        alice (citizen db :alice)
        loom (d/entity db [:place/id :alice-loom])
        hugh (citizen db :hugh)
        second-loom {:id :hugh-loom, :kind :loom, :position [240.0 110.0]}
        busy (assoc (economy/decision db alice 0 false) :complete-ms 3600000)
        db (d/db-with db
                      [{:place/id :hugh-loom,
                        :place/kind :loom,
                        :place/position (:position second-loom),
                        :place/owner :alice}
                       {:citizen/id :alice, :citizen/action busy}
                       {:citizen/id :hugh,
                        :citizen/discovered-places
                          (assoc (:citizen/discovered-places hugh)
                            :alice-loom {:id :alice-loom,
                                         :kind :loom,
                                         :position (:place/position loom)}
                            :hugh-loom second-loom),
                        :citizen/inventory {:thread 6, :salad 4800},
                        :citizen/costs {:thread 12, :salad 400}}])
        action (economy/decision db (citizen db :hugh) 0 false)]
    (let [free (d/db-with db
                          [[:db/retract [:citizen/id :alice] :citizen/action]])]
      (is (= :alice-loom
             (:workstation
               (economy/decision free (citizen free :hugh) 0 false)))))
    (is (= :hugh-loom (:workstation action)))))

(deftest private-well-can-only-be-used-by-its-owners
  (let [db (town/add-object (town/initial-town)
                            :alice :garden-well
                            :well [541.0 531.0])
        db (d/db-with db
                      (for [id [:alice :hugh :will]]
                        {:citizen/id id, :citizen/position [541.0 531.0]}))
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
                                   :citizen/inventory {:salad 5000}}])]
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

(deftest waiting-at-a-loom-is-blocked-time
  (let [db (loom-town true)
        action (economy/decision db (citizen db :alice) 0 false)
        ready (d/db-with db
                         [{:place/id :alice-loom, :place/released-ms 500}
                          {:citizen/id :alice,
                           :citizen/action action,
                           :citizen/position (:position action)}
                          {:citizen/id :hugh, :citizen/wake-ms 60000}])
        closed (report/finish-day (town/advance ready 1000) 1000)
        summary (:yesterday (town/household-economy closed :alice))]
    (is (= (/ 500 3600000) (:blocked summary) (:production summary)))
    (is (zero? (:travel summary)))))
