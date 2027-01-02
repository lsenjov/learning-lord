(ns learning-lord.town.secondhand-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.conversation :as chat]
            [learning-lord.town.interface :as town]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.trade-experience :as experience]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(defn- residents
  []
  (d/db-with (town/initial-town :exploration)
             (for [id [:alice :hugh :edith :robert :joan :will]]
               {:citizen/id id,
                :citizen/household id,
                :citizen/profession (if (#{:joan :will} id) :farmer :weaver),
                :citizen/position (case id
                                    :joan [101 100]
                                    :will [112 100]
                                    [0 0])})))

(defn- trade-at
  [db buyer seller time outcome]
  (d/db-with db
             (experience/transaction
               (citizen db buyer)
               (citizen db seller)
               {:wanted 1000, :maximum 150, :minimum 70}
               (cond-> {:buyer buyer,
                        :seller seller,
                        :time-ms time,
                        :good :flax,
                        :quantity 1000,
                        :outcome outcome}
                 (= outcome :accepted) (assoc :coins 120)
                 (= outcome :rejected)
                   (assoc :turns
                     [{:side :seller, :coins 180, :time-ms time}])))))

(defn- tell
  [db from to time]
  (let [members (mapv #(:db/id (citizen db %)) [from to])
        started (chat/breakfast db members time)
        advance
          #(chat/advance %1 (chat/active %1) (+ time %2) (constantly false))]
    (-> started
        (advance 10000)
        (advance 20000))))

(defn- reports
  [db id]
  (filter #(= :report (:memory/type %)) (:memory/_citizen (citizen db id))))

(defn- shop
  [db time]
  (let [db (d/db-with db [{:citizen/id :edith, :citizen/position [100 100]}])]
    (trade/decision db (citizen db :edith) time :flax 1000)))

(defn- relay
  []
  (-> (residents)
      (trade-at :alice :will 100 :accepted)
      (tell :alice :hugh 101)
      (tell :hugh :edith 30101)))

(deftest a-chain-preserves-the-original-trade-and-each-informant
  (let [db (tell (relay) :edith :robert 60101)
        accounts (mapv #(first (reports db %)) [:hugh :edith :robert])
        interaction (first (d/datoms db :aevt :trade/entry))
        last-chat
          (town/conversation db (:db/id (:memory/conversation (last accounts))))
        text (:text (first (:turns last-chat)))
        known (mapv #(citizen db %) [:will :alice :hugh :edith :robert])]
    (is (= [:alice :hugh :edith] (mapv :memory/informant accounts)))
    (is (= [10101 40101 70101] (mapv :memory/learned-ms accounts)))
    (is (every? #(= :alice (:memory/originator %)) accounts))
    (is (every? #(= 100 (:memory/occurred-ms %)) accounts))
    (is (every? #(= (:e interaction) (:db/id (:memory/interaction %)))
                accounts))
    (is (apply = (map :memory/fact accounts)))
    (is (not-any? #(contains? (:memory/fact %) :maximum) accounts))
    (is (= :edith (:speaker (first (:turns last-chat)))))
    (is (every? #(.contains text %)
                [(town/citizen-name db :hugh) (town/citizen-name db :alice)
                 (town/citizen-name db :will) "1,000 flax" "120 coins"]))
    (is (nil? (speech/topic known 100000)))
    (is (empty?
          (speech/reports known (:memory/fact (first accounts)) 123 100000)))
    (is (= [0 0 1 1 1] (mapv #(count (reports db (:citizen/id %))) known)))
    (let [erased (d/db-with db
                            (mapv (fn [m] [:db/retractEntity (:db/id m)])
                              accounts))]
      (is (= last-chat (town/conversation erased (:id last-chat)))))))

(deftest
  secondhand-information-guides-a-visit-without-changing-prices-or-granting-sight
  (let [db (relay)
        before (shop (residents) 55000)
        after (shop db 55000)
        distant (d/db-with db
                           [{:citizen/id :will, :citizen/position [300 200]}])
        remembered (d/db-with distant
                              [{:citizen/id :edith,
                                :citizen/trade-memory
                                  {:people {:will {:profession :farmer,
                                                   :position [290 180]}}}}])]
    (is (= :joan (:seller before)))
    (is (= :will (:seller after)))
    (is (nil? (:quote after)))
    (is (= (trade/expected-price (citizen (residents) :edith) :buy :flax)
           (trade/expected-price (citizen db :edith) :buy :flax)))
    (is (nil? (trade/latest-asking-price (citizen db :edith) :flax)))
    (is (= :joan (:seller (shop distant 55000))))
    (is (= [290 180] (:position (shop remembered 55000))))
    (is (= :joan (:seller (shop db (+ 101 (* 7 86400000))))))
    (is (= :joan (:seller (shop db 40100))))
    (doseq [change [{:citizen/id :will, :citizen/household :edith}
                    {:citizen/id :edith,
                     :citizen/trade-memory {:asked-on {[:will :flax] 1}}}
                    {:citizen/id :edith,
                     :citizen/trade-memory {:missed #{[:will :flax]}}}]]
      (is (= :joan (:seller (shop (d/db-with db [change]) 55000)))))))

(deftest fresher-evidence-wins-even-when-an-old-story-arrives-later
  (let [db (-> (residents)
               (trade-at :alice :will 100 :accepted)
               (trade-at :robert :will 200 :out-of-stock)
               (tell :robert :edith 301)
               (tell :alice :edith 30301))
        own (-> (residents)
                (trade-at :alice :will 100 :accepted)
                (trade-at :edith :will 200 :out-of-stock)
                (tell :alice :edith 301))]
    (is (= 2 (count (reports db :edith))))
    (is (= {:will :out-of-stock}
           (experience/supplier-reports (citizen db :edith) 60000 :flax)))
    (is (= :joan (:seller (shop db 60000))))
    (is (empty? (experience/supplier-reports (citizen own :edith) 60000 :flax)))
    (is (= :joan (:seller (shop own 60000))))))

(deftest supplier-knowledge-depends-on-what-was-actually-reported
  (doseq [[outcome seller preferred]
            [[:accepted :will :will] [:out-of-stock :joan :will]
             [:lost-contact :will :joan] [:rejected :will :will]]]
    (let [db (-> (residents)
                 (trade-at :alice seller 100 outcome)
                 (d/db-with [{:citizen/id seller, :citizen/position [0 0]}])
                 (tell seller :edith 101)
                 (d/db-with [{:citizen/id seller,
                              :citizen/position
                                (if (= seller :will) [112 100] [101 100])}]))]
      (is (= preferred (:seller (shop db 22000))))
      (is (= :joan (:seller (shop db (+ 101 (* 7 86400000)))))))))

(deftest simultaneous-trades-are-independent-of-the-order-reports-arrive
  (let [base (-> (residents)
                 (trade-at :alice :will 100 :accepted)
                 (trade-at :robert :will 100 :out-of-stock))
        latest #(experience/supplier-reports (citizen % :edith) 60000 :flax)]
    (doseq [[first-source second-source] [[:alice :robert] [:robert :alice]]]
      (is (= {:will :out-of-stock}
             (latest (-> base
                         (tell first-source :edith 101)
                         (tell second-source :edith 30101))))))
    (is (empty? (latest (-> (residents)
                            (trade-at :edith :will 100 :out-of-stock)
                            (trade-at :alice :will 100 :accepted)
                            (tell :alice :edith 101)))))))

(deftest unanswered-inquiries-do-not-overwrite-a-supplier-report
  (doseq [outcome [:lost-contact :cancelled]]
    (let [db (-> (relay)
                 (trade-at :edith :will 55000 outcome))]
      (is (= {:will :deal}
             (experience/supplier-reports (citizen db :edith) 60000 :flax))))))
