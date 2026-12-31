(ns learning-lord.town.market-trade-test
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.caravan :as caravan]
            [learning-lord.town.conversation :as conversation]
            [learning-lord.town.household :as homes]
            [learning-lord.town.market :as market]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.trade-experience :as experience]))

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
        db (caravan/set-permissions db :flax false false)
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

(deftest successive-visits-hold-their-limits-and-leave-local-trade-intact
  (let [initial (d/db-with
                  (town {:expected {:buy {:charcoal {:coins 1, :quantity 1}}}}
                        nil)
                  [{:town/id :town, :town/treasury 0}
                   {:place/id :seller-chest,
                    :chest/inventory {:onions 3000, :potatoes 40000, :flax 100},
                    :chest/costs {:flax 1, :onions 1}}])
        visit
          (fn [db day]
            (let [time (+ market-time (* (dec day) calendar/day-ms))
                  db (-> db
                         (d/db-with [{:citizen/id :buyer,
                                      :citizen/market {:day day}}
                                     {:citizen/id :seller,
                                      :citizen/market {:day day,
                                                       :representative? true}}])
                         (caravan/sync-visit time))
                  buyer (d/entity db [:citizen/id :buyer])
                  seller (d/entity db [:citizen/id :seller])
                  settle (fn [buyer seller action coins]
                           (:db-after (#'trade/settle-trade
                                       db
                                       buyer
                                       seller
                                       (assoc action
                                         :market? true
                                         :turns [{:side :seller, :coins coins}])
                                       time
                                       :accepted)))
                  import-order {:seller :caravan, :good :charcoal, :quantity 1}
                  export-order {:buyer :caravan,
                                :seller :seller,
                                :chest :seller-chest,
                                :good :onions,
                                :quantity 3000}]
              (doseq [rejected [(settle buyer nil import-order 14)
                                (settle nil seller export-order 36)]]
                (is (= :unavailable-at-settlement
                       (:outcome (peek (trade/ledger rejected)))))
                (is (= (caravan/active db) (caravan/active rejected))))
              (is (= 15
                     (:coins (trade/negotiation-turn (assoc import-order
                                                       :ask 1
                                                       :maximum 1
                                                       :bid 1
                                                       :buy-baseline 1
                                                       :turns [])
                                                     0))))
              (is (= 35
                     (:coins (trade/negotiation-turn (assoc export-order
                                                       :bid 500
                                                       :maximum 500
                                                       :turns [{:side :seller,
                                                                :coins 36}]
                                                       :ask 36
                                                       :minimum 36
                                                       :sell-baseline 36)
                                                     1))))
              (-> (settle buyer
                          seller
                          {:seller :seller,
                           :chest :seller-chest,
                           :good :flax,
                           :quantity 10}
                          10)
                  (caravan/sync-visit (+ time 7200000)))))
        db (reduce visit initial [1 4 7])]
    (is (= 30 (:flax (:citizen/inventory (d/entity db [:citizen/id :buyer])))))
    (is (= 3 (count (:town/caravan-visits (d/entity db [:town/id :town])))))))

(defn- visiting-town
  [cost]
  (-> (town {} nil)
      (d/db-with [{:town/id :town, :town/treasury 0}
                  {:place/id :seller-chest,
                   :chest/inventory {:onions 3000, :potatoes 40000},
                   :chest/costs {:onions cost}}
                  {:citizen/id :seller,
                   :citizen/trade-memory
                     {:expected {:sell {:onions {:coins 35,
                                                 :quantity 3000}}}}}])
      (caravan/sync-visit market-time)))

(defn- negotiate
  [db id ceiling]
  (loop [db db
         time market-time]
    (let [person (d/entity db [:citizen/id id])]
      (if-let [action (:citizen/action person)]
        (let [[after stop] (trade/caravan-step db
                                               person
                                               action
                                               time
                                               (:next-turn action time)
                                               (constantly ceiling))]
          (recur after stop))
        db))))

(deftest caravan-refuses-bad-prices-and-pays-local-revenue-tax
  (let [sell (fn [db]
               (negotiate (trade/request-export db
                                                (d/entity db
                                                          [:citizen/id :seller])
                                                market-time)
                          :seller
                          nil))
        refused (sell (visiting-town 36))
        sold (sell
               (tax/set-policy (visiting-town 1) :domain :revenue {:rate 25}))
        db (visiting-town 1)
        order (trade/market-decision db
                                     (d/entity db [:citizen/id :buyer])
                                     market-time
                                     :charcoal
                                     1)
        refused-import (negotiate (d/db-with db
                                             [{:citizen/id :buyer,
                                               :citizen/action order}])
                                  :buyer
                                  14)]
    (doseq [after [refused refused-import]]
      (is (= :rejected (:outcome (peek (trade/ledger after)))))
      (is (= (caravan/active db) (assoc (caravan/active after) :asked #{}))))
    (is (= 35 (:coins (peek (trade/ledger sold)))))
    (is (= 115 (:coins (caravan/active sold))))
    (is (= 1027 (:household/coins (d/entity sold [:household/id :seller]))))
    (is (= 8 (:town/treasury (d/entity sold [:town/id :town]))))))

(defn- order-charcoal
  [db quantity]
  (let [buyer (d/entity db [:citizen/id :buyer])
        order (trade/market-decision db buyer market-time :charcoal quantity)]
    (d/db-with db [{:db/id (:db/id buyer), :citizen/action order}])))

(defn- next-import-turn
  [db]
  (let [buyer (d/entity db [:citizen/id :buyer])
        action (:citizen/action buyer)]
    (first (trade/caravan-step db
                               buyer
                               action
                               market-time
                               (:next-turn action market-time)
                               (constantly 100)))))

(defn- trade-transcript
  [db citizen]
  (when-let [summary (first (conversation/conversations db citizen))]
    (conversation/conversation db (:id summary))))

(deftest import-duty-survives-reload-and-applies-to-the-next-purchase
  (let [db (tax/set-policy (visiting-town 1) :domain :import-tariff {:rate 10})
        buy #(negotiate (order-charcoal % 1) :buyer 100)
        first-sale (buy db)
        datoms (mapv (juxt :e :a :v :tx) (d/datoms first-sale :eavt))
        restored (d/init-db (map #(apply d/datom %)
                              (edn/read-string (pr-str datoms)))
                            (d/schema first-sale))
        second-sale (buy restored)
        buyer (d/entity second-sale [:citizen/id :buyer])]
    (let [first-record (trade-transcript first-sale :buyer)]
      (is (= first-record
             (conversation/conversation second-sale (:id first-record))))
      (is (= 2 (count (conversation/conversations second-sale :buyer)))))
    (is (= [[15 1] [15 2]]
           (mapv (juxt :coins :tariff) (trade/ledger second-sale))))
    (is (= 967
           (:household/coins (d/entity second-sale [:household/id :buyer]))))
    (is (= 33 (get-in buyer [:citizen/costs :charcoal])))
    (is (= 17 (trade/remembered-price buyer :buy :charcoal)))
    (is (= 3 (:town/treasury (d/entity second-sale [:town/id :town]))))))

(deftest trade-transcripts-follow-negotiation-turns
  (let [ordered (order-charcoal (visiting-town 1) 1)
        started (next-import-turn ordered)
        initial (trade-transcript started :buyer)
        progressed (next-import-turn started)
        transcript (trade-transcript progressed :buyer)
        completed (negotiate progressed :buyer 100)
        finished (trade-transcript completed :buyer)
        turns (:turns (peek (trade/ledger completed)))
        rejected (negotiate ordered :buyer 14)
        refusal (trade-transcript rejected :buyer)]
    (let [next-id #(get-in (d/with %
                                   [{:db/id "next",
                                     :conversation/start-ms market-time}])
                           [:tempids "next"])]
      (is (= (next-id ordered) (next-id progressed))))
    (is (nil? (trade-transcript ordered :buyer)))
    (is (= :ongoing (:status initial)))
    (is (= [:buyer] (mapv :speaker (:turns initial))))
    (is (= (:id initial) (:id transcript) (:id finished)))
    (is (= [:buyer :caravan] (mapv :speaker (:turns transcript))))
    (is (= :finished (:status finished)))
    (is (= (inc (count turns)) (count (:turns finished))))
    (doseq [[turn line] (map vector turns (rest (:turns finished)))]
      (is (= (:time-ms turn) (:time-ms line)))
      (is (= (if (= :buyer (:side turn)) :buyer :caravan) (:speaker line)))
      (when-not (= :accept (:action turn))
        (is (str/includes? (:text line)
                           (str (:coins turn)
                                " coins for 1 unit of charcoal")))))
    (is (= "Agreed." (:text (peek (:turns finished)))))
    (is (= :rejected (:outcome (peek (trade/ledger rejected)))))
    (is (= "No deal." (:text (peek (:turns refusal)))))))

(deftest unaffordable-enquiries-end-without-a-price
  (let [db (d/db-with (visiting-town 1)
                      [{:household/id :buyer, :household/coins 1}])
        done (negotiate (order-charcoal db 1) :buyer 100)]
    (is (= :unaffordable (:outcome (peek (trade/ledger done)))))
    (is (= [:buyer :caravan :buyer]
           (mapv :speaker (:turns (trade-transcript done :buyer)))))))

(deftest empty-stores-are-reported-only-when-the-seller-replies
  (let [db (d/db-with (visiting-town 1)
                      [{:place/id :seller-chest, :chest/inventory {:onions 0}}])
        asked (trade/request-export db
                                    (d/entity db [:citizen/id :seller])
                                    market-time)
        question (trade-transcript asked :seller)
        answered (negotiate asked :seller nil)
        answer (trade-transcript answered :seller)
        depart #(caravan/sync-visit % (+ market-time 7200000))
        interrupted (trade-transcript (depart asked) :seller)]
    (is (= (:id question) (:id answer)))
    (is (= [:caravan] (mapv :speaker (:turns question))))
    (is (= [:caravan :seller] (mapv :speaker (:turns answer))))
    (is (= ["Do you have any onions to sell?" "I have none to sell."]
           (mapv :text (:turns answer))))
    (is (< (:start-ms answer) (:time-ms (peek (:turns answer)))))
    (is (empty? (:turns (peek (trade/ledger answered)))))
    (is (= answer (trade-transcript (depart answered) :seller)))
    (is (= (:turns question) (:turns interrupted)))
    (is (= "The caravan left." (:end-reason interrupted)))))

(deftest caravan-bans-block-requests-without-marking-them-asked
  (let [db (-> (visiting-town 1)
               (caravan/set-permissions :charcoal false true)
               (caravan/set-permissions :onions true false))
        buyer (d/entity db [:citizen/id :buyer])
        seller (d/entity db [:citizen/id :seller])
        blocked-import (trade/market-decision db buyer market-time :charcoal 1)
        blocked-export (trade/request-export db seller market-time)
        allowed (-> db
                    (caravan/set-permissions :charcoal true true)
                    (caravan/set-permissions :onions true true))
        bought (negotiate (order-charcoal allowed 1) :buyer 100)
        sold (negotiate (trade/request-export allowed
                                              (d/entity allowed
                                                        [:citizen/id :seller])
                                              market-time)
                        :seller
                        nil)]
    (is (nil? blocked-import))
    (is (nil? blocked-export))
    (is (= #{} (:asked (caravan/active db))))
    (is (= :accepted (:outcome (peek (trade/ledger bought)))))
    (is (= :accepted (:outcome (peek (trade/ledger sold)))))))

(deftest banning-an-active-import-cancels-without-trade-effects
  (let [started (-> (visiting-town 1)
                    (tax/set-policy :domain :import-tariff {:rate 10})
                    (d/db-with [{:citizen/id :buyer,
                                 :citizen/market {:day 1,
                                                  :trip {:order
                                                           {:good :charcoal,
                                                            :seller :local}}}}])
                    (order-charcoal 1)
                    next-import-turn
                    next-import-turn)
        before (d/entity started [:citizen/id :buyer])
        action (:citizen/action before)
        banned (caravan/set-permissions started :charcoal false true)
        [after] (trade/caravan-step banned
                                    before
                                    action
                                    market-time
                                    (:next-turn action)
                                    (constantly 100))
        buyer (d/entity after [:citizen/id :buyer])]
    (is (seq (:turns action)))
    (is (= "The trade was prohibited."
           (:end-reason (trade-transcript banned :buyer))))
    (is (nil? (:citizen/action buyer)))
    (let [left (market/finish-trip after buyer market-time)]
      (is (= (:citizen/trade-memory before)
             (:citizen/trade-memory (d/entity left [:citizen/id :buyer])))))
    (is (empty? (trade/negotiating after)))
    (is (empty? (trade/ledger after)))
    (is (= 1000 (:household/coins (d/entity after [:household/id :buyer]))))
    (is (zero? (:town/treasury (d/entity after [:town/id :town]))))
    (is (= (:citizen/trade-memory before) (:citizen/trade-memory buyer)))
    (is (= (caravan/active started) (caravan/active after)))))

(deftest an-export-ban-leaves-other-and-completed-trades-alone
  (let [db (visiting-town 1)
        started (trade/request-export db
                                      (d/entity db [:citizen/id :seller])
                                      market-time)
        allowed (caravan/set-permissions started :charcoal false true)
        stopped (caravan/set-permissions allowed :onions true false)
        sold (negotiate allowed :seller nil)
        departed (-> sold
                     (caravan/set-permissions :onions true false)
                     (caravan/sync-visit (+ market-time 7200000)))]
    (is (= [:caravan :seller :caravan :seller]
           (mapv :speaker (:turns (trade-transcript departed :seller)))))
    (let [lines (:turns (trade-transcript sold :seller))]
      (is (str/includes? (:text (lines 1)) "39 coins for 3000 g of onions"))
      (is (str/includes? (:text (lines 2)) "35 coins for 3000 g of onions"))
      (is (= "Agreed." (:text (lines 3)))))
    (is (nil? (:citizen/action (d/entity stopped [:citizen/id :seller]))))
    (is (empty? (trade/ledger stopped)))
    (is (= 3000
           (get-in (d/entity stopped [:place/id :seller-chest])
                   [:chest/inventory :onions])))
    (is (= 3000
           (get-in (peek (:town/caravan-visits (d/entity departed
                                                         [:town/id :town])))
                   [:closing :cargo :onions])))))

(deftest tariff-is-locked-and-the-same-offer-cannot-settle-twice
  (let [db (-> (visiting-town 1)
               (tax/set-policy :domain :import-tariff {:rate 10})
               (order-charcoal 1)
               next-import-turn
               (tax/set-policy :domain :import-tariff {:rate 100})
               next-import-turn)
        buyer (d/entity db [:citizen/id :buyer])
        action (:citizen/action buyer)
        sold (negotiate db :buyer 100)
        replayed (first (trade/caravan-step sold
                                            buyer
                                            action
                                            market-time
                                            (:next-turn action)
                                            (constantly 100)))
        again (negotiate (order-charcoal sold 1) :buyer 100)]
    (is (= 1 (get-in action [:turns 0 :tariff])))
    (is (= [1 15] (mapv :tariff (trade/ledger again))))
    (is (identical? sold replayed))))

(deftest tariffs-respect-budgets-and-failed-deals-collect-nothing
  (let [db (tax/set-policy (visiting-town 1) :domain :import-tariff {:rate 10})
        funds #(d/db-with %1 [{:household/id :buyer, :household/coins %2}])
        sized (negotiate (order-charcoal (funds db 30) 2) :buyer 100)
        started (next-import-turn (order-charcoal db 1))
        buyer (d/entity started [:citizen/id :buyer])
        cancelled (trade/cancel-inquiry started
                                        buyer
                                        (:citizen/action buyer)
                                        market-time)
        failed (negotiate (funds started 15) :buyer 100)
        refusal (negotiate (order-charcoal db 1) :buyer 15)
        costly (-> (visiting-town 25)
                   (tax/set-policy :domain :export-tariff {:rate 10})
                   (tax/set-policy :domain :revenue {:rate 25}))
        unsold (negotiate (trade/request-export costly
                                                (d/entity costly
                                                          [:citizen/id :seller])
                                                market-time)
                          :seller
                          nil)]
    (is (= 1 (:quantity (peek (trade/ledger sized)))))
    (is (= :unavailable-at-settlement (:outcome (peek (trade/ledger failed)))))
    (is (= "They agreed, but the exchange fell through."
           (:end-reason (trade-transcript failed :buyer))))
    (is (= "The exchange was interrupted."
           (:end-reason (trade-transcript cancelled :buyer))))
    (is (= :rejected (:outcome (peek (trade/ledger refusal)))))
    (is (= :rejected (:outcome (peek (trade/ledger unsold)))))
    (doseq [after [cancelled failed refusal unsold]]
      (let [root (d/entity after [:town/id :town])]
        (is (zero? (:town/treasury root)))
        (is (empty? (:town/tax-carry root)))
        (is (= 150 (:coins (caravan/active after))))))))

(deftest lower-export-price-can-net-more-after-rounding
  (doseq [[cost rate carry duty] [[23 10 1/2 3] [26 1 13/20 0]]]
    (let [db (-> (visiting-town cost)
                 (tax/set-policy :domain :export-tariff {:rate rate})
                 (tax/set-policy :domain :revenue {:rate 25})
                 (d/db-with [{:citizen/id :seller,
                              :citizen/trade-memory
                                {:expected {:sell {:onions {:coins 34,
                                                            :quantity 3000}}}}}
                             {:town/id :town,
                              :town/tax-carry {:seller {:export-tariff carry,
                                                        :revenue 1/4}}}]))
          sold (negotiate (trade/request-export db
                                                (d/entity db
                                                          [:citizen/id :seller])
                                                market-time)
                          :seller
                          nil)
          entry (peek (trade/ledger sold))]
      (is (= [34 duty 8] ((juxt :coins :tariff :revenue-tax) entry)))
      (is (= (+ 1000 cost)
             (:household/coins (d/entity sold [:household/id :seller])))))))

(deftest refused-exports-below-cost-count-toward-clearance
  (let [db (-> (visiting-town 25)
               (tax/set-policy :domain :export-tariff {:rate 25})
               (tax/set-policy :domain :revenue {:rate 25}))
        refused (negotiate (trade/request-export
                             db
                             (d/entity db [:citizen/id :seller])
                             market-time)
                           :seller
                           nil)
        seller (d/entity refused [:citizen/id :seller])
        memory (first (:memory/_citizen seller))]
    (is (= :rejected (:memory/outcome memory)))
    (is (= 19 (get-in memory [:memory/last-bid :net])))
    (is (= 25 (:memory/minimum-net memory)))
    (is (= #{1} (second (#'experience/refusal-days [nil #{}] memory))))))

(deftest export-duty-and-revenue-tax-are-separate-ledger-receipts
  (let [db (-> (visiting-town 1)
               (tax/set-policy :domain :export-tariff {:rate 25})
               (tax/set-policy :domain :revenue {:rate 10}))
        sold (negotiate (trade/request-export db
                                              (d/entity db
                                                        [:citizen/id :seller])
                                              market-time)
                        :seller
                        nil)
        entry (peek (trade/ledger sold))]
    (is (= 35 (:coins entry)))
    (is (= 8 (:tariff entry)))
    (is (= 3 (:revenue-tax entry)))
    (is (= 1024 (:household/coins (d/entity sold [:household/id :seller]))))
    (is (= 11 (:town/treasury (d/entity sold [:town/id :town]))))))

(deftest caravan-never-overcommits
  (let [db (visiting-town 1)
        visit (caravan/active db)
        change #(d/db-with db [(caravan/update-visit db (merge visit %))])
        ask #(trade/request-export %
                                   (d/entity % [:citizen/id :seller])
                                   market-time)
        buy #(trade/market-decision %
                                    (d/entity % [:citizen/id :buyer])
                                    market-time
                                    :charcoal
                                    1)
        started (ask db)
        deal #(get-in (d/entity (ask %) [:citizen/id :seller])
                      [:citizen/action :quantity])]
    (is (nil? (buy started)))
    (is (nil? (ask (negotiate started :seller nil))))
    (is (nil? (ask (change {:coins 0}))))
    (is (nil? (ask (change {:cargo {:charcoal 6, :onions 12000}}))))
    (is (= 1000 (deal (change {:cargo {:charcoal 6, :onions 11000}}))))
    (is (= 1028 (deal (change {:coins 11}))))
    (is (= 0
           (deal (d/db-with db
                            [{:place/id :seller-chest,
                              :chest/inventory {:onions 3000}}]))))
    (let [empty-hold (change {:cargo {}})
          after (negotiate (d/db-with empty-hold
                                      [{:citizen/id :buyer,
                                        :citizen/action (buy empty-hold)}])
                           :buyer
                           100)]
      (is (= :out-of-stock (:outcome (peek (trade/ledger after))))))))
