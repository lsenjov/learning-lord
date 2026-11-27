(ns learning-lord.town.production-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.production :as production]))

(deftest stock-and-labour-cost
  (let [[inventory costs] (goods/add-stock {:flax 100} {:flax 10} :flax 100 20)
        [inventory costs input-cost]
          (production/commit-inputs inventory costs :thread)
        [inventory costs]
          (production/complete-job inventory costs :thread input-cost)]
    (is (= {:thread 5} inventory))
    (is (= {:thread 50} costs))
    (is (= [{:thread 3} {:thread 30} 20]
           (goods/remove-stock inventory costs :thread 2)))))

(deftest profitability-ranks-production
  (let [prices {:flax 1/10, :thread 8, :cloth 64}]
    (is (= [:cloth :thread]
           (production/ranked-jobs :weaver {:thread 5, :cloth 4} prices)))
    (is (= [:thread]
           (production/ranked-jobs :weaver {:thread 5, :cloth 16} prices)))
    (is (= {:good :thread, :missing {:flax 200}}
           (production/next-job :cloth {}))))
  (is (= #{:potatoes :onions :flax}
         (set (production/ranked-jobs :farmer
                                      {:potatoes 30000}
                                      pricing/starting-prices)))))

(deftest forecast-prices-cross-job-partial-lots
  (let [prices (assoc pricing/starting-prices
                 :cloth 70
                 :clothing-block 100
                 :garment 650)
        plan (production/material-plan :tailor {:clothing-block 5} prices)]
    (is (= [:clothing-block :garment] (mapv :good (take 2 plan))))
    (is (= [{:cloth 1, :thread 1} {:thread 1}] (mapv :missing (take 2 plan))))
    (is (= 10 (pricing/bid-limit :thread 1 plan prices 1000)))
    (is (= 40 (pricing/bid-limit :thread 2 plan prices 1000)))
    (is (= 30 (pricing/bid-limit :thread 2 plan prices 30))))
  (is (= 740 (pricing/baseline :garment))))

(deftest whole-coins
  (is (= 5 (pricing/seller-floor {:flax 10} {:flax 42} :flax 1)))
  (is (= [44 32 20] (mapv #(pricing/offer 44 20 % 3) (range 3))))
  (is (= 44 (pricing/starting-ask 40 20 7/2 7/2)))
  (is (= 36 (pricing/starting-ask 40 20 8 7/2))))
