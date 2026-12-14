(ns learning-lord.town.learning-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.files :as files]
            [learning-lord.town.interface :as town]
            [learning-lord.town.learning :as learning])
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
                                   [{:citizen/id id, :citizen/learned? true}])]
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
          (is (= :joan (:citizen (ex-data error))))
          (is (= "previous export\n" (slurp file)))
          (is (= "22:00" (:clock (ex-data error))))
          (is (re-find #":day 1" log))
          (is (re-find #"broken learning" log))
          (is (re-find #"Caused by: .*underlying failure" log))
          (is (re-find #"learning_test.clj" log)))))))
