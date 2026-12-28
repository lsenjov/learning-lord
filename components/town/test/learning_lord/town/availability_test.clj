(ns learning-lord.town.availability-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.market :as market]
            [learning-lord.town.household :as household]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.trade-experience :as experience]))

(def day calendar/day-ms)
(defn- person [town id] (d/entity town [:citizen/id id]))

(defn- town
  []
  (let [db (sim/initial-town)
        position [500.0 550.0]]
    (d/db-with
      db
      (for [{:keys [v]} (d/datoms db :aevt :citizen/id)]
        {:citizen/id v,
         :citizen/position (if (#{:edith :alice} v) position [300.0 400.0]),
         :citizen/discovered-places
           (if (= v :edith)
             {:alice-home
                {:id :alice-home, :profession :weaver, :position [541.0 507.0]}}
             (:citizen/discovered-places (person db v) {}))}))))

(defn- ask
  [db time forecast]
  (let [buyer (person db :edith)
        action {:kind :trade,
                :seller :alice,
                :good :cloth,
                :wanted 6,
                :started-ms time}
        [opened _] (trade/step db buyer action time time (constantly 1000))
        buyer (person opened :edith)]
    (first (trade/step opened
                       buyer
                       (:citizen/action buyer)
                       time
                       (+ time 60000)
                       nil
                       forecast))))

(defn- wake [db] (trade/wake db (person db :edith)))

(defn- shop [db time good] (trade/decision db (person db :edith) time good 1))

(deftest filtering-and-ranking-use-one-availability-history
  (let [db (d/db-with (town)
                      [{:citizen/id :hugh, :citizen/position [500.0 550.0]}])
        buyer (person db :edith)
        calls (atom 0)]
    (with-redefs [availability/recent (fn [_ _]
                                        (swap! calls inc)
                                        [{:memory/type :report,
                                          :memory/good :cloth,
                                          :memory/occurred-ms 0,
                                          :memory/learned-ms 0,
                                          :memory/fact {:kind :deal,
                                                        :partner :hugh}}])]
      (is (= :hugh
             (:citizen/id
               (#'trade/nearby-contact db nil buyer {:good :cloth} day))))
      (is (= 1 @calls))
      (is (= :hugh (:seller (shop db day :cloth))))
      (is (= 2 @calls)))))

(deftest a-single-failure-survives-sleep-and-expiry
  (let [db (wake (ask (town) 0 nil))
        later (* 10 day)]
    (is (= :out-of-stock (:outcome (first (trade/ledger db)))))
    (is (nil? (shop db later :cloth)))
    (is (not (trade/can-source? db (person db :edith) later :cloth 1)))
    (is (= :alice (:seller (shop db later :thread))))
    (is (nil? (#'trade/nearby-contact
               db
               nil
               (person db :edith)
               {:good :cloth}
               later)))
    (let [new (d/db-with db
                         [{:citizen/id :hugh,
                           :citizen/position [500.0 550.0]}])]
      (is (= :hugh (:seller (shop new later :cloth)))))))

(deftest revised-estimates-remain-personal
  (let [first-date (+ day 100)
        first-db (wake (ask (town) 0 (constantly first-date)))
        second-db (wake (ask first-db first-date (constantly (* 2 day))))
        third-db (wake (ask second-db (* 2 day) (constantly (* 3 day))))]
    (is (= [first-date (* 2 day) (* 3 day)]
           (mapv :restock-ms (trade/ledger third-db))))
    (is (nil? (shop first-db day :cloth)))
    (is (= :alice (:seller (shop first-db first-date :cloth))))
    (is (nil? (shop third-db (dec (* 3 day)) :cloth)))
    (is (= :alice (:seller (shop third-db (* 3 day) :cloth))))
    (is (every? #(nil? (:restock-ms (speech/account % (* 3 day))))
                (experience/recent (person third-db :alice) (* 3 day))))))

(deftest inquiry-can-create-the-sellers-intention
  (let [db (d/db-with (town)
                      [{:citizen/id :alice,
                        :citizen/inventory {:thread 6},
                        :citizen/demand-sales-started {:cloth 0, :thread 0}}])
        at #(economy/restock-estimate % (person % :alice) :cloth 60000)
        after (ask db 1 economy/restock-estimate)]
    (is (nil? (at db)))
    (is (< 60001 (:restock-ms (first (trade/ledger after)))))
    (is (nil? (shop after 60002 :cloth)))))

(deftest a-buyer-can-retry-after-the-seller-spins-and-weaves
  (let [db (d/db-with (town)
                      [{:citizen/id :alice,
                        :citizen/inventory {:flax 400},
                        :citizen/demand-sales-started {:thread 0, :cloth 0}}])
        after (ask db 1 economy/restock-estimate)
        {:keys [time-ms restock-ms]} (first (trade/ledger after))]
    (is (= (+ time-ms (* 3 3600000)) restock-ms))
    (is (nil? (shop after (+ time-ms (* 4 3600000)) :cloth)))
    (is (= :alice (:seller (shop (wake after) day :cloth))))))

(defn- tell
  [db seller listener good time]
  (let [people [(person db seller) (person db listener)]
        restock (first (filter #(= good (:memory/good %))
                         (availability/current-restocks (first people) time)))
        news (speech/account restock time)
        reports (speech/reports people news (:db/id (first people)) time)]
    (availability/hear (d/db-with db reports) reports)))

(defn- add-stock
  [db n time]
  (availability/restocks
    db
    (d/db-with db [{:citizen/id :alice, :citizen/inventory {:cloth n}}])
    time))

(deftest only-a-new-lot-generates-news
  (let [empty (ask (town) 0 nil)
        first-lot (add-stock empty 2 70000)
        more (add-stock first-lot 6 71000)
        seller #(person % :alice)
        current #(availability/current-restocks (seller %) 80000)
        gone (add-stock more 0 73000)
        next-lot (add-stock gone 4 74000)
        heard (tell more :alice :edith :cloth 72000)]
    (is (= 1 (count (current first-lot))))
    (is (= (map :db/id (current first-lot)) (map :db/id (current more))))
    (is (empty? (current gone)))
    (is (not= (map :db/id (current first-lot)) (map :db/id (current next-lot))))
    (is (nil? (shop (wake more) day :cloth)))
    (is (nil? (shop (wake heard) 75000 :cloth)))
    (is (= :alice (:seller (shop (wake heard) day :cloth))))
    (is (= :alice (:seller (shop (wake heard) (* 10 day) :cloth))))
    (is (empty? (experience/supplier-reports (person heard :edith)
                                             (* 10 day)
                                             :cloth)))))

(deftest a-stall-is-evidence-only-while-present
  (let [db (wake (ask (town) 0 nil))
        time (+ day 7200000)
        db (d/db-with db
                      [{:place/id :alice-chest, :chest/inventory {:cloth 2}}
                       {:citizen/id :alice,
                        :citizen/market {:day 2, :representative? true},
                        :citizen/position (:place/position market/square)}])
        db (d/db-with db
                      [{:citizen/id :alice,
                        :citizen/home-memory
                          (household/home-memory db (person db :alice))}])
        away (availability/see-stalls db (person db :edith) time)
        arrived (d/db-with away
                           [{:citizen/id :edith,
                             :citizen/market {:day 2},
                             :citizen/position (:place/position
                                                 market/square)}])
        observed (availability/see-stalls arrived (person arrived :edith) time)]
    (is (nil? (shop away time :cloth)))
    (is (= :alice (:seller (shop observed time :cloth))))))

(deftest even-an-interrupted-inquiry-counts-until-midnight
  (let [db (town)
        start (dec (* 18 3600000))
        [opened] (trade/step
                   db
                   (person db :edith)
                   {:kind :trade, :seller :alice, :good :cloth, :wanted 1}
                   start
                   start
                   (constantly 1000))
        buyer (person opened :edith)
        cancelled
          (wake
            (trade/cancel-inquiry opened buyer (:citizen/action buyer) start))
        eligible? #(availability/eligible? (person cancelled :edith)
                                           :alice
                                           :cloth
                                           %
                                           false)]
    (is (not (eligible? start)))
    (is (eligible? (inc start)))
    (is (nil? (get-in (person cancelled :edith)
                      [:citizen/availability :cloth :alice])))))

(deftest early-news-overrides-the-estimate-even-with-pending-learning
  (let [asked (ask (town) 0 (constantly (* 5 day)))
        buyer (person asked :edith)
        snapshot (d/db-with asked
                            [{:town/id :town, :town/time-ms 60001}
                             [:db/retract (:db/id buyer)
                              :citizen/availability]])
        pending (availability/learn snapshot :edith)
        stocked (add-stock asked 6 70000)
        heard (tell stocked :alice :edith :cloth 72000)
        learned (d/db-with heard pending)]
    (is (seq pending))
    (is (nil? (shop stocked day :cloth)))
    (is (= :alice (:seller (shop learned day :cloth))))
    (is (nil? (shop learned 75000 :cloth)))))

(deftest a-quote-before-cancellation-counts-immediately
  (let [db (ask (town) 0 (constantly day))
        buyer (person db :edith)
        cancelled (trade/cancel-inquiry
                    db
                    buyer
                    {:good :cloth,
                     :seller :alice,
                     :quantity 1,
                     :offered 1,
                     :turns [{:side :seller, :coins 40, :time-ms (+ day 100)}],
                     :next-turn (+ day 101)}
                    (+ day 101))
        evidence (get-in (person cancelled :edith)
                         [:citizen/availability :cloth :alice])]
    (is (= :quote (:kind evidence)))
    (is (nil? (:wait-until evidence)))
    (is (= (+ day 100) (first (:order evidence))))))

(deftest a-workshop-can-have-another-known-supplier
  (let [db (wake (ask (town) 0 nil))
        buyer (person db :edith)
        shared (d/db-with db
                          [{:citizen/id :edith,
                            :citizen/trade-memory
                              (assoc-in (:citizen/trade-memory buyer)
                                [:people :hugh]
                                {:home :alice-home, :goods #{:cloth}})}])]
    (is (nil? (shop db day :cloth)))
    (is (= :alice-home (:workshop (shop shared day :cloth))))))
