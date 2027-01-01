(ns learning-lord.town.market-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.household :as homes]
            [learning-lord.town.market :as market]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.treasury :as treasury]))

(def open 7200000)
(def close 14400000)

(defn- person [db id] (d/entity db [:citizen/id id]))

(deftest a-public-square-with-discoverable-hours
  (let [db (sim/initial-town)
        square (first (filter #(= :market-square (:id %)) (sim/places db)))]
    (is (= [576.0 550.0] (:position square)))
    (is (= [8 10] (:hours square)))
    (is (= square
           (get-in (person db :alice)
                   [:citizen/discovered-places :market-square])))
    (is (nil? (get-in (person db :agnes)
                      [:citizen/discovered-places :market-square])))
    (is (= square
           (get-in (sim/sight db (:position square) (person db :agnes))
                   [:citizen/discovered-places :market-square])))
    (is (nil? (d/entity (sim/initial-town :economy)
                        [:place/id :market-square])))))

(deftest market-attendance-uses-personal-knowledge
  (let [db (sim/initial-town)
        choose (fn [db id time] (market/nomination db (person db id) time))
        target (choose db :hugh open)
        trip (market/depart db (person db :hugh) target open)
        arrived (d/db-with trip
                           [{:citizen/id :hugh,
                             :citizen/position (:position target)}])]
    (is (:representative? target))
    (is (:representative? (choose db :alice open)))
    (is (nil? (choose db :hugh 0)))
    (is (nil? (choose db :hugh (dec close))))
    (is (nil? (choose db :will open)))
    (is (:representative? (choose trip :alice open)))
    (is (nil? (choose trip :hugh open)))
    (is (choose (market/leave trip (person trip :hugh)) :hugh open))
    (is (nil?
          (choose (market/leave arrived (person arrived :hugh)) :hugh open)))
    (is (:representative?
          (choose (market/leave arrived (person arrived :hugh)) :alice open)))
    (is (not (market/present? trip (person trip :hugh) open)))
    (is (market/representative? arrived (person arrived :hugh) open))
    (is (not (market/representative? arrived (person arrived :hugh) close)))
    (is (empty? (trade/ledger arrived)))))

(deftest departure-checks-cover-the-market-arrival-window
  (let [db (sim/initial-town)
        hugh (person db :hugh)
        citizen (assoc (into {} hugh) :citizen/position [0.0 0.0])
        distance 1000.0
        speed 1.0
        window-open (- open 300000)
        path-distance (fn [_ from _] (+ distance (first from)))
        check (with-redefs [navigation/path-distance path-distance]
                (market/departure-check-ms db citizen 0))
        moved (assoc citizen :citizen/position [(* 0.0014 speed check) 0.0])]
    (is (= (long (Math/ceil (/ (- window-open (/ distance 0.0014))
                               (+ 1 speed))))
           check))
    (is (< check (market/closing-time check)))
    (is (with-redefs [navigation/path-distance path-distance]
          (market/shopping-trip db moved check nil)))))

(deftest departure-checks-skip-ineligible-market-visits
  (let [db (sim/initial-town)
        hugh (person db :hugh)
        hugh (into {} hugh)
        no-market (sim/initial-town :economy)
        unknown (assoc hugh :citizen/discovered-places {})
        no-household (assoc hugh :citizen/household nil)
        visited (assoc hugh
                  :citizen/market-shopping-day (calendar/calendar-day 0))]
    (is (nil? (market/departure-check-ms db unknown 0)))
    (is (nil? (market/departure-check-ms no-market hugh 0)))
    (is (nil? (market/departure-check-ms db no-household 0)))
    (is (nil? (market/departure-check-ms db visited 0)))
    (is (nil? (market/departure-check-ms db hugh open)))
    (is (nil? (market/departure-check-ms db hugh close)))))

(deftest cancelling-before-arrival-does-not-teach-market-failure
  (let [db (sim/initial-town)
        hugh (person db :hugh)
        target (market/nomination db hugh open)]
    (doseq [target [target
                    (assoc target
                      :representative? false
                      :order {:good :cloth, :seller :joan})]]
      (let [trip (market/depart db hugh target open)
            ended (market/finish-trip trip (person trip :hugh) open)
            returned (person ended :hugh)]
        (is (= (:citizen/trade-memory hugh) (:citizen/trade-memory returned)))
        (is (market/nomination ended returned open))))))

(defn- attending
  [time]
  (let [db (sim/initial-town)
        p (person db :edith)
        db (d/db-with
             db
             (into [{:town/id :town, :town/time-ms time}]
                   (for [{:keys [e]} (d/datoms db :aevt :citizen/id)]
                     (if (= e (:db/id p))
                       {:db/id e,
                        :citizen/position (:place/position market/square),
                        :citizen/hydration [900 time]}
                       {:db/id e, :citizen/idle-until-ms (+ close 100000)}))))]
    (market/depart db
                   (person db :edith)
                   (market/nomination db (person db :edith) time)
                   time)))

(deftest market-waits-still-end-on-an-exact-deadline
  (let [start (- close 3000)
        waiting (sim/advance (attending start) 1000)
        step @#'sim/market-step
        times (atom [])
        run (fn [db]
              (with-redefs [sim/market-step
                              (fn [town citizen action time end]
                                (swap! times conj time)
                                (step town citizen action time end))]
                (#'sim/advance-citizen
                 db
                 [:citizen/id :edith]
                 (- close 2000)
                 (- close 1000))))]
    (is (:citizen/market (person (run waiting) :edith)))
    (is (= [(- close 2000)] @times))
    (let [hungry (d/db-with waiting
                            [{:citizen/id :edith,
                              :citizen/energy-deadline-ms (- close 1000)}])]
      (is (nil? (:citizen/market (person (run hungry) :edith))))
      (is (= (- close 1000) (last @times))))))

(deftest a-visit-ends-at-closing-or-when-thirsty
  (let [db (attending (- close 2000))
        waiting (sim/advance db 1000)
        thirsty (d/db-with waiting
                           [{:citizen/id :edith,
                             :citizen/hydration [300 (- close 1000)]}])
        after (sim/advance db 4000)]
    (is (= :at-market (:citizen/activity (person waiting :edith))))
    (is (nil? (:citizen/market (person after :edith))))
    (is (nil? (:citizen/market (person (sim/advance thirsty 999) :edith))))
    (is (empty? (trade/ledger after)))))

(deftest personal-market-trip-outcomes-guide-buyers-and-sellers
  (let [initial (sim/initial-town)
        seller-target {:kind :market,
                       :position (:place/position market/square),
                       :representative? true}
        seller-trip
          (market/depart initial (person initial :edith) seller-target open)
        seller-trip (d/db-with seller-trip
                               [{:citizen/id :edith,
                                 :citizen/market
                                   (assoc (:citizen/market (person seller-trip
                                                                   :edith))
                                     :trip {:started-ms open,
                                            :sales 0,
                                            :proceeds 0,
                                            :sold {},
                                            :load {:cloth 1},
                                            :representative? true})}])
        seller-trip (d/db-with seller-trip
                               [{:citizen/id :edith,
                                 :citizen/position (:place/position
                                                     market/square)}])
        sold (market/record-sale seller-trip
                                 (person seller-trip :edith)
                                 :cloth
                                 1
                                 24)
        finished (market/finish-trip sold (person sold :edith) (+ open 60000))
        attendance (get-in (person finished :edith)
                           [:citizen/trade-memory :market :attendance])
        buyer (person initial :alice)
        order {:kind :trade, :good :cloth, :seller :joan, :wanted 1}
        market-buyer (d/db-with
                       initial
                       [{:citizen/id :alice,
                         :citizen/trade-memory
                           {:market {:goods {:cloth {:purchase 2,
                                                     :missed-market 1,
                                                     :suppliers
                                                       {:joan {:purchase 2,
                                                               :last {:time-ms
                                                                        0}}},
                                                     :last {:time-ms 0}}}}}}])
        visiting (market/shopping-trip market-buyer
                                       (person market-buyer :alice)
                                       (- open 300000)
                                       order)
        no-evidence (market/shopping-trip initial buyer (- open 300000) order)]
    (is (= 1 (:trips attendance)))
    (is (= 1 (:sales attendance)))
    (is (= 24 (:proceeds attendance)))
    (is (= 0 (:unsold attendance)))
    (is (= {} (get-in attendance [:last :unsold])))
    (is (false? (get-in attendance [:last :unsold?])))
    (is (= order (:order visiting)))
    (is (nil? no-evidence))))

(deftest a-market-order-that-finds-nobody-is-remembered-as-a-miss
  (let [initial (sim/initial-town)
        target {:kind :market,
                :position (:place/position market/square),
                :order {:kind :trade, :good :cloth, :seller :joan, :wanted 1}}
        trip
          (market/depart initial (person initial :alice) target (* 7 3600000))
        arrived (d/db-with trip
                           [{:citizen/id :alice,
                             :citizen/position (:position target)}])
        ended (market/finish-trip arrived (person arrived :alice) open)]
    (is (= 1
           (get-in (person ended :alice)
                   [:citizen/trade-memory :market :goods :cloth
                    :missed-market])))
    (is (= :missed-market
           (get-in (person ended :alice)
                   [:citizen/trade-memory :market :goods :cloth :last
                    :outcome])))))

(defn- with-stall
  [db id good n]
  (let [chest (first (homes/stores db (person db id)))]
    (let [db (d/db-with db
                        [{:db/id (:db/id chest),
                          :chest/inventory {good n},
                          :chest/costs {good 1}}
                         {:citizen/id id,
                          :citizen/market {:day 1, :representative? true},
                          :citizen/position [576.0 550.0],
                          :citizen/activity :at-market,
                          :citizen/action (assoc (market/wait-action open)
                                            :started-ms open),
                          :citizen/hydration [900 open]}])]
      (d/db-with db
                 [{:citizen/id id,
                   :citizen/home-memory (homes/home-memory db
                                                           (person db id))}]))))

(defn- buy
  [db buyer good quantity]
  (let [action (trade/market-decision db
                                      (person db buyer)
                                      (sim/time-ms db)
                                      good
                                      quantity)]
    (-> db
        (d/db-with [{:citizen/id buyer,
                     :citizen/action action,
                     :citizen/activity :shopping}])
        (sim/advance 60000))))

(deftest local-buyers-have-the-first-market-interval
  (let [initial (sim/initial-town)
        db (-> initial
               (d/db-with (cons {:town/id :town, :town/time-ms open}
                                (for [{:keys [e v]}
                                        (d/datoms initial :aevt :citizen/id)
                                      :when (not= :alice v)]
                                  {:db/id e, :citizen/idle-until-ms close})))
               (with-stall :alice :flax 4000)
               (d/db-with [{:citizen/id :alice,
                            :citizen/inventory {:flax 4000},
                            :citizen/action {:kind :market,
                                             :open-ms open,
                                             :close-ms close,
                                             :position (:place/position
                                                         market/square)}}]))
        waiting (sim/advance db 1000)
        later (sim/advance waiting 350000)]
    (is (= :at-market (:citizen/activity (person waiting :alice))))
    (is (empty? (trade/negotiating waiting)))
    (is (= :caravan (:buyer (first (trade/ledger later)))))))

(deftest sell-buy-and-talk-during-one-visit
  (let [initial (sim/initial-town)
        db (-> initial
               (d/db-with (cons {:town/id :town, :town/time-ms open}
                                (for [{:keys [e v]}
                                        (d/datoms initial :aevt :citizen/id)
                                      :when (not (#{:edith :alice :joan} v))]
                                  {:db/id e, :citizen/idle-until-ms close})))
               (with-stall :alice :cloth 4)
               (with-stall :joan :flax 4000)
               (with-stall :edith :garment 2)
               (d/db-with [{:citizen/id :edith,
                            :citizen/trade-memory
                              {:expected {:buy {:cloth {:quantity 1,
                                                        :coins 70}}}}}])
               (buy :edith :cloth 1)
               (buy :alice :flax 1000))
        later (sim/advance db 1200000)
        alice (person later :alice)]
    (is (= [[:alice :edith :cloth :accepted true]
            [:joan :alice :flax :accepted true]]
           (mapv (juxt :seller :buyer :good :outcome :market?)
             (trade/ledger db))))
    (is (= 1000 (get-in (person db :alice) [:citizen/inventory :flax])))
    (is (= 1 (get-in (person db :edith) [:citizen/inventory :cloth])))
    (is (market/representative? later alice (sim/time-ms later)))
    (is (some #(and (= :market-square
                       (get-in % [:conversation/location :landmark]))
                    (seq (:conversation/turns %)))
              (:conversation/_members alice)))))

(deftest an-urgent-need-preempts-the-final-turn
  (let [db (-> (sim/initial-town)
               (with-stall :alice :cloth 5)
               (with-stall :edith :garment 2))
        order (trade/market-decision db (person db :edith) open :cloth 1)
        [started]
          (trade/step db (person db :edith) order open open (constantly 1000))
        action (assoc (:citizen/action (person started :edith))
                 :turns [{:side :seller, :coins 1}]
                 :next-turn (+ open 900))]
    (doseq [id [:alice :edith]]
      (let [thirsty (d/db-with started
                               [{:citizen/id id,
                                 :citizen/hydration [300 (+ open 500)]}])
            [after at] (#'sim/market-trade-step
                        thirsty
                        (person thirsty :edith)
                        action
                        open
                        (+ open 1000))]
        (is (= (+ open 500) at))
        (is (= :cancelled (:outcome (peek (trade/ledger after)))))
        (is (= 5
               (:cloth (homes/storage-total after
                                            (person after :alice)
                                            :chest/inventory))))))))

(deftest a-provisioner-can-find-a-new-supplier-at-the-square
  (let [db (-> (sim/initial-town)
               (with-stall :edith :cloth 2)
               (with-stall :alice :potatoes 4000)
               (d/db-with [{:citizen/id :edith,
                            :citizen/discovered-places {},
                            :citizen/trade-memory
                              {:people {:alice {:goods #{:cloth}}}},
                            :citizen/inventory {:roots 600},
                            :citizen/restocking? true}]))
        buyer (person db :edith)
        action (trade/decision db buyer open :potatoes 1000)]
    (is (#'sim/provisioning? db buyer open))
    (is (= [:alice :potatoes true] ((juxt :seller :good :market?) action)))))

(deftest an-accepted-offer-before-closing-survives-a-long-step
  (let [start (- close 900)
        initial (sim/initial-town)
        db (-> initial
               (d/db-with
                 (cons {:town/id :town, :town/time-ms start}
                       (for [{:keys [e v]} (d/datoms initial :aevt :citizen/id)
                             :when (not (#{:alice :edith} v))]
                         {:db/id e, :citizen/idle-until-ms (+ close 10000)})))
               (with-stall :alice :cloth 5)
               (with-stall :edith :garment 2))
        buyer (person db :edith)
        order (trade/market-decision db buyer start :cloth 1)
        [started] (trade/step db buyer order start start (constantly 1000))
        action (assoc (:citizen/action (person started :edith))
                 :turns [{:side :seller, :coins 60}]
                 :buy-baseline 70)
        result (fn [delay]
                 (let [db (d/db-with started
                                     [{:citizen/id :edith,
                                       :citizen/action (assoc action
                                                         :next-turn
                                                           (+ start delay))}])]
                   ((juxt :time-ms :outcome)
                     (peek (trade/ledger (sim/advance db 1000))))))]
    (is (= [(+ start 500) :accepted] (result 500)))
    (is (= [close :cancelled] (result 900)))
    (is (= [close :cancelled] (result 1500)))))

(deftest thirst-interrupts-a-negotiation-and-records-one-missed-purchase
  (let [db (attending open)
        db (d/db-with db
                      [{:citizen/id :edith,
                        :citizen/hydration [300 open],
                        :citizen/action {:kind :trade,
                                         :market? true,
                                         :seller :joan,
                                         :good :flax,
                                         :quantity 100,
                                         :wanted 100,
                                         :started-ms open,
                                         :next-turn (+ open 5000),
                                         :turns []}}])
        after (sim/advance db 1000)
        buyer (person after :edith)]
    (is (nil? (:citizen/market buyer)))
    (is (= [:cancelled] (map :outcome (trade/ledger after))))
    (is (= 1
           (get-in buyer
                   [:citizen/trade-memory :market :goods :flax
                    :missed-market])))
    (is (= 1
           (get-in buyer [:citizen/trade-memory :market :attendance :trips])))))

(defn- caravan-visit
  [initial]
  (let [start (- close 140000)
        db (-> initial
               (d/db-with (cons {:town/id :town, :town/time-ms start}
                                (for [{:keys [e v]}
                                        (d/datoms initial :aevt :citizen/id)
                                      :when (not= v :alice)]
                                  {:db/id e, :citizen/idle-until-ms close})))
               (with-stall :alice :onions 3000)
               (d/db-with [{:citizen/id :alice,
                            :citizen/inventory {:flax 4000}}]))
        chest (first (homes/stores db (person db :alice)))
        db (d/db-with db
                      [{:db/id (:db/id chest),
                        :chest/inventory {:onions 3000, :potatoes 40000}}])
        db (d/db-with
             db
             [{:citizen/id :alice,
               :citizen/trade-memory {:expected {:sell {:onions {:quantity 3000,
                                                                 :coins 35}}}},
               :citizen/home-memory (homes/home-memory db (person db :alice)),
               :citizen/hydration [900 start]}])
        exported (sim/advance db 70000)
        time (sim/time-ms exported)
        shopper (person exported :edith)
        db (d/db-with
             exported
             [[:db/retract (:db/id shopper) :citizen/idle-until-ms]
              {:citizen/id :edith,
               :citizen/position (:place/position market/square),
               :citizen/hydration [900 time],
               :citizen/home-memory (homes/home-memory exported shopper),
               :citizen/trade-memory
                 {:expected {:buy {:charcoal {:quantity 1, :coins 22}}}}}])
        db (market/depart db
                          (person db :edith)
                          {:kind :market,
                           :position (:place/position market/square),
                           :open-ms open,
                           :close-ms close,
                           :order {:kind :trade, :good :charcoal, :wanted 1}}
                          time)
        finished (sim/advance db 70000)]
    (is (nil? (get-in (d/entity finished (:db/id chest))
                      [:chest/inventory :onions])))
    finished))

(deftest caravan-takes-the-export-away-at-closing
  (let [finished (caravan-visit (sim/initial-town))
        town (d/entity finished [:town/id :town])]
    (is (= [[:alice :caravan :onions 3000 35] [:caravan :edith :charcoal 1 15]]
           (mapv (juxt :seller :buyer :good :quantity :coins)
             (trade/ledger finished))))
    (is (= {:day 1, :imports {:charcoal 1}, :exports {:onions 3000}}
           (peek (:town/caravan-visits town))))
    (is (nil? (:town/caravan town)))
    (is (= 1 (get-in (person finished :edith) [:citizen/inventory :charcoal])))
    (is (empty? (d/datoms finished :aevt :citizen/collection-memory)))))

(deftest tariffs-reconcile-at-departure
  (let [initial (-> (sim/initial-town)
                    (d/db-with [{:household/id homes/estate-id,
                                 :household/coins 100}])
                    (tax/set-policy :domain :import-tariff {:rate 10M})
                    (tax/set-policy :domain :export-tariff {:rate 10M})
                    (tax/set-policy :domain :revenue {:rate 25M}))
        finished (caravan-visit initial)
        change (fn [id]
                 (- (get (sim/household-balances finished) id)
                    (get (sim/household-balances initial) id)))]
    (is (= 24 (change :alice)))
    (is (= -16 (change :edith)))
    (is (= 112 (:coins (treasury/balances finished))))
    (is (= {:imports 1, :exports 3} (treasury/tariff-receipts finished)))
    (is (= [[35 3 8] [15 1 nil]]
           (mapv (juxt :coins :tariff :revenue-tax) (trade/ledger finished))))))

(deftest a-shopper-waiting-before-opening-sees-the-arriving-caravan
  (let [start (- open 1000)
        db (attending start)
        shopper (person db :edith)
        target (assoc (:citizen/action shopper)
                 :representative? false
                 :order {:kind :trade, :good :charcoal, :wanted 1})
        db (market/depart db shopper target start)
        arrived (sim/advance db 1000)]
    (is (= :caravan
           (get-in (person arrived :edith) [:citizen/action :seller])))))
