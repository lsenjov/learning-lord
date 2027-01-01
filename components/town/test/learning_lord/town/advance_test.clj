(ns learning-lord.town.advance-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.conversation :as conversation]
            [learning-lord.town.supply :as supply]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.household :as home]
            [learning-lord.town.inspection :as inspection]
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

(deftest advance-settlement-preserves-tax-paid-to-estate-buyer
  (let [db (-> (sim/initial-town)
               (d/db-with [{:household/id :lord,
                            :household/profession :lord,
                            :household/coins 10000}
                           {:citizen/id :edith, :citizen/household :lord}])
               (tax/set-policy :domain :revenue {:rate 25}))
        accepted (advance/accept db terms 0)
        settled (advance/settle accepted (:id (order accepted)) 12 100)]
    (is (= 9864 (household-coins settled :lord)))
    (is (= 20136 (household-coins settled :alice)))))

(deftest market-records-each-advance-sale-at-settlement
  (let [accepted (advance/accept (sim/initial-town) terms 0)
        id (:id (order accepted))
        partial (advance/settle accepted id 5 100)
        market (inspection/refresh-market partial nil)
        day-two (* 18 3600000)
        finished (-> partial
                     (advance/settle id 3 day-two)
                     (advance/settle id 99 (inc day-two))
                     (d/db-with [{:town/id :town,
                                  :town/time-ms (inc day-two)}]))
        updated (inspection/refresh-market finished market)
        sales (trade/ledger finished)
        buyer #(d/entity % [:citizen/id :edith])]
    (is (empty? (trade/ledger accepted)))
    (is (= [[100 5 75] [day-two 3 45] [(inc day-two) 4 61]]
           (mapv (juxt :time-ms :quantity :coins) sales)))
    (is (every? #(= [:accepted :edith :alice :cloth]
                    ((juxt :outcome :buyer :seller :good) %))
                sales))
    (is (every? #(= {:id id,
                     :accepted-ms 0,
                     :quantity 12,
                     :coins 181,
                     :deadline-ms 86400000}
                    (:agreement %))
                sales))
    (is (= (advance/pending accepted (buyer accepted))
           (advance/pending finished (buyer finished))))
    (is (= [[5 75 15 15 15 {}] [7 106 106/7 15 61/4 {}]]
           (mapv (juxt :units :coins :average :low :high :failures)
             (inspection/market-days updated :cloth))))
    (is (= (reverse sales) (get-in updated [:recent :cloth])))
    (is (= updated (inspection/refresh-market finished updated)))))

(deftest zero-coin-instalments-still-count-the-units-sold
  (let [accepted (advance/accept (sim/initial-town) (assoc terms :coins 1) 0)
        id (:id (order accepted))
        settled (-> accepted
                    (advance/settle id 1 100)
                    (advance/settle id 11 200))]
    (is (= [[1 0] [11 1]]
           (mapv (juxt :quantity :coins) (trade/ledger settled))))))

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
    (is (= [[0 12] [5 7] [5 0]]
           (mapv (fn [snapshot]
                   (let [market (inspection/refresh-market snapshot nil)]
                     ((juxt :units :unfulfilled)
                       (peek (inspection/market-days market :cloth)))))
             [accepted partial expired])))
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
    (is (= [[12 181]] (mapv (juxt :quantity :coins) (trade/ledger settled))))
    (is (= (- (household-coins db buyer-household) 181)
           (household-coins settled buyer-household)))
    (is (= (+ (household-coins db seller-household) 136)
           (household-coins settled seller-household)))
    (is (= 45 (:town/treasury (d/entity settled [:town/id :town]))))
    (is (= settled (advance/expire settled 86400000)))))

(defn- resident [db id] (d/entity db [:citizen/id id]))
(defn- chest [db] (d/entity db [:place/id :alice-chest]))

(defn- at-chest
  [db id fields]
  (let [actor (resident db id)]
    (d/db-with db
               [(assoc fields
                  :db/id (:db/id actor)
                  :citizen/position
                    (home/collection-position db actor (chest db)))])))

(defn- fulfil
  [db needs]
  (let [alice (resident db :alice)
        action (advance/delivery db alice 500 needs)]
    (advance/fulfil db alice action 500 needs)))

(deftest delivery-is-fifo-and-respects-essentials-and-free-space
  (let [db (-> (sim/initial-town)
               (advance/accept terms 0)
               (advance/accept (assoc terms :buyer :robert) 0)
               (at-chest :alice {:citizen/inventory {:cloth 16}}))
        full (d/db-with db
                        [{:db/id (:db/id (chest db)),
                          :chest/inventory {:flax 100000}}])
        partial (fulfil db {:needs {:cloth 2}})
        delivered (fulfil partial {:ingredients {:cloth {1 2}}})]
    (is (nil? (advance/delivery full (resident full :alice) 500 {})))
    (is (zero? (:available (availability/sale-stock db
                                                    (resident db :alice)
                                                    :cloth
                                                    :choose
                                                    nil))))
    (is (= [[:edith 12] [:robert 2]]
           (mapv (juxt :buyer :fulfilled) (advance/orders delivered))))
    (is (= 2 (get (:citizen/inventory (resident delivered :alice)) :cloth)))
    (is (= 1680 (:chest/reserved-grams (chest delivered))))))

(deftest paid-goods-survive-expiry-and-are-collected-in-loads
  (let [db (-> (sim/initial-town)
               (advance/accept terms 0)
               (at-chest :alice {:citizen/inventory {:cloth 8}})
               (fulfil {})
               (advance/expire 86400000)
               (at-chest :edith {:citizen/inventory {:flax 24520}}))
        visit (fn [town]
                (first (advance/visit town
                                      (resident town :edith)
                                      {:order (:id (order db))}
                                      86400001
                                      86400002
                                      nil)))
        first-load (visit db)
        last-load (visit (at-chest first-load
                                   :edith
                                   {:citizen/inventory {}, :citizen/costs {}}))]
    (is (= 12 (advance/expected db (resident db :edith) :cloth)))
    (is (= 4 (advance/expected first-load (resident first-load :edith) :cloth)))
    (is (= 4 (:collected (order first-load))))
    (is (= 480 (:chest/reserved-grams (chest first-load))))
    (is (= 8 (:collected (order last-load))))
    (is (= [[8 120]] (mapv (juxt :quantity :coins) (trade/ledger last-load))))
    (is (empty? (advance/pending last-load (resident last-load :edith))))
    (is (zero? (:chest/reserved-grams (chest last-load))))
    (is (= 120
           (reduce +
             (map #(get-in (resident % :edith) [:citizen/costs :cloth])
               [first-load last-load]))))))

(deftest simulation-expires-at-deadline
  (let [db (advance/accept (sim/initial-town) terms 0)
        before (d/db-with db [{:town/id :town, :town/time-ms 86399999}])
        after (sim/advance before 1)]
    (is (identical? db (advance/settle db (:id (order db)) 1 86400000)))
    (is (= :expired (:status (order after))))))

(deftest orders-cannot-take-a-needed-replacement-garment
  (let [db (-> (sim/initial-town)
               (advance/accept (assoc terms
                                 :good :woollen-garment
                                 :quantity 1)
                               0)
               (at-chest :alice
                         {:citizen/inventory {:woollen-garment 1},
                          :citizen/clothing-until-ms 100}))]
    (is (some? (order db)))
    (is (nil? (advance/delivery db (resident db :alice) 500 {})))))

(deftest sales-cannot-use-the-inputs-of-a-housemates-essential-plan
  (let [db (-> (sim/initial-town)
               (advance/accept (assoc terms
                                 :good :thread
                                 :quantity 5)
                               0)
               (at-chest :alice
                         {:citizen/inventory {:thread 10},
                          :citizen/production-plans
                            {:day (calendar/calendar-day 0),
                             :plans {:hugh {:inputs {:thread {1 5}}}}}}))]
    (is (zero? (:available (availability/sale-stock db
                                                    (resident db :alice)
                                                    :thread
                                                    :choose
                                                    nil))))
    (is (zero? (:available (availability/actual-sale-stock db
                                                           (resident db :alice)
                                                           :thread
                                                           nil
                                                           nil))))))

(deftest announced-order-ingredients-come-before-sales
  (let [db (at-chest (sim/initial-town)
                     :alice
                     {:citizen/inventory {:thread 10},
                      :citizen/production-plans
                        {:day (calendar/calendar-day 0),
                         :plans {:hugh {:inputs {:thread {3/2 7}}}}}})]
    (is (= 3
           (:available (availability/sale-stock db
                                                (resident db :alice)
                                                :thread
                                                :choose
                                                nil))))))

(defn- approach
  [db]
  (let [seller (resident db :alice)]
    (d/db-with db
               [{:citizen/id :edith,
                 :citizen/position (:citizen/position seller),
                 :citizen/activity :shopping}
                {:citizen/id :alice,
                 :citizen/activity :idle,
                 :citizen/inventory {:thread 36}}])))

(defn- finish-talk
  [db start]
  (loop [db (conversation/advance db [] start (constantly false))
         left 10]
    (let [active (conversation/active db)]
      (if (and (seq active) (pos? left))
        (recur (conversation/advance db
                                     active
                                     (:due-ms (:v (first active)))
                                     (constantly false))
               (dec left))
        db))))

(defn- ask
  [db n]
  (let [action {:kind :trade,
                :good :cloth,
                :wanted n,
                :seller :alice,
                :activity :shopping}
        db (d/db-with db [{:citizen/id :edith, :citizen/action action}])]
    (loop [db db
           t 0]
      (let [buyer (resident db :edith)
            task (:citizen/action buyer)]
        (if (and (= :trade (:kind task)) (< t 200000))
          (let [[db until]
                  (trade/step db buyer task t 200000 (constantly 5000))]
            (recur db until))
          (finish-talk db t))))))

(deftest a-stockout-can-become-a-negotiated-order
  (let [db (approach (sim/initial-town))
        agreed (ask db 12)
        o (order agreed)]
    (is (= [:edith :alice :cloth 12 :active]
           ((juxt :buyer :seller :good :quantity :status) o)))
    (is (= 12 (advance/expected agreed (resident agreed :edith) :cloth)))
    (is (= (- (household-coins db :edith) (:coins o 0))
           (household-coins agreed :edith)))
    (is (<= 86400000 (- (:deadline-ms o 0) (:accepted-ms o 0)) (* 7 86400000)))
    (is (= 12
           (get-in (supply/forecast agreed (resident agreed :edith) 0)
                   [:tomorrow :cloth])))
    (is (nil? (get-in (resident agreed :edith) [:citizen/inventory :cloth])))))

(deftest an-immediate-sale-leaves-only-the-shortfall-for-negotiation
  (let [db (-> (sim/initial-town)
               approach
               (d/db-with [{:place/id :alice-chest,
                            :chest/inventory {:cloth 2}}]))
        agreed (ask db 12)]
    (is (= 10 (:quantity (order agreed))))
    (is (= 2 (get-in (resident agreed :edith) [:citizen/action :quantity])))
    (is (= 12
           (get-in (supply/forecast agreed (resident agreed :edith) 0)
                   [:tomorrow :cloth])))))

(deftest an-unreachable-check-allows-replacement-without-destroying-ownership
  (let [paid (-> (sim/initial-town)
                 (advance/accept terms 0)
                 (at-chest :alice {:citizen/inventory {:cloth 12}})
                 (fulfil {}))
        buyer (resident paid :edith)
        task (advance/collection paid buyer 86400000)
        blocked (d/db-with paid [[:db/retractEntity (:db/id (chest paid))]])
        [checked _] (advance/visit blocked
                                   (resident blocked :edith)
                                   task
                                   86400000
                                   86400001
                                   nil)]
    (is (= :check-order (:kind task)))
    (is (= 12 (advance/expected paid buyer :cloth)))
    (is (zero? (advance/expected checked (resident checked :edith) :cloth)))
    (is (= [12 0 181] ((juxt :fulfilled :collected :paid) (order checked))))))

(deftest idle-checks-retry-unreachable-orders-after-a-day
  (let [db (advance/accept (sim/initial-town)
                           (assoc terms :deadline-ms (* 2 calendar/day-ms))
                           0)
        at (* 4 3600000)
        task (advance/idle-check db (resident db :edith) at)
        blocked (d/db-with db [[:db/retractEntity (:db/id (chest db))]])
        [checked _]
          (advance/visit blocked (resident blocked :edith) task at (inc at) nil)
        retry #(advance/idle-check checked (resident checked :edith) %)
        tomorrow (+ at calendar/day-ms)]
    (is (nil? (retry (dec tomorrow))))
    (is (= task (retry tomorrow)))))

(deftest proximity-does-not-reveal-a-delivery
  (let [db (-> (sim/initial-town)
               (advance/accept terms 0)
               (at-chest :alice {:citizen/inventory {:cloth 3}})
               (fulfil {})
               (at-chest :edith {}))
        id (:id (order db))
        known (advance/observe db id 3600000)
        collect #(advance/collection %1 (resident %1 :edith) %2)]
    (is (nil? (collect db 3600000)))
    (is (= id (:order (collect known 3600000))))
    (is (= id (:order (collect db (:deadline-ms terms)))))))

(deftest idle-checks-wait-four-hours-after-acceptance-or-observation
  (let [db (-> (sim/initial-town)
               (advance/accept terms 0)
               (at-chest :edith {}))
        wait (* 4 3600000)
        check #(advance/idle-check %1 (resident %1 :edith) %2)
        task (check db wait)
        id (:id (order db))
        [empty-visit]
          (advance/visit db (resident db :edith) task wait (inc wait) nil)
        supplied (-> db
                     (at-chest :alice {:citizen/inventory {:cloth 3}})
                     (fulfil {}))
        [partial] (advance/visit supplied
                                 (resident supplied :edith)
                                 task
                                 wait
                                 (inc wait)
                                 nil)]
    (is (nil? (check db (dec wait))))
    (is (= id (:order task)))
    (is (= task (check supplied wait)))
    (is (= 3 (:collected (order partial))))
    (doseq [checked [empty-visit partial (advance/observe db id wait)]]
      (is (nil? (check checked (dec (* 2 wait)))))
      (is (= id (:order (check checked (* 2 wait))))))))

(deftest a-final-report-on-the-way-only-ends-an-empty-trip
  (let [db (advance/accept (sim/initial-town) terms 0)
        time (:deadline-ms terms)
        task (advance/idle-check db (resident db :edith) (dec time))
        walking (d/db-with db [{:citizen/id :edith, :citizen/action task}])
        resume (fn [town]
                 (let [heard (-> town
                                 (advance/expire time)
                                 (advance/observe (:order task) time))]
                   (advance/visit heard
                                  (resident heard :edith)
                                  task
                                  time
                                  (inc time)
                                  (fn [b _ _ _ end] [b end]))))
        [stopped at] (resume walking)
        [continuing until] (resume
                             (advance/settle walking (:order task) 1 1000))]
    (is (nil? (:citizen/action (resident stopped :edith))))
    (is (= time at))
    (is (= task (:citizen/action (resident continuing :edith))))
    (is (= (inc time) until))))

(deftest idle-checks-prefer-the-earliest-eligible-deadline
  (let [db (-> (sim/initial-town)
               (advance/accept (update terms :deadline-ms inc) 0)
               (advance/accept terms 0)
               (advance/accept terms 0))
        [later first-due second-due] (sort-by :id (advance/orders db))
        check #(:order (advance/idle-check % (resident % :edith) (* 4 3600000)))
        checked (advance/observe db (:id first-due) 3600000)]
    (is (= (:id first-due) (check db)))
    (is (= (:id second-due) (check checked)))
    (is (= (:id later)
           (check (advance/observe checked (:id second-due) 3600000))))))

(deftest acceptance-checks-room-across-housemates
  (let [db (advance/accept (sim/initial-town)
                           (assoc terms
                             :good :planks
                             :quantity 6)
                           0)
        second-order (assoc terms
                       :good :planks
                       :quantity 6
                       :buyer :robert
                       :seller :hugh)]
    (is (= 1 (count (advance/orders db))))
    (is (identical? db (advance/accept db second-order 0)))))

(deftest reserving-existing-stock-does-not-need-more-space
  (let [store {:place/id :chest,
               :place/kind :chest,
               :chest/inventory {:cloth 2, :flax 99760}}
        prior [{:chest :chest, :good :cloth, :quantity 1, :fulfilled 0}]]
    (is (advance/room-for? store prior :cloth 1))
    (is (not (advance/room-for? store prior :cloth 2)))))
