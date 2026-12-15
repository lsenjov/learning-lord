(ns learning-lord.town.consolidation-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.consolidation :as consolidation]
            [learning-lord.town.interface :as town]
            [learning-lord.town.memory :as memory]))

(defn- morning [day] (* (dec day) calendar/day-ms))

(defn- well
  [time wet?]
  {:observation/citizen [:citizen/id :joan],
   :observation/activity :draw,
   :observation/good :water,
   :observation/place [:place/id :chapel-well],
   :observation/time-ms time,
   :observation/available? wet?})

(defn- sleep
  [db day]
  (let [db (d/db-with db
                      [{:town/id :town,
                        :town/time-ms (+ (morning day) 57600000)}])]
    (d/db-with db (consolidation/transactions db :joan))))

(defn- summaries
  [db]
  (sort-by :memory/start-day
           (:memory/_citizen (d/entity db [:citizen/id :joan]))))

(defn- periods
  [db]
  (mapv (juxt :memory/period :memory/start-day :memory/count) (summaries db)))

(deftest daily-summary-preserves-availability-and-ownership
  (let [raw (d/db-with
              (town/initial-town :exploration)
              [(well 0 true) (well 100 true) (well 100 false)
               (assoc (well 100 true) :observation/citizen [:citizen/id :will])
               (assoc (well 50 true) :observation/place [:place/id :dry-well])
               (assoc (well 50 true)
                 :observation/activity :forage
                 :observation/good :roots)
               {:observation/activity :trade-sale,
                :observation/citizen [:citizen/id :joan]}])
        learned (sleep raw 1)
        water #(memory/remembered-availability % :joan :draw :water)
        summary (first (filter #(= 3 (:memory/count %)) (summaries learned)))]
    (is (= {:chapel-well false, :dry-well true} (water raw) (water learned)))
    (is (= #{:chapel-well} (town/remembered-sources learned :will :water)))
    (is (= #{:chapel-well} (town/remembered-sources learned :joan :roots)))
    (is (= #{:trade-sale :forage}
           (set (map :observation/activity
                  (:observation/_citizen (d/entity learned
                                                   [:citizen/id :joan]))))))
    (is (= [0 100 2 100 100]
           ((juxt :memory/first-ms
                  :observation/time-ms :memory/successes
                  :memory/last-success-ms :memory/last-failure-ms)
             summary)))
    (is (empty? (consolidation/transactions learned :joan)))
    (let [more (d/db-with learned [(well 100 true)])]
      (is (= #{:chapel-well :dry-well}
             (town/remembered-sources more :joan :water)))
      (is (= (water more) (water (sleep more 1))))
      (is (= [1 4] (sort (map :memory/count (summaries (sleep more 1)))))))))

(deftest rollups-merge-partial-periods-and-do-not-recount
  (let [first-week (-> (town/initial-town :exploration)
                       (d/db-with [(well 1 true) (well (morning 2) false)])
                       (sleep 7))
        eighth (sleep first-week 8)
        ninth (sleep eighth 9)
        spring (-> ninth
                   (d/db-with [(well (morning 30) true)
                               (well (morning 31) false)])
                   (sleep 38))
        second-year (sleep spring 361)
        later (sleep second-year 391)
        old (first (summaries later))]
    (is (= [[:day 1 1] [:day 2 1]] (periods first-week)))
    (is (= [[:month 1 1] [:day 2 1]] (periods eighth)))
    (is (= [[:month 1 2]] (periods ninth)))
    (is (= [[:month 1 3] [:month 31 1]] (periods spring)))
    (is (= [[:year 1 3] [:month 31 1]] (periods second-year)))
    (is (= [[:year 1 4]] (periods later) (periods (sleep later 900))))
    (is (= [2 1 (morning 30) (morning 31)]
           ((juxt :memory/successes :memory/first-ms
                  :memory/last-success-ms :memory/last-failure-ms)
             old)))
    (is (= {:chapel-well false}
           (memory/remembered-availability later :joan :draw :water)))
    (is (empty? (d/datoms later :aevt :memory/due)))))

(deftest civil-midnight-and-year-boundaries
  (let [midnight (- calendar/day-ms (calendar/civil-time-ms 0))
        db (d/db-with (town/initial-town :exploration)
                      [(well (dec midnight) false) (well midnight true)])
        recent (sleep db 2)
        old (-> recent
                (d/db-with [(well (morning 360) false)
                            (well (morning 361) true)])
                (sleep 800))]
    (is (= [[:day 1 1] [:day 2 1]] (periods recent)))
    (is (= [[:year 1 3] [:year 361 1]] (periods old)))
    (is (= 1 (count (:memory/_current-for (d/entity old [:citizen/id :joan])))))
    (is (= #{:chapel-well} (town/remembered-sources old :joan :water)))))

(deftest field-inspections-retain-crop-counts-and-the-latest-state
  (let [field (fn [day state]
                {:observation/citizen [:citizen/id :joan],
                 :observation/activity :field,
                 :observation/place [:place/id :joan-section-1],
                 :observation/time-ms (morning day),
                 :observation/state state})
        db (town/initial-town :farming)
        today (-> db
                  (d/db-with [(field 1 {:crop :onions})
                              (field 1 {:crop :onions, :water 5})])
                  (sleep 1))
        learned (-> today
                    (d/db-with [(field 2 {:crop :flax}) (field 2 {:growth 0})])
                    (sleep 2)
                    (sleep 9)
                    (sleep 361))
        record (first (summaries learned))]
    (is (= [[:year 1 4]] (periods learned)))
    (is (= {:onions 2, :flax 1} (:memory/crop-counts record)))
    (is (= {:growth 0} (:observation/state record)))
    (is (= (:citizen/fields (d/entity db [:citizen/id :joan]))
           (:citizen/fields (d/entity learned [:citizen/id :joan]))))))
