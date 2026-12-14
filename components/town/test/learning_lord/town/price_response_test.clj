(ns learning-lord.town.price-response-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.trade :as trade]))

(defn- citizen [town id] (d/entity town [:citizen/id id]))

(defn- town-with-memory
  [memory]
  (d/db-with (d/empty-db {:citizen/id {:db/unique :db.unique/identity}})
             [{:citizen/id :citizen, :citizen/trade-memory memory}]))

(defn- learn
  [town]
  (let [snapshot (citizen town :citizen)
        tx (trade/learn-prices town :citizen)
        current (trade/begin-night town snapshot)]
    (d/db-with current tx)))

(deftest a-rejection-is-used-only-once
  (let [town (town-with-memory
               {:expected {:buy {:good {:coins 10, :quantity 1}}},
                :failed-finals {:good 13},
                :pending-finals {:good {:price 13, :quantity 1}}})
        after-one (learn town)
        after-two (learn after-one)
        after-three (learn after-two)]
    (is (= 12 (trade/expected-price (citizen after-one :citizen) :buy :good)))
    (is (= 12 (trade/expected-price (citizen after-two :citizen) :buy :good)))
    (is (= 12
           (trade/expected-price (citizen after-three :citizen) :buy :good)))))

(deftest seller-estimate-recovers-toward-buyer-counter
  (let [town (town-with-memory
               {:expected {:sell {:good {:coins 16, :quantity 1}}},
                :pending-buyer-counters {:good {:price 13, :quantity 1}}})
        after-one (learn town)
        after-two (learn after-one)
        after-three (learn after-two)]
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
        buyer (citizen (learn refused) :citizen)]
    (is (= 56 (* 2250 (trade/expected-price buyer :buy :potatoes))))
    (is (= 55 (* 2250 (trade/remembered-price buyer :buy :potatoes))))))

(deftest changing-input-costs-flow-through-intermediate-products
  (let [weaver {:citizen/profession :weaver}
        price #(trade/expected-price % :sell :cloth)
        costly (assoc weaver
                 :citizen/trade-memory
                   {:expected {:buy {:flax {:coins 240, :quantity 1000}}}})]
    (is (= 12 (- (price costly) (price weaver))))))

(deftest bedtime-learning-preserves-new-sales-and-rejections
  (let [town (town-with-memory
               {:expected {:buy {:good {:coins 10, :quantity 1}}},
                :failed-finals {:good 13},
                :pending-finals {:good {:price 13, :quantity 1}}})
        snapshot (citizen town :citizen)
        learning (trade/learn-prices town :citizen)
        begun (trade/begin-night town snapshot)
        newer-memory
          (-> (:citizen/trade-memory (citizen begun :citizen))
              (assoc-in [:expected :buy :good] {:coins 20, :quantity 1})
              (assoc-in [:prices :buy :good] {:coins 20, :quantity 1})
              (assoc-in [:pending-finals :good] {:price 13, :quantity 1}))
        with-newer-inputs (d/db-with begun
                                     [{:db/id (:db/id snapshot),
                                       :citizen/trade-memory newer-memory}])
        after-learning (d/db-with with-newer-inputs learning)
        result (:citizen/trade-memory (citizen after-learning :citizen))]
    (is (= 20 (get-in result [:expected :buy :good :coins])))
    (is (= 20 (get-in result [:prices :buy :good :coins])))
    (is (= 13 (get-in result [:pending-finals :good :price])))))

(deftest begin-night-clears-only-snapshotted-inputs
  (let [town (town-with-memory
               {:prices {:buy {:good {:coins 8, :quantity 1}}},
                :expected {:sell {:good {:coins 12, :quantity 1}}},
                :pending-finals {:good {:price 10, :quantity 1}},
                :pending-buyer-counters {:other {:price 7, :quantity 1}}})
        person (citizen town :citizen)
        memory (:citizen/trade-memory (citizen (trade/begin-night town person)
                                               :citizen))]
    (is (= {:buy {:good {:coins 8, :quantity 1}}} (:prices memory)))
    (is (= {:sell {:good {:coins 12, :quantity 1}}} (:expected memory)))
    (is (nil? (:pending-finals memory)))
    (is (nil? (:pending-buyer-counters memory)))))

(deftest older-quotes-and-sale-memories
  (let [db (town-with-memory {:prices {:sell {:cloth {:coins 50, :quantity 1}}},
                              :pending-finals {:flax 24/100}})
        awake (assoc (into {} (citizen (learn db) :citizen))
                :citizen/profession :weaver)]
    (is (= 19/100 (trade/expected-price awake :buy :flax)))
    (is (= 56 (trade/expected-price awake :sell :cloth)))))
