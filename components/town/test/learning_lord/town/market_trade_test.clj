(ns learning-lord.town.market-trade-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.household :as homes]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.trade :as trade]))

(def square [576.0 550.0])
(def market-time (* 2 3600000))

(defn- town
  [seller-memory seller-action]
  (d/db-with (d/empty-db {:town/id {:db/unique :db.unique/identity},
                          :citizen/id {:db/unique :db.unique/identity},
                          :household/id {:db/unique :db.unique/identity},
                          :place/id {:db/unique :db.unique/identity}})
             [{:place/id :market-square,
               :place/kind :market-square,
               :place/position square}
              {:place/id :seller-chest,
               :place/kind :chest,
               :fixture/home :seller-home,
               :chest/inventory {:flax 100}}
              {:household/id :buyer, :household/coins 1000}
              {:household/id :seller, :household/coins 1000}
              {:citizen/id :buyer,
               :citizen/household :buyer,
               :citizen/position square,
               :citizen/knowledge {:flax {:state :known}},
               :citizen/market {:day 1},
               :citizen/trade-memory seller-memory}
              (cond-> {:citizen/id :seller,
                       :citizen/household :seller,
                       :citizen/home :seller-home,
                       :citizen/profession :farmer,
                       :citizen/position square,
                       :citizen/knowledge {:flax {:state :known}},
                       :citizen/market {:day 1, :representative? true}}
                seller-action (assoc :citizen/action seller-action))]))

(deftest market-decision-selects-a-free-known-representative
  (let [db (town {} nil)
        action (trade/market-decision db
                                      (d/entity db [:citizen/id :buyer])
                                      market-time
                                      :flax
                                      10)]
    (is (= {:kind :trade,
            :market? true,
            :seller :seller,
            :position square,
            :good :flax,
            :wanted 10,
            :activity :shopping,
            :started-ms market-time}
           action))))

(deftest market-decision-respects-blocks
  (let [buyer-memory {:asked-on {[:seller :flax] 1}}
        blocked (town buyer-memory nil)]
    (is (nil? (trade/market-decision blocked
                                     (d/entity blocked [:citizen/id :buyer])
                                     market-time
                                     :flax
                                     10)))))

(deftest market-negotiation-cancels-when-attendance-ends
  (let [db (town {} nil)
        buyer (d/entity db [:citizen/id :buyer])
        action {:kind :trade,
                :market? true,
                :seller :seller,
                :good :flax,
                :quantity 10,
                :turns [{:side :seller, :coins 10}],
                :next-turn (* 4 3600000)}
        [closed] (trade/step db
                             buyer
                             action
                             market-time
                             (* 4 3600000)
                             (constantly 10))]
    (is (= :cancelled (:outcome (first (trade/ledger closed)))))
    (is (true? (:market? (first (trade/ledger closed)))))))

(deftest market-settlement-delivers-from-chest-to-pack
  (let [db (town {} nil)
        db (d/db-with
             db
             [{:town/id :town, :town/treasury 0}
              [:db/add [:citizen/id :buyer] :citizen/inventory {:thread 1}]
              [:db/add [:citizen/id :buyer] :citizen/costs {:thread 2}]
              [:db/add [:citizen/id :seller] :citizen/inventory {:thread 1}]
              [:db/add [:place/id :seller-chest] :chest/costs {:flax 3}]])
        buyer (d/entity db [:citizen/id :buyer])
        seller (d/entity db [:citizen/id :seller])
        action {:kind :trade,
                :market? true,
                :seller :seller,
                :good :flax,
                :quantity 10,
                :chest :seller-chest,
                :turns [{:side :seller, :coins 10}]}
        settled (:db-after ((deref #'trade/settle-trade)
                             db
                             buyer
                             seller
                             action
                             market-time
                             :accepted))]
    (is (= 10
           (get (:citizen/inventory (d/entity settled [:citizen/id :buyer]))
                :flax)))
    (is (= 1
           (get (:citizen/inventory (d/entity settled [:citizen/id :seller]))
                :thread)))
    (is (= 90
           (get (:chest/inventory (d/entity settled [:place/id :seller-chest]))
                :flax)))
    (is (true? (:market? (first (trade/ledger settled)))))))

(deftest no-overlapping-negotiations
  (doseq [role [:buyer :seller]]
    (let [db (d/db-with (town {} nil)
                        [{:citizen/id :other,
                          :citizen/action {:kind :trade,
                                           :seller role,
                                           :next-turn (+ market-time 10000)}}])]
      (is (nil? (trade/market-decision db
                                       (d/entity db [:citizen/id :buyer])
                                       market-time
                                       :flax
                                       10))))))

(deftest settlement-checks-live-stock-capacity-cash-and-presence
  (let [db (-> (town {} nil)
               (tax/set-policy :domain :revenue {:rate 20})
               (d/db-with [{:place/id :seller-chest, :chest/costs {:flax 30}}]))
        action {:kind :trade,
                :market? true,
                :seller :seller,
                :good :flax,
                :quantity 100,
                :chest :seller-chest,
                :turns [{:side :seller, :coins 50}]}
        settle (fn [db]
                 (:db-after (#'trade/settle-trade
                             db
                             (d/entity db [:citizen/id :buyer])
                             (d/entity db [:citizen/id :seller])
                             action
                             market-time
                             :accepted)))
        coins (fn [db id] (:household/coins (d/entity db [:household/id id])))
        sold (settle db)]
    (is (= 950 (coins sold :buyer)))
    (is (= 1040 (coins sold :seller)))
    (is (= 10 (:town/treasury (d/entity sold [:town/id :town]))))
    (is (= {:flax 50} (:citizen/costs (d/entity sold [:citizen/id :buyer]))))
    (is (= {} (:chest/costs (d/entity sold [:place/id :seller-chest]))))
    (is (nil? (:chest/reserved-grams (d/entity sold
                                               [:place/id :seller-chest]))))
    (let [away (d/db-with db
                          [{:household/id :seller, :household/home :seller-home}
                           {:citizen/id :seller,
                            :citizen/home-memory
                              {:purse {:household/id :seller},
                               :stores [{:place/id :seller-chest,
                                         :chest/inventory {:flax 100, :cloth 4},
                                         :chest/costs {:flax 30, :cloth 15}}]}}
                           {:place/id :seller-chest,
                            :chest/inventory {:cloth 7},
                            :chest/costs {:cloth 99},
                            :chest/reserved-grams 250}])
          result (settle away)
          store (first (homes/known-stores result
                                           (d/entity result
                                                     [:citizen/id :seller])))]
      (is (= :unavailable-at-settlement
             (:outcome (peek (trade/ledger result)))))
      (is (= {:cloth 4} (:chest/inventory store)))
      (is (= {:cloth 15} (:chest/costs store)))
      (is (nil? (:chest/reserved-grams store))))
    (doseq [start [sold
                   (d/db-with db
                              [{:place/id :seller-chest,
                                :chest/costs {:flax 80}}])
                   (d/db-with db
                              [{:place/id :seller-chest,
                                :chest/inventory {:flax 99}}])
                   (d/db-with db
                              [{:citizen/id :buyer,
                                :citizen/inventory {:roots 25000}}])
                   (d/db-with db [{:household/id :buyer, :household/coins 49}])
                   (d/db-with db
                              [{:citizen/id :seller,
                                :citizen/position [0.0 0.0]}])]]
      (let [result (settle start)]
        (is (= :unavailable-at-settlement
               (:outcome (peek (trade/ledger result)))))
        (is (= (coins result :buyer) (coins start :buyer)))
        (is (= (coins result :seller) (coins start :seller)))))))

(deftest the-representative-can-sell-a-housemates-output
  (let [db (d/db-with (town {:people {:seller {:goods #{:cloth}}}} nil)
                      [{:citizen/id :seller, :citizen/knowledge {}}
                       {:citizen/id :grower,
                        :citizen/household :seller,
                        :citizen/profession :farmer}])
        buyer (d/entity db [:citizen/id :buyer])
        action (trade/market-decision db buyer market-time :flax 10)
        [after]
          (trade/step db buyer action market-time market-time (constantly 10))]
    (is (= :seller (:seller action)))
    (is (= 10
           (get-in (d/entity after [:citizen/id :buyer])
                   [:citizen/action :quantity])))))

(deftest selling-out-at-the-stall-with-more-to-sell-in-person
  (let [db (d/db-with (town {} nil)
                      [{:place/id :seller-chest, :chest/costs {}}
                       {:citizen/id :seller, :citizen/inventory {:flax 10}}])
        action {:kind :trade,
                :market? true,
                :seller :seller,
                :good :flax,
                :quantity 100,
                :chest :seller-chest,
                :turns [{:side :seller, :coins 100}]}
        sold (#'trade/close-trade
              db
              (d/entity db [:citizen/id :buyer])
              (d/entity db [:citizen/id :seller])
              action
              market-time
              :accepted
              nil)
        entry (first (trade/ledger sold))]
    (is (:sold-out? entry))
    (is (= (* 4 3600000) (:restock-ms entry)))))
