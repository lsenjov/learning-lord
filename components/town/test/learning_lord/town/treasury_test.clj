(ns learning-lord.town.treasury-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]))

(deftest grants-are-atomic-and-respect-reserved-storage
  (let [db (d/db-with
             (town/initial-town)
             [{:town/id :town, :town/treasury 100, :town/warehouse {:planks 12}}
              {:place/id :joan-chest, :chest/reserved-grams 10000}])
        coins (town/give db :joan :coins 60)
        delivered (town/give coins :joan :planks 10)]
    (is (= {:coins 40, :planks 2} (town/treasury delivered)))
    (is (= 10060 (:joan (town/household-balances delivered))))
    (is (= {:planks 10}
           (:chest/inventory (d/entity delivered [:place/id :joan-chest]))))
    (is (thrown? clojure.lang.ExceptionInfo
                 (town/give delivered :joan :planks 1)))
    (is (thrown? clojure.lang.ExceptionInfo
                 (town/give delivered :alice :coins 41)))
    (is (thrown? clojure.lang.ExceptionInfo (town/give db :alice :coins -1)))
    (is (= {:coins 40, :planks 2} (town/treasury delivered)))))
