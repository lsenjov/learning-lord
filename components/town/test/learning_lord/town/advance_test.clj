(ns learning-lord.town.advance-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.tax :as tax]))

(def terms
  {:buyer :edith,
   :seller :alice,
   :good :cloth,
   :quantity 12,
   :coins 181,
   :deadline-ms 86400000,
   :chest :alice-chest})

(defn- household-coins
  [db id]
  (:household/coins (d/entity db [:household/id id])))

(defn- order [db] (first (advance/orders db)))

(deftest acceptance-reserves-funds-and-rejects-invalid-orders
  (let [db (sim/initial-town)
        accepted (advance/accept db terms 0)
        accepted-order (order accepted)
        buyer-household (:citizen/household (d/entity db [:citizen/id :edith]))
        seller-household (:citizen/household (d/entity db
                                                       [:citizen/id :alice]))]
    (is (= 1 (count (advance/orders accepted))))
    (is (= [0 :active] ((juxt :fulfilled :status) accepted-order)))
    (is (= (- (household-coins db buyer-household) 181)
           (household-coins accepted buyer-household)))
    (is (= (household-coins db seller-household)
           (household-coins accepted seller-household)))
    (is (identical? db (advance/accept db (assoc terms :coins 999999999) 0)))
    (is (identical? db (advance/accept db (assoc terms :seller :edith) 0)))))

(deftest partial-settlement-uses-cumulative-floor-shares
  (let [db (tax/set-policy (sim/initial-town) :domain :revenue {:rate 25})
        accepted (advance/accept db terms 0)
        id (:id (order accepted))
        half (advance/settle accepted id 5 100)
        settled (advance/settle half id 3 200)
        settled-order (order settled)
        buyer-household (:citizen/household (d/entity db [:citizen/id :edith]))
        seller-household (:citizen/household (d/entity db
                                                       [:citizen/id :alice]))]
    (is (= 181 (:paid (order (advance/settle settled id 4 300)))))
    (is (= [8 120 :active] ((juxt :fulfilled :paid :status) settled-order)))
    (is (= (- (household-coins db buyer-household) 181)
           (household-coins settled buyer-household)))
    (is (= (+ (household-coins db seller-household) 90)
           (household-coins settled seller-household)))
    (is (= 30 (:town/treasury (d/entity settled [:town/id :town]))))
    (is (= 12
           (advance/expected settled
                             (d/entity settled [:citizen/id :edith])
                             :cloth)))))

(deftest expiry-refunds-the-unpaid-balance-but-keeps-buyer-memory
  (let [db (sim/initial-town)
        accepted (advance/accept db terms 0)
        id (:id (order accepted))
        partial (advance/settle accepted id 5 100)
        expired (advance/expire partial 86400000)
        expired-order (order expired)
        buyer-household (:citizen/household (d/entity db [:citizen/id :edith]))]
    (is (= (advance/pending accepted (d/entity accepted [:citizen/id :edith]))
           (advance/pending expired (d/entity expired [:citizen/id :edith]))))
    (is (= [:expired 5 75] ((juxt :status :fulfilled :paid) expired-order)))
    (is (= (- (household-coins db buyer-household) 75)
           (household-coins expired buyer-household)))
    (is (= 12
           (advance/expected expired
                             (d/entity expired [:citizen/id :edith])
                             :cloth)))
    (is (identical? expired (advance/expire expired 86400000)))))

(deftest buyers-do-not-know-an-agreement-they-did-not-accept
  (let [db (sim/initial-town)
        accepted (advance/accept db terms 0)]
    (is (zero? (advance/expected db (d/entity db [:citizen/id :edith]) :cloth)))
    (is (zero? (advance/expected accepted
                                 (d/entity accepted [:citizen/id :alice])
                                 :cloth)))))

(deftest full-settlement-closes-the-agreement
  (let [db (tax/set-policy (sim/initial-town) :domain :revenue {:rate 25})
        accepted (advance/accept db terms 0)
        id (:id (order accepted))
        settled (advance/settle accepted id 99 100)
        settled-order (order settled)
        buyer-household (:citizen/household (d/entity db [:citizen/id :edith]))
        seller-household (:citizen/household (d/entity db
                                                       [:citizen/id :alice]))]
    (is (= [:fulfilled 12 181] ((juxt :status :fulfilled :paid) settled-order)))
    (is (= (- (household-coins db buyer-household) 181)
           (household-coins settled buyer-household)))
    (is (= (+ (household-coins db seller-household) 136)
           (household-coins settled seller-household)))
    (is (= 45 (:town/treasury (d/entity settled [:town/id :town]))))
    (is (= settled (advance/expire settled 86400000)))))
