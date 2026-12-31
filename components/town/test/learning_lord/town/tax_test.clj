(ns learning-lord.town.tax-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.production :as production]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.treasury :as treasury]
            [learning-lord.town.trade :as trade]
            [datascript.core :as d]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.simulation :as simulation]))

(defn- make-town [] (simulation/initial-town :households))
(def alice
  {:citizen/id :alice, :citizen/household :alice, :citizen/profession :weaver})

(deftest policy-inheritance-and-exemption
  (let [town (-> (make-town)
                 (tax/set-policy :domain :revenue {:rate 10})
                 (tax/set-policy [:profession :weaver] :revenue {:rate 20})
                 (tax/set-policy [:household :alice] :revenue {:rate 0}))]
    (is (= {:rate 10} (tax/policy town :domain :revenue)))
    (is (= 0 (:rate (tax/effective town alice :revenue))))
    (is (= 20
           (:rate (tax/effective town
                                 {:citizen/household :other,
                                  :citizen/profession :weaver}
                                 :revenue))))
    (is (= 10
           (:rate (tax/effective town
                                 {:citizen/household :edith,
                                  :citizen/profession :tailor}
                                 :revenue))))
    (is (= 0 (:rate (tax/effective (make-town) alice :wealth))))))

(deftest revenue-conserves-and-carries-exact-fractions
  (let [town (tax/set-policy (make-town) :domain :revenue {:rate 25})
        [town net-1] (tax/collect-revenue town alice 1)
        [town net-2] (tax/collect-revenue town alice 1)
        [town net-3] (tax/collect-revenue town alice 2)]
    (is (= [1 1 1] [net-1 net-2 net-3]))
    (is (= 1 (:town/treasury (d/entity town [:town/id :town]))))
    (is (= 0
           (get-in (d/entity town [:town/id :town])
                   [:town/tax-carry :alice :revenue])))))

(deftest socage-selects-goods-and-carries-fractions
  (let [town (tax/set-policy (make-town)
                             :domain
                             :socage
                             {:rate 50, :goods #{:flax}})
        [town kept-1] (tax/collect-output town alice :flax 1)
        [town kept-2] (tax/collect-output town alice :flax 1)
        [town kept-thread] (tax/collect-output town alice :thread 3)
        entity (d/entity town [:town/id :town])]
    (is (= [1 0 3] [kept-1 kept-2 kept-thread]))
    (is (= {:flax 1} (:town/warehouse entity)))
    (is (= 0 (get-in entity [:town/tax-carry :alice :socage :flax])))))

(deftest an-away-worker-forecasts-only-observed-tax-remainders
  (let [db
          (->
            (simulation/initial-town)
            (tax/set-policy :domain :socage {:rate 50, :goods #{:flax :thread}})
            (d/db-with [{:citizen/id :alice, :citizen/position [576.0 550.0]}
                        {:citizen/id :hugh, :citizen/position [541.0 507.0]}]))
        person #(d/entity %1 [:citizen/id %2])
        forecast (fn [db good]
                   (second
                     ((tax/forecast-output db (person db :alice)) {} good 1)))
        [elsewhere] (tax/collect-output db (person db :hugh) :thread 1)
        [paid] (tax/collect-output elsewhere (person elsewhere :alice) :flax 1)
        home (d/db-with paid
                        [{:citizen/id :alice,
                          :citizen/position [541.0 507.0]}])]
    (is (= 1
           (forecast db :thread)
           (forecast elsewhere :thread)
           (forecast paid :thread)))
    (is (= 0 (forecast paid :flax)))
    (is (= 0 (forecast home :thread)))))

(deftest full-tax-and-exemption
  (let [town
          (tax/set-policy (make-town) [:household :alice] :revenue {:rate 100})
        [town net] (tax/collect-revenue town alice 7)]
    (is (= 0 net))
    (is (= 7 (:town/treasury (d/entity town [:town/id :town]))))
    (is (= 7 (second (tax/collect-revenue (make-town) alice 7))))))

(deftest estate-is-exempt-and-receives-other-households-taxes
  (let [town (-> (make-town)
                 (d/db-with [{:household/id :lord,
                              :household/profession :lord,
                              :household/coins 10000}])
                 (tax/set-policy :domain :revenue {:rate 100})
                 (tax/set-policy :domain :socage {:rate 100, :goods :all})
                 (tax/set-policy :domain :wealth {:rate 100}))
        estate {:citizen/household :lord, :citizen/profession :lord}
        [taxed net] (tax/collect-revenue town estate 100)
        levied (tax/finish-day taxed 14)]
    (is (= [town 8] (tax/collect-output town estate :roots 8)))
    (is (= 100 net))
    (is (= 10000 (:coins (treasury/balances taxed))))
    (is (= 90000 (:coins (treasury/balances levied))))
    (is (nil? (:town/treasury (d/entity levied [:town/id :town]))))
    (is (thrown? clojure.lang.ExceptionInfo
                 (treasury/give town :lord :coins 1)))))

(deftest wealth-levy-only-on-fourteenth-completed-day
  (let [town (tax/set-policy (make-town) :domain :wealth {:rate 10})
        before (:household/coins (d/entity town [:household/id :alice]))
        day-13 (tax/finish-day town 13)
        day-14 (tax/finish-day day-13 14)
        entity (d/entity day-14 [:town/id :town])
        repeated (tax/finish-day day-14 14)]
    (is (= town day-13))
    (is (= (- before 2000)
           (:household/coins (d/entity day-14 [:household/id :alice]))))
    (is (= 8000 (:town/treasury entity)))
    (is (= -2000
           (get-in (d/entity day-14 [:household/id :alice])
                   [:household/receipts :wealth-tax])))
    (is (= day-14 repeated))))


(deftest exact-decimal-rate-carry
  (let [town (tax/set-policy (make-town) :domain :revenue {:rate 12.5})
        [town net-a] (tax/collect-revenue town alice 4)
        [town net-b] (tax/collect-revenue town alice 4)]
    (is (= [4 3] [net-a net-b]))
    (is (= 1 (:town/treasury (d/entity town [:town/id :town]))))))

(deftest caravan-tariffs-carry-by-household-and-direction
  (let [town (make-town)
        [town first-duty] (tax/collect-tariff town alice :import-tariff 15 10)
        [exempt zero-duty] (tax/collect-tariff town alice :import-tariff 15 0)]
    (is (= 1 first-duty))
    (is (zero? zero-duty))
    (is (identical? town exempt))
    (is (= 2 (tax/quote town alice :import-tariff 15 10)))
    (is (= 1 (tax/quote town alice :export-tariff 15 10)))
    (is (= 1 (tax/quote town {:citizen/household :joan} :import-tariff 15 10)))
    (is
      (thrown?
        clojure.lang.ExceptionInfo
        (tax/set-policy town [:household :alice] :export-tariff {:rate 10})))))

(deftest policy-removal-and-validation
  (let [town (tax/set-policy (make-town) :domain :revenue {:rate 10})
        town (tax/set-policy town :domain :revenue nil)]
    (is (nil? (tax/policy town :domain :revenue)))
    (is (thrown? clojure.lang.ExceptionInfo
                 (tax/set-policy town :domain :revenue {:rate 101})))
    (is (thrown? clojure.lang.ExceptionInfo
                 (tax/set-policy town
                                 [:household :alice]
                                 :socage
                                 {:rate 5, :goods :flax})))
    (is (thrown? clojure.lang.ExceptionInfo
                 (tax/collect-revenue town alice -1)))))


(deftest seasonal-levy-at-midnight
  (let [boundary (* (- (* 14 24) 6) 3600000)
        initial (make-town)
        db (-> initial
               (tax/set-policy [:profession :weaver] :wealth {:rate 12.5M})
               (d/db-with
                 (cons {:town/id :town, :town/time-ms (- boundary 2)}
                       (for [{:keys [e]} (d/datoms initial :aevt :citizen/id)]
                         {:db/id e, :citizen/wake-ms (+ boundary 100000)}))))
        before (simulation/advance db 1)
        after (simulation/advance before 2)]
    (is (= {:coins 0} (treasury/balances before)))
    (is (= {:coins 2500} (treasury/balances after)))
    (is (= 17500 (:alice (simulation/household-balances after))))))

(deftest socage-on-harvest-and-completed-work
  (let [db (-> (make-town)
               (tax/set-policy :domain :socage {:rate 20, :goods :all})
               (d/db-with [{:place/id :joan-section-1,
                            :field/state {:crop :flax,
                                          :water 0,
                                          :growth farming/maturity-ms,
                                          :at 0}}]))
        harvested (farming/finish
                    db
                    (d/entity db [:citizen/id :joan])
                    {:job :harvest, :section :joan-section-1, :started-ms 0}
                    3600000)
        [made] (economy/step
                 harvested
                 (d/entity harvested [:citizen/id :alice])
                 {:kind :craft, :good :thread, :complete-ms 1, :input-cost 10}
                 0
                 1
                 nil)
        producer (d/entity made [:citizen/id :alice])]
    (is (= {:coins 0, :flax 200, :thread 1} (treasury/balances made)))
    (is (= 800
           (:flax (:citizen/inventory (d/entity made [:citizen/id :joan])))))
    (is (= 4 (:thread (:citizen/inventory producer))))
    (is (= 30 (:thread (:citizen/costs producer))))))

(deftest producers-evaluate-net-returns
  (let [db (make-town)
        farmer (d/entity db [:citizen/id :joan])
        taxed (tax/set-policy db :domain :socage {:rate 100, :goods #{:flax}})]
    (is (some #{:flax} (economy/crop-order db farmer 0 0)))
    (is (not-any? #{:flax} (economy/crop-order taxed farmer 0 0)))
    (is (= #{:potatoes :onions}
           (set (economy/crop-order
                  (tax/set-policy db :domain :revenue {:rate 100})
                  farmer
                  0
                  0))))
    (is (= 112 (tax/gross-price 100 9/10)))
    (is (nil? (tax/gross-price 100 0)))))

(deftest profession-levy-on-purses-predating-household-professions
  (let [town (-> (make-town)
                 (d/db-with [[:db/retract [:household/id :alice]
                              :household/profession]])
                 (tax/set-policy [:profession :weaver] :wealth {:rate 10})
                 (tax/finish-day 14))]
    (is (= 2000 (:coins (treasury/balances town))))))

(defn- flax-offer
  [cost rate]
  (let [db (-> (make-town)
               (d/db-with [{:citizen/id :joan,
                            :citizen/position [200 125],
                            :citizen/inventory {:flax 100},
                            :citizen/costs {:flax cost},
                            :citizen/trade-memory
                              {:prices {:sell {:flax {:quantity 100,
                                                      :coins 30}}}}}
                           {:citizen/id :alice, :citizen/position [200 124]}])
               (tax/set-policy :domain :revenue {:rate rate}))
        [offered] (trade/step
                    db
                    (d/entity db [:citizen/id :alice])
                    {:kind :trade, :seller :joan, :good :flax, :wanted 100}
                    0
                    60000
                    (constantly 1000))]
    (:citizen/action (d/entity offered [:citizen/id :alice]))))

(deftest seller-recovers-costs-without-compounding-tax-on-remembered-prices
  (is (= 30 (:minimum (flax-offer 10 25))))
  (is (= 40 (:minimum (flax-offer 30 25))))
  (is (= :unaffordable (:inquiry (flax-offer 10 100)))))

(deftest material-plans-use-retained-batches-without-paying-tax
  (let [db (tax/set-policy (make-town)
                           :domain
                           :socage
                           {:rate 50, :goods #{:thread}})
        plan (production/material-plan :weaver
                                       {}
                                       {}
                                       {:flax 1/100, :thread 10}
                                       {:thread 10, :cloth 200}
                                       :cloth
                                       (tax/forecast-output db alice))]
    (is (= [:thread :thread :thread :cloth] (mapv :good (take 4 plan))))
    (is (= {:coins 0} (treasury/balances db)))))
