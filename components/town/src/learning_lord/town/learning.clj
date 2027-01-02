(ns learning-lord.town.learning
  (:require [learning-lord.town.availability :as availability]
            [learning-lord.town.discovery :as discovery]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.study :as study]
            [learning-lord.town.skills :as skills]
            [clojure.java.io :as io]
            [datascript.core :as d]
            [learning-lord.town.consolidation :as consolidation]
            [learning-lord.town.files :as files]
            [learning-lord.town.memory :as memory]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.question-needs :as question-needs])
  (:import (java.io PrintWriter)
           (java.time Instant)
           (java.util.concurrent ArrayBlockingQueue
                                 Callable
                                 ExecutionException
                                 Future
                                 ThreadFactory
                                 ThreadPoolExecutor
                                 ThreadPoolExecutor$CallerRunsPolicy
                                 TimeUnit)))

(defonce ^:private workers
  (let [n (max 1 (min 4 (- (.availableProcessors (Runtime/getRuntime)) 2)))]
    (doto (ThreadPoolExecutor. n
                               n
                               30
                               TimeUnit/SECONDS
                               (ArrayBlockingQueue. 256)
                               (reify
                                 ThreadFactory
                                   (newThread [_ task]
                                     (doto (Thread. task "Nighttime learning")
                                       (.setDaemon true))))
                               (ThreadPoolExecutor$CallerRunsPolicy.))
      (.allowCoreThreadTimeOut true))))

(defn- run-process
  [process f]
  (try (f)
       (catch Throwable cause
         (throw (ex-info (or (.getMessage cause) (str cause))
                         {:process process}
                         cause)))))

(defn learn
  "Return transactions derived solely from the bedtime snapshot."
  [town id]
  (let [citizen (d/entity town [:citizen/id id])
        time (:town/time-ms (d/entity town [:town/id :town]) 0)
        suppliers (run-process :availability #(availability/learn town id))
        snapshot (if (seq suppliers) (d/db-with town suppliers) town)]
    {:discovery (run-process :discovery #(discovery/remember citizen time)),
     :availability suppliers,
     :study (run-process :study #(study/learn town id)),
     :planning (run-process :planning #(plans/learn town id)),
     :skills (run-process :skills #(skills/learn town id)),
     :prices (run-process :prices #(trade/learn-prices town id)),
     :questions (run-process :questions
                             #(question-needs/transactions snapshot id)),
     :consolidation (run-process :consolidation
                                 #(consolidation/transactions town id))}))

(defn- failure
  [context cause]
  (let [file (.toFile (files/workspace-path "logs/learning-errors.log"))
        ;; The original price-only worker returned unlabelled failures.
        process (or (:process (ex-data cause)) :prices)
        label (case process
                :study "Recipe learning"
                :planning "Household planning"
                :skills "Skill learning"
                :prices "Price learning"
                :consolidation "Memory consolidation"
                :questions "Question reassessment"
                :discovery "Idea discovery"
                "Nighttime learning")
        message (str label
                     " failed for " (or (:citizen-name context)
                                        (name (:citizen context)))
                     ". " (.getMessage ^Throwable cause))
        minutes (quot (:civil-time-ms context) 60000)
        details (assoc context
                  :learning-failure true
                  :process process
                  :day (inc (quot minutes 1440))
                  :clock (format "%02d:%02d"
                                 (mod (quot minutes 60) 24)
                                 (mod minutes 60)))]
    (try (io/make-parents file)
         (with-open [out (PrintWriter. (io/writer file :append true))]
           (.println out (str (Instant/now) " " (pr-str details)))
           (.printStackTrace ^Throwable cause out)
           (when (.checkError out)
             (throw (java.io.IOException. "Write failed"))))
         (ex-info (str message " See " file) details cause)
         (catch Exception log-error
           (.printStackTrace ^Throwable cause)
           (ex-info
             (str message " Could not write " file ". " (.getMessage log-error))
             details
             cause)))))

(defn start
  [town citizen time civil-time]
  (let [town (memory/with-schema town)
        id (:citizen/id citizen)
        context {:citizen id,
                 :citizen-name (:citizen/name citizen),
                 :household (:citizen/household citizen),
                 :bedtime-ms time,
                 :civil-time-ms civil-time}
        ;; Snapshot-local handles survive db-with, but never enter datoms
        ;; or exports. Discarding a tentative simulation step discards its
        ;; handles as well.
        snapshot (-> (vary-meta town dissoc ::jobs)
                     (d/db-with [{:town/id :town, :town/time-ms time}]))
        work learn
        task (.submit ^ThreadPoolExecutor workers
                      ^Callable (fn [] (work snapshot id)))]
    (-> (trade/begin-night town citizen)
        (vary-meta assoc-in [::jobs id] [task context]))))

(defn- apply-batch
  [db process tx]
  (if (seq tx) (run-process process #(d/db-with db tx)) db))

(defn finish
  [town id]
  (if-let [[^Future task context] (get (::jobs (meta town)) id)]
    (try (let [result (.get task)
               ;; Jobs started before a live reload can still return just
               ;; price transactions.
               batches (if (map? result) result {:prices result})
               updated (reduce-kv apply-batch town batches)]
           (vary-meta updated update ::jobs dissoc id))
         (catch InterruptedException ex (throw ex))
         (catch ExecutionException ex (throw (failure context (.getCause ex))))
         (catch Throwable ex (throw (failure context ex))))
    town))

(defn drain
  "Consume completed results without waiting for slower citizens."
  [town]
  (reduce-kv (fn [db id [^Future task]] (if (.isDone task) (finish db id) db))
             town
             (::jobs (meta town))))

(defn finish-all [town] (reduce finish town (keys (::jobs (meta town)))))
