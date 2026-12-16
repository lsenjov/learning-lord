(ns learning-lord.town.learning-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.consolidation :as consolidation]
            [learning-lord.town.files :as files]
            [learning-lord.town.interface :as town]
            [learning-lord.town.learning :as learning]
            [learning-lord.town.memory :as memory]
            [learning-lord.town.trade :as trade])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def ^:private hour 3600000)
(def ^:private bedtime (* 16 hour))
(def ^:private morning (* 24 hour))

(defn- resident [db id] (d/entity db [:citizen/id id]))

(defn- evening
  []
  (d/db-with (town/initial-town :exploration)
             [[:db/retractEntity [:citizen/id :will]]
              {:town/id :town, :town/time-ms bedtime}
              {:citizen/id :joan,
               :citizen/hydration [900 bedtime],
               :citizen/trade-memory
                 {:expected {:buy {:flax {:quantity 1, :coins 10}}},
                  :pending-finals {:flax {:price 14, :quantity 1}}}}]))

(defn- water-observation
  [time available?]
  {:observation/citizen [:citizen/id :joan],
   :observation/place [:place/id :chapel-well],
   :observation/activity :draw,
   :observation/good :water,
   :observation/available? available?,
   :observation/time-ms time})

(defn- price
  [db]
  (get-in (resident db :joan)
          [:citizen/trade-memory :expected :buy :flax :coins]))

(defn- wait-for-worker
  [job]
  (.get ^java.util.concurrent.Future job
        3
        java.util.concurrent.TimeUnit/SECONDS))

(deftest completed-learning-applies-during-sleep-even-on-a-quiet-step
  (let [started (promise)
        release (promise)
        learn learning/learn]
    (with-redefs [learning/learn (fn [snapshot id]
                                   (deliver started
                                            [(town/time-ms snapshot) id])
                                   (deref release 3000 nil)
                                   (learn snapshot id))]
      (try (let [asleep (town/advance (evening) 1000)
                 waiting (town/advance asleep 1000)
                 job (first (get-in (meta waiting) [::learning/jobs :joan]))]
             (is (= [bedtime :joan] (deref started 2000 nil)))
             (is (= 10 (price waiting)))
             (deliver release true)
             (wait-for-worker job)
             (let [learned (town/advance waiting 1000)]
               (is (= 12 (price learned)))
               (is (= morning (:citizen/wake-ms (resident learned :joan))))
               (is (identical? learned (town/finish-learning learned)))))
           (finally (deliver release true))))))

(deftest a-retried-step-cannot-apply-the-discarded-result
  (let [before (evening)
        discarded (town/advance before 1)
        changed (d/db-with before
                           [{:citizen/id :joan,
                             :citizen/trade-memory
                               {:expected {:buy {:flax {:coins 30,
                                                        :quantity 1}}}}}])
        kept (town/advance changed 1)]
    (is (= 12 (price (town/finish-learning discarded))))
    (is (= 30 (price (town/finish-learning kept))))))

(deftest waking-waits-for-learning-in-fast-forward
  (let [release (promise)
        started (promise)
        learn learning/learn]
    (with-redefs [learning/learn (fn [snapshot id]
                                   (deliver started true)
                                   (deref release 3000 nil)
                                   (learn snapshot id))]
      (try (let [asleep (town/advance (evening) 1000)
                 before-wake (d/db-with asleep
                                        [{:town/id :town,
                                          :town/time-ms (- morning 1000)}])
                 advancing (future (town/advance before-wake 1000))]
             (is (deref started 2000 false))
             (is (= :waiting (deref advancing 50 :waiting)))
             (deliver release true)
             (let [awake (deref advancing 2000 nil)]
               (is (nil? (:citizen/wake-ms (resident awake :joan))))
               (is (= 12 (price awake)))))
           (finally (deliver release true))))))

(deftest early-breakfast-waits-for-the-actual-sleeper
  (let [night (- morning 1)
        ready (d/db-with (town/initial-town)
                         (cons {:town/id :town, :town/time-ms night}
                               (for [id [:alice :hugh]]
                                 {:citizen/id id,
                                  :citizen/last-bedtime-ms bedtime,
                                  :citizen/sleep-outcome {:night-ms bedtime,
                                                          :surface :floor},
                                  :citizen/inventory {:roots 600},
                                  :citizen/hydration [900 night],
                                  :citizen/wake-ms (if (= id :alice)
                                                     morning
                                                     (+ morning hour))})))
        started (promise)
        release (promise)]
    (with-redefs [learning/learn (fn [_ id]
                                   (deliver started true)
                                   (deref release 3000 nil)
                                   {:prices [{:citizen/id id,
                                              :citizen/learned? true}]})]
      (try (let [asleep (learning/start ready
                                        (resident ready :hugh)
                                        (+ bedtime hour)
                                        (town/civil-time-ms (+ bedtime hour)))
                 advancing (future (town/advance asleep 1))]
             (is (deref started 2000 false))
             (is (= :waiting (deref advancing 50 :waiting)))
             (deliver release true)
             (let [awake (resident (deref advancing 2000 nil) :hugh)]
               (is (nil? (:citizen/wake-ms awake)))
               (is (:citizen/learned? awake))
               (is (= :breakfast (get-in awake [:citizen/action :kind])))))
           (finally (deliver release true))))))

(defn- with-temp-paths
  [f]
  (let [dump (Files/createTempFile "learning-test-"
                                   ".edn"
                                   (make-array FileAttribute 0))
        log (Files/createTempFile "learning-test-"
                                  ".log"
                                  (make-array FileAttribute 0))]
    (try (with-redefs [files/workspace-path {"town-dump.edn" dump,
                                             "logs/learning-errors.log" log}]
           (f (.toFile dump) (.toFile log)))
         (finally (Files/deleteIfExists dump) (Files/deleteIfExists log)))))

(deftest dump-credits-practice-once-before-wake
  (with-temp-paths
    (fn [file _]
      (let [before (d/db-with (evening)
                              [{:memory/citizen [:citizen/id :joan],
                                :memory/type :practice,
                                :practice/detail-for [:citizen/id :joan],
                                :practice/pending? true,
                                :practice/data {:day 1,
                                                :skill :spinning,
                                                :mode :independent,
                                                :activity :thread,
                                                :duration-ms hour,
                                                :experience-ms hour,
                                                :start-ms (- bedtime hour),
                                                :end-ms bedtime}}])
            asleep (town/advance before 1)]
        (town/dump-town! asleep)
        (let [{:keys [schema datoms]} (edn/read-string (slurp file))
              restored (d/init-db (map #(apply d/datom %) datoms) schema)
              joan (resident restored :joan)]
          (is (= morning (:citizen/wake-ms joan)))
          (is (= hour (get-in joan [:citizen/skills :spinning :acquired-ms])))
          (is (empty? (d/datoms restored :aevt :practice/pending?)))
          (is (= (town/skills restored :joan)
                 (town/skills (town/finish-learning asleep) :joan))))))))

(deftest dump-contains-learned-prices-before-wake
  (with-temp-paths (fn [file _]
                     (let [db (town/advance (evening) 1)]
                       (town/dump-town! db)
                       (let [datoms (:datoms (edn/read-string (slurp file)))
                             attrs (into {} (for [[_ a v] datoms] [a v]))]
                         (is (= morning (:citizen/wake-ms attrs)))
                         (is (= 12
                                (get-in attrs
                                        [:citizen/trade-memory :expected :buy
                                         :flax :coins])))
                         (is (= (inc bedtime) (:town/time-ms attrs))))))))

(deftest price-job-started-before-consolidation-still-finishes
  (let [asleep (with-redefs [learning/learn trade/learn-prices]
                 (town/advance (evening) 1))
        learned (town/finish-learning asleep)]
    (is (= 12 (price learned)))
    (is (identical? learned (town/finish-learning learned)))))

(deftest town-created-before-consolidation-keeps-its-history
  (let [db (evening)
        old-schema (apply dissoc (d/schema db) (keys memory/schema))
        before (d/db-with (d/with-schema db old-schema)
                          [(water-observation (dec bedtime) true)
                           (water-observation bedtime false)])
        learned (town/finish-learning (town/advance before 1))
        records (:memory/_citizen (resident learned :joan))]
    (is (= [2] (mapv :memory/count records)))
    (is (= {:chapel-well false}
           (memory/remembered-availability learned :joan :draw :water)))
    (is (= 12 (price learned)))
    (is (= (d/schema db) (d/schema learned)))))

(deftest delayed-consolidation-uses-the-bedtime-snapshot
  (let [before (d/db-with (evening) [(water-observation bedtime true)])
        started (promise)
        release (promise)
        consolidate consolidation/transactions]
    (with-redefs [consolidation/transactions
                    (fn [snapshot id]
                      (deliver started [(town/time-ms snapshot) id])
                      (deref release 3000 nil)
                      (consolidate snapshot id))]
      (try
        (let [job (town/advance before 1)
              _ (is (= [bedtime :joan] (deref started 2000 nil)))
              later (d/db-with job [(water-observation (inc bedtime) false)])]
          (deliver release true)
          (let [learned (learning/finish later :joan)
                memories (d/datoms learned :aevt :memory/citizen)
                record (d/entity learned (:e (first memories)))]
            (is (= {:chapel-well false}
                   (memory/remembered-availability learned :joan :draw :water)))
            (is (= 1 (:memory/count record)))
            (is (= :day (:memory/period record)))
            (is (= true (:observation/available? record)))))
        (finally (deliver release true))))))

(deftest dump-contains-consolidated-water-record
  (with-temp-paths
    (fn [file _]
      (let [observed (d/db-with (evening)
                                [(water-observation (dec bedtime) false)
                                 (water-observation bedtime true)])]
        (town/dump-town! (town/advance observed 1))
        (let [datoms (:datoms (edn/read-string (slurp file)))
              id (some (fn [[e a]] (when (= :memory/citizen a) e)) datoms)
              attrs (into {} (for [[e a v] datoms :when (= id e)] [a v]))]
          (is (= [:day 2 :water true]
                 ((juxt :memory/period :memory/count
                        :observation/good :observation/available?)
                   attrs)))
          (is (not-any? #(= :observation/citizen (second %)) datoms)))))))

(deftest consolidation-failure-aborts-the-whole-night
  (doseq [fail [(fn [_ _] (throw (ex-info "broken consolidation" {})))
                (fn [_ _] [[:db.fn/call
                            (fn [_]
                              (throw (ex-info "broken consolidation" {})))]])]]
    (with-temp-paths
      (fn [_ log-file]
        (with-redefs [consolidation/transactions fail]
          (let [current (atom (town/advance (evening) 1))
                error (try (swap! current learning/finish-all)
                           nil
                           (catch clojure.lang.ExceptionInfo error error))]
            (is (= :consolidation (:process (ex-data error))))
            (is (= 10 (price @current)))
            (is (re-find #"broken consolidation" (slurp log-file)))))))))

(deftest errors-include-the-original-cause-and-do-not-replace-an-export
  (with-temp-paths
    (fn [file log-file]
      (spit file "previous export\n")
      (with-redefs [learning/learn (fn [_ _]
                                     (throw (ex-info "broken learning"
                                                     {}
                                                     (Exception.
                                                       "underlying failure"))))]
        (let [error (try (town/dump-town! (town/advance (evening) 1))
                         nil
                         (catch clojure.lang.ExceptionInfo error error))
              log (slurp log-file)]
          (is (:learning-failure (ex-data error)))
          (is (= :prices (:process (ex-data error))))
          (is (= :joan (:citizen (ex-data error))))
          (is (= "previous export\n" (slurp file)))
          (is (= "22:00" (:clock (ex-data error))))
          (is (re-find #":day 1" log))
          (is (re-find #"broken learning" log))
          (is (re-find #"Caused by: .*underlying failure" log))
          (is (re-find #"learning_test.clj" log)))))))
