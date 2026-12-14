(ns learning-lord.town.trade-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.learning :as learning]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.tax :as tax]))

(defn- citizen [town id] (d/entity town [:citizen/id id]))

(defn- coins [town id] (:household/coins (d/entity town [:household/id id])))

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

(defn- haggle
  ([town ceiling]
   (haggle town
           (trade/decision town (citizen town :weaver) 0 :flax 1000)
           ceiling))
  ([town action ceiling]
   (loop [town town
          action action
          time 0]
     (if action
       (let [[town time] (trade/step town
                                     (citizen town :weaver)
                                     action
                                     time
                                     60000
                                     (constantly ceiling))]
         (recur town (:citizen/action (citizen town :weaver)) time))
       town))))

(deftest sale-and-sleep
  (let [result (haggle (fixture) 140)
        buyer (citizen result :weaver)
        seller (citizen result :farmer)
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
    (is (nil? (trade/decision result buyer 60000 :flax 1000)))
    (let [awake (trade/wake result buyer)]
      (is (trade/decision awake (citizen awake :weaver) 60000 :flax 1000)))))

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
    (is (= [:farmer] (mapv :seller (trade/ledger result))))))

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
    (is (= [:out-of-stock] (mapv :outcome (trade/ledger result))))))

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
    (is (empty? (:turns (first (trade/ledger result)))))))

(deftest wallet-limits-lot-before-first-offer
  (let [town (d/db-with (fixture)
                        [{:household/id :weaver, :household/coins 10}])
        result (haggle town 200)
        entry (first (trade/ledger result))]
    (is (= :accepted (:outcome entry)))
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
        observations (fn [role]
                       (filter #(= :trade-quote (:observation/activity %))
                         (:observation/_citizen (citizen result role))))]
    (is (= 3 (count (observations :weaver))))
    (is (= 2 (count (observations :farmer))))
    (is (= 7/50 (trade/latest-asking-price (citizen result :weaver) :flax)))))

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
