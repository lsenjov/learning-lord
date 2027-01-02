(ns learning-lord.town.supply-enquiry-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.conversation :as chat]
            [learning-lord.town.demand-sales :as sales]
            [learning-lord.town.question-needs :as needs]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.trade-experience :as experience]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(defn- ready
  [stock]
  (let [db (d/db-with (sim/initial-town)
                      [{:household/id :alice,
                        :household/order {:object :workshop,
                                          :kind :building,
                                          :position [104 120],
                                          :carpenter :thomas}}
                       {:citizen/id :thomas,
                        :citizen/position [400.0 400.0],
                        :citizen/activity :idle,
                        :citizen/idle-until-ms 1800000,
                        :citizen/trade-memory {:people {:agnes {:goods
                                                                  #{:planks}}}}}
                       {:citizen/id :agnes,
                        :citizen/position [401.0 400.0],
                        :citizen/activity :idle,
                        :citizen/idle-until-ms 1800000,
                        :citizen/demand-sales-started {:planks 0},
                        :citizen/inventory {:planks stock}}])]
    (d/db-with db
               (questions/raise (citizen db :thomas)
                                :supplier :planks
                                0 {:purpose :commission,
                                   :commission :workshop,
                                   :kind :no-supplier,
                                   :wanted 12,
                                   :time-ms 0,
                                   :text "I need planks."}))))

(defn- start [db] (chat/advance db [] 180000 (constantly false)))

(defn- progress
  [db time]
  (chat/progress-active db (chat/active db) time (constantly false)))

(defn- record
  [db]
  (chat/conversation db (:id (first (chat/conversations db :thomas)))))

(defn- memory
  [db who kind]
  (first (filter #(= kind (:memory/type %))
           (:memory/_citizen (citizen db who)))))

(defn- trial?
  [db]
  (get-in (sales/forecast [(citizen db :agnes)] 200000) [:planks :trial?]))

(deftest the-seller-only-discloses-what-the-buyer-asked-for
  (doseq [[stock answer disclosed] [[20 "I do." 12] [12 "I do." 12]
                                    [5 "I can offer 5." 5]]]
    (let [db (-> (ready stock)
                 start
                 (progress 190000)
                 (progress 200000))
          buyer (citizen db :thomas)
          q (first (questions/active buyer))
          fact (memory db :thomas :stock-answer)]
      (is (= ["Do you have 12 planks for sale?" answer]
             (mapv :text (:turns (record db)))))
      (is (= [(str (:citizen/name buyer) " wanted 12 planks.")]
             (get-in (record db) [:learned :agnes])))
      (is (= 12 (:memory/wanted fact)))
      (is (= {:available disclosed} (:memory/fact fact)))
      (is (= :answered (:question/status q)))
      (is (= answer
             (get-in (questions/question db (:db/id q)) [:attempts 0 :answer])))
      (is (= {:agnes :restock} (availability/reports buyer 200000 :planks)))
      (is (empty? (availability/reports buyer
                                        (+ 200001 availability/week-ms)
                                        :planks)))
      (is (availability/eligible? buyer :agnes :planks 200000 false))
      (is (empty? (trade/ledger db)))
      (is (false? (trial? db)))
      (is (nil? (speech/topic [buyer (citizen db :joan)] 200000)))
      (is (nil? (speech/topic [(citizen db :agnes) (citizen db :joan)]
                              200000))))))

(deftest demand-and-stock-are-learned-on-separate-completed-turns
  (let [started (start (ready 0))
        asked (progress started 190000)
        interrupt #(progress (d/db-with %
                                        [{:citizen/id :agnes,
                                          :citizen/activity :walking}])
                             %2)
        stopped (interrupt asked 195000)
        done (progress asked 200000)
        buyer (citizen done :thomas)
        request (memory stopped :agnes :enquiry)
        reply (memory done :thomas :stock-answer)
        at (:restock-ms (:memory/fact reply))]
    (is (nil? (memory (interrupt started 185000) :agnes :enquiry)))
    (is (= [:thomas 12 :out-of-stock 190000]
           (mapv request
             [:memory/partner :memory/wanted :memory/outcome
              :memory/learned-ms])))
    (is (true? (trial? stopped)))
    (is (nil? (memory stopped :thomas :stock-answer)))
    (is (= 1 (count (:turns (record stopped)))))
    (is (= :open (:question/status (first (questions/active buyer)))))
    (is (= 0 (:available (:memory/fact reply))))
    (is (= 2000000 at))
    (is (= "I've none to spare. I should have some around 06:33 on Day 1."
           (get-in (record done) [:turns 1 :text])))
    (is (not (availability/eligible? buyer :agnes :planks (dec at) false)))
    (is (availability/eligible? buyer :agnes :planks at false))
    (is (empty? (trade/ledger done)))))

(deftest the-reply-uses-saleable-stock-when-the-seller-finishes-speaking
  (let [asked (-> (ready 20)
                  start
                  (progress 190000))
        done (-> asked
                 (d/db-with [{:citizen/id :agnes,
                              :citizen/inventory {:planks 3}}])
                 (progress 200000))]
    (is (= "I can offer 3." (get-in (record done) [:turns 1 :text])))
    (is (= {:available 3} (:memory/fact (memory done :thomas :stock-answer))))))

(deftest only-the-remaining-commission-materials-are-requested
  (let [db (-> (ready 8)
               (d/db-with [{:town/id :town,
                            :town/construction-stockpiles {[104 120] {:planks
                                                                        2}}}
                           {:citizen/id :thomas,
                            :citizen/inventory {:planks 1},
                            :citizen/action
                              {:kind :collect, :good :planks, :quantity 2}}])
               start
               (progress 190000))]
    (is (= "Do you have 7 planks for sale?"
           (get-in (record db) [:turns 0 :text])))
    (is (= 7 (:memory/wanted (memory db :agnes :enquiry))))))

(deftest a-stranger-still-gets-a-general-supplier-question
  (let [db (-> (ready 0)
               (d/db-with [{:citizen/id :thomas, :citizen/trade-memory {}}])
               start
               (progress 190000))]
    (is (= "Who sells planks?" (get-in (record db) [:turns 0 :text])))
    (is (nil? (memory db :agnes :enquiry)))))

(deftest a-revised-request-at-purchase-does-not-renew-a-spent-trial
  (let [asked (-> (ready 0)
                  start
                  (progress 190000)
                  (progress 200000))
        started (sales/record-start asked (citizen asked :agnes) :planks 210000)
        attempt (fn [db who at]
                  (d/db-with db
                             (experience/transaction (citizen db who)
                                                     (citizen db :agnes)
                                                     {:wanted 7}
                                                     {:time-ms at,
                                                      :buyer who,
                                                      :seller :agnes,
                                                      :good :planks,
                                                      :quantity 0,
                                                      :outcome :out-of-stock})))
        retry (attempt started :thomas 220000)
        other (attempt retry :joan 230000)
        forecast #(get (sales/forecast [(citizen % :agnes)] 240000) :planks)]
    (is (= {:sales 0, :trial? false} (forecast retry)))
    (is (= {:sales 0, :trial? true} (forecast other)))))

(deftest an-undated-stockout-does-not-clear-a-prior-refusal
  (let [without-stock (d/db-with (ready 0)
                                 [{:citizen/id :agnes,
                                   :citizen/discovered-places {}}])
        prior (d/db-with without-stock
                         [{:citizen/id :thomas,
                           :citizen/availability
                             {:planks {:agnes {:order [0 true 1],
                                               :kind :out-of-stock,
                                               :wait-until ##Inf}}}}])
        answer #(-> %
                    start
                    (progress 190000)
                    (progress 200000))
        db (answer without-stock)
        buyer (citizen db :thomas)
        later (+ availability/week-ms 200001)]
    (is (= "I've none to spare." (get-in (record db) [:turns 1 :text])))
    (is (not (availability/eligible? buyer :agnes :planks 200000 false)))
    (is (availability/eligible? buyer :agnes :planks later false))
    (is (not (availability/eligible? (citizen (answer prior) :thomas)
                                     :agnes
                                     :planks
                                     later
                                     false)))))

(deftest asking-for-alternatives-only-excludes-the-named-seller
  (let [base (ready 12)]
    (doseq [[excluded text] [[:agnes
                              (str "Who sells planks besides "
                                   (:citizen/name (citizen base :agnes))
                                   "?")]
                             [:will "Do you have 12 planks for sale?"]]]
      (let [db (-> base
                   (d/db-with (questions/raise (citizen base :thomas)
                                               :supplier :planks
                                               1 {:kind :repeated-failures,
                                                  :purpose :commission,
                                                  :commission :workshop,
                                                  :seller excluded,
                                                  :exclude-until-ms 300000,
                                                  :time-ms 1}))
                   start
                   (progress 190000))]
        (is (= text (get-in (record db) [:turns 0 :text])))))))

(deftest a-clothing-enquiry-can-be-for-several-ingredients
  (let [db (d/db-with (sim/initial-town)
                      [{:citizen/id :robert, :citizen/clothing-until-ms 0}])
        raised (d/db-with db
                          (questions/raise (citizen db :robert)
                                           :availability :clothing-block
                                           0 {:purpose :clothing,
                                              :wanted 6,
                                              :kind :shortage,
                                              :time-ms 0}))]
    (doseq [[stock expected] [[{} 6] [{:clothing-block 4} 2]
                              [{:clothing-block 6} 0] [{:garment 1} nil]]]
      (let [town (d/db-with raised
                            [{:citizen/id :robert, :citizen/inventory stock}])
            q (first (questions/active (citizen town :robert)))]
        (is (= expected (needs/shortfall town q 1000)))))))

(deftest a-shortfall-is-requested-only-after-the-stock-answer
  (let [answered (-> (ready 0)
                     start
                     (progress 190000)
                     (progress 200000))
        requested (progress answered 210000)
        interrupted (progress (d/db-with answered
                                         [{:citizen/id :agnes,
                                           :citizen/activity :walking}])
                              205000)]
    (is (= 2 (count (:turns (record answered)))))
    (is (= :thomas (:speaker (last (:turns (record requested))))))
    (is (re-find #"12 planks" (:text (last (:turns (record requested))))))
    (is (= 2 (count (:turns (record interrupted)))))
    (is (empty? (d/datoms requested :aevt :advance/order)))))
