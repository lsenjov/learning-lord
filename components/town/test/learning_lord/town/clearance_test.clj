(ns learning-lord.town.clearance-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.interface :as town]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.trade-experience :as experience]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(defn- trade-at
  [db time outcome entry]
  (d/db-with db
             (experience/transaction
               (citizen db :alice)
               (citizen db :bob)
               {:minimum 10}
               (merge {:buyer :alice,
                       :seller :bob,
                       :time-ms time,
                       :good :flax,
                       :quantity 1,
                       :outcome outcome,
                       :turns [{:side :buyer, :coins 5, :time-ms time}]}
                      entry))))

(defn- base-db
  []
  (d/db-with (town/initial-town :exploration)
             [{:citizen/id :alice, :citizen/household :alice}
              {:citizen/id :bob, :citizen/household :bob}]))

(deftest discount-needs-two-distinct-qualifying-days-and-a-week
  (let [db (-> (base-db)
               (trade-at 100 :rejected {})
               (trade-at (+ 100 calendar/day-ms) :rejected {}))
        seller (citizen db :bob)]
    (is (= 0
           (experience/clearance-discount seller
                                          :flax
                                          (+ 99 (* 7 calendar/day-ms)))))
    (is (= 1/5
           (experience/clearance-discount seller
                                          :flax
                                          (+ 100 (* 7 calendar/day-ms)))))))

(deftest normal-sales-reset-history-clearance-sales-do-not
  (let [rejections (-> (base-db)
                       (trade-at 100 :rejected {})
                       (trade-at (+ 100 calendar/day-ms) :rejected {}))
        after-clearance (trade-at rejections
                                  (+ 100 (* 2 calendar/day-ms))
                                  :accepted
                                  {:clearance? true})
        after-sale
          (trade-at after-clearance (+ 100 (* 3 calendar/day-ms)) :accepted {})
        time (+ 100 (* 10 calendar/day-ms))]
    (is (= 1/5
           (experience/clearance-discount (citizen after-clearance :bob)
                                          :flax
                                          time)))
    (is (= 0
           (experience/clearance-discount (citizen after-sale :bob)
                                          :flax
                                          time)))))

(deftest stockout-and-sold-out-clearance-sales-reset-history
  (let [db (-> (base-db)
               (trade-at 100 :rejected {})
               (trade-at (+ 100 calendar/day-ms) :rejected {})
               (trade-at (+ 100 (* 2 calendar/day-ms)) :out-of-stock {}))
        after-stockout (->
                         db
                         (trade-at (+ 100 (* 3 calendar/day-ms)) :rejected {})
                         (trade-at (+ 100 (* 4 calendar/day-ms)) :rejected {}))
        after-sold-out (trade-at after-stockout
                                 (+ 100 (* 5 calendar/day-ms))
                                 :accepted
                                 {:clearance? true, :sold-out? true})]
    (is (= 0
           (experience/clearance-discount (citizen after-stockout :bob)
                                          :flax
                                          (+ 100 (* 7 calendar/day-ms)))))
    (is (= 0
           (experience/clearance-discount (citizen after-sold-out :bob)
                                          :flax
                                          (+ 100 (* 9 calendar/day-ms)))))))

(deftest
  transaction-flags-are-only-stored-when-true-and-floor-rounds-after-discount
  (let [db (trade-at (base-db)
                     100
                     :accepted
                     {:clearance? true, :sold-out? false})
        seller-memory (first (:memory/_citizen (citizen db :bob)))]
    (is (true? (:memory/clearance? seller-memory)))
    (is (= 5 (pricing/seller-floor {:flax 10} {:flax 42} :flax 1)))
    (is (= 3 (pricing/seller-floor {:flax 10} {:flax 36} :flax 1 1/5)))
    (is (= 4 (pricing/seller-floor {:flax 10} {:flax 42} :flax 1 1/4)))))

(deftest a-sold-out-normal-sale-cannot-age-the-next-batch
  (let [db (-> (base-db)
               (trade-at 0 :accepted {:sold-out? true})
               (trade-at (* 5 calendar/day-ms) :rejected {})
               (trade-at (* 6 calendar/day-ms) :rejected {}))]
    (is (zero? (experience/clearance-discount (citizen db :bob)
                                              :flax
                                              (* 7 calendar/day-ms))))))
