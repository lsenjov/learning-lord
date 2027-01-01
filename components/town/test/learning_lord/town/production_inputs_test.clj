(ns learning-lord.town.production-inputs-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.interface :as town]))

(deftest production-inputs-lists-distinct-method-input-sets
  (is (= [{:method :firewood, :inputs [:logs]}] (town/production-inputs :bark)))
  (is (= [{:method :iron, :inputs [:charcoal :ore]}]
         (town/production-inputs :iron)))
  (is (= [{:method :firewood, :inputs [:logs]}
          {:method :gather-firewood, :inputs []}]
         (town/production-inputs :firewood)))
  (is (= [{:method :bread, :inputs [:firewood :flour]}
          {:method :bread-with-charcoal, :inputs [:charcoal :flour]}]
         (town/production-inputs :bread)))
  (is (= [{:method :fish, :inputs []}] (town/production-inputs :fish)))
  (is (= [] (town/production-inputs :no-such-good))))
