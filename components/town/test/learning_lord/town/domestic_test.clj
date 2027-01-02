(ns learning-lord.town.domestic-test
  (:require [learning-lord.town.interface :as town]
            [learning-lord.town.tax :as tax]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.domestic :as domestic]))

(defn- fixture
  [coins economy]
  (d/db-with
    (d/empty-db {:town/id {:db/unique :db.unique/identity},
                 :citizen/id {:db/unique :db.unique/identity},
                 :household/id {:db/unique :db.unique/identity}})
    [{:household/id :home, :household/coins coins, :household/economy economy}
     {:citizen/id :buyer,
      :citizen/household :home,
      :citizen/profession :weaver,
      :citizen/trade-memory {:prices {:buy {:clay {:coins 12,
                                                   :quantity 2}}}}}]))

(deftest hourly-value-uses-nonnegative-rolling-effective-rate
  (is (= 0 (domestic/hourly-value (fixture 100 {}) {:citizen/household :home})))
  (is (= 5
         (domestic/hourly-value (fixture 100 {:rolling {:effective-rate 5}})
                                {:citizen/household :home})))
  (is (= 0
         (domestic/hourly-value (fixture 100 {:rolling {:effective-rate -2}})
                                {:citizen/household :home}))))

(deftest plans-a-remembered-purchase-with-an-offer
  (let [town (fixture 100 {})
        buyer (d/entity town [:citizen/id :buyer])
        offer (fn [_ _] {:seller :vendor})
        plan (domestic/plan town buyer :clay 2 (constantly true) offer)]
    (is (= {:kind :buy, :good :clay, :quantity 2, :action {:seller :vendor}}
           (:step plan)))
    (is (= 12 (:cash plan)))
    (is (= 12 (:cost plan)))))

(deftest declines-purchases-that-exceed-household-coins
  (let [town (fixture 5 {})
        buyer (d/entity town [:citizen/id :buyer])]
    (is (nil? (domestic/plan town
                             buyer
                             :clay
                             2
                             (constantly true)
                             (fn [_ _] {:seller :vendor}))))))

(defn- tailor
  [rate coins]
  (d/db-with (fixture coins {:rolling {:effective-rate rate}})
             [{:citizen/id :buyer,
               :citizen/profession :tailor,
               :citizen/inventory {:thread 7, :cloth 6},
               :citizen/costs {:thread 14, :cloth 60}}]))

(defn- choose
  [db quotes]
  (domestic/plan db
                 (d/entity db [:citizen/id :buyer])
                 :garment
                 1
                 (constantly true)
                 (fn [good _] (when (quotes good) {:quote (quotes good)}))))

(deftest costs-all-seven-hours-and-every-input-once
  (let [cheap (choose (tailor 1 300) {:garment 100})
        costly (choose (tailor 10 300) {:garment 100})
        broke (choose (tailor 10 0) {:garment 100})]
    (is (= 81 (:cost cheap)))
    (is (= 7 (:hours cheap)))
    (is (= {:kind :make, :good :clothing-block} (:step cheap)))
    (is (= :buy (get-in costly [:step :kind])))
    (is (= :make (get-in broke [:step :kind])))
    (is (= 144 (:cost broke)))))

(deftest batch-costs-account-for-the-remaining-threads
  (let [db (d/db-with (tailor 0 1000)
                      [{:citizen/id :buyer,
                        :citizen/inventory {:thread 6, :cloth 6},
                        :citizen/costs {:thread 12, :cloth 60}}])
        plan (choose db {:thread 5})]
    (is (= 77 (:cost plan)))
    (is (= 5 (:cash plan)))
    (is (= :clothing-block (get-in plan [:step :good])))))

(deftest taxation-and-facilities-are-real-constraints
  (let [db (tailor 0 0)
        taxed
          (tax/set-policy db :domain :socage {:rate 100, :goods #{:garment}})]
    (is (nil? (choose taxed {})))
    (is (nil? (domestic/plan db
                             (d/entity db [:citizen/id :buyer])
                             :garment
                             1
                             (constantly false)
                             (constantly nil))))))

(deftest an-unprofitable-novice-can-sew-clothing-for-personal-use
  (let [db (town/initial-town :economy)
        db (d/db-with db
                      [{:citizen/id :edith,
                        :citizen/skills {},
                        :citizen/hydration [900 0],
                        :citizen/clothing-until-ms 0,
                        :citizen/inventory
                          {:salad 8000, :thread 1, :clothing-block 6}}
                       {:household/id :edith, :household/coins 0}])
        working (town/advance db 1)
        done (town/advance working 10800000)
        person (d/entity done [:citizen/id :edith])]
    (is (= :garment
           (get-in (d/entity working [:citizen/id :edith])
                   [:citizen/action :domestic])))
    (is (> (:citizen/clothing-until-ms person) 10800000))
    (is (zero? (:clothing-block (:citizen/inventory person) 0)))))

(deftest buy-one-block-and-cut-the-other-five
  (let [db (d/db-with (tailor 0 10)
                      [{:citizen/id :buyer,
                        :citizen/inventory {:thread 6, :cloth 5},
                        :citizen/costs {:thread 12, :cloth 50}}])
        plan (choose db {:clothing-block 10})]
    (is (= :garment (get-in plan [:step :recipe])))
    (is (= 72 (:cost plan)))
    (is (= 6 (:hours plan)))
    (is (= 1 (get-in plan [:step :quantity])))))

(deftest domestic-intermediates-keep-the-household-labour-basis
  (let [db (d/db-with (town/initial-town :economy)
                      [{:citizen/id :edith,
                        :citizen/hydration [900 0],
                        :citizen/clothing-until-ms 0,
                        :citizen/inventory {:salad 8000, :thread 7, :cloth 6},
                        :citizen/costs {:thread 14, :cloth 60}}
                       {:household/id :edith,
                        :household/economy {:rolling {:effective-rate 1}}}])
        db (with-redefs [learning-lord.town.trade/decision
                           (fn [_ _ _ good _]
                             (when (= :garment good)
                               {:kind :trade, :good good, :quote 100}))]
             (town/advance db 7200001))
        edith (d/entity db [:citizen/id :edith])]
    (is (= 26 (:clothing-block (:citizen/costs edith))))
    (is (= :clothing-block (:good (:citizen/action edith))))))

(deftest one-purchase-can-free-a-whole-batch-for-later-stages
  (let [db (d/db-with (tailor 0 1)
                      [{:citizen/id :buyer,
                        :citizen/knowledge
                          (assoc (learning-lord.town.knowledge/initial :tailor)
                            :cloth {:state :known}),
                        :citizen/inventory {:thread 42},
                        :citizen/costs {:thread 420}}])
        db (tax/set-policy db
                           :domain
                           :socage
                           {:rate 50, :goods #{:clothing-block}})
        plan (choose db {:cloth 1})]
    (is (= 421 (:cost plan)))
    (is (= 1 (:cash plan)))))
