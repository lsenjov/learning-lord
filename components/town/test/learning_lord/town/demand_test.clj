(ns learning-lord.town.demand-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.demand :as demand]
            [learning-lord.town.demand-fixture :as fixture]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.production :as production]
            [learning-lord.town.simulation :as sim]))

(defn- person [db id] (d/entity db [:citizen/id id]))

(deftest six-days-of-food-counts-growing-crops-but-cannot-be-eaten-yet
  (let [db (town/initial-town)
        well (first (filter #(= :chapel-well (:id %)) (town/places db)))
        fields (:citizen/fields (person db :joan))
        state {:at 0, :crop :potatoes, :water 0, :growth 0, :weeded? false}
        db (d/db-with db
                      [{:citizen/id :joan,
                        :citizen/inventory {:roots 12000},
                        :citizen/demand-sales-started
                          {:potatoes 0, :onions 0, :flax 0},
                        :citizen/discovered-places {:chapel-well well},
                        :citizen/fields
                          (assoc-in fields [:joan-section-1 :state] state)}])
        farmer (person db :joan)
        order #(economy/crop-order % (person % :joan) 0 0)
        low (d/db-with db
                       [{:citizen/id :joan,
                         :citizen/inventory {:roots 11999}}])]
    (is (empty? (order db)))
    (is (= :water (:job (#'sim/farm-job db farmer 0 false))))
    (is (= #{:potatoes :onions} (set (order low))))
    (is (= [:potatoes] (order (fixture/sale db :joan :potatoes 750))))
    (let [hungry (d/db-with db [{:citizen/id :joan, :citizen/inventory {}}])]
      (is (= 4800 (household/food-needed hungry (person hungry :joan)))))))

(deftest material-errands-still-count-when-food-is-plentiful
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice, :citizen/inventory {:salad 11000}}
                       {:conversation/start-ms 0}])
        people (mapv #(person db %) [:alice :hugh])
        conversation (:e (first (d/datoms db :aevt :conversation/start-ms)))]
    (doseq [good [:potatoes :roots]]
      (let [spec {:goal good,
                  :task :material,
                  :requester :hugh,
                  :target 4400,
                  :intent (str "buy " (name good))}
            agreed (plans/accept db people :alice spec conversation 0)
            context (demand/context agreed (person agreed :alice) 0)]
        (is (= 4400 (get-in context [:needs good])) (name good))))))

(deftest sales-and-eating-do-not-claim-the-same-food
  (let [targets #'demand/food-targets
        market {:potatoes {:sales 3000}}
        stock {:onions 36000, :potatoes 3000}]
    (is (zero? (:potatoes (targets stock market 1))))
    (is (= 3000 (:potatoes (targets (assoc stock :onions 30000) market 1))))
    (is (> (:onions (targets stock market 2)) (:onions stock)))))

(deftest demand-context-includes-only-the-sellers-active-orders
  (let [db (town/initial-town)
        terms {:buyer :edith,
               :seller :alice,
               :good :cloth,
               :quantity 12,
               :coins 181,
               :deadline-ms calendar/day-ms,
               :chest :alice-chest}
        accepted (advance/accept db terms 0)
        id (:id (first (advance/orders accepted)))
        partial (advance/settle accepted id 4 100)
        context (demand/context accepted (person accepted :alice) 0)]
    (is (= {:cloth 12} (:advance context)))
    (is (= {:cloth 8}
           (:advance (demand/context partial (person partial :alice) 100))))
    (is (empty? (:advance
                  (demand/context accepted (person accepted :edith) 0))))))

(deftest a-wanted-garment-needs-exactly-six-blocks
  (let [plan (fn [inventory]
               (production/material-plan :tailor
                                         inventory
                                         {}
                                         pricing/starting-prices
                                         pricing/starting-prices
                                         :garment
                                         (fn [carry _ n] [carry n])
                                         {:sales {:garment {:sales 1},
                                                  :clothing-block {:trial?
                                                                     false}}}))
        work (plan {})]
    (is (= (conj (vec (repeat 6 :clothing-block)) :garment) (mapv :good work)))
    (is (= {:cloth 6, :thread 7} (apply merge-with + (map :missing work))))
    (is (empty? (plan {:garment 1})))))

(deftest commitments-reserve-inputs-but-sales-forecasts-do-not
  (let [stock {:thread 6}
        context {:needs {:thread 6}, :committed #{:thread}}]
    (is (zero? (:thread (production/input-stock context :cloth stock))))
    (is (= stock
           (production/input-stock (assoc context :materials #{:thread})
                                   :cloth
                                   stock)))
    (is (= 6
           (:thread (production/input-stock {:sales {:thread {:sales 2}}}
                                            :cloth
                                            stock))))
    (is (= :thread
           (:good (first (production/material-plan :weaver
                                                   stock
                                                   {}
                                                   pricing/starting-prices
                                                   pricing/starting-prices
                                                   :cloth
                                                   (fn [carry _ n] [carry n])
                                                   context)))))))

(deftest workers-do-not-act-on-housemates-pack-inputs
  (let [db (d/db-with (town/initial-town)
                      (for [id [:alice :hugh]]
                        {:citizen/id id,
                         :citizen/inventory {:thread 5},
                         :citizen/costs {:thread 20}}))
        act #(economy/decision %1 (person %1 %2) 0 false)
        deliver (act db :hugh)]
    (is (nil? (:deliver deliver)))))

(defn- weaving-town
  [pack stored]
  (let [db (-> (town/initial-town)
               (fixture/sale :alice :cloth 8)
               (d/db-with [{:citizen/id :hugh, :citizen/inventory {:salad 600}}
                           {:place/id :alice-chest,
                            :chest/inventory {:thread stored, :salad 12000}}]))
        here (household/delivery db (person db :alice) :thread 1)]
    (d/db-with db
               [{:citizen/id :alice,
                 :citizen/inventory pack,
                 :citizen/position (:position here),
                 :citizen/hydration [900 0]}])))

(defn- occupy-loom
  [db]
  (d/db-with db
             [{:citizen/id :hugh,
               :citizen/action {:kind :craft,
                                :good :cloth,
                                :workstation :alice-loom,
                                :complete-ms 3600000}}]))

(deftest a-weaver-waits-with-one-batch-while-the-loom-is-busy
  (let [db (occupy-loom (weaving-town {:salad 600} 8))
        after (town/advance db 1)
        alice (person after :alice)
        free (d/db-with after
                        [[:db/retract [:citizen/id :hugh] :citizen/action]])]
    (is (= 6 (:thread (:citizen/inventory alice))))
    (is (= 2
           (:thread (:chest/inventory (d/entity after
                                                [:place/id :alice-chest])))))
    (is (= :loom (:activity (:citizen/capacity alice))))
    (is (= :cloth
           (:good (economy/decision free (person free :alice) 1 false))))))

(deftest a-weaver-can-share-the-surplus-while-waiting
  (let [db (occupy-loom (weaving-town {:salad 600, :thread 8} 0))
        action (economy/decision db (person db :alice) 0 false)]
    (is (nil? (:deliver action)))))

(deftest alternative-work-does-not-trigger-a-delivery-and-immediate-refetch
  (let [pack {:roots 600, :thread 6, :clothing-block 6}
        db (occupy-loom (weaving-town pack 2))
        alice (person db :alice)
        db (d/db-with db
                      [{:citizen/id :alice,
                        :citizen/knowledge (assoc (:citizen/knowledge alice)
                                             :garment {:state :known}),
                        :citizen/skills (assoc (:citizen/skills alice)
                                          :sewing {:multiplier 1})}])]
    (is (= :garment (:good (economy/decision db (person db :alice) 0 false))))))

(deftest a-weaver-without-room-for-a-batch-does-not-share-private-stock
  (let [full (weaving-town {:roots 600, :clay 24240, :thread 4} 4)
        alice (person full :alice)
        decision (economy/decision full alice 0 false)]
    (is (nil? (:deliver decision)))))

(deftest a-weaver-unloads-spare-food-before-fetching-a-batch
  (let [act #(economy/decision % (person % :alice) 0 false)
        spare-food (weaving-town {:roots 24900} 8)
        unload (act spare-food)
        ready (household/transfer spare-food (person spare-food :alice) unload)]
    (is (= :household-stock (:kind unload)))
    (is (= 600 (:roots (:citizen/inventory (person ready :alice)))))
    (is (= [:thread 6] ((juxt :fetch :quantity) (act ready))))))

(deftest inputs-must-fit-together
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :robert, :citizen/inventory {:clay 24880}}
                       {:place/id :robert-chest,
                        :chest/inventory {:cloth 1, :thread 1}}])
        fits (d/db-with db
                        [{:citizen/id :robert,
                          :citizen/inventory {:clay 24840}}])
        collect #(:action
                   (#'economy/craft-plan % (person % :robert) :clothing-block))]
    (is (= :clay (:store (collect db))))
    (is (#{:cloth :thread} (:fetch (collect fits))))))

(deftest domestic-crafting-waits-for-one-physical-batch
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :robert,
                        :citizen/inventory {:roots 600},
                        :citizen/clothing-until-ms 0}
                       {:place/id :robert-chest,
                        :chest/inventory {:thread 7, :clothing-block 2}}])
        db (advance/accept db
                           {:buyer :robert,
                            :seller :hugh,
                            :quantity 15,
                            :good :cloth,
                            :coins 915,
                            :deadline-ms calendar/day-ms,
                            :chest :alice-chest}
                           0)
        robert (person db :robert)
        ready (d/db-with db
                         [{:place/id :robert-chest,
                           :chest/inventory
                             {:thread 7, :clothing-block 2, :cloth 1}}])
        action
          (economy/domestic-action ready (person ready :robert) 0 :garment 1)]
    (is (= 15 (advance/expected db robert :cloth)))
    (is (nil? (economy/domestic-action db robert 0 :garment 1)))
    (is (= :household-stock (:kind action)))
    (is (#{:thread :cloth} (:fetch action)))
    (is (= :clothing-block (:recipe action)))))

(deftest paid-inputs-stop-another-household-purchase
  (let [db (town/initial-town)
        action {:kind :trade,
                :production-target :cloth,
                :good :flax,
                :wanted 400,
                :quantity 400,
                :seller :joan,
                :plan [{:good :thread, :missing {:flax 400}}],
                :next-turn 10,
                :turns []}
        db (d/db-with db
                      [{:citizen/id :alice, :citizen/action action}
                       {:citizen/id :hugh,
                        :citizen/action
                          {:kind :collect, :good :flax, :quantity 400}}])
        [result] (economy/step db (person db :alice) action 0 10 nil)]
    (is (nil? (:citizen/action (person result :alice))))
    (is (not-any? #(= :accepted (:outcome %)) (town/ledger result)))))

(deftest timely-clothes-in-progress-prevent-duplicate-domestic-work
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/clothing-until-ms 0,
                        :citizen/action
                          {:kind :craft, :good :garment, :complete-ms 100}}])
        c (person db :alice)]
    (is (= 1 (get-in (demand/context db c 0) [:tomorrow :garment])))
    (is (nil? (economy/domestic-choice db c 0 :garment 1)))))

(deftest satisfied-work-does-not-buy-inputs-or-raise-shortages
  (let [db (-> (town/initial-town)
               (fixture/sale :alice :thread 7)
               (fixture/sale :hugh :cloth 6)
               (d/db-with [{:place/id :alice-chest,
                            :chest/inventory {:thread 42, :cloth 16}}
                           [:db/retractEntity [:place/id :alice-loom]]]))
        c (person db :alice)]
    (is (empty? (:missing (economy/material-needs db c 0))))
    (is (nil? (economy/missing-workstation db c)))
    (is (zero? (economy/opportunity-rate db c 0)))
    (is (empty? (:missing
                  (economy/material-needs db c (* 8 calendar/day-ms)))))))

(deftest no-sowing-without-a-water-source
  (let [db (town/initial-town)
        db (d/db-with
             db
             [{:citizen/id :joan,
               :citizen/explored-regions (set (map :center
                                                (exploration/regions db))),
               :citizen/discovered-places {},
               :citizen/fields
                 {:empty {:position [100 100],
                          :state {:at 0, :growth 0, :water 0}},
                  :dry {:position [110 100],
                        :state {:crop :onions, :at 0, :growth 0, :water 0}}}}])
        c (person db :joan)]
    (is (seq (economy/crop-order db c 0 0)))
    (is (nil? (#'sim/farm-job db c 0 false)))))

(deftest missing-loom-uses-pooled-inputs-and-current-time
  (let [db (-> (town/initial-town)
               (fixture/sale :alice :cloth 6)
               (d/db-with [{:citizen/id :alice,
                            :citizen/demand-sales-started {:cloth 0},
                            :citizen/inventory {:thread 5}}
                           {:citizen/id :hugh, :citizen/inventory {:thread 5}}
                           [:db/retractEntity [:place/id :alice-loom]]]))
        c (person db :alice)]
    (is (nil? (economy/missing-workstation db c 0)))
    (is (nil? (economy/missing-workstation db c (* 8 calendar/day-ms))))))

(deftest a-spare-garment-is-shared-before-asking-for-a-supplier
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice, :citizen/clothing-until-ms 0}
                       {:citizen/id :hugh,
                        :citizen/inventory {:garment 1, :flax 200},
                        :citizen/clothing-until-ms (* 10 calendar/day-ms)}])
        act #(economy/decision db (person db %) 0 false)]
    (is (not-any? #(= :garment (:good %)) (:questions (act :alice))))
    (is (nil? (:deliver (act :hugh))))))

(deftest a-lower-production-ceiling-cancels-the-live-bid
  (let [plan [{:good :thread, :missing {:flax 200}}]
        action {:kind :trade,
                :production-target :cloth,
                :good :flax,
                :wanted 200,
                :quantity 200,
                :seller :joan,
                :plan plan,
                :maximum 12,
                :bid 11,
                :next-turn 10,
                :turns [{:coins 11}]}
        db (d/db-with (town/initial-town)
                      [{:citizen/id :alice, :citizen/action action}])]
    (with-redefs-fn {#'economy/purchase-plan (constantly plan),
                     #'pricing/bid-limit (constantly 9),
                     #'learning-lord.town.trade/step
                       (fn [& _] (throw (ex-info "Stale bid" {})))}
      (fn []
        (let [[result] (economy/step db (person db :alice) action 0 10 nil)]
          (is (nil? (:citizen/action (person result :alice)))))))))

(deftest a-garment-order-makes-block-work-an-opportunity
  (let [db (-> (town/initial-town)
               (fixture/sale :robert :garment 1)
               (d/db-with [{:citizen/id :robert,
                            :citizen/demand-sales-started {:clothing-block 0},
                            :citizen/inventory {:cloth 6, :thread 7}}]))
        tailor (person db :robert)]
    (is (= :clothing-block (:good (economy/decision db tailor 0 false))))
    (is (pos? (economy/opportunity-rate db tailor 0)))))

(deftest the-farming-comparison-still-uses-every-field
  (let [db (town/initial-town :farming)
        well (first (filter #(= :chapel-well (:id %)) (town/places db)))
        db (d/db-with
             db
             [{:citizen/id :joan,
               :citizen/inventory {:roots 50000},
               :citizen/discovered-places {:chapel-well well},
               :citizen/demand-sales-started {:potatoes 0, :onions 0, :flax 0},
               :citizen/fields
                 {:plot {:position [100 100],
                         :state {:crop :onions, :growth 0, :water 0, :at 0}}}}])
        c (person db :joan)]
    (is (empty? (economy/crop-order db c 0 0)))
    (is (#'sim/blocked-field? db c 0))))

(deftest domestic-input-purchases-stop-when-the-garment-arrives
  (let [action {:kind :trade,
                :domestic :garment,
                :domestic-quantity 1,
                :good :thread,
                :wanted 1,
                :quantity 1,
                :seller :robert,
                :next-turn 10,
                :turns []}
        db (d/db-with (town/initial-town)
                      [{:citizen/id :alice, :citizen/action action}
                       {:citizen/id :hugh, :citizen/inventory {:garment 1}}])]
    (with-redefs [learning-lord.town.trade/step
                    (fn [& _] (throw (ex-info "Stale purchase" {})))]
      (let [[result] (economy/step db (person db :alice) action 0 10 nil)]
        (is (nil? (:citizen/action (person result :alice))))))))

(deftest raw-materials-do-not-serve-an-unannounced-housemate-recipe
  (let [db (-> (town/initial-town)
               (fixture/sale :alice :thread 5)
               (d/db-with [{:citizen/id :hugh,
                            :citizen/skills (learning-lord.town.skills/initial
                                              :farmer),
                            :citizen/knowledge {:flax {:state :known}},
                            :citizen/demand-sales-started {:flax 0}}]))]
    (is (empty? (economy/crop-order db (person db :hugh) 0 0)))))

(deftest a-busy-kiln-blocks-work-even-with-a-different-profession
  (let [db (town/settle (town/initial-town) [20.0 20.0 100.0 100.0] :potter 1)
        kiln (:place/position (d/entity db [:place/id :settlement-1-kiln]))
        db (d/db-with db
                      [{:citizen/id :settlement-1-1,
                        :citizen/knowledge {:bowl {:state :known}},
                        :citizen/profession :tailor,
                        :citizen/position kiln,
                        :citizen/inventory
                          {:clay 2000, :firewood 1, :roots 8000}}
                       {:citizen/id :alice,
                        :citizen/position kiln,
                        :citizen/action {:kind :craft,
                                         :good :bowl,
                                         :workstation :settlement-1-kiln,
                                         :complete-ms 100}}])
        c (person db :settlement-1-1)
        after (#'sim/track-time db c 0 1 :idle)]
    (is (= :kiln (economy/blocked-station db c 0)))
    (is (= :kiln
           (:activity (:citizen/capacity (person after :settlement-1-1)))))))

(deftest housemate-paid-ingredients-do-not-cancel-a-domestic-bid
  (let [action {:kind :trade,
                :domestic :garment,
                :domestic-quantity 1,
                :good :thread,
                :wanted 1,
                :quantity 1,
                :seller :robert,
                :next-turn 10,
                :turns []}
        db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/action action,
                        :citizen/knowledge {:garment {:state :known}},
                        :citizen/clothing-until-ms 0,
                        :citizen/inventory {:clothing-block 6}}
                       {:citizen/id :hugh,
                        :citizen/action
                          {:kind :collect, :good :thread, :quantity 1}}])]
    (is (pos? (#'economy/domestic-order db (person db :alice) 0 action)))))

(deftest a-spinner-keeps-the-flax-just-fetched-for-a-ready-batch
  (let [db (-> (town/initial-town)
               (fixture/sale :alice :thread 5)
               (d/db-with [{:place/id :alice-chest,
                            :chest/inventory {:flax 200}}
                           {:citizen/id :hugh,
                            :citizen/skills {:spinning {:multiplier 3/2}}}]))
        act #(economy/decision % (person % :hugh) 0 false)
        fetch (act db)
        here (d/db-with db
                        [{:citizen/id :hugh,
                          :citizen/position (:position fetch)}])
        ready (household/transfer here (person here :hugh) fetch)]
    (is (= :flax (:fetch fetch)))
    (is (= :thread (:good (act ready))))))

(deftest dress-before-an-errand
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :hugh,
                        :citizen/inventory {:garment 1, :roots 600},
                        :citizen/clothing-until-ms 0,
                        :citizen/hydration [900 0]}
                       {:place/id :alice-chest,
                        :chest/inventory {:roots 12000}}])]
    (with-redefs [learning-lord.town.planning/work (constantly {:activity
                                                                  :shopping})]
      (is (= :dressing (first (#'sim/decision db (person db :hugh) 0))))
      (let [stored (d/db-with db
                              [{:citizen/id :hugh,
                                :citizen/inventory {:roots 600}}
                               {:place/id :alice-chest,
                                :chest/inventory {:roots 12000, :garment 1}}])]
        (is (= :garment
               (:fetch (second
                         (#'sim/decision stored (person stored :hugh) 0)))))))))

(deftest a-housemates-private-stock-does-not-cancel-a-cloth-trial
  (let [db (-> (town/initial-town)
               (fixture/sale :hugh :garment 1)
               (d/db-with [{:citizen/id :hugh,
                            :citizen/skills (learning-lord.town.skills/initial
                                              :tailor),
                            :citizen/knowledge {:clothing-block {:state :known},
                                                :garment {:state :known}}}
                           {:citizen/id :alice,
                            :citizen/demand-sales-started {:cloth 0, :thread 0},
                            :citizen/inventory {:thread 43}}]))
        actor (person db :alice)
        covered (d/db-with db
                           [{:citizen/id :hugh,
                             :citizen/inventory {:garment 1,
                                                 :clothing-block 1}}])]
    (is (= (economy/decision db actor 0 false)
           (economy/decision covered (person covered :alice) 0 false)))))

(deftest household-material-needs-propagate-across-two-handoffs
  (let [db (-> (town/initial-town)
               (fixture/sale :hugh :clothing-block 1)
               (d/db-with
                 [{:citizen/id :hugh,
                   :citizen/skills (learning-lord.town.skills/initial :tailor),
                   :citizen/knowledge {:clothing-block {:state :known}}}
                  {:citizen/id :alice,
                   :citizen/knowledge {:cloth {:state :known}},
                   :citizen/demand-sales-started {:cloth 0, :thread 0},
                   :citizen/production-plans
                     {:day 1,
                      :plans {:robert {:good :thread,
                                       :quantity 1,
                                       :inputs {:flax {2 200}}}}}}
                  {:citizen/id :robert,
                   :citizen/household :alice,
                   :citizen/knowledge {:thread {:state :known}},
                   :citizen/inventory {:flax 400},
                   :citizen/production-plans
                     {:day 1,
                      :plans {:alice {:good :cloth,
                                      :quantity 1,
                                      :inputs {:thread {2 6}}}}}}]))
        ctx (#'economy/production-context db (person db :robert) 0)]
    (is (= {2 6} (get-in ctx [:ingredients :thread])))
    (is (nil? (get-in ctx [:ingredients :cloth])))))

(deftest own-paid-ingredients-stop-a-redundant-domestic-craft
  (let [action {:kind :craft,
                :good :thread,
                :domestic :garment,
                :domestic-quantity 1}
        db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/knowledge {:garment {:state :known},
                                            :thread {:state :known}},
                        :citizen/clothing-until-ms 0,
                        :citizen/inventory {:clothing-block 6, :flax 200},
                        :citizen/action
                          {:kind :collect, :good :thread, :quantity 1}}])]
    (is (not (#'economy/still-needed? db (person db :alice) 0 action)))))

(deftest a-housemate-trial-does-not-reserve-private-customer-inputs
  (let [db (-> (town/initial-town)
               (fixture/sale :alice :thread 101)
               (d/db-with
                 [{:citizen/id :hugh,
                   :citizen/skills (learning-lord.town.skills/initial :tailor),
                   :citizen/knowledge {:clothing-block {:state :known}}}
                  {:citizen/id :alice,
                   :citizen/demand-sales-started {:cloth 0},
                   :citizen/inventory {:thread 100, :flax 200}}]))
        c (person db :alice)
        ctx (#'economy/production-context db c 0)]
    (is (nil? (get-in ctx [:ingredients :cloth])))
    (is (= 100 (:thread (production/input-stock ctx :cloth (:tomorrow ctx)))))
    (is (= :thread (:good (economy/decision db c 0 false))))))

(deftest lower-priority-work-protects-ingredients-for-a-housemates-orders
  (let [stock {:thread 6}
        ctx {:ingredients {:thread {2 7}}}]
    (is (zero? (:thread (production/input-stock ctx :cloth stock))))
    (is (= stock
           (production/input-stock (assoc ctx :sales {:garment {:sales 7}})
                                   :garment
                                   stock)))
    (is (= stock
           (production/input-stock (assoc ctx :needs {:garment 1})
                                   :garment
                                   stock)))))

(deftest supplied-recipe-inputs-and-direct-sales-are-independent
  (let [db (-> (town/initial-town)
               (fixture/sale :hugh :garment 1)
               (fixture/sale :alice :thread 5)
               (d/db-with
                 [{:citizen/id :hugh,
                   :citizen/skills (learning-lord.town.skills/initial :tailor),
                   :citizen/knowledge {:garment {:state :known}}}
                  {:citizen/id :alice,
                   :citizen/inventory {:thread 11, :clothing-block 6}}]))
        ctx (#'economy/production-context db (person db :alice) 0)]
    (is (nil? (get-in ctx [:ingredients :thread])))
    (is (= 11 (:thread (production/input-stock ctx :cloth (:tomorrow ctx)))))))

(deftest commercial-blocks-replace-the-trial-in-the-same-forecast
  (let [db (-> (town/initial-town)
               (fixture/sale :robert :garment 1)
               (d/db-with
                 [{:citizen/id :hugh,
                   :citizen/skills (learning-lord.town.skills/initial :tailor),
                   :citizen/knowledge {:clothing-block {:state :known}}}
                  {:citizen/id :robert,
                   :citizen/household :alice,
                   :citizen/knowledge {:garment {:state :known}}}
                  {:citizen/id :alice,
                   :citizen/inventory {:thread 20, :cloth 6}}]))
        ctx (#'economy/production-context db (person db :alice) 0)]
    (is (nil? (get-in ctx [:ingredients :cloth])))
    (is (nil? (production/score ctx :cloth 6 40)))))

(deftest production-context-uses-only-heard-production-inputs
  (let [db (d/db-with
             (town/initial-town)
             [{:citizen/id :alice,
               :citizen/production-plans
                 {:day 1,
                  :plans {:hugh {:good :cloth,
                                 :quantity 1,
                                 :inputs {:thread {2 6}, :flax {3 1}}}}}}
              {:citizen/id :hugh,
               :citizen/production-plans
                 {:day 1,
                  :plans {:alice {:good :garment,
                                  :quantity 1,
                                  :inputs {:cloth {2 6}, :thread {2 7}}}}}}])
        alice (#'economy/production-context db (person db :alice) 0)
        hugh (#'economy/production-context db (person db :hugh) 0)]
    (is (= {:thread {2 6}, :flax {3 1}} (:ingredients alice)))
    (is (= {:cloth {2 6}, :thread {2 7}} (:ingredients hugh)))))

(deftest a-breakfast-request-for-clothing-outranks-a-workshop-trial
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :hugh,
                        :citizen/clothing-until-ms 0,
                        :citizen/knowledge {:garment {:state :known}}}])
        plan (economy/production-intention db (person db :hugh) 0)
        heard (plans/announce-production db
                                         (mapv #(person db %) [:hugh :alice])
                                         :hugh plan
                                         100 10000)
        context
          (#'economy/production-context heard (person heard :alice) 10000)]
    (is (= :garment (:good plan)))
    (is (= {1 1} (get-in plan [:inputs :thread])))
    (is (= 5 (:thread (production/input-stock context :cloth {:thread 6}))))))
