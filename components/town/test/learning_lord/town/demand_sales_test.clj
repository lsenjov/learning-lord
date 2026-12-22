(ns learning-lord.town.demand-sales-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.demand-sales :as demand-sales]
            [learning-lord.town.memory :as memory]))

(defn- town
  []
  (d/empty-db (merge memory/schema
                     {:citizen/id {:db/unique :db.unique/identity}})))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(defn- add-trade
  [db citizen-id interaction-id good time role outcome purchased wanted
   clearance? sold-out?]
  (let [citizen-id* (:db/id (citizen db citizen-id))]
    (d/db-with db
               [{:db/id interaction-id,
                 :trade/entry (cond-> {} sold-out? (assoc :sold-out? true))}
                {:db/id (str "memory-" citizen-id "-" interaction-id),
                 :memory/citizen [:citizen/id citizen-id],
                 :memory/trade-at [citizen-id* time],
                 :memory/interaction interaction-id,
                 :memory/type :trade,
                 :memory/role role,
                 :memory/partner (if (= interaction-id "later") :robert :edith),
                 :memory/good good,
                 :memory/occurred-ms time,
                 :memory/learned-ms time,
                 :memory/outcome outcome,
                 :memory/purchased purchased,
                 :memory/wanted wanted,
                 :memory/clearance? clearance?}])))

(deftest ordinary-sales-use-the-larger-seven-day-measure
  (let [now (* 10 calendar/day-ms)
        db (-> (town)
               (d/db-with [{:citizen/id :a} {:citizen/id :b}])
               (add-trade :a "old"
                          :cloth (- now (* 6 calendar/day-ms))
                          :seller :accepted
                          4 4
                          false false)
               (add-trade :b "recent"
                          :cloth (- now calendar/day-ms)
                          :seller :accepted
                          8 8
                          false false)
               (add-trade :b "clearance"
                          :cloth (- now 100)
                          :seller :accepted
                          30 30
                          true false)
               (add-trade :a "refusal"
                          :cloth (- now 50)
                          :seller :rejected
                          0 12
                          false false))
        result (get (demand-sales/forecast [(citizen db :a) (citizen db :b)]
                                           now)
                    :cloth)]
    (is (= 8 (:sales result)))
    (is (false? (:trial? result)))))

(deftest crop-sales-scale-to-the-four-day-horizon
  (let [now (* 10 calendar/day-ms)
        db (-> (town)
               (d/db-with [{:citizen/id :a}])
               (add-trade :a "first"
                          :potatoes (- now (* 2 calendar/day-ms))
                          :seller :accepted
                          25 25
                          false false)
               (add-trade :a "one"
                          :potatoes (- now calendar/day-ms)
                          :seller :accepted
                          10 10
                          false false))]
    (is (= 20
           (:sales (:potatoes (demand-sales/forecast [(citizen db :a)] now)))))
    (is (false? (:trial? (:potatoes (demand-sales/forecast [(citizen db :a)]
                                                           now)))))))

(deftest stockout-requests-allow-one-trial-and-starts-consume-the-evidence
  (let [now (* 10 calendar/day-ms)
        db (-> (town)
               (d/db-with [{:citizen/id :a} {:citizen/id :b}])
               (add-trade :a "request"
                          :cloth (- now 100)
                          :seller :out-of-stock
                          0 11
                          false false)
               (add-trade :b "request"
                          :cloth (- now 100)
                          :seller :out-of-stock
                          0 11
                          false false))
        members [(citizen db :a) (citizen db :b)]
        first-result (:cloth (demand-sales/forecast members now))
        started (demand-sales/record-start db (citizen db :a) :cloth now)
        after-start (:cloth (demand-sales/forecast [(citizen started :a)
                                                    (citizen started :b)]
                                                   now))
        repeat-request (add-trade started
                                  :b "retry"
                                  :cloth (inc now)
                                  :seller :out-of-stock
                                  0 11
                                  false false)
        later-request (add-trade started
                                 :b "later"
                                 :cloth (+ now 1)
                                 :seller :out-of-stock
                                 0 11
                                 false false)]
    (is (= 0 (:sales first-result)))
    (is (:trial? first-result))
    (is (false? (:trial? after-start)))
    (is (false? (:trial? (:cloth (demand-sales/forecast
                                   [(citizen repeat-request :a)
                                    (citizen repeat-request :b)]
                                   (inc now))))))
    (is (:trial? (:cloth (demand-sales/forecast [(citizen later-request :a)
                                                 (citizen later-request :b)]
                                                (+ now 1)))))))

(deftest sold-out-sales-add-at-most-one-batch-toward-the-wanted-quantity
  (let [now (* 10 calendar/day-ms)
        db (-> (town)
               (d/db-with [{:citizen/id :a,
                            :citizen/demand-sales-started {:cloth (- now
                                                                     200)}}])
               (add-trade :a "sold-out"
                          :cloth (- now 100)
                          :seller :accepted
                          2 20
                          false true))]
    (doseq [town [db (demand-sales/record-start db (citizen db :a) :cloth now)]]
      (is (= 4
             (:sales (:cloth (demand-sales/forecast [(citizen town :a)]
                                                    now))))))))

(deftest clearance-blocks-the-initial-trial
  (let [now (* 10 calendar/day-ms)
        db (-> (town)
               (d/db-with [{:citizen/id :a}])
               (add-trade :a "clearance"
                          :cloth (- now 100)
                          :seller :accepted
                          3 3
                          true false))]
    (is (false? (:trial? (:cloth (demand-sales/forecast [(citizen db :a)]
                                                        now)))))))

(deftest a-start-at-zero-is-persisted
  (let [db (d/db-with (town) [{:citizen/id :a}])
        started (demand-sales/record-start db (citizen db :a) :cloth 0)]
    (is (= {:cloth 0} (:citizen/demand-sales-started (citizen started :a))))
    (is (false? (:trial? (:cloth (demand-sales/forecast [(citizen started :a)]
                                                        1)))))))

(deftest an-expiring-inquiry-does-not-rearm-its-duplicate
  (let [day calendar/day-ms
        db (-> (town)
               (d/db-with [{:citizen/id :a,
                            :citizen/demand-sales-started {:cloth (* 2 day)}}
                           {:citizen/id :b}])
               (add-trade :a "first"
                          :cloth day
                          :seller :out-of-stock
                          0 11
                          false false)
               (add-trade :b "repeat"
                          :cloth (* 3 day)
                          :seller :out-of-stock
                          0 11
                          false false))
        trial? (fn [db]
                 (get-in (demand-sales/forecast [(citizen db :a)
                                                 (citizen db :b)]
                                                (* 9 day))
                         [:cloth :trial?]))]
    (is (false? (trial? db)))
    (is (true? (trial? (add-trade db
                                  :a "sale"
                                  :cloth (inc (* 2 day))
                                  :seller :accepted
                                  2 2
                                  false false))))))
