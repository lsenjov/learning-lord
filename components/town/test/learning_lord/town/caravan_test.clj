(ns learning-lord.town.caravan-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.caravan :as caravan]
            [learning-lord.town.pricing :as pricing]))

(defn- fixture
  []
  (d/db-with
    (d/empty-db {:town/id {:db/unique :db.unique/identity},
                 :place/id {:db/unique :db.unique/identity},
                 :citizen/id {:db/unique :db.unique/identity}})
    [{:town/id :town} {:place/id :market-square}
     {:citizen/id :buyer, :citizen/action {:kind :trade, :buyer :caravan}}
     {:citizen/id :seller, :citizen/action {:kind :trade, :seller :caravan}}
     {:citizen/id :local, :citizen/action {:kind :trade, :buyer :local}}]))

(defn- day-time
  [day hour]
  (+ (* (dec day) calendar/day-ms) (* (- hour 6) 3600000)))

(deftest caravan-visits-open-and-close-on-scheduled-days
  (let [town (fixture)
        open-time (day-time 1 8)
        opened (caravan/sync-visit town open-time)
        visit (caravan/active opened)
        closed (caravan/sync-visit opened (day-time 1 10))]
    (is (= {:day 1, :imports {}, :exports {}, :asked #{}} visit))
    (is (nil? (caravan/active closed)))
    (is (= [{:day 1, :imports {}, :exports {}}]
           (:town/caravan-visits (d/entity closed [:town/id :town]))))
    (is (nil? (:citizen/action (d/entity closed [:citizen/id :buyer]))))
    (is (nil? (:citizen/action (d/entity closed [:citizen/id :seller]))))
    (is (= :trade
           (:kind (:citizen/action (d/entity closed [:citizen/id :local])))))
    (is (nil? (caravan/active (caravan/sync-visit town (day-time 2 8)))))
    (is (= 4
           (:day (caravan/active (caravan/sync-visit town (day-time 4 8))))))))

(deftest caravan-prices-round-the-whole-lot
  (is (= 35 (caravan/price :export :onions 3000)))
  (is (= 11 (caravan/price :export :onions 1000)))
  (is (= 15 (caravan/price :import :charcoal 1)))
  (is (= 0 (caravan/price :export :onions 1/100000)))
  (is (= 105 (caravan/price :import :onions 3000)))
  (is (= 92 (caravan/price :import :cloth 1)))
  (is (= 5 (caravan/price :export :charcoal 1)))
  (is (= (disj (set (keys pricing/starting-prices)) :sheep)
         caravan/trade-goods)))

(deftest caravan-deadline-respects-hours
  (is (= (day-time 1 8) (caravan/deadline (day-time 1 7) (day-time 1 12))))
  (is (= (day-time 1 10) (caravan/deadline (day-time 1 9) (day-time 1 12))))
  (is (= (day-time 1 12) (caravan/deadline (day-time 1 10) (day-time 1 12))))
  (is (= (day-time 2 12) (caravan/deadline (day-time 2 9) (day-time 2 12)))))

(deftest caravan-permissions-default-to-allowed-and-are-per-direction
  (let [db (fixture)
        buyer (d/entity db [:citizen/id :buyer])
        estate {:citizen/household :lord}]
    (doseq [direction [:import :export]]
      (is (caravan/allowed? db buyer :charcoal direction)))
    (doseq [imports? [true false]
            exports? [true false]]
      (let [town (caravan/set-permissions db :charcoal imports? exports?)]
        (is (= imports? (caravan/allowed? town buyer :charcoal :import)))
        (is (= exports? (caravan/allowed? town buyer :charcoal :export)))
        (doseq [direction [:import :export]]
          (is (caravan/allowed? town estate :charcoal direction))
          (is (caravan/allowed? town buyer :onions direction)))))))

(deftest caravan-permissions-persist-across-visits
  (let [db (-> (fixture)
               (caravan/set-permissions :onions false true)
               (caravan/sync-visit (day-time 1 8))
               (caravan/sync-visit (day-time 1 10))
               (caravan/sync-visit (day-time 4 8)))
        buyer (d/entity db [:citizen/id :buyer])]
    (is (not (caravan/allowed? db buyer :onions :import)))
    (is (caravan/allowed? db buyer :onions :export))))
