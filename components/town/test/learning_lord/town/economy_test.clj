(ns learning-lord.town.economy-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.interface :as town]
            [learning-lord.town.production :as production]
            [learning-lord.town.trade :as trade]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(defn- household [db id] (d/entity db [:household/id id]))

(defn- workshop-fixture
  []
  (let [db (town/initial-town :economy)
        home (:citizen/position (citizen db :alice))]
    (d/db-with db
               (concat (for [id [:hugh :will :edith :robert]]
                         [:db/retractEntity [:citizen/id id]])
                       [{:citizen/id :joan,
                         :citizen/position home,
                         :citizen/inventory {:flax 1000, :roots 8000},
                         :citizen/costs {:flax 20, :roots 400},
                         :citizen/foraging [:forest 0]}
                        {:citizen/id :alice,
                         :citizen/hydration [900 0],
                         :citizen/trade-memory
                           {:people {:joan {:profession :farmer,
                                            :position home}}}}]))))

(deftest shopping-to-spinning
  (let [db (workshop-fixture)
        result (town/advance db 61000)
        buyer (citizen result :alice)
        [deal :as ledger] (town/ledger result)
        after-work (town/advance result 3600000)]
    (is (= 1 (count ledger)))
    (is (= [:accepted :flax 400] (mapv deal [:outcome :good :quantity])))
    (is (= [:offer :counteroffer :counteroffer :accept]
           (mapv :action (:turns deal))))
    (is (= (+ 10000 (:coins deal)) (:household/coins (household result :joan))))
    (is (= (- 10000 (:coins deal))
           (:household/coins (household result :alice))))
    (is (= (/ (:coins deal) 400) (trade/remembered-price buyer :buy :flax)))
    (is (availability/eligible? buyer :joan :flax 61000 true))
    (is (= 200 (:flax (:citizen/inventory buyer))))
    (is (= :crafting (:citizen/activity buyer)))
    (is (pos? (:thread (:citizen/inventory (citizen after-work :alice)) 0)))))

(deftest workshop-reuses-supplier-searches-within-a-decision
  (let [db (workshop-fixture)
        buyer (citizen db :alice)
        calls (atom [])
        decide #(economy/decision db buyer 100 false)]
    (with-redefs [trade/decision (fn [_ _ _ good _] (swap! calls conj good) nil)
                  production/material-plan
                    (fn [& _] (throw (ex-info "unexpected forecast" {})))]
      (is (= :explore-commerce (:activity (decide))))
      (is (= {:flax 1, :thread 1} (frequencies @calls))))
    (is (= [:flax 400] ((juxt :good :wanted) (decide))))))

(deftest workshop-prices-only-known-recipe-inputs-and-outputs
  (let [db (d/db-with (workshop-fixture)
                      [{:citizen/id :alice,
                        :citizen/knowledge {:thread {:state :known},
                                            :firewood {:state :known},
                                            :hand-grind {:state :known}}}])
        buyer (citizen db :alice)
        captured (atom nil)
        context {:tomorrow {}, :costs {}, :share (constantly 1)}]
    (with-redefs [economy/workstation-job (constantly true)
                  trade/expected-price (fn [_ _ _] 7)
                  production/options (fn [_ _ _ buy-prices sell-prices & _]
                                       (reset! captured [buy-prices
                                                         sell-prices])
                                       [])]
      (#'economy/workshop-options db buyer context))
    (let [outputs {:thread 7, :firewood 7, :bark 7, :coarse-meal 7}]
      (is (= [(assoc outputs
                :flax 7
                :wheat 7) outputs]
             @captured)))))

(deftest production-intention-exposes-only-the-citizens-own-ranked-product
  (let [db (workshop-fixture)
        c (citizen db :alice)
        plan [{:good :thread, :priority 2} {:good :thread, :priority 2}
              {:good :cloth, :priority 3}]]
    (with-redefs [economy/production-context (constantly {})
                  economy/workshop-options (fn [& _]
                                             {:worker c,
                                              :ranked [:thread],
                                              :forecast (fn [& _] plan)})]
      (let [intent (economy/production-intention db c 0)]
        (is (= :thread (:good intent)))
        (is (= (* 2 (:quantity (production/recipes :thread)))
               (:quantity intent)))
        (is (= {:flax {2 (* 2
                            (:flax (get-in production/recipes
                                           [:thread :inputs])))}}
               (:inputs intent)))))))

(deftest a-baker-checks-for-firewood-once-across-fuel-and-workshop-plans
  (let [db (town/expanded-town 1)
        calls (atom [])]
    (with-redefs [trade/decision
                    (fn [_ _ _ good _] (swap! calls conj good) nil)]
      (is (= :explore-commerce
             (:activity (economy/decision db (citizen db :matilda) 0 false))))
      (is (= {:firewood 1, :flour 1} (frequencies @calls))))))

(deftest zero-forecast-quantity-falls-through-to-another-material
  (let [calls (atom [])
        plan [{:missing {:flax 0, :thread 4}}]
        supplier (fn [good] (swap! calls conj good) {:kind :trade, :good good})
        action (#'economy/shop-for-inputs
                {:flax 1, :thread 1}
                (delay plan)
                supplier
                (delay nil))]
    (is (= [:flax :thread] @calls))
    (is (= :thread (:good action)))
    (is (= 4 (:wanted action)))
    (is (= plan (:plan action)))))

(deftest firewood-purchase-keeps-its-work-plan
  (let [db (town/expanded-town 1)]
    (with-redefs [trade/decision (fn [_ _ _ good quantity]
                                   (when (= :firewood good)
                                     {:kind :trade,
                                      :seller :firewood-seller,
                                      :good good,
                                      :wanted quantity}))]
      (let [action (economy/decision db (citizen db :matilda) 0 false)]
        (is (= :firewood (:good action)))
        (is (= :trade (:kind action)))
        (is (= 1 (:wanted action)))
        (is (seq (:plan action)))))))

(deftest past-blanket-savings-no-longer-prompt-a-purchase
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/floor-sleep-nights 1,
                        :citizen/benefits {:blanket {:expected-hours-saved 90,
                                                     :uses 1}},
                        :citizen/trade-memory
                          {:people {:edith {:profession :tailor,
                                            :position [541 507]}}}}])]
    (is (not= :blanket
              (:good (economy/decision db (citizen db :alice) 0 false))))))

(deftest replace-worn-garment
  (let [db (d/db-with (town/initial-town :economy)
                      [{:citizen/id :edith,
                        :citizen/hydration [900 0],
                        :citizen/inventory {:garment 2, :roots 8000},
                        :citizen/costs {:garment 80},
                        :citizen/clothing-until-ms 0}])
        tailor (citizen (town/advance db 100) :edith)]
    (is (= goods/garment-life-ms (:citizen/clothing-until-ms tailor)))
    (is (= 1 (:garment (:citizen/inventory tailor))))
    (is (= 40 (:garment (:citizen/costs tailor))))))

(deftest food-shopping-thresholds
  (let [db (workshop-fixture)
        stocked (fn [qty]
                  (d/db-with db
                             [{:citizen/id :alice,
                               :citizen/inventory {:roots qty}}]))
        action (fn [qty]
                 (:citizen/action (citizen (town/advance (stocked qty) 1)
                                           :alice)))]
    (is (not (:citizen/restocking? (citizen (town/advance (stocked 2400) 1)
                                            :alice))))
    (is (contains? #{:potatoes :onions :roots :berries} (:good (action 2399))))
    (is (true? (:citizen/restocking? (citizen (town/advance (stocked 2399) 1)
                                              :alice))))))
