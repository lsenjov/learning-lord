(ns learning-lord.town.treasury-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.treasury :as treasury]))

(deftest tariff-receipt-totals-survive-grants
  (let [db (d/db-with
             (town/initial-town)
             [{:town/id :town, :town/treasury 12}
              {:trade/entry {:outcome :accepted, :seller :caravan, :tariff 1}}
              {:trade/entry {:outcome :accepted, :buyer :caravan, :tariff 3}}
              {:trade/entry {:outcome :rejected, :buyer :caravan, :tariff 5}}
              {:trade/entry {:outcome :accepted, :seller :caravan}}
              {:trade/entry {:outcome :accepted, :seller :joan}}])
        given (town/give db :joan :coins 12)]
    (is (= {:coins 0} (town/treasury given)))
    (is (= {:imports 1, :exports 3}
           (town/tariff-receipts db)
           (town/tariff-receipts given)))))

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

(deftest root-stock-grants-use-the-physical-meal-weight
  (let [batch {:good :salad,
               :ingredients {:roots 120000},
               :kcal 600,
               :grams 120000,
               :prepared-ms 1}
        db (treasury/receive (town/initial-town) :caravan :salad 600 [batch])]
    (is (= 600 (:salad (town/treasury db))))
    (is (thrown? clojure.lang.ExceptionInfo (town/give db :joan :salad 600)))
    (is (= 600 (:salad (town/treasury db))))))
