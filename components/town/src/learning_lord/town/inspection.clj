(ns learning-lord.town.inspection
  (:require [clojure.java.io :as io]
            [clojure.pprint :as pprint]
            [datascript.core :as d]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.simulation :as sim])
  (:import (java.nio.file Files Path StandardCopyOption)
           (java.nio.file.attribute FileAttribute)))

(def market-goods (vec (sort (keys pricing/starting-prices))))

(def ^:private empty-day {:units 0, :coins 0, :failures {}})

(defn- market-window [today] (range (max 1 (- today 89)) (inc today)))

(defn- record-trade
  [day {:keys [quantity coins outcome]}]
  (let [day (or day empty-day)]
    (if (= :accepted outcome)
      (let [price (/ coins quantity)]
        (-> day
            (update :units + quantity)
            (update :coins + coins)
            (update :low #(min (or % price) price))
            (update :high #(max (or % price) price))))
      (update-in day [:failures outcome] (fnil inc 0)))))

(defn refresh-market
  "Retain 90 completed days plus today from successive town snapshots."
  [town {:keys [last-eid totals recent], :or {last-eid 0}}]
  (let [today (sim/calendar-day (sim/time-ms town))
        days (range (max 1 (- today 90)) (inc today))
        ;; Trade entries are appended as new entities. Their timestamps can
        ;; arrive out of order within a simulation step.
        entries (take-while
                  #(= :trade/entry (:a %))
                  (d/seek-datoms town :aevt :trade/entry (inc last-eid)))]
    (reduce (fn [market {:keys [e v]}]
              (let [day (sim/calendar-day (:time-ms v))]
                (cond-> (assoc market :last-eid e)
                  (<= (first days) day today)
                    (update-in [:totals day (:good v)] record-trade v)
                  (= :accepted (:outcome v))
                    (update-in [:recent (:good v)]
                               #(vec (take 5
                                           (sort-by :time-ms
                                                    >
                                                    (cons (dissoc v :turns)
                                                          %))))))))
      {:last-eid last-eid,
       :today today,
       :recent recent,
       :totals (select-keys totals days)}
      entries)))

(defn- summaries
  [totals good days]
  (mapv (fn [day]
          (let [{:keys [units coins], :as summary}
                  (get-in totals [day good] empty-day)]
            (cond-> (assoc summary :day day)
              (pos? units) (assoc :average (/ coins units)))))
    days))

(defn market-days
  "Return up to 90 daily summaries, oldest first, including today."
  [{:keys [today totals]} good]
  (summaries totals good (market-window today)))

(defn completed-days
  "Return the most recent completed days, oldest first."
  [{:keys [today totals]} good length]
  (summaries totals good (range (max 1 (- today (min length 90))) today)))

(defn- dump-path
  []
  (let [cwd (.toAbsolutePath (Path/of "." (make-array String 0)))
        directories (iterate #(.getParent ^Path %) (.normalize cwd))
        root (some (fn [^Path directory]
                     (when (.isFile (.toFile (.resolve directory
                                                       "workspace.edn")))
                       directory))
                   (take-while some? directories))]
    (.resolve ^Path (or root (.normalize cwd)) "town-dump.edn")))

(defn dump-town!
  "Write one current database snapshot as plain EDN and return its path."
  [town]
  (let [target (dump-path)
        temporary (Files/createTempFile (.getParent target)
                                        ".town-dump-"
                                        ".edn"
                                        (make-array FileAttribute 0))]
    (try (with-open [writer (io/writer (.toFile temporary) :encoding "UTF-8")]
           (binding [*print-length* nil
                     *print-level* nil]
             (pprint/pprint {:schema (d/schema town),
                             :datoms (mapv (fn [{:keys [e a v tx]}] [e a v tx])
                                       (d/datoms town :eavt))}
                            writer)))
         (Files/move temporary
                     target
                     (into-array StandardCopyOption
                                 [StandardCopyOption/ATOMIC_MOVE
                                  StandardCopyOption/REPLACE_EXISTING]))
         (finally (Files/deleteIfExists temporary)))))
