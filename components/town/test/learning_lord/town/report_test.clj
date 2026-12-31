(ns learning-lord.town.report-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.report :as report]))

(def hour 3600000)

(defn- record-coins
  [db owner amounts]
  (d/db-with db [(report/payment (d/entity db [:household/id owner]) amounts)]))

(deftest export-duty-reduces-household-income-once
  (let [db (-> (town/initial-town)
               (record-coins :alice
                             {:sales 35, :revenue-tax -8, :export-tariff -3})
               (report/finish-day hour))
        {:keys [yesterday rolling]} (town/household-economy db :alice)]
    (is (= 24 (:production-income yesterday) (:cash-flow rolling)))))

(defn- spend-time
  [db person from to activity]
  (report/record-time db
                      (d/entity db [:citizen/id person])
                      (* hour from)
                      (* hour to)
                      activity))

(deftest completed-periods-combine-members-and-weight-by-time
  (let [open (-> (town/initial-town)
                 (record-coins :alice {:sales 500, :revenue-tax -50})
                 (record-coins :alice
                               {:materials -150,
                                :food -40,
                                :clothing -10,
                                :construction -80,
                                :wealth-tax -20})
                 (spend-time :alice 0 2 :production)
                 (spend-time :alice 2 4 :production)
                 (spend-time :alice 4 6 :travel)
                 (spend-time :alice 6 10 :idle)
                 (spend-time :hugh 0 4 :production)
                 (spend-time :hugh 4 6 :blocked)
                 (spend-time :hugh 6 10 :personal))
        closed (report/finish-day open (* hour 10))
        later (-> closed
                  (record-coins :alice {:materials -10})
                  (spend-time :hugh 10 11 :production))
        first-report (town/household-economy closed :alice)
        {:keys [yesterday rolling days]}
          (town/household-economy (report/finish-day later (* hour 11)) :alice)]
    (is (= {:days 0} (town/household-economy open :alice)))
    (is (= first-report (town/household-economy later :alice)))
    (is (= 1 (:days first-report)))
    (is
      (= (:yesterday first-report)
         (:rolling first-report)
         {:sales 500,
          :commissions 0,
          :revenue-tax -50,
          :materials -150,
          :production-income 300,
          :food -40,
          :clothing -10,
          :construction -80,
          :wealth-tax -20,
          :cash-flow 150,
          :production 8,
          :travel 2,
          :idle 4,
          :blocked 2,
          :available 16,
          :utilisation 5/8,
          :productive-rate 30,
          :effective-rate 75/4}))
    (is (= 2 days))
    (is (= -10 (:effective-rate yesterday) (:productive-rate yesterday)))
    (is (= 290/11 (:productive-rate rolling)))
    (is (= 290/17 (:effective-rate rolling)))
    (is (= 11/17 (:utilisation rolling)))
    (is (= 140 (:cash-flow rolling)))))

(deftest empty-and-idle-periods
  (let [db (-> (town/initial-town)
               (spend-time :joan 0 1 :idle)
               (report/finish-day hour))
        yesterday #(:yesterday (town/household-economy db %))]
    (is (every? nil?
                (map (yesterday :alice)
                  [:productive-rate :effective-rate :utilisation])))
    (is (nil? (:productive-rate (yesterday :joan))))
    (is (zero? (:effective-rate (yesterday :joan))))
    (is (zero? (:utilisation (yesterday :joan))))))

(deftest only-fourteen-days-are-retained
  (let [db (reduce (fn [town day]
                     (-> town
                         (record-coins :joan {:sales day})
                         (report/finish-day (* 24 hour day))))
             (town/initial-town)
             (range 1 16))
        {:keys [days rolling yesterday]} (town/household-economy db :joan)]
    (is (= 14 days))
    (is (= 15 (:sales yesterday)))
    (is (= 119 (:sales rolling)))
    (is (= 14
           (count (:household/economy-days
                    (d/entity db [:household/id :joan])))))))

(deftest midnight-includes-the-closing-days-wealth-levy
  (let [midnight (* (- (* 14 24) 6) hour)
        db (town/initial-town)
        before (-> db
                   (town/set-policy :domain :wealth {:rate 10})
                   (d/db-with
                     (cons {:town/id :town, :town/time-ms (dec midnight)}
                           (for [{:keys [e]} (d/datoms db :aevt :citizen/id)]
                             {:db/id e, :citizen/wake-ms (+ midnight hour)}))))
        after (town/advance before 1)
        yesterday (:yesterday (town/household-economy after :alice))]
    (is (= -2000 (:wealth-tax yesterday) (:cash-flow yesterday)))
    (is (= 0 (:production-income yesterday)))
    (is (= 18000 (:alice (town/household-balances after))))))

(deftest production-across-midnight-is-split-at-the-day-boundary
  (let [midnight (* 18 hour)
        db (town/initial-town)
        ready (d/db-with
                db
                (cons {:town/id :town, :town/time-ms (- midnight 2000)}
                      (for [{:keys [e v]} (d/datoms db :aevt :citizen/id)]
                        (if (= v :edith)
                          {:db/id e,
                           :citizen/action {:kind :craft,
                                            :good :clothing-block,
                                            :complete-ms (+ midnight 4000)}}
                          {:db/id e, :citizen/wake-ms (+ midnight hour)}))))
        after (town/advance ready 5000)]
    (is (= after (nth (iterate #(town/advance % 1000) ready) 5)))
    (is (= (/ 2000 hour)
           (get-in (town/household-economy after :edith)
                   [:yesterday :production])))
    (is (= (/ 3000 hour)
           (get-in (town/household-economy
                     (report/finish-day after (town/time-ms after))
                     :edith)
                   [:yesterday :production])))))
