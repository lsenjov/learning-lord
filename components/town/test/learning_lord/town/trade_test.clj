(ns learning-lord.town.trade-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.learning :as learning]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.comfort :as comfort]
            [learning-lord.town.decision :as decision]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.interface :as town]
            [learning-lord.town.household :as homes]
            [learning-lord.town.production :as production]
            [learning-lord.town.report :as report]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.trade-experience :as experience]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.treasury :as treasury]))

(defn- citizen [town id] (d/entity town [:citizen/id id]))

(defn- coins [town id] (:household/coins (d/entity town [:household/id id])))

(defn- set-coins
  [town id amount]
  (let [town (d/db-with town [{:household/id id, :household/coins amount}])]
    (homes/observe-payment town (citizen town id))))

(defn- trade-memories
  [town id]
  (filter #(= :trade (:memory/type %)) (:memory/_citizen (citizen town id))))

(defn- interaction-id [memory] (:db/id (:memory/interaction memory)))

(defn- fixture
  []
  (d/db-with (d/empty-db {:citizen/id {:db/unique :db.unique/identity},
                          :household/id {:db/unique :db.unique/identity},
                          :town/id {:db/unique :db.unique/identity},
                          :place/id {:db/unique :db.unique/identity},
                          :observation/citizen {:db/valueType :db.type/ref}})
             [{:town/id :town} {:household/id :farmer, :household/coins 10000}
              {:household/id :weaver, :household/coins 10000}
              {:citizen/id :farmer,
               :citizen/household :farmer,
               :citizen/profession :farmer,
               :citizen/position [0 0],
               :citizen/inventory {:flax 1000},
               :citizen/costs {:flax 20}}
              {:citizen/id :weaver,
               :citizen/household :weaver,
               :citizen/profession :weaver,
               :citizen/position [0 1],
               :citizen/trade-memory {:people {:farmer {:profession :farmer,
                                                        :position [0 0]}}}}]))

(deftest shopping-scan-is-shared-across-goods-in-one-decision
  (let [base (fixture)
        buyer (citizen base :weaver)
        db (d/db-with base
                      [{:household/id :carpenter}
                       {:citizen/id :carpenter,
                        :citizen/household :carpenter,
                        :citizen/profession :carpenter,
                        :citizen/position [0 2]}
                       {:db/id (:db/id buyer),
                        :citizen/trade-memory (assoc-in (:citizen/trade-memory
                                                          buyer)
                                                [:people :carpenter]
                                                {:profession :carpenter,
                                                 :goods #{:planks},
                                                 :position [0 2]})}])
        buyer (citizen db :weaver)
        original @#'trade/citizens
        scans (atom 0)
        actions (with-redefs [trade/citizens
                                (fn [town] (swap! scans inc) (original town))]
                  (decision/within
                    db
                    buyer
                    0
                    (fn [town buyer time]
                      [(trade/decision town buyer time :flax 12)
                       (trade/decision town buyer time :planks 34)])))]
    (is (= 1 @scans))
    (is (= [[:farmer :flax 12] [:carpenter :planks 34]]
           (mapv (juxt :seller :good :wanted) actions)))))

(defn- moving-contact-fixture
  [people]
  (d/db-with (d/empty-db {:citizen/id {:db/unique :db.unique/identity},
                          :household/id {:db/unique :db.unique/identity},
                          :town/id {:db/unique :db.unique/identity},
                          :place/id {:db/unique :db.unique/identity}})
             (concat [{:town/id :town, :town/dimensions [1152.0 1056.0]}]
                     (map (fn [{:keys [id household position action]}]
                            {:household/id household,
                             :household/coins 10000,
                             :citizen/id id,
                             :citizen/household household,
                             :citizen/position position,
                             :citizen/action action})
                       people))))

(defn- advance-people
  [town start end people]
  (let [order (mapv #(:db/id (citizen town %)) people)
        swapped (vec (reverse order))]
    (mapv (fn [order] (first (#'sim/advance-to-event town order start end)))
      [order swapped])))

(defn- haggle
  ([town ceiling]
   (haggle town
           (trade/decision town (citizen town :weaver) 0 :flax 1000)
           ceiling))
  ([town action ceiling] (haggle town action ceiling 0 nil))
  ([town action ceiling start estimate]
   (loop [town town
          action action
          time start]
     (if action
       (let [[town time] (trade/step town
                                     (citizen town :weaver)
                                     action
                                     time
                                     (+ start 60000)
                                     (constantly ceiling)
                                     estimate)]
         (recur town (:citizen/action (citizen town :weaver)) time))
       town))))

(deftest sale-and-sleep
  (let [result (haggle (fixture) 140)
        buyer (citizen result :weaver)
        seller (citizen result :farmer)
        buyer-memory (first (trade-memories result :weaver))
        seller-memory (first (trade-memories result :farmer))
        entry (first (trade/ledger result))
        amount (:coins entry)]
    (is (= :accepted (:outcome entry)))
    (is (= 1000 (get (:citizen/inventory buyer) :flax)))
    (is (empty? (:citizen/inventory seller)))
    (is (= (+ 10000 amount) (coins result :farmer)))
    (is (= (- 10000 amount) (coins result :weaver)))
    (is (= amount
           (get-in (d/entity result [:household/id :farmer])
                   [:household/receipts :sales])))
    (is (= (- amount)
           (get-in (d/entity result [:household/id :weaver])
                   [:household/receipts :materials])))
    (is (= (/ amount 1000) (trade/remembered-price buyer :buy :flax)))
    (is (= (/ amount 1000) (trade/remembered-price seller :sell :flax)))
    (is (= :accepted
           (:memory/outcome buyer-memory)
           (:memory/outcome seller-memory)))
    (is (= amount (:memory/coins buyer-memory) (:memory/coins seller-memory)))
    (is (= (interaction-id buyer-memory)
           (interaction-id seller-memory)
           (:e (first (d/datoms result :aevt :trade/entry)))))
    (is (= [:weaver :farmer]
           (mapv :memory/originator [buyer-memory seller-memory])))
    (is (= [:farmer :weaver]
           (mapv :memory/partner [buyer-memory seller-memory])))
    (is (= (:time-ms entry)
           (:memory/occurred-ms buyer-memory)
           (:memory/learned-ms buyer-memory)
           (:memory/occurred-ms seller-memory)
           (:memory/learned-ms seller-memory)))
    (is (= 1 (count (trade-memories result :weaver))))
    (is (= 1 (count (trade-memories result :farmer))))
    (is (empty? (:observation/_citizen buyer)))
    (is (empty? (:observation/_citizen seller)))
    (is (nil? (trade/decision result buyer 60000 :flax 1000)))
    (let [awake (trade/wake result buyer)]
      (is (nil?
            (trade/decision awake (citizen awake :weaver) 60000 :flax 1000))))))

(deftest sale-during-sleep-supersedes-bedtime-price-learning
  (let [db (d/db-with (fixture)
                      [{:citizen/id :farmer,
                        :citizen/activity :sleeping,
                        :citizen/wake-ms 28800000,
                        :citizen/trade-memory {:pending-buyer-counters
                                                 {:flax {:price 1/100,
                                                         :quantity 1000}}}}])
        asleep (learning/start db (citizen db :farmer) 0 21600000)
        sold (haggle asleep 140)
        learned (learning/finish-all sold)
        farmer (citizen learned :farmer)]
    (is (= :accepted (:outcome (first (trade/ledger learned)))))
    (is (= :sleeping (:citizen/activity farmer)))
    (is (= 7/50 (trade/expected-price farmer :sell :flax)))
    (is (= (:citizen/trade-memory (citizen sold :farmer))
           (:citizen/trade-memory farmer)))))

(deftest sale-records-gross-income-and-actual-revenue-tax
  (let [result (haggle (tax/set-policy (fixture) :domain :revenue {:rate 25})
                       140)
        amount (:coins (first (trade/ledger result)))
        seller (d/entity result [:household/id :farmer])]
    (is (= amount (get-in seller [:household/receipts :sales])))
    (is (= (- (long (/ amount 4)))
           (get-in seller [:household/receipts :revenue-tax])))))

(deftest estate-purchases-retain-seller-tax-through-a-later-grant
  (let [db (-> (fixture)
               (d/db-with [{:household/id :lord,
                            :household/profession :lord,
                            :household/coins 10000}
                           {:citizen/id :weaver, :citizen/household :lord}])
               (tax/set-policy :domain :revenue {:rate 10}))
        action (trade/decision db (citizen db :weaver) 0 :flax 714)
        sold (haggle db action 140)
        granted (treasury/give sold :weaver :coins 50)]
    (is (= 100 (:coins (first (trade/ledger sold)))))
    (is (= 9860 (:household/coins (d/entity granted [:household/id :lord]))))
    (is (= 10090 (:household/coins (d/entity granted [:household/id :farmer]))))
    (is (= 9860 (:coins (treasury/balances granted))))))

(deftest failed-haggle
  (let [result (haggle (fixture) 18)
        buyer (citizen result :weaver)
        entry (first (trade/ledger result))]
    (is (= :rejected (:outcome entry)))
    (is (= 6 (count (:turns entry))))
    (is (= :reject (:action (last (:turns entry)))))
    (is (:final? (nth (:turns entry) 4)))
    (is (= 60000 (:time-ms entry)))
    (is (nil? (trade/remembered-price buyer :buy :flax)))
    (is (= 7/50 (trade/latest-asking-price buyer :flax)))
    (is (nil? (trade/latest-asking-price (citizen result :farmer) :flax)))
    (is (= 7/50
           (trade/failed-final-price (citizen (trade/wake result buyer) :weaver)
                                     :flax)))
    (is (= 10000 (coins result :farmer) (coins result :weaver)))
    (is (= {:flax 1000} (:citizen/inventory (citizen result :farmer))))))

(deftest a-successful-partial-sale-allows-another-purchase-the-same-day
  (let [db (d/db-with (fixture)
                      [{:citizen/id :weaver,
                        :citizen/inventory {:roots 24500}}])
        first-sale (haggle db 140)
        buyer (citizen first-sale :weaver)
        unloaded (d/db-with first-sale
                            [{:citizen/id :weaver,
                              :citizen/inventory
                                (dissoc (:citizen/inventory buyer) :roots)}])
        action
          (trade/decision unloaded (citizen unloaded :weaver) 60000 :flax 500)
        second-sale (haggle unloaded action 140 60000 nil)]
    (is (= [[:accepted 500] [:accepted 500]]
           (mapv (juxt :outcome :quantity) (trade/ledger second-sale))))
    (is (= 1000 (:flax (:citizen/inventory (citizen second-sale :weaver)))))))

(deftest failed-trades-keep-the-same-day-purchase-restriction
  (let [result (haggle (fixture) 18)
        buyer (citizen result :weaver)]
    (is (= :rejected (:outcome (first (trade/ledger result)))))
    (is (not (availability/eligible? buyer :farmer :flax 60000 true)))))

(deftest food-reserve
  (let [seller {:citizen/profession :farmer,
                :citizen/inventory {:roots 4800, :potatoes 1250}}]
    (is (= 1250 (trade/available seller :potatoes)))
    (is (= 1000 (trade/available seller :roots)))
    (is (zero? (trade/available
                 (assoc-in seller [:citizen/inventory :roots] 3800)
                 :potatoes)))))

(deftest concurrent-acceptance
  (let [town (d/db-with (fixture)
                        [{:household/id :other, :household/coins 10000}
                         {:citizen/id :other,
                          :citizen/household :other,
                          :citizen/position [1 0]}])
        seller :farmer
        action {:kind :trade,
                :seller seller,
                :good :flax,
                :quantity 1000,
                :minimum 20,
                :maximum 140,
                :ask 100,
                :bid 126,
                :next-turn 20000,
                :turns
                  [{:side :seller, :action :offer, :coins 100, :time-ms 10000}]}
        [late t] (trade/step town
                             (citizen town :weaver)
                             (assoc action :observed-position [0 0])
                             21000
                             21000
                             nil)
        [sold _] (trade/step town (citizen town :weaver) action 19000 20000 nil)
        [settled _]
          (trade/step sold (citizen sold :other) action 19000 20000 nil)]
    (is (= 21000 t (:time-ms (last (trade/ledger late)))))
    (is (= [:accepted :unavailable-at-settlement]
           (mapv :outcome (trade/ledger settled))))
    (is (= #{:accepted :unavailable-at-settlement}
           (set (map :memory/outcome (trade-memories settled :farmer)))))
    (is (= 2
           (count (set (map interaction-id (trade-memories settled :farmer))))))
    (is (= :failed-purchase
           (-> (citizen settled :other)
               :question/_active-for
               first
               :question/causes
               first
               :kind)))
    (let [failed (first (trade-memories settled :other))]
      (is (= 0 (:memory/purchased failed)))
      (is (nil? (:memory/coins failed)))
      (is (= :unavailable-at-settlement (:memory/outcome failed))))
    (is (= 1000 (get (:citizen/inventory (citizen settled :weaver)) :flax)))
    (is (nil? (:citizen/inventory (citizen settled :other))))
    (is (= 10100 (coins settled :farmer)))
    (is (= 10000 (coins settled :other)))))

(deftest missing-seller-leaves-failed-ledger-entry
  (let [town (fixture)
        buyer (citizen town :weaver)
        action (trade/decision town buyer 0 :flax 1000)
        [talking _] (trade/step town buyer action 0 1000 (constantly 200))
        buyer (citizen talking :weaver)
        action (:citizen/action buyer)
        gone (d/db-with talking [[:db/retractEntity [:citizen/id :farmer]]])
        [result _]
          (trade/step gone (citizen gone :weaver) action 1000 2000 nil)]
    (is (= [:lost-contact] (mapv :outcome (trade/ledger result))))
    (is (= [:farmer] (mapv :seller (trade/ledger result))))
    (is (= 1 (count (trade-memories result :weaver))))
    (is (= :lost-contact
           (:memory/outcome (first (trade-memories result :weaver)))))
    (is (empty? (trade-memories result :farmer)))))

(deftest
  interrupted-negotiation-preserves-both-accounts-when-the-seller-still-exists
  (let [town (fixture)
        start (trade/decision town (citizen town :weaver) 0 :flax 1000)
        step (fn [db action time]
               (first (trade/step db
                                  (citizen db :weaver)
                                  action
                                  time
                                  60000
                                  (constantly 18))))
        talking (step town start 0)
        offered (step talking (:citizen/action (citizen talking :weaver)) 0)
        countered
          (step offered (:citizen/action (citizen offered :weaver)) 10000)
        missing (d/db-with countered
                           [[:db/retract [:citizen/id :farmer]
                             :citizen/position]])
        result (step missing (:citizen/action (citizen missing :weaver)) 20000)
        buyer (first (trade-memories result :weaver))
        seller (first (trade-memories result :farmer))]
    (is (= :lost-contact (:memory/outcome buyer) (:memory/outcome seller)))
    (is (= (interaction-id buyer) (interaction-id seller)))
    (is (= 20000 (:time-ms (:memory/last-bid seller))))
    (is (= 10000 (:time-ms (:memory/last-ask buyer))))
    (is (= 0 (:memory/purchased buyer) (:memory/purchased seller)))))

(deftest interrupted-introductions-are-not-supplier-experiences
  (let [db (d/db-with (fixture)
                      [{:citizen/id :farmer, :citizen/profession :tailor}])
        buyer (citizen db :weaver)
        [talking] (trade/step db
                              buyer
                              (trade/decision db buyer 0 :flax 1000)
                              0
                              1000
                              nil)
        action (:citizen/action (citizen talking :weaver))]
    (is (= :introduction (:inquiry action)))
    (doseq [position [[4 1] [120 1]]]
      (let [moved (d/db-with talking
                             [{:citizen/id :farmer,
                               :citizen/position position}])
            [result]
              (trade/step moved (citizen moved :weaver) action 0 1000 nil)]
        (is (= [:lost-contact] (mapv :outcome (trade/ledger result))))
        (is (empty? (trade-memories result :weaver)))
        (is (empty? (trade-memories result :farmer)))))))

(deftest inquiry-takes-one-minute
  (let [town (d/db-with (fixture)
                        [{:citizen/id :farmer, :citizen/inventory {}}])
        buyer (citizen town :weaver)
        action (trade/decision town buyer 0 :flax 1000)
        [talking _] (trade/step town buyer action 0 1000 (constantly 200))
        action (:citizen/action (citizen talking :weaver))
        [almost _]
          (trade/step talking (citizen talking :weaver) action 0 59999 nil)
        [result _]
          (trade/step almost (citizen almost :weaver) action 59999 60000 nil)]
    (is (empty? (trade/ledger almost)))
    (is (= [:out-of-stock] (mapv :outcome (trade/ledger result))))
    (doseq [id [:weaver :farmer]]
      (let [memory (first (trade-memories result id))]
        (is (= [1000 0 0 0]
               ((juxt :memory/wanted :memory/offered
                      :memory/negotiated :memory/purchased)
                 memory)))
        (is (= 60000 (:memory/negotiation-ms memory)))
        (is (= :out-of-stock (:memory/outcome memory)))))))

(deftest unaffordable-inquiry-has-private-outcomes
  (let [town (d/db-with (fixture)
                        [{:household/id :weaver, :household/coins 1}
                         {:citizen/id :farmer, :citizen/costs {:flax 2000}}])
        buyer (citizen town :weaver)
        action (trade/decision town buyer 0 :flax 1000)
        [talking _] (trade/step town buyer action 0 1000 (constantly 200))
        action (:citizen/action (citizen talking :weaver))
        [result _]
          (trade/step talking (citizen talking :weaver) action 0 60000 nil)
        buyer-memory (first (trade-memories result :weaver))
        seller-memory (first (trade-memories result :farmer))]
    (is (= :unaffordable (:inquiry action)))
    (is (= :unaffordable (:memory/outcome buyer-memory)))
    (is (= :no-deal (:memory/outcome seller-memory)))
    (is (= 1000 (:memory/wanted buyer-memory)))
    (is
      (= 0 (:memory/negotiated buyer-memory) (:memory/purchased buyer-memory)))
    (is (nil? (:memory/coins buyer-memory)))
    (is (= 1 (count (trade-memories result :weaver))))
    (is (= 1 (count (trade-memories result :farmer))))))

(deftest moving-partner-must-stay-within-talking-range
  (let [town (fixture)
        buyer (citizen town :weaver)
        action (trade/decision town buyer 0 :flax 1000)
        [talking _] (trade/step town buyer action 0 1000 (constantly 200))
        action (:citizen/action (citizen talking :weaver))
        moved (d/db-with talking
                         [{:citizen/id :farmer, :citizen/position [4 1]}])
        [result _] (trade/step moved (citizen moved :weaver) action 0 1000 nil)]
    (is (= [:lost-contact] (mapv :outcome (trade/ledger result))))
    (is (empty? (:turns (first (trade/ledger result)))))
    (let [experience (first (trade-memories result :weaver))]
      (is (nil? (:memory/offered experience)))
      (is (nil? (:memory/negotiated experience)))
      (is (nil? (:memory/last-ask experience))))))

(deftest moving-trade-contact-uses-both-parties-at-the-same-time
  (let [town (d/db-with
               (moving-contact-fixture
                 [{:id :lucy,
                   :household :lucy-house,
                   :position [613.4732139139753 659.0],
                   :action {:kind :trade,
                            :activity :shopping,
                            :good :firewood,
                            :seller :robert,
                            :wanted 1,
                            :position [542.8982264117924 658.4395344850551],
                            :observed-position [614.5 658.0267860860247],
                            :started-ms 1704635,
                            :contact-ms 1704635,
                            :next-turn 1764635,
                            :inquiry :out-of-stock}}
                  {:id :robert,
                   :household :robert-house,
                   :position [614.5 658.0267860860247],
                   :action {:kind :trade,
                            :activity :shopping,
                            :good :cloth,
                            :started-ms 1704636,
                            :position [614.5 654.5],
                            :workshop :helen-home,
                            :wanted 6}}])
               [{:citizen/id :robert,
                 :citizen/trade-memory {:people {:lucy {:goods #{}}}}}
                {:place/id :helen-home,
                 :place/position [614.5 658.5],
                 :home/room {:bounds [608.5 650.5 620.5 658.5],
                             :door [614.5 658.5]}}])
        results (advance-people town 1756477 1756478 [:lucy :robert])]
    ;; One millimetre farther left, sight is briefly lost and then
    ;; restored.
    (let [offset (d/db-with town
                            [{:citizen/id :lucy,
                              :citizen/position [613.4722139139753 659.0]}])]
      (doseq [result (advance-people offset 1756477 1756577 [:lucy :robert])]
        (is (= [:lost-contact 1756481]
               ((juxt :outcome :time-ms) (first (trade/ledger result)))))))
    (doseq [result results]
      (is (< (second (:citizen/position (citizen result :robert)))
             658.0267860860247))
      (is (> (first (:citizen/position (citizen result :lucy)))
             613.4732139139753))
      (is (= :trade (:kind (:citizen/action (citizen result :lucy)))))
      (is (= 1704635 (:contact-ms (:citizen/action (citizen result :lucy))))))))

(deftest distant-people-skip-eligibility-and-footwear-checks
  (let [town (d/db-with (fixture)
                        [{:citizen/id :farmer, :citizen/position [100 0]}
                         {:citizen/id :weaver,
                          :citizen/action
                            {:kind :trade, :seller :farmer, :good :flax}}])
        buyer (citizen town :weaver)
        unexpected (fn [& _] (throw (ex-info "Unreachable contact" {})))]
    (with-redefs [availability/supplier-search (constantly {:eligible?
                                                              unexpected})]
      (is (nil? (trade/nearby-contact town nil buyer {:good :flax} 0))))
    (with-redefs [comfort/travel-distance unexpected]
      (is (nil? (trade/contact-change town town nil (:db/id buyer) 0 1000))))))

(deftest fast-walkers-can-meet-before-the-step-ends
  (let [town (d/db-with (fixture)
                        [{:town/id :town, :town/expansion 4}
                         {:citizen/id :farmer, :citizen/position [5.3 0.0]}
                         {:citizen/id :weaver,
                          :citizen/position [0.0 0.0],
                          :citizen/action {:kind :trade, :good :flax}}])
        moved (d/db-with town
                         [{:citizen/id :weaver, :citizen/position [1.652 0.0]}
                          {:citizen/id :farmer,
                           :citizen/position [3.648 0.0]}])]
    (with-redefs [comfort/footwear (fn [_ _] {:good :boots, :remaining 1000})]
      (is (= 999
             (trade/contact-change town
                                   moved
                                   nil
                                   (:db/id (citizen town :weaver))
                                   0
                                   1000))))))

(deftest moving-trade-contact-starts-at-first-shared-position
  (let [town (moving-contact-fixture
               [{:id :gilbert,
                 :household :gilbert-house,
                 :position [342.01340048269856 502.8007777832407],
                 :action {:kind :trade,
                          :activity :shopping,
                          :good :firewood,
                          :seller :walter,
                          :started-ms 922754,
                          :position [430.8681159560068 314.43405797800347],
                          :wanted 1}}
                {:id :walter,
                 :household :walter-house,
                 :position [342.7098203487408 504.67648956974006],
                 :action {:kind :trade,
                          :activity :shopping,
                          :good :hoe,
                          :seller :evelyn,
                          :started-ms 1158000,
                          :position [362.13118639197273 461.1504081989947],
                          :wanted 1}}])
        results (advance-people town 1161134 1161135 [:gilbert :walter])]
    (doseq [result results]
      (is (= 1161135
             (:contact-ms (:citizen/action (citizen result :gilbert))))))))

(deftest contact-during-a-walk-stops-both-people-at-the-same-instant
  (let [town (moving-contact-fixture [{:id :gilbert,
                                       :household :gilbert-house,
                                       :position [100.0 100.0],
                                       :action {:kind :trade,
                                                :activity :shopping,
                                                :good :firewood,
                                                :seller :walter,
                                                :wanted 1}}
                                      {:id :walter,
                                       :household :walter-house,
                                       :position [103.0 100.0],
                                       :action {:kind :household-stock,
                                                :position [90.0 100.0]}}])
        ids [:gilbert :walter]]
    (doseq [result (advance-people town 0 1000 ids)]
      (is (= 358 (:contact-ms (:citizen/action (citizen result :gilbert)))))
      (is (= [102.4988 100.0] (:citizen/position (citizen result :walter)))))
    (let [retreat (d/db-with town
                             [{:citizen/id :walter,
                               :citizen/action {:kind :household-stock,
                                                :position [110.0 100.0]}}])]
      (doseq [result (advance-people retreat 0 1000 ids)]
        (is (nil? (:contact-ms (:citizen/action (citizen result :gilbert)))))
        (is (= [101.4 100.0] (:citizen/position (citizen result :gilbert))))))))

(deftest passing-a-supplier-between-two-out-of-range-positions
  (let [town (moving-contact-fixture [{:id :gilbert,
                                       :household :gilbert-house,
                                       :position [100.0 100.0],
                                       :action {:kind :trade,
                                                :activity :shopping,
                                                :good :firewood,
                                                :position [110.0 100.0],
                                                :wanted 1}}
                                      {:id :walter,
                                       :household :walter-house,
                                       :position [101.4 101.9],
                                       :action {:kind :household-stock,
                                                :position [90.0 101.9]}}])]
    (doseq [end [500 1000]
            result (advance-people town 0 end [:gilbert :walter])]
      (is (= 277 (:contact-ms (:citizen/action (citizen result :gilbert))))))))

(deftest following-a-seller-who-is-following-another-seller
  (let [following (fn [seller]
                    {:kind :trade,
                     :activity :shopping,
                     :good :firewood,
                     :wanted 1,
                     :seller seller,
                     :contact-ms 0,
                     :next-turn 60000,
                     :inquiry :out-of-stock})
        town (moving-contact-fixture [{:id :agnes,
                                       :household :agnes-house,
                                       :position [100.0 100.0],
                                       :action (following :cecily)}
                                      {:id :cecily,
                                       :household :cecily-house,
                                       :position [102.0 100.0],
                                       :action (following :thomas)}
                                      {:id :thomas,
                                       :household :thomas-house,
                                       :position [104.0 100.0],
                                       :action {:kind :household-stock,
                                                :position [110.0 100.0]}}])]
    (doseq [result (advance-people town 0 1000 [:agnes :cecily :thomas])]
      (is (= [101.4 100.0] (:citizen/position (citizen result :agnes))))
      (is (= [103.4 100.0] (:citizen/position (citizen result :cecily))))
      (is (= 0 (:contact-ms (:citizen/action (citizen result :agnes))))))))

(deftest a-busy-market-seller-does-not-trigger-another-arrival
  (let [town (d/db-with (fixture)
                        [{:citizen/id :weaver,
                          :citizen/action {:kind :trade,
                                           :seller :farmer,
                                           :good :flax,
                                           :wanted 1,
                                           :activity :shopping}}
                         {:citizen/id :farmer,
                          :citizen/market {:representative? true}}
                         {:citizen/id :other,
                          :citizen/action
                            {:kind :trade, :seller :farmer, :next-turn 10000}}])
        buyer (:db/id (citizen town :weaver))
        [out stop] (#'sim/advance-to-event town [buyer] 0 1000)]
    (is (= 1000 stop))
    (is (nil? (:contact-ms (:citizen/action (citizen out :weaver)))))))

(deftest a-wall-keeps-walkers-out-of-contact-until-the-door
  (let [room {:bounds [0 0 20 10], :door [5 10], :door-width 1.0}
        start (d/db-with (fixture)
                         [{:citizen/id :weaver,
                           :citizen/position [3.5 10.5],
                           :citizen/action
                             {:kind :trade, :seller :farmer, :good :flax}}
                          {:citizen/id :farmer, :citizen/position [3.5 9.5]}])
        moved (d/db-with start
                         [{:citizen/id :weaver, :citizen/position [4.9 10.5]}
                          {:citizen/id :farmer, :citizen/position [4.9 9.5]}])
        buyer (:db/id (citizen start :weaver))]
    (is (= 715 (trade/contact-change start moved room buyer 0 1000)))
    (is (nil? (trade/contact-change start
                                    moved
                                    (assoc room :door [15 10])
                                    buyer
                                    0
                                    1000)))))

(deftest a-wall-between-visible-doors-interrupts-an-active-trade
  (let [room {:rooms [{:bounds [0 0 20 10],
                       :doors [{:at [5 10], :width 1}
                               {:at [6.1 10], :width 1}]}]}
        start (d/db-with (fixture)
                         [{:citizen/id :weaver,
                           :citizen/position [5.55 10.5],
                           :citizen/action {:kind :trade,
                                            :seller :farmer,
                                            :good :flax,
                                            :next-turn 10000}}
                          {:citizen/id :farmer, :citizen/position [4.9 9.5]}])
        moved (d/db-with start
                         [{:citizen/id :farmer, :citizen/position [6.3 9.5]}])]
    (is (= 393
           (trade/contact-change start
                                 moved
                                 room
                                 (:db/id (citizen start :weaver))
                                 0
                                 1000)))))

(deftest footwear-can-break-contact-before-the-end-of-a-walk
  (let [item (fn [id good distance]
               {:household/id id,
                :household/items {[id 1] {:id [id 1],
                                          :owner id,
                                          :holder id,
                                          :user id,
                                          :good good,
                                          :remaining distance}}})
        start (d/db-with (fixture)
                         [{:town/id :town, :town/expansion 3}
                          (item :weaver :shoes 1000) (item :farmer :boots 0.826)
                          {:citizen/id :weaver,
                           :citizen/position [0.0 0.0],
                           :citizen/action {:kind :trade,
                                            :seller :farmer,
                                            :good :flax,
                                            :next-turn 10000}}
                          {:citizen/id :farmer, :citizen/position [1.95 0.0]}])
        moved (d/db-with start
                         [{:citizen/id :weaver, :citizen/position [1.476 0.0]}
                          {:citizen/id :farmer,
                           :citizen/position [3.476 0.0]}])]
    (is (= 447
           (trade/contact-change start
                                 moved
                                 nil
                                 (:db/id (citizen start :weaver))
                                 0
                                 1000)))
    (let [start (d/db-with start
                           [(item :weaver :boots 0.1652)
                            (item :farmer :shoes 1000)])
          stopped (d/db-with
                    start
                    [{:citizen/id :weaver, :citizen/position [1.182 0.0]}
                     {:citizen/id :farmer, :citizen/position [3.182 0.0]}])]
      (is (= 538
             (trade/contact-change start
                                   stopped
                                   nil
                                   (:db/id (citizen start :weaver))
                                   0
                                   1000))))))

(deftest contact-before-a-seller-starts-walking
  (let [town (d/db-with (fixture)
                        [{:town/id :town, :town/dimensions [1152 1056]}
                         {:citizen/id :weaver,
                          :citizen/position [99.44 100.0],
                          :citizen/action {:kind :trade,
                                           :activity :shopping,
                                           :good :flax,
                                           :position [110.0 100.0],
                                           :wanted 1}}
                         {:citizen/id :farmer,
                          :citizen/position [100.0 101.95],
                          :citizen/idle-until-ms 500,
                          :citizen/idle-since-ms 0}])]
    (with-redefs [sim/work-choice (constantly [:stocking-home
                                               {:kind :household-stock,
                                                :position [100.0 110.0]}])]
      (doseq [result (advance-people town 0 1000 [:weaver :farmer])]
        (is (= 83 (:contact-ms (:citizen/action (citizen result :weaver)))))
        (is (= [100.0 101.95] (:citizen/position (citizen result :farmer))))))))

(deftest wallet-limits-lot-before-first-offer
  (let [town (d/db-with (fixture)
                        [{:household/id :weaver, :household/coins 10}])
        result (haggle town 200)
        entry (first (trade/ledger result))]
    (is (= :accepted (:outcome entry)))
    (is (= [1000 1000 71 71]
           ((juxt :memory/wanted :memory/offered
                  :memory/negotiated :memory/purchased)
             (first (trade-memories result :weaver)))))
    (is (= 71 (:quantity entry)))
    (is (= 10 (:coins entry)))))

(deftest lost-contact-preserves-last-observed-positions
  (let [town (fixture)
        buyer (citizen town :weaver)
        action (trade/decision town buyer 0 :flax 1000)
        [talking _] (trade/step town buyer action 0 1000 (constantly 200))
        action (:citizen/action (citizen talking :weaver))
        moved (d/db-with talking
                         [{:citizen/id :farmer,
                           :citizen/position [4 1],
                           :citizen/trade-memory
                             {:people {:weaver {:position [0 0]}}}}])
        [result _] (trade/step moved (citizen moved :weaver) action 0 1000 nil)]
    (is (= [0 0]
           (get-in (:citizen/trade-memory (citizen result :weaver))
                   [:people :farmer :position])))
    (is (= [0 0]
           (get-in (:citizen/trade-memory (citizen result :farmer))
                   [:people :weaver :position])))))

(deftest latest-asking-price-uses-the-final-quote
  (let [result (haggle (fixture) 18)
        buyer-memory (first (trade-memories result :weaver))
        seller-memory (first (trade-memories result :farmer))]
    (is (= 1 (count (trade-memories result :weaver))))
    (is (= 1 (count (trade-memories result :farmer))))
    (is (= :buyer (:memory/role buyer-memory)))
    (is (= :seller (:memory/role seller-memory)))
    (is (= 7/50 (trade/latest-asking-price (citizen result :weaver) :flax)))
    (is (= {:coins 140, :time-ms 50000, :final? true}
           (:memory/last-ask buyer-memory)))
    (is (= :rejected
           (:memory/outcome buyer-memory)
           (:memory/outcome seller-memory)))
    (is (= 18 (:memory/maximum buyer-memory)))
    (is (= 140 (:memory/minimum seller-memory)))
    (is (= 18 (:coins (:memory/last-bid seller-memory))))
    (is (= (interaction-id buyer-memory) (interaction-id seller-memory)))
    (is (nil? (:memory/purpose seller-memory)))
    (is (nil? (:memory/travel-ms seller-memory)))
    (is (empty? (:observation/_citizen (citizen result :farmer))))
    (is (nil? (:memory/maximum seller-memory)))
    (is (nil? (:memory/minimum buyer-memory)))
    (is (empty? (:observation/_citizen (citizen result :weaver))))))

(deftest production-purchase-preserves-the-original-expectations
  (let [db (d/db-with (fixture)
                      [{:citizen/id :weaver,
                        :citizen/trade-memory
                          {:expected {:buy {:flax {:coins 120,
                                                   :quantity 1000}}}}}])
        action {:seller :farmer,
                :good :flax,
                :wanted 1000,
                :plan [{:good :cloth, :missing {:thread 1}}
                       {:good :thread, :missing {:flax 200}}]}
        result (haggle db action 200)
        purchase (first (trade-memories result :weaver))
        sale (first (trade-memories result :farmer))]
    (is (= [:production #{:thread}]
           ((juxt :memory/purpose :memory/planned-products) purchase)))
    (is (nil? (:memory/planned-products sale)))
    (is (= 120/1000 (:memory/expected-unit-price purchase)))
    (is (= (trade/expected-price (citizen db :farmer) :sell :flax)
           (:memory/expected-unit-price sale)))))

(deftest quote-lookup-compares-actual-offer-times-across-a-live-upgrade
  (let [db (haggle (fixture) 18)
        add-old-quote (fn [t]
                        (d/db-with db
                                   [{:observation/activity :trade-quote,
                                     :observation/citizen [:citizen/id :weaver],
                                     :observation/speaker-role :buyer,
                                     :observation/good :flax,
                                     :observation/time-ms t,
                                     :observation/coins 160,
                                     :observation/quantity 1000}]))]
    (is (= 7/50
           (trade/latest-asking-price (citizen (add-old-quote 40000) :weaver)
                                      :flax)))
    (is (= 4/25
           (trade/latest-asking-price (citizen (add-old-quote 55000) :weaver)
                                      :flax)))))

(deftest moving-partner-is-sampled-at-fractional-turn-boundary
  (let [town (d/db-with (fixture)
                        [{:citizen/id :weaver, :citizen/position [-2 0]}])
        buyer (citizen town :weaver)
        action (trade/decision town buyer 500 :flax 1000)
        [talking _] (trade/step town buyer action 500 1000 (constantly 200))
        buyer (citizen talking :weaver)
        action (:citizen/action buyer)
        advanced (d/db-with talking
                            [{:citizen/id :farmer, :citizen/position [1.4 0]}])
        [result time] (trade/step advanced buyer action 10000 11000 nil)]
    (is (= 10500 time))
    (is (empty? (trade/ledger result)))
    (is (= :offer
           (get-in (:citizen/action (citizen result :weaver))
                   [:turns 0 :action])))
    (is (= [-1.3 0.0] (:citizen/position (citizen result :weaver))))))

(deftest moving-partner-samples-each-slice-and-remembers-final-position
  (let [town (d/db-with (fixture)
                        [{:citizen/id :weaver, :citizen/position [-2 0]}])
        buyer (citizen town :weaver)
        action (trade/decision town buyer 500 :flax 1000)
        [talking _] (trade/step town buyer action 500 500 (constantly 200))
        result
          (reduce
            (fn [town end]
              (let [town (d/db-with town
                                    [{:citizen/id :farmer,
                                      :citizen/position [(* 0.0014 (- end 500))
                                                         0]}])]
                (loop [town town
                       time (max 500 (- end 1000))]
                  (let [buyer (citizen town :weaver)]
                    (if-let [action (:citizen/action buyer)]
                      (if (< time end)
                        (let [[town time]
                                (trade/step town buyer action time end nil)]
                          (recur town time))
                        town)
                      town)))))
            talking
            (range 1000 41001 1000))
        entry (first (trade/ledger result))
        buyer-position (get-in (:citizen/trade-memory (citizen result :farmer))
                               [:people :weaver :position])
        seller-position (get-in (:citizen/trade-memory (citizen result :weaver))
                                [:people :farmer :position])]
    (is (= :accepted (:outcome entry)))
    (is (= 40500 (:time-ms entry)))
    (is (< (abs (- 56 (first seller-position))) 1e-8))
    (is (< (abs (- 54 (first buyer-position))) 1e-8))))

(deftest accepts-opening-ask-below-both-buyer-limits
  (let [town (d/db-with (fixture)
                        [{:citizen/id :farmer,
                          :citizen/inventory {:flax 4000}}])
        [deal] (trade/ledger (haggle town 130))]
    (is (= [:offer :accept] (mapv :action (:turns deal))))
    (is (= 126 (:coins deal)))))

(deftest accepts-final-ask-within-hard-limit
  (let [town (d/db-with (fixture)
                        [{:citizen/id :farmer, :citizen/costs {:flax 150}}])
        [deal] (trade/ledger (haggle town 150))]
    (is (= [154 126 150 140 150 nil] (mapv :coins (:turns deal))))
    (is (= :accepted (:outcome deal)))
    (is (= 150 (:coins deal)))))

(deftest scarcity-floor-uses-stock-before-sale
  (let [haggle-with-stock
          (fn [stock]
            (let [town
                    (d/db-with
                      (fixture)
                      [{:citizen/id :farmer,
                        :citizen/profession :weaver,
                        :citizen/inventory {:thread stock},
                        :citizen/costs {},
                        :citizen/trade-memory
                          {:prices {:sell {:thread {:coins 12, :quantity 1}}}}}
                       {:citizen/id :weaver,
                        :citizen/inventory {:thread 2},
                        :citizen/trade-memory
                          {:prices {:buy {:thread {:coins 6, :quantity 1}}}}}])
                  action {:seller :farmer, :good :thread, :wanted 5}
                  result (haggle town action 55)]
              [result (first (trade/ledger result))]))
        [_ below] (haggle-with-stock 19)
        [result at] (haggle-with-stock 20)]
    (is (= :rejected (:outcome below)))
    (is (= 60 (get-in below [:turns 4 :coins])))
    (is (= :accepted (:outcome at)))
    (is (= 34 (:coins at)))
    (is (= {:thread 15} (:citizen/inventory (citizen result :farmer))))
    (is (= {} (:citizen/costs (citizen result :farmer))))
    (is (= {:thread 7} (:citizen/inventory (citizen result :weaver))))
    (is (= {:thread 46} (:citizen/costs (citizen result :weaver))))))

(deftest trades-exclude-members-of-the-same-household
  (let [town (d/db-with (fixture)
                        [{:citizen/id :farmer, :citizen/household :weaver}])
        buyer (citizen town :weaver)
        stale-action {:kind :trade,
                      :seller :farmer,
                      :position [0 0],
                      :good :flax,
                      :wanted 1000}
        [result _] (trade/step town buyer stale-action 0 1000 (constantly 200))
        [other-result _] (trade/step town
                                     buyer
                                     (dissoc stale-action :seller)
                                     0
                                     1000
                                     (constantly 200))]
    (is (nil? (trade/decision town buyer 0 :flax 1000)))
    (is (empty? (trade/ledger result)))
    (is (nil? (:citizen/action (citizen result :weaver))))
    (is (nil? (:citizen/action (citizen other-result :weaver))))
    (is (= {:flax 1000} (:citizen/inventory (citizen result :farmer))))))

(defn- with-room
  [town buyer-position seller-position]
  (d/db-with town
             [{:town/room-home :room}
              {:place/id :room, :home/room {:bounds [0 0 10 10], :door [5 10]}}
              {:citizen/id :weaver, :citizen/position buyer-position}
              {:citizen/id :farmer, :citizen/position seller-position}]))

(deftest a-wall-blocks-conversation-but-the-door-allows-a-visit
  (let [town (with-room (fixture) [4 -1] [4 0.5])
        buyer (citizen town :weaver)
        action {:kind :trade,
                :seller :farmer,
                :position [4 0.5],
                :good :flax,
                :wanted 1000}
        ceiling (constantly 200)
        [walking time] (trade/step town buyer action 0 1000 ceiling)
        [arrived time] (trade/step walking
                                   (citizen walking :weaver)
                                   action
                                   time
                                   60000
                                   ceiling)
        [talking _] (trade/step arrived
                                (citizen arrived :weaver)
                                action
                                time
                                60000
                                ceiling)]
    (is (nil? (:citizen/action (citizen walking :weaver))))
    (is (neg? (second (:citizen/position (citizen walking :weaver)))))
    (is (nil? (:citizen/action (citizen arrived :weaver))))
    (is (= [4 0.5] (:citizen/position (citizen arrived :weaver))))
    (is (= :farmer (:seller (:citizen/action (citizen talking :weaver)))))))

(deftest a-wall-ends-an-active-conversation
  (let [town (with-room (fixture) [3.2 10.5] [5 10.1])
        buyer (citizen town :weaver)
        ceiling (constantly 200)
        action (trade/decision town buyer 0 :flax 1000)
        [talking _] (trade/step town buyer action 0 1000 ceiling)
        moved (d/db-with talking
                         [{:citizen/id :farmer, :citizen/position [5 9.5]}])
        buyer (citizen moved :weaver)
        [result _]
          (trade/step moved buyer (:citizen/action buyer) 1000 2000 ceiling)]
    (is (= [:lost-contact] (mapv :outcome (trade/ledger result))))
    (is (= [3.2 10.5] (:citizen/position (citizen result :weaver))))))

(deftest a-failed-lead-reopens-the-same-question-and-a-purchase-closes-it
  (let [empty-shop (d/db-with (fixture)
                              [{:citizen/id :farmer, :citizen/inventory {}}])
        action {:good :flax, :seller :farmer, :wanted 1000}
        first-try (haggle empty-shop action 200 0 (constantly calendar/day-ms))
        question (first (:question/_active-for (citizen first-try :weaver)))
        heard (d/db-with first-try
                         [[:db/add (:db/id question) :question/status
                           :answered]])
        failed (haggle (trade/wake heard (citizen heard :weaver))
                       action
                       200
                       calendar/day-ms
                       (constantly (* 2 calendar/day-ms)))
        active (:question/_active-for (citizen failed :weaver))
        supplied (haggle (d/db-with (trade/wake failed (citizen failed :weaver))
                                    [{:citizen/id :farmer,
                                      :citizen/inventory {:flax 1000}}])
                         action
                         200
                         (* 2 calendar/day-ms)
                         nil)]
    (is (= :supplier (:question/type question)))
    (is (= (interaction-id (first (trade-memories first-try :weaver)))
           (:interaction (first (:question/causes question)))))
    (is (empty? (:question/_citizen (citizen first-try :farmer))))
    (is (= #{:supplier :availability} (set (map :question/type active))))
    (is (every? #(= :open (:question/status %)) active))
    (is (= 2 (count (:question/causes (d/entity failed (:db/id question))))))
    (is (empty? (:question/_active-for (citizen supplied :weaver))))
    (is (= [:resolved :resolved]
           (mapv :question/status
             (:question/_citizen (citizen supplied :weaver)))))))

(deftest price-questions-use-expected-unit-price-instead-of-the-wallet-limit
  (let [low (d/db-with (fixture)
                       [{:citizen/id :weaver,
                         :citizen/trade-memory
                           {:expected {:buy {:flax {:coins 45,
                                                    :quantity 1000}}}}}])
        attempt (fn [db]
                  (haggle db {:seller :farmer, :good :flax, :wanted 1000} 18))
        types #(set (map :question/type
                      (:question/_active-for (citizen (attempt %) :weaver))))]
    (is (= #{:supplier} (types (fixture))))
    (is (= #{:supplier :price} (types low)))))

(deftest partial-purchases-do-not-resolve-an-outstanding-shortage
  (let [db (d/db-with (fixture)
                      [{:citizen/id :farmer, :citizen/inventory {}}
                       {:citizen/id :weaver, :citizen/inventory {:flax 700}}])
        order {:seller :farmer, :good :flax, :wanted 300}
        missing (haggle db order 100 0 (constantly calendar/day-ms))
        partial (haggle (d/db-with
                          (trade/wake missing (citizen missing :weaver))
                          [{:citizen/id :farmer, :citizen/inventory {:flax 1}}])
                        order
                        100
                        calendar/day-ms
                        (constantly (* 2 calendar/day-ms)))
        smaller (haggle (d/db-with
                          (trade/wake partial (citizen partial :weaver))
                          [{:citizen/id :farmer, :citizen/inventory {:flax 1}}])
                        (assoc order :wanted 1)
                        100
                        (* 2 calendar/day-ms)
                        nil)
        q (first (:question/_active-for (citizen partial :weaver)))]
    (is (= 701 (get (:citizen/inventory (citizen partial :weaver)) :flax)))
    (is (= 1000 (:question/target-stock q)))
    (is (= 702 (get (:citizen/inventory (citizen smaller :weaver)) :flax)))
    (is (= :open (:question/status (d/entity smaller (:db/id q)))))
    (is (= :open (:question/status q)))
    (is (empty? (:questions (learning/learn (d/db-with partial
                                                       [{:town/id :town,
                                                         :town/time-ms
                                                           (+ calendar/day-ms
                                                              180000)}])
                                            :weaver))))))

(deftest domestic-inputs-are-charged-to-the-household-need
  (let [db (fixture)
        action (trade/decision db (citizen db :weaver) 0 :flax 1000)
        result (haggle db (assoc action :domestic :garment) 140)
        receipts (:household/receipts (d/entity result
                                                [:household/id :weaver]))]
    (is (= {:clothing (- (:coins (first (trade/ledger result))))} receipts))
    (is (= :clothing
           (:memory/purpose (first (trade-memories result :weaver)))))))

(def ^:private market-time (* 12 calendar/day-ms))

(defn- unsold
  [seller good held cost]
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/position [200 124],
                        :citizen/inventory {}}
                       {:citizen/id seller,
                        :citizen/position [200 125],
                        :citizen/clothing-until-ms (* 20 calendar/day-ms),
                        :citizen/inventory {good held},
                        :citizen/costs {good cost}}])]
    (reduce (fn [db day]
              (let [time (* day calendar/day-ms)]
                (d/db-with db
                           (experience/transaction
                             (citizen db :alice)
                             (citizen db seller)
                             {:minimum 33, :good good}
                             {:buyer :alice,
                              :seller seller,
                              :good good,
                              :quantity 1,
                              :time-ms time,
                              :outcome :rejected,
                              :turns
                                [{:side :buyer, :coins 30, :time-ms time}]}))))
      db
      [1 2 3])))

(defn- open-offer
  [db seller good n ceiling]
  (first (trade/step db
                     (citizen db :alice)
                     {:kind :trade, :seller seller, :good good, :wanted n}
                     market-time
                     (+ market-time 60000)
                     (constantly ceiling))))

(defn- finish-offer
  [db]
  (loop [db db
         time market-time]
    (let [buyer (citizen db :alice)
          action (:citizen/action buyer)]
      (if (= :trade (:kind action))
        (let [[after t]
                (trade/step db buyer action time (+ market-time 60000) nil)]
          (recur after t))
        db))))

(deftest liquidation-preserves-costs-and-caps-production-until-a-normal-sale
  (let [db (unsold :robert :garment 8 3800)
        buyer (coins db :alice)
        seller (coins db :robert)
        offer #(open-offer %1 :robert :garment 1 %2)
        rejected (finish-offer (offer db 356))
        poor (set-coins db :alice 357)
        sold (finish-offer (offer poor 357))
        c (citizen sold :robert)
        expensive (d/db-with sold
                             [[:db/add (:db/id c) :citizen/trade-memory
                               (assoc-in (:citizen/trade-memory c)
                                 [:expected :buy :thread]
                                 {:coins 100, :quantity 1})]])
        worker (citizen expensive :robert)
        forecast (#'economy/proceeds expensive worker)
        recovered (with-redefs [market-time (+ market-time calendar/day-ms)]
                    (-> (set-coins expensive :alice buyer)
                        (d/db-with [{:citizen/id :alice,
                                     :citizen/trade-memory
                                       {:expected {:buy {:garment {:coins 1500,
                                                                   :quantity
                                                                     1}}}}}])
                        (offer 2000)
                        finish-offer))
        restored (citizen recovered :robert)]
    (is (= :rejected (:outcome (peek (trade/ledger rejected)))))
    (is (= 3800 (:garment (:citizen/costs (citizen rejected :robert)))))
    (is (= 357 (:coins (peek (trade/ledger sold)))))
    (is (= (trade/expected-price (citizen db :robert) :sell :garment)
           (trade/expected-price c :sell :garment)))
    (is (= 357 (trade/expected-price (citizen sold :alice) :buy :garment)))
    (is (some :memory/clearance? (trade-memories sold :robert)))
    (is (= 0 (coins sold :alice)))
    (is (= (+ 357 seller) (coins sold :robert)))
    (is (= {:garment 7} (:citizen/inventory c)))
    (is (= {:garment 3325} (:citizen/costs c)))
    (is (= 357 (:garment (:citizen/costs (citizen sold :alice)))))
    (is (> (trade/expected-price worker :sell :garment) 357))
    (is (= 357 (:garment forecast)))
    (is (not-any? #{:garment}
                  (production/ranked-jobs worker
                                          {}
                                          {}
                                          {:thread 100, :clothing-block 60}
                                          forecast
                                          0)))
    (is (= :accepted (:outcome (peek (trade/ledger recovered)))))
    (is (not (:clearance? (peek (trade/ledger recovered)))))
    (is (> (:garment (#'economy/proceeds recovered restored)) 357))
    (is (zero? (experience/clearance-discount
                 restored
                 :garment
                 (+ market-time calendar/day-ms 60000))))))

(deftest clearance-protects-reserves-at-quotation-and-settlement
  (let [db (unsold :robert :garment 8 3800)
        offer-one #(open-offer % :robert :garment 1 357)
        scarce #(d/db-with %
                           [{:citizen/id :robert,
                             :citizen/inventory {:garment 4},
                             :citizen/costs {:garment 1900}}])
        tentative (d/db-with db
                             [{:citizen/id :robert,
                               :citizen/production-plans
                                 {:day (calendar/calendar-day market-time),
                                  :plans {:alice {:good :garment,
                                                  :quantity 1,
                                                  :inputs {:thread {3 1}}}}}}])
        committed
          (fn [db]
            (let [db (d/db-with db [{:conversation/start-ms market-time}])
                  id (:e (last (d/datoms db :aevt :conversation/start-ms)))]
              (plans/accept db
                            [(citizen db :robert)]
                            :robert
                            {:goal :garment, :intent "get a garment"}
                            id
                            market-time)))]
    (is (= 357
           (:minimum (:citizen/action (citizen (offer-one tentative) :alice)))))
    (doseq [change [scarce committed]]
      (is (= 475
             (:minimum (:citizen/action (citizen (offer-one (change db))
                                                 :alice)))))
      (let [after (finish-offer (change (offer-one db)))]
        (is (= :unavailable-at-settlement
               (:outcome (peek (trade/ledger after)))))
        (is (= (coins db :alice) (coins after :alice)))))))

(deftest a-stale-balance-cannot-pay-for-an-agreed-purchase
  (let [db (unsold :robert :garment 8 3800)
        offered (open-offer db :robert :garment 1 357)
        spent (d/db-with offered [{:household/id :alice, :household/coins 1}])
        after (finish-offer spent)]
    (is (= 20000 (homes/known-balance spent (citizen spent :alice))))
    (is (= :unavailable-at-settlement (:outcome (peek (trade/ledger after)))))
    (is (= 1
           (coins after :alice)
           (homes/known-balance after (citizen after :alice))))
    (is (= (coins db :robert) (coins after :robert)))
    (is (= 8 (get-in (citizen after :robert) [:citizen/inventory :garment])))))

(deftest gross-clearance-receipts-and-tax-count-once
  (let [db (-> (unsold :robert :garment 8 3800)
               (tax/set-policy :domain :revenue {:rate 25}))
        sale (finish-offer (open-offer db :robert :garment 1 476))
        end (->
              sale
              (report/record-time (citizen sale :robert) 0 3600000 :production)
              (report/finish-day 3600000))
        totals (:rolling (report/household-economy end :robert))]
    (is (= 476 (:sales totals)))
    (is (= -119 (:revenue-tax totals)))
    (is (= 357 (:effective-rate totals)))))

(deftest an-onion-seller-can-hold-out-after-a-normal-sale
  (let [db (unsold :joan :onions 60000 660)
        held (d/db-with db
                        (experience/transaction (citizen db :alice)
                                                (citizen db :joan)
                                                {:good :onions}
                                                {:buyer :alice,
                                                 :seller :joan,
                                                 :good :onions,
                                                 :quantity 3000,
                                                 :time-ms (- market-time
                                                             calendar/day-ms),
                                                 :coins 33,
                                                 :outcome :accepted}))
        sell #(finish-offer (open-offer % :joan :onions 3000 30))]
    (is (= :rejected (:outcome (peek (trade/ledger (sell held))))))
    (is (= :accepted (:outcome (peek (trade/ledger (sell db))))))))


(deftest full-buyer-pack-does-not-reset-seller-history
  (let [db (d/db-with (unsold :robert :garment 8 3800)
                      [{:citizen/id :alice, :citizen/inventory {:garment 25}}])
        after (finish-offer (open-offer db :robert :garment 1 357))]
    (is (= :cancelled (:outcome (peek (trade/ledger after)))))
    (is (= 1/4
           (experience/clearance-discount (citizen after :robert)
                                          :garment
                                          (+ market-time 60000))))))

(defn- workshop-trip
  []
  (d/db-with (town/initial-town :exploration)
             [{:citizen/id :joan,
               :citizen/position [90.0 144.0],
               :citizen/action {:kind :trade,
                                :activity :shopping,
                                :started-ms 0,
                                :workshop :will-home,
                                :position [160.0 144.0],
                                :production-target :cloth,
                                :good :flax,
                                :wanted 400,
                                :plan [{:good :thread, :missing {:flax 400}}]}}
              {:citizen/id :will, :citizen/position [180.0 144.0]}]))

(defn- continue-trip
  [db time]
  (let [buyer (citizen db :joan)]
    (first (economy/trade-step db
                               buyer
                               (:citizen/action buyer)
                               time
                               (+ time 100)
                               db))))

(deftest a-workshop-walk-reconsiders-a-new-observation-once
  (let [checks (atom [])
        forecast [{:good :thread, :missing {:flax 200}}]]
    (with-redefs [economy/purchase-plan
                    (fn [_ _ time _] (swap! checks conj time) forecast)]
      (let [walk (-> (workshop-trip)
                     (continue-trip 0)
                     (continue-trip 100))
            changed (d/db-with walk
                               [{:citizen/id :joan,
                                 :citizen/inventory {:flax 200}}])
            buyer (citizen changed :joan)
            boundary (first (economy/trade-step changed
                                                buyer
                                                (:citizen/action buyer)
                                                200
                                                200
                                                nil))
            after (-> boundary
                      (continue-trip 200)
                      (continue-trip 300))]
        (is (= [200] @checks))
        (is (= forecast (get-in (citizen after :joan) [:citizen/action :plan])))
        (is (< 90.0 (first (:citizen/position (citizen after :joan)))))))))

(deftest an-obsolete-order-stops-before-contact-or-arrival
  (let [db (workshop-trip)]
    (with-redefs [economy/purchase-plan (constantly nil)]
      (doseq [change [{:citizen/id :will, :citizen/position [91.0 144.0]}
                      {:citizen/id :joan, :citizen/position [160.0 144.0]}]]
        (let [after (continue-trip (d/db-with db [change]) 100)
              buyer (citizen after :joan)]
          (is (nil? (:citizen/action buyer)))
          (is (empty? (get-in buyer [:citizen/trade-memory :missed])))))
      (is (nil? (:citizen/action (citizen (continue-trip db calendar/day-ms)
                                          :joan)))))))

(deftest workshop-orders-reconsider-published-taxes-and-expiring-sales
  (let [db (workshop-trip)
        taxed (tax/set-policy db :domain :socage {:rate 100, :goods #{:cloth}})
        buyer (citizen db :joan)
        id (:db/id buyer)
        week (* 7 calendar/day-ms)
        recent (d/db-with db
                          [{:memory/type :trade,
                            :memory/role :seller,
                            :memory/citizen id,
                            :memory/trade-at [id 10],
                            :memory/occurred-ms 10}
                           {:db/id id,
                            :citizen/action (assoc (:citizen/action buyer)
                                              :started-ms week)}])]
    (with-redefs [economy/purchase-plan (constantly nil)]
      (is (nil? (:citizen/action (citizen (continue-trip taxed 100) :joan))))
      (is (some? (:citizen/action (citizen (continue-trip recent (+ week 10))
                                           :joan))))
      (is (nil? (:citizen/action (citizen (continue-trip recent (+ week 11))
                                          :joan)))))))

(deftest a-new-inquiry-can-change-demand-without-changing-a-contact
  (let [db (workshop-trip)
        id (:db/id (citizen db :joan))
        asked (d/db-with db
                         [{:memory/type :trade,
                           :memory/role :seller,
                           :memory/outcome :out-of-stock,
                           :memory/good :cloth,
                           :memory/citizen id,
                           :memory/trade-at [id 100],
                           :memory/occurred-ms 100}])]
    (with-redefs [economy/purchase-plan (constantly nil)]
      (is (some? (:citizen/action (citizen (continue-trip db 100) :joan))))
      (is (nil? (:citizen/action (citizen (continue-trip asked 100) :joan)))))))
