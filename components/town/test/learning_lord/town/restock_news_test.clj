(ns learning-lord.town.restock-news-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.conversation :as chat]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.trade-experience :as experience]))

(defn- neighbours
  []
  (d/db-with (sim/initial-town)
             (for [id [:alice :edith :robert]]
               {:citizen/id id, :citizen/position [500.0 550.0]})))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(defn- stock
  [db quantity time]
  (availability/restocks
    db
    (d/db-with db [{:citizen/id :alice, :citizen/inventory {:cloth quantity}}])
    time))

(defn- meet
  [db from to time]
  (let [started
          (chat/breakfast db (mapv #(:db/id (citizen db %)) [from to]) time)]
    (chat/progress-active started
                          (chat/active started)
                          (+ time 10000)
                          (constantly false))))

(deftest old-stock-can-be-rechecked-and-news-can-travel
  (let [time (+ 100 availability/week-ms)
        db (stock (neighbours) 2 1)
        seller (citizen db :alice)
        original (first (availability/current-restocks seller time))
        heard (meet db :alice :edith time)
        informant (citizen heard :edith)
        m (first (experience/recent informant (+ time 10000)))
        turn (questions/answer heard
                               {:speaker :robert,
                                :recipient :edith,
                                :question-id 1,
                                :question-type :availability,
                                :good :cloth}
                               (+ time 10001))
        listeners [informant (citizen heard :robert)]
        reports (speech/reports listeners turn (:db/id seller) (+ time 20000))
        relayed (availability/hear (d/db-with heard reports) reports)
        robert (citizen relayed :robert)
        learned (first (experience/recent robert (+ time 20000)))]
    (is (= :restock (:kind turn)))
    (is (= :alice (:originator turn)))
    (is (= :edith (:speaker turn)))
    (is (= (:db/id original) (:interaction turn)))
    (is
      (= (:memory/occurred-ms m) (:memory/occurred-ms learned) (+ time 10000)))
    (is (= {:alice :restock}
           (experience/supplier-reports robert (+ time 20000) :cloth)))
    (is (empty? (speech/reports [robert] turn (:db/id seller) (+ time 20001))))
    (is (empty? (experience/supplier-reports robert
                                             (+ time 10001 availability/week-ms)
                                             :cloth)))
    (is (empty? (speech/reports listeners
                                turn
                                (:db/id seller)
                                (+ time 10001 availability/week-ms))))
    (is (.contains (speech/learned relayed turn)
                   (:citizen/name (citizen relayed :alice))))
    (let [later (+ time 30000 availability/week-ms)]
      (is (nil? (speech/topic [(citizen relayed :alice) robert] later)))
      (is (empty? (speech/reports [(citizen relayed :alice) robert]
                                  (speech/account original later)
                                  (:db/id seller)
                                  later))))))

(deftest seller-rechecks-before-speaking
  (let [db (stock (neighbours) 2 1)
        started (chat/breakfast db
                                (mapv #(:db/id (citizen db %)) [:alice :edith])
                                100)
        sold (stock started 0 500)
        finished (chat/progress-active sold
                                       (chat/active sold)
                                       10100
                                       (constantly false))]
    (is (seq (chat/active started)))
    (is (empty? (experience/supplier-reports (citizen finished :edith)
                                             10100
                                             :cloth)))))

(deftest a-sale-of-the-last-units-is-a-warning
  (let [db (neighbours)
        db (d/db-with db
                      (experience/transaction (citizen db :edith)
                                              (citizen db :alice)
                                              {:good :cloth, :wanted 4}
                                              {:buyer :edith,
                                               :seller :alice,
                                               :outcome :accepted,
                                               :quantity 2,
                                               :good :cloth,
                                               :time-ms 100,
                                               :coins 40,
                                               :sold-out? true}))
        learned (meet db :edith :robert 200)
        robert (citizen learned :robert)
        report (first (experience/recent robert 10200))]
    (is (= :deal (get-in report [:memory/fact :kind])))
    (is (= 40 (get-in report [:memory/fact :coins])))
    (is (= {:alice :out-of-stock}
           (experience/supplier-reports robert 10200 :cloth)))
    (is (availability/eligible? robert :alice :cloth 10200 false))))

(deftest a-failed-settlement-does-not-refresh-a-quote
  (let [db (neighbours)
        db (d/db-with db
                      (experience/transaction
                        (citizen db :edith)
                        (citizen db :alice)
                        {:good :cloth, :wanted 1}
                        {:buyer :edith,
                         :seller :alice,
                         :good :cloth,
                         :quantity 1,
                         :time-ms 300,
                         :outcome :unavailable-at-settlement,
                         :turns [{:side :seller, :coins 40, :time-ms 100}]}))
        db (d/db-with db
                      (experience/transaction (citizen db :robert)
                                              (citizen db :alice)
                                              {:good :cloth, :wanted 1}
                                              {:buyer :robert,
                                               :seller :alice,
                                               :good :cloth,
                                               :quantity 1,
                                               :time-ms 200,
                                               :outcome :accepted,
                                               :coins 40,
                                               :sold-out? true}))
        event (speech/account (first (experience/recent (citizen db :edith)
                                                        400))
                              400)
        listeners [(citizen db :robert)]
        reports
          (speech/reports listeners event (:db/id (citizen db :edith)) 400)
        after (availability/hear (d/db-with db reports) reports)]
    (is (= 100 (:occurred-ms event)))
    (is (= 1 (count reports)))
    (is (not (availability/eligible? (citizen after :robert)
                                     :alice :cloth
                                     86400000 false)))
    (is (empty?
          (speech/reports listeners event 1 (+ 101 availability/week-ms))))))

(deftest untradable-output-does-not-generate-news
  (let [before (neighbours)
        after (d/db-with before
                         [{:citizen/id :agnes, :citizen/inventory {:logs 1}}])
        db (availability/restocks before after 1)]
    (is (empty? (availability/current-restocks (citizen db :agnes) 2)))))

(deftest a-firsthand-answer-wins-a-tie-with-a-rumour
  (let [db (neighbours)
        alice (citizen db :alice)
        attempt (fn [db buyer outcome]
                  (d/db-with db
                             (experience/transaction
                               (citizen db buyer)
                               alice
                               {:good :cloth, :wanted 1}
                               (cond-> {:buyer buyer,
                                        :seller :alice,
                                        :good :cloth,
                                        :time-ms 100,
                                        :outcome outcome,
                                        :quantity 1}
                                 (= outcome :accepted) (assoc :coins 10)))))
        db (-> db
               (attempt :edith :out-of-stock)
               (attempt :robert :accepted))
        sale (speech/account (first (experience/recent (citizen db :robert)
                                                       200))
                             200)
        reports (speech/reports [(citizen db :edith)] sale (:db/id alice) 200)
        after (availability/hear (d/db-with db reports) reports)
        answer (questions/answer after
                                 {:speaker :hugh,
                                  :recipient :edith,
                                  :question-id 1,
                                  :question-type :availability,
                                  :good :cloth}
                                 300)]
    (is (= 1 (count reports)))
    (is (= :out-of-stock (:kind answer)))))
