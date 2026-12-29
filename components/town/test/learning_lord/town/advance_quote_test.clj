(ns learning-lord.town.advance-quote-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.advance-quote :as quote]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.settlement :as settlement]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.simulation :as sim]))

(deftest field-forecasts-include-growth-and-require-a-known-well
  (let [db (sim/initial-town)
        farmer (d/entity db [:citizen/id :joan])
        town (d/db-with db
                        [{:citizen/id :joan,
                          :citizen/discovered-places
                            (assoc (:citizen/discovered-places farmer)
                              :chapel-well {:kind :well,
                                            :position [598.0 550.0]})}])
        seller (d/entity town [:citizen/id :joan])
        estimate (quote/estimate town seller :flax 1000 0)]
    (is (nil? (quote/estimate db farmer :flax 1000 0)))
    (is (= :joan-chest (:chest estimate)))
    (is (<= (* 9/2 calendar/day-ms)
            (:duration-ms estimate)
            (* 7 calendar/day-ms)))
    (is (pos? (:minimum estimate)))
    (is (nil? (quote/estimate town seller :potatoes 1 0)))
    (is (nil? (quote/estimate town seller :cloth 1 0)))
    (is (nil? (quote/estimate town seller :flax 1000000 0)))))

(deftest orders-compete-for-inputs
  (let [db (d/db-with (sim/initial-town)
                      [{:citizen/id :alice, :citizen/inventory {:thread 12}}])
        estimate
          #(quote/estimate % (d/entity % [:citizen/id :alice]) :cloth 4 0)
        terms (estimate db)
        committed (advance/accept db
                                  (assoc terms
                                    :good :cloth
                                    :quantity 4
                                    :buyer :edith
                                    :seller :alice
                                    :coins 120
                                    :deadline-ms calendar/day-ms)
                                  0)]
    (is (= calendar/day-ms (:duration-ms terms)))
    (is (nil? (estimate committed)))))

(deftest shepherd-forecasts-wool-in-grams-and-births-from-the-remaining-cycle
  (let [db (settlement/expanded 3)
        pen (flock/pen-for db :hilda)
        town (d/db-with db
                        [{:db/id (:db/id pen),
                          :flock/state (assoc (:flock/state pen)
                                         :reproduction-ms (* 2 calendar/day-ms)
                                         :wool-g 600)}])
        shepherd (d/entity town [:citizen/id :hilda])
        sheep (quote/estimate town shepherd :sheep 1 0)
        wool (quote/estimate town shepherd :wool 1200 0)]
    (is (= (:place/id pen) (:chest sheep)))
    (is (< (* 4 calendar/day-ms) (:duration-ms sheep) (* 6 calendar/day-ms)))
    (is (= :hilda-chest (:chest wool)))
    (is (< (* 4 calendar/day-ms) (:duration-ms wool) (* 6 calendar/day-ms)))
    (is (nil? (quote/estimate town shepherd :sheep 2 0)))
    (is (nil? (quote/estimate town shepherd :wool 2400 0)))))

(deftest a-future-input-does-not-make-a-batch-ready-today
  (let [db (advance/accept (sim/initial-town)
                           {:buyer :alice,
                            :seller :edith,
                            :good :thread,
                            :quantity 6,
                            :coins 50,
                            :chest :edith-chest,
                            :deadline-ms (* 7 calendar/day-ms)}
                           0)]
    (is (= 1 (count (advance/orders db))))
    (is (nil?
          (quote/estimate db (d/entity db [:citizen/id :alice]) :cloth 2 0)))))

(deftest a-pen-or-store-cannot-be-promised-twice
  (let [db (settlement/expanded 3)
        pen (flock/pen-for db :hilda)
        grown (d/db-with db
                         [{:db/id (:db/id pen),
                           :pasture/bounds [0 0 30 10],
                           :flock/state (assoc (:flock/state pen) :sheep 3)}])
        held (advance/accept grown
                             {:buyer :robin,
                              :seller :hilda,
                              :good :sheep,
                              :quantity 1,
                              :coins 80,
                              :chest (:place/id pen),
                              :deadline-ms calendar/day-ms}
                             0)]
    (is (= 1 (count (advance/orders held))))
    (is
      (nil?
        (quote/estimate held (d/entity held [:citizen/id :hilda]) :sheep 1 0)))
    (is
      (nil?
        (quote/estimate db (d/entity db [:citizen/id :agnes]) :planks 20 0)))))

(deftest a-supplier-known-to-be-out-of-stock-cannot-cover-a-short-deadline
  (let [db (d/db-with (sim/initial-town)
                      [{:citizen/id :alice,
                        :citizen/trade-memory
                          {:people {:joan {:position [160.0 550.0],
                                           :goods #{:flax}}}}}])
        waiting (d/db-with db
                           [{:citizen/id :alice,
                             :citizen/availability
                               {:flax {:joan {:kind :out-of-stock,
                                              :wait-until
                                                (* 8 calendar/day-ms)}}}}])
        estimate
          #(quote/estimate % (d/entity % [:citizen/id :alice]) :thread 5 0)]
    (is (some? (estimate db)))
    (is (nil? (estimate waiting)))))

(deftest a-paid-sheep-stays-in-the-pen-until-led-home
  (let [db (settlement/expanded 3)
        pen (flock/pen-for db :hilda)
        position (:place/position pen)
        person #(d/entity %1 [:citizen/id %2])
        ready (-> db
                  (advance/accept {:buyer :robin,
                                   :seller :hilda,
                                   :good :sheep,
                                   :quantity 1,
                                   :coins 80,
                                   :chest (:place/id pen),
                                   :deadline-ms calendar/day-ms}
                                  0)
                  (d/db-with [{:db/id (:db/id pen),
                               :flock/state (assoc (:flock/state pen) :sheep 3)}
                              {:citizen/id :hilda,
                               :citizen/position position}]))
        shepherd (person ready :hilda)
        delivery (advance/delivery ready shepherd 1 {})
        paid (advance/fulfil ready shepherd delivery 1 {})
        visiting (d/db-with paid
                            [{:citizen/id :robin, :citizen/position position}
                             {:citizen/id :hilda, :citizen/position [0.0 0.0]}])
        [leading _] (advance/visit visiting
                                   (person visiting :robin)
                                   {:order (:id (first (advance/orders paid)))}
                                   2
                                   3
                                   nil)
        action (:citizen/action (person leading :robin))
        arrived (d/db-with leading
                           [{:citizen/id :robin,
                             :citizen/position (:position action)}])
        [home _] (trade/collect arrived (person arrived :robin) action 4 5 nil)]
    (is (= 80 (:paid (first (advance/orders paid)))))
    (is (= [[:sheep 1 80]]
           (mapv (juxt :good :quantity :coins) (trade/ledger paid))))
    (is (= (trade/ledger paid) (trade/ledger home)))
    (is (= 3 (get-in (flock/pen-for paid :hilda) [:flock/state :sheep])))
    (is (false? (flock/ready? (flock/pen-for paid :hilda) 2 :sheep)))
    (is (:leading? action))
    (is (= 2 (get-in (flock/pen-for leading :hilda) [:flock/state :sheep])))
    (is (nil? (get-in (person leading :robin) [:citizen/inventory :sheep])))
    (is (= 1 (get-in (person home :robin) [:citizen/inventory :sheep])))))
