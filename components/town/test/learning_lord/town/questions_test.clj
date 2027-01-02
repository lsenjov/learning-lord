(ns learning-lord.town.questions-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.conversation :as chat]
            [learning-lord.town.interface :as town]
            [learning-lord.town.learning :as learning]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.trade-experience :as experience]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(defn- residents
  []
  (d/db-with (town/initial-town :exploration)
             (for [id [:joan :will :alice :edith :hugh]]
               {:citizen/id id,
                :citizen/position [90.0 144.0],
                :citizen/household id,
                :citizen/profession :weaver,
                :citizen/activity :idle,
                :citizen/idle-until-ms 1800000,
                :citizen/hydration [900 0]})))

(defn- trade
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
                 (= :accepted outcome) (assoc :coins 120)
                 (= :rejected outcome)
                   (assoc :turns
                     [{:side :seller, :coins 180, :time-ms time}])))))

(defn- raise
  [db who type time]
  (d/db-with db
             (questions/raise (citizen db who)
                              type
                              :flax
                              time
                              {:purpose :production,
                               :kind :no-supplier,
                               :time-ms time,
                               :text "I need flax to spin thread."})))

(defn- detail
  [db who type]
  (let [q (some #(when (= type (:question/type %)) %)
                (questions/active (citizen db who)))]
    (when q (town/question db (:db/id q)))))

(defn- chat
  [db members time]
  (chat/breakfast db (mapv #(:db/id (citizen db %)) members) time))

(defn- progress
  [db time]
  (chat/progress-active db (chat/active db) time (constantly false)))

(defn- reports
  [db who]
  (filter #(= :report (:memory/type %)) (:memory/_citizen (citizen db who))))

(defn- exchange
  []
  (-> (residents)
      (trade :edith :will 0 :accepted)
      (raise :hugh :supplier 100)
      (chat [:hugh :edith] 100)))

(deftest a-price-follow-up-fills-in-one-account-over-four-complete-turns
  (let [started (exchange)
        asked (progress started 10100)
        heard (progress asked 20100)
        follow (progress heard 30100)
        done (progress follow 40100)
        supplier (detail done :hugh :supplier)
        price (detail done :hugh :price)
        attempt (first (:attempts supplier))
        record (town/conversation done (:conversation attempt))
        will (town/citizen-name done :will)
        edith (town/citizen-name done :edith)
        first-report (first (reports heard :hugh))
        report (first (reports done :hugh))]
    (is (zero? (:asked (detail started :hugh :supplier))))
    (is (nil? (:answer (first (:attempts (detail asked :hugh :supplier))))))
    (is (empty? (reports asked :hugh)))
    (is (= [:answered :open]
           (mapv #(:status (detail heard :hugh %)) [:supplier :price])))
    (is (= {:will :deal}
           (experience/supplier-reports (citizen heard :hugh) 20100 :flax)))
    (is (every? #(not (contains? (:memory/fact first-report) %))
                [:coins :quantity :answer-to :question-id :about]))
    (is (= 1 (:asked (detail follow :hugh :price))))
    (is (nil? (:memory/terms (first (reports follow :hugh)))))
    (is (= [:answered :answered] (mapv :status [supplier price])))
    (is (= "I need flax to spin thread." (:reason supplier)))
    (is (= [10100 :edith 20100 true]
           (mapv attempt [:asked-ms :recipient :answer-ms :useful?])))
    (is (= (:conversation attempt) (get-in price [:attempts 0 :conversation])))
    (is (= [10100 20100 30100 40100] (mapv :time-ms (:turns record))))
    (is (= ["Who sells flax?" (str "I bought some flax from " will " today.")
            "How much did that cost?" "120 coins for 1,000 flax."]
           (mapv :text (:turns record))))
    (is
      (=
        [(str edith " bought some flax from " will " on Day 1.")
         (str edith " bought 1,000 flax from " will " for 120 coins on Day 1.")]
        (get-in record [:learned :hugh])))
    (is (= 1 (count (reports done :hugh))))
    (is (= (:db/id first-report) (:db/id report)))
    (is (= 20100 (:memory/learned-ms report)))
    (is (nil? (:coins (speech/account report 30100))))
    (is (= 120 (:coins (speech/account report 40100))))
    (is (nil? (speech/topic (mapv #(citizen done %) [:hugh :edith]) 40100)))
    (is (= record
           (town/conversation (d/db-with done
                                         [[:db/retractEntity (:db/id report)]])
                              (:id record))))))

(deftest interrupted-follow-up-and-partial-relay-cannot-invent-a-price
  (let [asked (-> (exchange)
                  (progress 10100)
                  (progress 20100)
                  (progress 30100))
        interrupted
          (chat/progress-active
            (d/db-with asked [{:citizen/id :edith, :citizen/activity :farming}])
            (chat/active asked)
            30500
            (constantly false))
        relayed (-> interrupted
                    (raise :alice :availability 100)
                    (chat [:alice :hugh] 31000)
                    (progress 41000)
                    (progress 51000)
                    (progress 61000)
                    (progress 71000))
        report (first (reports relayed :alice))
        supplier (first (:attempts (detail relayed :alice :availability)))
        price (first (:attempts (detail relayed :alice :price)))]
    (is (nil? (:answer (first (:attempts (detail interrupted :hugh :price))))))
    (is (= :open (:status (detail interrupted :hugh :price))))
    (is (= :edith (:memory/originator report)))
    (is (= :hugh (:memory/informant report)))
    (is (.contains (:answer supplier) (town/citizen-name relayed :edith)))
    (is (.contains (:source supplier)
                   (str (town/citizen-name relayed :hugh)
                        " heard it from "
                        (town/citizen-name relayed :edith))))
    (is (false? (:useful? price)))
    (is (string? (:answer price)))
    (is (nil? (:coins (speech/account report 71000))))
    (is (= :open (:status (detail relayed :alice :price))))))

(deftest different-informants-can-supply-the-terms-without-a-second-report
  (let [heard (-> (exchange)
                  (progress 10100)
                  (progress 20100))
        will (citizen heard :will)
        event (speech/account (first (:memory/_citizen will)) 20100)
        update (speech/reports [(citizen heard :hugh)] event 999 25000)
        enriched (d/db-with heard update)
        report (first (reports enriched :hugh))
        relay (speech/topic [(citizen enriched :hugh) (citizen enriched :alice)]
                            26000)]
    (is (= 1 (count (reports enriched :hugh))))
    (is (= :edith (:memory/informant report)))
    (is (= :will
           (get-in report [:memory/terms :informant])
           (:informant relay)
           (:originator relay)))
    (is (= [:seller :edith 120] (mapv relay [:role :partner :coins])))
    (is (empty? (speech/reports [(citizen enriched :hugh)] event 1000 27000)))))

(deftest stock-warnings-known-reports-and-unanswered-questions-stay-open
  (doseq [db [(residents) (trade (residents) :edith :will 0 :out-of-stock)
              (trade (residents) :hugh :edith 0 :accepted)]]
    (let [after (-> db
                    (raise :hugh :supplier 100)
                    (chat [:hugh :edith] 100)
                    (progress 10100)
                    (progress 20100))
          q (detail after :hugh :supplier)
          attempt (first (:attempts q))]
      (is (= :open (:status q)))
      (is (false? (:useful? attempt)))
      (is (string? (:answer attempt)))
      (is (nil? (detail after :hugh :price)))
      (is (nil? (questions/topic (mapv #(citizen after %) [:edith :hugh])
                                 20101)))
      (is (= :question
             (:kind (questions/topic (mapv #(citizen after %) [:edith :hugh])
                                     (+ calendar/day-ms 20101))))))))

(deftest a-newer-stock-warning-outweighs-an-older-sale
  (let [db (-> (residents)
               (trade :edith :will 0 :accepted)
               (trade :edith :will 1 :out-of-stock)
               (raise :hugh :supplier 100)
               (chat [:hugh :edith] 100)
               (progress 10100)
               (progress 20100))]
    (is (= {:will :out-of-stock}
           (experience/supplier-reports (citizen db :hugh) 20100 :flax)))
    (is (= :open (:status (detail db :hugh :supplier))))))

(deftest
  asking-about-prices-can-reveal-a-quote-without-private-bargaining-limits
  (let [db (-> (residents)
               (trade :edith :will 0 :rejected)
               (raise :hugh :price 100)
               (chat [:hugh :edith :alice] 100)
               (progress 10100)
               (progress 20100))
        q (detail db :hugh :price)]
    (is (= :answered (:status q)))
    (is (re-find #"180 coins" (get-in q [:attempts 0 :answer])))
    (doseq [id [:hugh :alice]]
      (let [event (:memory/fact (first (reports db id)))]
        (is (= :quote (:kind event)))
        (is (not-any? #(contains? event %) [:maximum :minimum :answer-to]))))))

(deftest questions-alone-can-start-an-encounter
  (let [db (-> (town/initial-town :exploration)
               (d/db-with (for [id [:joan :will]]
                            {:citizen/id id,
                             :citizen/position [90.0 144.0],
                             :citizen/activity :idle,
                             :citizen/idle-until-ms 1800000,
                             :citizen/hydration [900 0],
                             :citizen/profession :weaver}))
               (raise :joan :availability 0))
        fast (town/advance db 80000)
        slow (nth (iterate town/tick db) 800)]
    (is (= (detail fast :joan :availability) (detail slow :joan :availability)))
    (is (= 1 (:asked (detail fast :joan :availability))))
    (is (false? (get-in (detail fast :joan :availability)
                        [:attempts 0 :useful?])))))

(defn- overnight
  [db time]
  (-> db
      (learning/start (citizen db :hugh) time (calendar/civil-time-ms time))
      town/finish-learning))

(deftest nighttime-reconsiders-repeated-failures-once-and-keeps-unmet-needs
  (let [db (-> (residents)
               (raise :hugh :supplier 0)
               (trade :hugh :joan 100 :out-of-stock)
               (trade :hugh :joan 200 :out-of-stock)
               (trade :hugh :joan 300 :out-of-stock)
               (trade :hugh :alice 320 :out-of-stock)
               (trade :edith :will 350 :accepted))
        once (overnight db 400)
        twice (overnight once 500)
        later (overnight twice (* 9 calendar/day-ms))
        q (detail twice :hugh :supplier)
        topic (questions/topic (mapv #(citizen twice %) [:hugh :edith]) 600)]
    (is (= 2 (:importance q)))
    (is (.contains (:reason q)
                   (str (town/citizen-name twice :joan) " 3 times")))
    (is (= (detail once :hugh :supplier) q (detail later :hugh :supplier)))
    (is (= :open (:status q)))
    (is (= (str "Who sells flax besides " (town/citizen-name twice :joan) "?")
           (speech/spoken twice topic 600)))
    (is (= :will (:partner (questions/answer twice topic 600))))
    (is (nil? (:excluding (questions/topic (mapv #(citizen later %)
                                             [:hugh :edith])
                                           (* 9 calendar/day-ms)))))
    (is (= 1
           (:importance
             (detail (overnight db (* 9 calendar/day-ms)) :hugh :supplier))))))

(deftest closed-questions-keep-their-history-when-a-new-problem-arises
  (let [db (-> (exchange)
               (progress 10100)
               (progress 20100)
               (progress 30100)
               (progress 40100))
        original (detail db :hugh :supplier)]
    (doseq [[change status] [[{:citizen/inventory {:flax 1600}} :resolved]
                             [{:citizen/profession :farmer} :obsolete]]]
      (let [closed (-> db
                       (d/db-with [(assoc change :citizen/id :hugh)])
                       (overnight 50000))
            again (raise closed :hugh :supplier 60000)
            historical (town/question again (:id original))]
        (is (empty? (questions/active (citizen closed :hugh))))
        (is (= status (:status historical)))
        (is (seq (:closed-reason historical)))
        (is (= (:attempts original) (:attempts historical)))
        (is (= [:open status status]
               (mapv :status (town/questions again :hugh))))))))

(deftest later-failures-do-not-erase-an-active-request-for-alternatives
  (let [db (-> (residents)
               (raise :hugh :supplier 0)
               (trade :hugh :joan 100 :out-of-stock)
               (trade :hugh :joan 200 :out-of-stock)
               (trade :hugh :joan 300 :out-of-stock)
               (overnight 400))
        next-day (d/db-with db
                            (questions/raise
                              (citizen db :hugh)
                              :supplier :flax
                              500 {:kind :shortage,
                                   :purpose :production,
                                   :seller :alice,
                                   :time-ms 500,
                                   :text "Alice had none available."}))]
    (doseq [snapshot [next-day (overnight next-day 600)]]
      (is (= :joan
             (:excluding (questions/topic (mapv #(citizen snapshot %)
                                            [:hugh :edith])
                                          700)))))))

(deftest availability-prefers-a-sale-to-an-unrelated-stock-warning-or-quote
  (doseq [outcome [:out-of-stock :rejected]]
    (let [db (-> (residents)
                 (trade :edith :will 100 :accepted)
                 (trade :edith :joan 200 outcome)
                 (raise :hugh :availability 300)
                 (chat [:hugh :edith] 300)
                 (progress 10300)
                 (progress 20300))]
      (is (= :answered (:status (detail db :hugh :availability))))
      (is (= {:will :deal}
             (experience/supplier-reports (citizen db :hugh) 20300 :flax))))))

(deftest commission-questions-count-planks-already-delivered-to-site
  (let [position [104 120]
        db (d/db-with (residents)
                      [{:household/id :alice,
                        :household/order {:object :workshop,
                                          :kind :building,
                                          :position position,
                                          :carpenter :hugh}}
                       {:citizen/id :hugh, :citizen/profession :carpenter}])
        asked (d/db-with db
                         (questions/raise (citizen db :hugh)
                                          :supplier :planks
                                          0 {:purpose :commission,
                                             :commission :workshop,
                                             :wanted 12,
                                             :kind :no-supplier,
                                             :text "I need planks.",
                                             :time-ms 0}))
        loaded (d/db-with asked
                          [{:town/id :town,
                            :town/construction-stockpiles {position {:planks
                                                                       10}}}
                           {:citizen/id :hugh, :citizen/inventory {:planks 2}}])
        tx (questions/purchase {:memory/citizen (citizen loaded :hugh),
                                :memory/outcome :accepted,
                                :memory/commission :workshop,
                                :memory/good :planks,
                                :memory/occurred-ms 500,
                                :memory/wanted 2,
                                :memory/purchased 2})]
    (is (= :resolved
           (:status (first (town/questions (d/db-with loaded tx) :hugh)))))
    (is (= :resolved
           (:status (first (town/questions (overnight loaded 600) :hugh)))))
    (is (= :open
           (:status (first (town/questions (overnight asked 600) :hugh)))))))

(deftest
  an-unreachable-or-superseded-lead-reopens-without-repeating-the-original-cause
  (let [answered (-> (exchange)
                     (progress 10100)
                     (progress 20100)
                     (progress 30100)
                     (progress 40100))
        before (detail answered :hugh :supplier)
        again (raise answered :hugh :supplier 50000)
        contradicted (-> answered
                         (trade :hugh :will 50000 :out-of-stock)
                         (overnight 60000))]
    (is (= :answered
           (:status (detail (overnight answered 60000) :hugh :supplier))))
    (doseq [db [again contradicted (overnight answered (* 8 calendar/day-ms))]]
      (is (= (assoc before :status :open) (detail db :hugh :supplier))))
    (is (empty? (questions/raise (citizen again :hugh)
                                 :supplier :flax
                                 51000 {:kind :no-supplier, :time-ms 51000})))))
