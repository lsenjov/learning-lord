(ns learning-lord.town.inspection
  (:require [clojure.java.io :as io]
            [clojure.pprint :as pprint]
            [datascript.core :as d]
            [learning-lord.town.files :as files]
            [learning-lord.town.learning :as learning]
            [learning-lord.town.market-volumes :as volumes]
            [learning-lord.town.production :as production]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.simulation :as sim])
  (:import (java.nio.file Files StandardCopyOption)
           (java.nio.file.attribute FileAttribute)))

(def market-goods (vec (sort (keys pricing/starting-prices))))

(defn production-inputs
  "Return distinct consumed input sets for methods that produce a good."
  [good]
  (second (reduce (fn [[seen methods] method]
                    (let [inputs (vec (sort (keys (:inputs (production/recipes
                                                             method)))))]
                      (if (contains? seen inputs)
                        [seen methods]
                        [(conj seen inputs)
                         (conj methods {:method method, :inputs inputs})])))
            [#{} []]
            (get production/methods-by-good good))))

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
       :current (volumes/snapshot town (sim/time-ms town)),
       :history (:town/market-days (d/entity town [:town/id :town])),
       :recent recent,
       :totals (select-keys totals days)}
      entries)))

(defn- summaries
  [{:keys [totals today current history]} good days]
  (mapv (fn [day]
          (let [{:keys [units coins], :as summary}
                  (get-in totals [day good] empty-day)
                snapshot (if (= day today) current (get history day))]
            (cond-> (assoc summary :day day)
              snapshot (assoc :available
                         (get-in snapshot [:available good] 0) :unfulfilled
                         (get-in snapshot [:unfulfilled good] 0))
              (pos? units) (assoc :average (/ coins units)))))
    days))

(defn market-days
  "Return up to 90 daily summaries, oldest first, including today."
  [{:keys [today], :as market} good]
  (summaries market good (market-window today)))

(defn completed-days
  "Return the most recent completed days, oldest first."
  [{:keys [today], :as market} good length]
  (summaries market good (range (max 1 (- today (min length 90))) today)))

(defn dump-town!
  "Write one current database snapshot as plain EDN and return its path."
  [town]
  (let [town (learning/finish-all town)
        target (files/workspace-path "town-dump.edn")
        temporary (Files/createTempFile (.getParent target)
                                        ".town-dump-"
                                        ".edn"
                                        (make-array FileAttribute 0))]
    (try (with-open [writer (io/writer (.toFile temporary) :encoding "UTF-8")]
           (binding [*print-length* nil
                     *print-level* nil
                     *print-meta* true]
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
