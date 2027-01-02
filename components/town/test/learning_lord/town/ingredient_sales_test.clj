(ns learning-lord.town.ingredient-sales-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.demand-fixture :as demand]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.production :as production]
            [learning-lord.town.settlement :as settlement]
            [learning-lord.town.interface :as town]
            [learning-lord.town.tax :as tax]))

(defn- person [db id] (d/entity db [:citizen/id id]))

(defn- baker
  [db id other good sales]
  (let [c (person db id)
        recipe (production/recipes good)]
    (-> db
        (d/db-with
          [{:citizen/id id,
            :citizen/inventory (assoc (:inputs recipe)
                                 :firewood 2
                                 :roots 12000),
            :citizen/knowledge (select-keys (:citizen/knowledge c)
                                            [good :gather-firewood :water
                                             :forage]),
            :citizen/trade-memory
              {:prices {:sell {:firewood {:coins 22, :quantity 1},
                               good {:coins 400, :quantity (:quantity recipe)}},
                        :buy {:firewood {:coins 22, :quantity 1}}},
               :people {other {:goods #{:firewood},
                               :position (:citizen/position (person db
                                                                    other))}}}}
           {:household/id (:citizen/household c),
            :household/production-water 1500}])
        (demand/sale id :firewood sales)
        (demand/sale id good 1))))

(defn- bakers
  []
  (-> (settlement/expanded 4)
      (baker :alan :simon :bread 16)
      (baker :simon :alan :meat-pie 18)))

(deftest high-firewood-sales-do-not-start-reciprocal-purchases
  (let [db (bakers)]
    (doseq [[id good] [[:alan :bread] [:simon :meat-pie]]]
      (let [c (person db id)
            context (economy/production-context db c 0)
            action (economy/decision db c 0 false)]
        (is (> (get-in context [:sales :firewood :sales]) 2))
        (is (= [:take-water good] ((juxt :kind :recipe) action)))))))

(deftest a-baker-can-sell-spare-fuel-and-keeps-the-next-batch
  (let [db (bakers)
        action (economy/decision db (person db :alan) 0 false)
        working (d/db-with db [{:citizen/id :alan, :citizen/action action}])
        available (fn [b]
                    (:available (availability/sale-stock b
                                                         (person b :alan)
                                                         :firewood :choose
                                                         0 false)))
        expensive (d/db-with db
                             [{:citizen/id :alan,
                               :citizen/trade-memory
                                 (assoc-in (:citizen/trade-memory
                                             (person db :alan))
                                   [:prices :sell :firewood :coins]
                                   500)}])]
    (is (= 1 (available working)))
    (is (= 2 (available expensive)))
    (is
      (not= :bread
            (:good
              (economy/decision expensive (person expensive :alan) 0 false))))))

(deftest resale-is-net-of-revenue-tax-without-a-second-production-tax
  (let [db (-> (bakers)
               (tax/set-policy :domain :revenue {:rate 25})
               (tax/set-policy :domain :socage {:goods #{:firewood}, :rate 50}))
        ctx (economy/production-context db (person db :alan) 0)]
    (is (= 33/2 (get-in ctx [:resale :firewood])))))

(deftest a-committed-batch-does-not-hold-another-batch
  (let [db (d/db-with (bakers)
                      [{:citizen/id :alan,
                        :citizen/action
                          {:kind :craft, :good :bread, :complete-ms 1000},
                        :citizen/inventory {:firewood 1}}])]
    (is (= 1
           (:available (availability/actual-sale-stock db
                                                       (person db :alan)
                                                       :firewood :choose
                                                       0 false))))))

(deftest household-food-still-takes-priority-over-selling-pies
  (let [db (bakers)
        stock (assoc (:citizen/inventory (person db :simon)) :roots 600)
        low (d/db-with db [{:citizen/id :simon, :citizen/inventory stock}])
        c (person low :simon)
        context (economy/production-context low c 0)
        available
          (production/input-stock context :meat-pie (:tomorrow context))]
    (is (zero? (:roots available)))
    (is (= 2 (:firewood available)))
    (is (not= :meat-pie (:good (economy/decision low c 0 false))))))

(deftest gathering-fuel-keeps-the-other-bread-ingredients
  (let [db (d/db-with (bakers)
                      [{:citizen/id :alan,
                        :citizen/action {:kind :craft,
                                         :good :gather-firewood,
                                         :production-target :bread,
                                         :complete-ms 1000}}])
        alan (person db :alan)]
    (is (zero? (:available
                 (availability/sale-stock db alan :flour :choose 0 false))))))

(deftest a-tailor-fetching-cloth-protects-the-whole-garment
  (let [db (-> (town/initial-town)
               (d/db-with [{:citizen/id :edith,
                            :citizen/inventory
                              {:roots 600, :thread 2, :clothing-block 5}}
                           {:place/id :edith-chest,
                            :chest/inventory {:roots 8800, :cloth 1}}])
               (demand/sale :edith :garment 1))
        job (economy/decision db (person db :edith) 0 false)
        fetching (d/db-with db [{:citizen/id :edith, :citizen/action job}])
        seller (person fetching :edith)]
    (is (= :cloth (:fetch job)))
    (doseq [good [:thread :clothing-block]]
      (is
        (zero?
          (:available
            (availability/sale-stock fetching seller good :choose 0 false)))))))

(deftest only-food-above-the-sale-floor-can-displace-sales
  (let [db (bakers)
        context (assoc (economy/production-context db (person db :alan) 0)
                  :needs {}
                  :sales {:onions {:sales 5000}}
                  :resale {:onions 1})
        cost (fn [n]
               (- (production/hourly-return nil
                                            :vegetable-soup
                                            {:onions n}
                                            {:onions 0}
                                            {}
                                            {}
                                            0
                                            context)))]
    (is (zero? (cost 7500)))
    (is (= 2000/3 (cost 12500)))
    (is (= 10000/3 (cost 14500)))))

(deftest a-pack-sale-cannot-take-the-fuel-on-its-way-to-the-oven
  (let [db (d/db-with (bakers)
                      [{:citizen/id :alan,
                        :citizen/action {:kind :craft, :good :bread},
                        :citizen/inventory {:flour 1400, :firewood 1}}
                       {:place/id :alan-chest, :chest/inventory {:firewood 1}}])
        stock #(availability/actual-sale-stock db
                                               (person db :alan)
                                               :firewood %
                                               0 false)]
    (is (zero? (:available (stock nil))))
    (is (= 1 (:available (stock :alan-chest))))))
