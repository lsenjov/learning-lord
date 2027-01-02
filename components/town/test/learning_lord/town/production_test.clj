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
  (let [prices {:flax 1/10, :thread 8, :cloth 64}
        rank #(production/ranked-jobs :weaver
                                      %
                                      {}
                                      prices
                                      prices
                                      0
                                      {:sales {:thread {:sales 10},
                                               :cloth {:sales 16}}})]
    (is (= [:cloth :thread] (rank {:thread 5, :cloth 4})))
    (is (= [:thread] (rank {:thread 5, :cloth 16})))
    (is (= {:good :thread, :missing {:flax 200}}
           (production/next-job :cloth {}))))
  (is (= #{:onions :flax}
         (set (production/ranked-jobs :farmer
                                      {:potatoes 30000}
                                      pricing/starting-prices)))))

(deftest advance-targets-precede-sales-and-reserve-their-goods
  (is (production/score {:advance {:thread 5}} :thread 0 0))
  (is (nil? (production/score {:sales {:thread {:sales 5}}} :thread 0 0)))
  (is (= 2
         (:thread
           (production/input-stock {:advance {:thread 4}} :cloth {:thread 6}))))
  (is (= 6
         (:thread (production/input-stock {:sales {:thread {:sales 4}}}
                                          :cloth
                                          {:thread 6})))))

(deftest forecast-prices-cross-job-partial-lots
  (let [prices (assoc pricing/starting-prices
                 :cloth 70
                 :clothing-block 100
                 :garment 650)
        plan (production/material-plan :tailor {:clothing-block 5} prices)]
    (is (= [:clothing-block :garment] (mapv :good (take 2 plan))))
    (is (= [{:cloth 1, :thread 1} {:thread 1}] (mapv :missing (take 2 plan))))
    (is (= 10 (pricing/bid-limit :thread 1 plan prices 1000)))
    (is (= 36 (pricing/bid-limit :thread 2 plan prices 1000)))
    (is (= 30 (pricing/bid-limit :thread 2 plan prices 30))))
  (is (= 740 (pricing/baseline :garment))))

(deftest whole-coins
  (is (= 5 (pricing/seller-floor {:flax 10} {:flax 42} :flax 1)))
  (is (= [44 32 20] (mapv #(pricing/offer 44 20 % 3) (range 3))))
  (is (= 44 (pricing/starting-ask 40 20 7/2 7/2)))
  (is (= 36 (pricing/starting-ask 40 20 8 7/2))))

(deftest carried-input-costs
  (let [buy-prices {:flax 1/5, :thread 10}
        sell-prices {:thread 14}
        stock {:flax 300}
        [remaining basis cost]
          (production/commit-inputs stock {} buy-prices :thread)]
    (is (= [{:flax 100} {} 40] [remaining basis cost]))
    (is (= [{:flax 100, :thread 10} {:thread 110}]
           (production/complete-job (assoc remaining :thread 5)
                                    basis
                                    buy-prices
                                    :thread
                                    cost)))
    (is (empty? (production/ranked-jobs :weaver
                                        stock
                                        {:flax 90}
                                        buy-prices
                                        sell-prices
                                        0)))
    (is (= [:thread]
           (production/ranked-jobs :weaver
                                   stock
                                   {:flax 60}
                                   buy-prices
                                   sell-prices
                                   0)))))

(deftest bid-limit-accounts-for-partially-owned-material
  (let [buy-prices {:flax 1/5}
        sell-prices {:thread 14}
        plan (production/material-plan :weaver
                                       {:flax 100}
                                       {:flax 10}
                                       buy-prices
                                       sell-prices
                                       :thread
                                       (fn [carry _ n] [carry n])
                                       {:sales {:thread {:sales 10}}})]
    (is (= {:good :thread, :missing {:flax 100}, :owned-costs {:flax 10}}
           (first plan)))
    (is (= {:good :thread, :missing {:flax 200}, :owned-costs {:flax 0}}
           (second plan)))
    (is (= 20 (pricing/bid-limit :flax 50 plan buy-prices sell-prices 1000)))
    (is (= 65 (pricing/bid-limit :flax 200 plan buy-prices sell-prices 1000)))))

(deftest resale-opportunity-cost-replaces-only-displaced-held-input
  (let [buy-prices {:flax 1/5}
        sell-prices {:thread 14}
        context {:sales {:flax {:sales 50}}, :resale {:flax 1/2}}
        plan (production/material-plan :weaver
                                       {:flax 100}
                                       {:flax 10}
                                       buy-prices
                                       sell-prices
                                       :thread
                                       (fn [carry _ n] [carry n])
                                       context)]
    (is (= 30 (:flax (:owned-costs (first plan)))))
    (is (= 20 (pricing/bid-limit :flax 100 plan buy-prices sell-prices 1000)))
    (is
      (=
        [{} {} 20]
        (production/commit-inputs {:flax 200} {:flax 20} buy-prices :thread)))))

(deftest a-trial-must-price-the-inputs-it-would-need-to-buy
  (let [stock {:thread 6}
        prices {:thread 15, :cloth 50}
        context {:ingredients {:thread {2 6}}}
        rate #(production/hourly-return :weaver
                                        :cloth
                                        stock
                                        {:thread 6}
                                        prices
                                        prices
                                        0
                                        %)]
    (is (= 10 (rate context)))
    (is (= 94 (rate (assoc context :sales {:cloth {:sales 1}}))))))

(deftest alternative-recipes-inherit-the-priority-of-their-output
  (let [stock {:charcoal 1, :flour 1400}
        context {:needs {:bread 8}, :advance {:charcoal 1}}]
    (is (= stock (production/input-stock context :bread-with-charcoal stock)))
    (is (zero? (production/hourly-return nil
                                         :bread-with-charcoal
                                         stock
                                         {:charcoal 0}
                                         {:charcoal 50}
                                         {}
                                         0
                                         context)))))

(deftest two-ingredients-share-the-households-saleable-food
  (let [context {:sale-floor-kcal 4800,
                 :sales {:potatoes {:sales 3000}, :onions {:sales 7500}},
                 :resale {:potatoes 4/5, :onions 2/5}}]
    (is (= -800
           (production/hourly-return nil
                                     :vegetable-soup
                                     {:potatoes 3000, :onions 7500}
                                     {:potatoes 0, :onions 0}
                                     {}
                                     {}
                                     0
                                     context)))))

(deftest staged-commercial-rates-price-each-technique
  (let [worker {:citizen/skills {:food-preparation {:multiplier 1},
                                 :roasting {:multiplier 3}}}
        recipe (production/recipes :roasted-vegetables)
        rate (production/hourly-return worker
                                       :roasted-vegetables
                                       {}
                                       {}
                                       {}
                                       {:roasted-vegetables 10}
                                       0)]
    (is (= 1 (production/batch-hours worker :roasted-vegetables recipe)))
    (is (= (* 10 (:quantity recipe)) rate))))

(deftest soup-stages-share-the-knifes-remaining-life
  ;; A quarter hour of assisted work saves 1/16 h, all in preparation.
  (is (= (- 3/4 1/16)
         (production/good-hours {:tools {:knife 1/4}} :vegetable-soup))))
