(ns learning-lord.town.flock-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.household :as household]))

(defn- town
  []
  (d/db-with (d/empty-db {:citizen/id {:db/unique :db.unique/identity}})
             [{:household/id :alice, :household/land [[100 100 140 140]]}
              {:place/id :alice-pen,
               :place/kind :sheep-pen,
               :place/owner :alice,
               :place/position [0 0]}]))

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

(deftest reservations-stay-in-the-pen-until-collected
  (let [db (flock/seed (town) :alice)
        db (d/db-with db
                      [{:db/id (:db/id (pen db)),
                        :flock/state {:sheep 4,
                                      :wool-g 0,
                                      :at-ms 0,
                                      :tended-ms 0,
                                      :reproduction-ms 0}}])
        [reserved amount] (flock/reserve db (pen db) 0 3)
        reserved-pen (pen reserved)
        [sold output] (flock/work reserved reserved-pen 0 :sheep)
        collected (flock/collect sold (pen sold) 0)]
    (is (= 2 amount))
    (is (= 4 (get-in reserved-pen [:flock/state :sheep])))
    (is (= 2 (get-in reserved-pen [:flock/state :reserved])))
    (is (false? (flock/ready? reserved-pen 0 :sheep)))
    (is (= {} output))
    (is (= 3 (get-in (pen collected) [:flock/state :sheep])))
    (is (= 1 (get-in (pen collected) [:flock/state :reserved])))))

(deftest shepherd-remembers-the-pen-after-working-there
  (let [db (d/db-with (flock/seed (town) :alice)
                      [{:citizen/id :shepherd,
                        :citizen/household :alice,
                        :citizen/profession :shepherd,
                        :citizen/position [0 0]}
                       {:citizen/id :away-shepherd,
                        :citizen/household :alice,
                        :citizen/profession :shepherd,
                        :citizen/position [10 10]}])
        [worked _] (flock/work db (pen db) 0 :tend)
        citizen (d/entity worked [:citizen/id :shepherd])
        remembered (get-in citizen [:citizen/known-pen :alice-pen])
        changed (d/db-with worked
                           [{:db/id (:db/id (pen worked)),
                             :flock/state (assoc (:flock/state (pen worked))
                                            :wool-g 999)}
                            {:citizen/id :shepherd,
                             :citizen/position [10 10]}])]
    (is (= (:flock/state (pen worked)) (:flock/state remembered)))
    (is (nil? (:citizen/known-pen (d/entity worked
                                            [:citizen/id :away-shepherd]))))
    (is (= (:flock/state remembered)
           (:flock/state (household/known-pen
                           changed
                           (d/entity changed [:citizen/id :shepherd])))))))
