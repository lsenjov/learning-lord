(ns learning-lord.town.flock-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.flock :as flock]))

(defn- town
  []
  (d/db-with
    (d/empty-db)
    [{:household/id :alice, :household/land [[100 100 140 140]]}
     {:place/id :alice-pen, :place/kind :sheep-pen, :place/owner :alice}]))

(defn- pen
  [db]
  (d/entity db
            (:e (first (filter #(= :alice-pen (:v %))
                         (d/datoms db :aevt :place/id))))))

(deftest seeds-pasture-and-an-initial-pair
  (let [db (flock/seed (town) :alice)]
    (is (= [100 120 140 140] (:pasture/bounds (pen db))))
    (is (= 2 (get-in (pen db) [:flock/state :sheep])))))

(deftest daily-care-allows-growth-and-wool
  (let [db (flock/seed (town) :alice)
        db (reduce (fn [db day]
                     (first
                       (flock/work db (pen db) (* day flock/day-ms) :tend)))
             db
             (range 1 6))
        projected (flock/project (pen db) (* 6 flock/day-ms))]
    (is (= 3 (get-in projected [:flock/state :sheep])))
    (is (pos? (get-in projected [:flock/state :wool-g])))))

(deftest selling-removes-only-surplus
  (let [db (flock/seed (town) :alice)
        db (d/db-with db
                      [{:db/id (:db/id (pen db)),
                        :flock/state {:sheep 3,
                                      :wool-g 0,
                                      :at-ms 0,
                                      :tended-ms 0,
                                      :reproduction-ms 0}}])
        [db output] (flock/work db (pen db) 0 :sheep)]
    (is (= {:sheep 1} output))
    (is (= 2 (get-in (pen db) [:flock/state :sheep])))))
