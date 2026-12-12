(ns learning-lord.town.price-response-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.trade :as trade]))

(defn- citizen [town id] (d/entity town [:citizen/id id]))

(defn- town-with-memory
  [memory]
  (d/db-with (d/empty-db {:citizen/id {:db/unique :db.unique/identity}})
             [{:citizen/id :citizen, :citizen/trade-memory memory}]))

(defn- wake-times
  [town n]
  (nth (iterate #(trade/wake % (citizen % :citizen)) town) n))

(deftest a-rejection-is-used-only-once
  (let [town (town-with-memory
               {:expected {:buy {:good {:coins 10, :quantity 1}}},
                :failed-finals {:good 13},
                :pending-finals {:good {:price 13, :quantity 1}}})
        after-one (wake-times town 1)
        after-two (wake-times town 2)
        after-three (wake-times town 3)]
    (is (= 12 (trade/expected-price (citizen after-one :citizen) :buy :good)))
    (is (= 12 (trade/expected-price (citizen after-two :citizen) :buy :good)))
    (is (= 12
           (trade/expected-price (citizen after-three :citizen) :buy :good)))))

(deftest seller-estimate-recovers-toward-buyer-counter
  (let [town (town-with-memory
               {:expected {:sell {:good {:coins 16, :quantity 1}}},
                :pending-buyer-counters {:good {:price 13, :quantity 1}}})
        after-one (wake-times town 1)
        after-two (wake-times town 2)
        after-three (wake-times town 3)]
    (is (= 14 (trade/expected-price (citizen after-one :citizen) :sell :good)))
    (is (= 14 (trade/expected-price (citizen after-two :citizen) :sell :good)))
    (is (= 14
           (trade/expected-price (citizen after-three :citizen) :sell :good)))))

(deftest repeated-rejections-bridge-the-last-coin
  (let [db (town-with-memory {:prices {:buy {:potatoes {:coins 110,
                                                        :quantity 4500}}}})
        refused (d/db-with
                  db
                  [{:citizen/id :citizen,
                    :citizen/trade-memory
                      (assoc (:citizen/trade-memory (citizen db :citizen))
                        :pending-finals {:potatoes {:price (/ 56 2250),
                                                    :quantity 2250}})}])
        buyer (citizen (wake-times refused 1) :citizen)]
    (is (= 56 (* 2250 (trade/expected-price buyer :buy :potatoes))))
    (is (= 55 (* 2250 (trade/remembered-price buyer :buy :potatoes))))))

(deftest changing-input-costs-flow-through-intermediate-products
  (let [weaver {:citizen/profession :weaver}
        price #(trade/expected-price % :sell :cloth)
        costly (assoc weaver
                 :citizen/trade-memory
                   {:expected {:buy {:flax {:coins 240, :quantity 1000}}}})]
    (is (= 12 (- (price costly) (price weaver))))))

(deftest older-quotes-and-sale-memories
  (let [db (town-with-memory {:prices {:sell {:cloth {:coins 50, :quantity 1}}},
                              :pending-finals {:flax 24/100}})
        awake (assoc (into {} (citizen (wake-times db 1) :citizen))
                :citizen/profession :weaver)]
    (is (= 19/100 (trade/expected-price awake :buy :flax)))
    (is (= 56 (trade/expected-price awake :sell :cloth)))))
