(ns learning-lord.town.joint-test
  (:require [learning-lord.town.trade :as trade]
            [clojure.test :refer [deftest is]]
            [learning-lord.town.production :as production]
            [learning-lord.town.pricing :as pricing]))

(deftest joint-products-are-exposed-and-priced
  (is (= {:meat 12000, :hide 1, :tallow 2000} (production/outputs :meat)))
  (is (= {:firewood 10, :bark 1000} (production/outputs :firewood)))
  (is (= {:planks 2, :bark 1000} (production/outputs :planks)))
  (is (= 7 (production/proceeds :meat {:meat 0, :hide 3, :tallow 2/1000})))
  (is (every? #(contains? pricing/starting-prices %) [:hide :tallow :bark])))

(deftest retained-products-share-one-batch-cost
  (let [[stock basis] (production/complete-batch
                        {}
                        {}
                        {}
                        :meat
                        100
                        {:meat 0, :hide 1, :tallow 1000}
                        {:citizen/skills {}}
                        0)]
    (is (= #{:hide :tallow} (set (keys stock))))
    (is (= 100 (reduce + (vals basis))))))

(deftest estimated-proceeds-count-the-sheep-and-labour-once
  (let [prices (into {}
                     (for [good [:meat :hide :tallow]]
                       [good (trade/expected-price {} :sell good)]))]
    (is (= (+ (pricing/baseline :sheep) (* 2 pricing/baseline-hourly-return))
           (production/proceeds :meat prices)))
    (is (= prices (select-keys pricing/starting-prices (keys prices))))))
