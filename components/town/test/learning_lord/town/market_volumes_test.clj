(ns learning-lord.town.market-volumes-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.commitments :as commitments]
            [learning-lord.town.interface :as town]
            [learning-lord.town.market-volumes :as volumes]
            [learning-lord.town.tax :as tax]))

(defn- today
  [db good]
  (peek (town/market-days (town/refresh-market db nil) good)))

(defn- available [db good] (:available (today db good)))

(deftest shared-stores-and-personal-packs
  (let [db (d/db-with (town/initial-town)
                      [{:place/id :alice-chest, :chest/inventory {:cloth 10}}
                       {:citizen/id :alice, :citizen/inventory {:cloth 3}}
                       {:citizen/id :hugh, :citizen/inventory {:cloth 4}}
                       {:citizen/id :edith, :citizen/inventory {:cloth 5}}])]
    (is (= 17 (available db :cloth)))
    (is (= 13
           (available (d/db-with db
                                 [{:citizen/id :hugh, :citizen/knowledge {}}])
                      :cloth)))
    (is (zero? (available (tax/set-policy db :domain :revenue {:rate 100})
                          :cloth)))))

(deftest saleable-food-protects-the-household-reserve
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :joan, :citizen/inventory {:roots 4900}}
                       {:citizen/id :will, :citizen/inventory {:roots 4100}}])]
    (is (= 100 (available db :roots)))))

(deftest promised-inputs-and-advance-orders-reduce-shared-stock
  (let [db (-> (town/initial-town)
               (d/db-with
                 [{:place/id :alice-chest, :chest/inventory {:thread 20}}
                  {:citizen/id :hugh,
                   :citizen/production-plans
                     {:day 1,
                      :plans {:alice {:inputs {:thread {1 2, 3/2 3}}}}}}])
               (advance/accept {:buyer :edith,
                                :seller :alice,
                                :good :thread,
                                :chest :alice-chest,
                                :quantity 6,
                                :coins 10,
                                :deadline-ms calendar/day-ms}
                               0))]
    (is (= [9 6] ((juxt :available :unfulfilled) (today db :thread))))))

(deftest reserve-only-materials-still-needed-at-the-building-site
  (let [db (d/db-with (town/initial-town)
                      [{:household/id :edith,
                        :household/order
                          {:kind :oven, :position [2 3], :carpenter :thomas}}
                       {:citizen/id :thomas,
                        :citizen/knowledge {:bricks {:state :known}},
                        :citizen/inventory {:bricks 8}}
                       {:town/id :town,
                        :town/construction-stockpiles {[2 3] {:bricks 3}}}])]
    (is (= 3 (available db :bricks)))))

(deftest finished-commitments-are-released-before-housemates-hear-the-news
  (let [db (d/db-with (town/initial-town)
                      [{:place/id :alice-chest, :chest/inventory {:thread 10}}
                       {:conversation/start-ms 0}])
        people (mapv #(d/entity db [:citizen/id %]) [:alice :hugh])
        conversation (:e (first (d/datoms db :aevt :conversation/start-ms)))
        accepted
          (commitments/accept
            db
            people
            :alice
            {:goal :thread, :target 6, :task :material, :intent "get thread"}
            conversation
            0)
        plan (first (commitments/active accepted (first people)))
        done (commitments/close accepted plan :fulfilled 10 "Delivered.")]
    (is (= 4 (available accepted :thread)))
    (is (commitments/expecting (d/entity done [:citizen/id :hugh]) :thread 11))
    (is (= 10 (available done :thread)))))

(deftest sheep-count-surplus-beyond-the-breeding-pair-and-reservations
  (let [db (d/db-with (town/expanded-town 4)
                      [[:db/add [:place/id :william-sheep-pen] :flock/state
                        {:sheep 7, :reserved 2}]])]
    (is (= 3 (available db :sheep)))))

(deftest midnight-snapshots-survive-page-reopening-and-stock-changes
  (let [midnight (* 18 3600000)
        town (town/initial-town)
        db (d/db-with town
                      (concat
                        [{:town/id :town, :town/time-ms (dec midnight)}
                         {:place/id :alice-chest, :chest/inventory {:cloth 9}}]
                        (for [{:keys [e]} (d/datoms town :aevt :citizen/id)]
                          {:db/id e, :citizen/wake-ms (+ midnight 100000)})))
        next-day (town/advance db 2)
        changed (d/db-with next-day
                           [{:place/id :alice-chest,
                             :chest/inventory {:cloth 4}}])
        days (town/market-days (town/refresh-market changed nil) :cloth)]
    (is (= [[1 9 0] [2 4 0]] (mapv (juxt :day :available :unfulfilled) days)))))

(deftest missing-history-is-distinct-from-a-measured-zero
  (let [time (* 91 calendar/day-ms)
        db (d/db-with (town/initial-town)
                      [{:town/id :town, :town/time-ms time}])
        missing (town/refresh-market db nil)
        recorded (reduce volumes/finish-day
                   db
                   (map #(- (* % calendar/day-ms) (* 6 3600000)) (range 1 92)))
        market (town/refresh-market recorded nil)]
    (is (nil? (:available (first (town/completed-days missing :cloth 7)))))
    (is (nil? (:unfulfilled (first (town/completed-days missing :cloth 7)))))
    (is (= (set (range 2 92)) (set (keys (:history market)))))
    (is (every? #(= 0 (:available %) (:unfulfilled %))
                (town/completed-days market :cloth 90)))))
