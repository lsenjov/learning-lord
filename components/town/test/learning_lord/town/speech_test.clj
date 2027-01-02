(ns learning-lord.town.speech-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.memory :as memory]))

(def ^:private now (* 20 86400000))

(defn- fixture
  []
  (d/db-with (d/empty-db (assoc memory/schema
                           :citizen/id {:db/unique :db.unique/identity}))
             [{:db/id 1, :citizen/id :farmer, :citizen/profession :farmer}
              {:db/id 2, :citizen/id :weaver, :citizen/profession :weaver}
              {:citizen/id :tailor, :citizen/profession :tailor}
              {:db/id "trade", :trade/tag true}
              {:db/id "experience",
               :memory/type :trade,
               :memory/trade-at [1 (- now 86400000)],
               :memory/citizen [:citizen/id :farmer],
               :memory/interaction "trade",
               :memory/originator :farmer,
               :memory/partner :joan,
               :memory/role :seller,
               :memory/good :flax,
               :memory/outcome :accepted,
               :memory/purchased 100,
               :memory/negotiated 100,
               :memory/coins 40,
               :memory/occurred-ms (- now 86400000)}]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))
(defn- interaction-id
  [db]
  (:db/id (:memory/interaction (first (:memory/_citizen (citizen db
                                                                 :farmer))))))

(deftest topic-selects-recent-unknown-firsthand-trades
  (let [db (fixture)
        citizens (mapv #(citizen db %) [:farmer :weaver :tailor])
        fact (speech/topic citizens now)]
    (is (= :farmer (:speaker fact)))
    (is (= (interaction-id db) (:interaction fact)))
    (is (= :flax (:good fact)))
    (is (true? (:relevant? fact)))
    (is (not (contains? fact :ledger)))))

(deftest utterance-and-reporting-use-stored-facts
  (let [db (fixture)
        citizens (mapv #(citizen db %) [:farmer :weaver :tailor])
        fact (speech/utterance (speech/topic citizens now) now)
        report (speech/reports (subvec citizens 1) fact 99 now)]
    (is (re-find #"100 flax" (speech/spoken nil fact now)))
    (is (re-find #"on Day 20" (speech/learned nil fact)))
    (is (= #{:farmer} (set (map :memory/informant report))))
    (is (= (set (map :db/id (subvec citizens 1)))
           (set (map :memory/citizen report))))
    (is (= #{(interaction-id db)} (set (map :memory/interaction report))))
    (is (every? #(= 99 (:memory/conversation %)) report))
    (is (every? #(not (contains? % :memory/role)) report))
    (is (every? #(not (contains? (:memory/fact %) :relevant?)) report))))

(deftest acknowledgement-is-not-reportable
  (let [fact (speech/utterance (speech/acknowledgement :weaver) now)]
    (is (= :weaver (:speaker fact)))
    (is (string? (speech/spoken nil fact now)))
    (is (empty? (speech/reports [] fact 99 now)))))

(deftest topic-skips-stale-and-known-interactions
  (let [base (fixture)
        db (d/db-with base
                      [{:db/id "report",
                        :memory/type :report,
                        :memory/trade-at [2 (- now 86400000)],
                        :memory/citizen [:citizen/id :weaver],
                        :memory/interaction (interaction-id base)}])
        citizens (mapv #(citizen db %) [:farmer :weaver])]
    (is (nil? (speech/topic citizens now)))
    (is (nil? (speech/topic [(citizen db :farmer) (citizen db :tailor)]
                            (+ now (* 8 86400000)))))))

(deftest sharing-a-quote-does-not-reveal-private-limits
  (let [base (fixture)
        experience (first (:memory/_citizen (citizen base :farmer)))
        db (d/db-with base
                      [{:db/id (:db/id experience),
                        :memory/outcome :rejected,
                        :memory/occurred-ms (- now 21600000),
                        :memory/trade-at [1 (- now 21600000)],
                        :memory/minimum 30,
                        :memory/last-ask {:coins 45,
                                          :time-ms (- now 21600001)}}])
        participants (mapv #(citizen db %) [:farmer :weaver])
        topic (speech/topic participants now)
        report (first (speech/reports participants topic 99 now))]
    (is (= :quote (:kind topic)))
    (is (re-find #"on Day 20. The trade fell through on Day 21"
                 (speech/learned nil topic)))
    (is (= 45 (:coins (:memory/fact report))))
    (is (nil? (:memory/last-ask report)))
    (is (nil? (:minimum (:memory/fact report))))
    (doseq [variant (range 3)]
      (let [text (speech/spoken nil (assoc topic :variant variant) now)]
        (is (re-find #"45 coins" text))
        (is (re-find #"Joan" text))
        (is (re-find #"yesterday" text))))))

(deftest old-accounts-can-be-shared-after-a-schema-upgrade
  (let [db (fixture)
        eid (:db/id (first (:memory/_citizen (citizen db :farmer))))
        old (d/with-schema
              (d/db-with db [[:db/retract eid :memory/trade-at]])
              (dissoc (d/schema db) :memory/trade-at :memory/conversation))
        upgraded (memory/with-schema old)]
    (is (= (interaction-id db)
           (:interaction (speech/topic (mapv #(citizen upgraded %)
                                         [:farmer :weaver])
                                       now))))))

(deftest relayed-economic-turns-name-the-source-and-actual-traders
  (let [base {:speaker :edith,
              :originator :alice,
              :informant :hugh,
              :partner :will,
              :role :buyer,
              :good :planks,
              :quantity 12,
              :coins 30,
              :occurred-ms (- now 86400000),
              :kind :deal}]
    (doseq [variant (range 3)]
      (let [turn (assoc base :variant variant)
            spoken (speech/spoken nil turn now)
            learned (speech/learned nil turn)]
        (is (re-find #"Hugh|heard from Hugh" spoken))
        (is (re-find #"Alice bought 12 planks from Will for 30 coins yesterday"
                     spoken))
        (is
          (re-find
            #"Alice bought 12 planks from Will for 30 coins on Day 20. Edith heard it from Hugh"
            learned))
        (is (not (re-find #"Alice told me" spoken)))))))

(deftest relayed-quote-keeps-quote-date-and-failed-outcome
  (let [turn {:kind :quote,
              :variant 0,
              :speaker :edith,
              :originator :alice,
              :informant :hugh,
              :partner :will,
              :role :buyer,
              :good :planks,
              :quantity 12,
              :coins 30,
              :occurred-ms (- now 86400000),
              :quoted-ms (- now (* 2 86400000))}]
    (is
      (re-find
        #"Hugh told me that Will quoted Alice 30 coins for 12 planks on day 19, but the trade fell through"
        (speech/spoken nil turn now)))
    (is
      (re-find
        #"Will quoted Alice 30 coins for 12 planks on Day 19. The trade fell through on Day 20"
        (speech/learned nil turn)))))

(deftest relayed-stock-and-failed-trade-summaries-preserve-outcomes
  (doseq [[kind expected] [[:out-of-stock "Will had no planks to sell Alice"]
                           [:failed "Alice couldn't buy planks from Will"]]]
    (let [turn {:kind kind,
                :variant 1,
                :speaker :edith,
                :originator :alice,
                :informant :hugh,
                :partner :will,
                :role :buyer,
                :good :planks,
                :occurred-ms (- now 86400000)}]
      (is (re-find #"I heard from Hugh that" (speech/spoken nil turn now)))
      (is (re-find (re-pattern expected) (speech/spoken nil turn now)))
      (is (re-find (re-pattern expected) (speech/learned nil turn)))
      (is (re-find #"Edith heard it from Hugh" (speech/learned nil turn))))))

(deftest directly-attributed-speech-uses-the-original-participants-role
  (let [base {:kind :deal,
              :good :flax,
              :quantity 1000,
              :coins 120,
              :variant 0,
              :originator :alice,
              :speaker :hugh,
              :informant :alice,
              :partner :will,
              :occurred-ms now}]
    (is
      (=
        "Alice bought 1,000 flax from Will for 120 coins on Day 21. Hugh heard it from Alice."
        (speech/learned nil (assoc base :role :buyer))))
    (is
      (=
        "Alice told me that they bought 1,000 flax from Will for 120 coins today."
        (speech/spoken nil (assoc base :role :buyer) now)))
    (is
      (=
        "Alice told me that Will bought 1,000 flax from them for 120 coins today."
        (speech/spoken nil (assoc base :role :seller) now)))))
