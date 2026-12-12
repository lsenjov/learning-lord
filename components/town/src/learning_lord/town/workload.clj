(ns learning-lord.town.workload
  (:require [datascript.core :as d]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.production :as production]))

(defn hourly-rate
  [citizen]
  (max production/minimum-hourly-return
       (:citizen/carpentry-rate citizen pricing/baseline-hourly-return)))

(defn- adjusted-rate
  [rate days]
  (let [{:keys [busy idle]} (apply merge-with + {:busy 0, :idle 0} days)
        share (/ busy (+ busy idle))
        factor (cond (< share 1/4) 9/10
                     (< share 1/2) 19/20
                     (<= share 3/4) 1
                     (< share 9/10) 21/20
                     :else 11/10)]
    (max production/minimum-hourly-return
         (Math/round (double (* rate factor))))))

(defn- totals-at
  [{:keys [since today activity], :or {today {}}} time]
  (if (and (#{:busy :idle} activity) (< since time))
    (update today activity (fnil + 0) (- time since))
    today))

(defn record-time
  "Keep a continuous activity open across simulation ticks."
  [town citizen start end status]
  (let [state (:citizen/workload citizen {})]
    (if (or (>= start end) (= status (:activity state)))
      town
      (d/db-with town
                 [{:db/id (:db/id citizen),
                   :citizen/workload (assoc state
                                       :today (totals-at state start)
                                       :activity status
                                       :since start)}]))))

(defn finish-day
  [town time]
  (let [changes
          (for [{:keys [e v]} (d/datoms town :aevt :citizen/workload)
                :when (:activity v)
                :let [completed (totals-at v time)
                      days (vec (take-last 7 (conj (:days v []) completed)))]]
            (cond-> {:db/id e, :citizen/workload {:days days}}
              (seq completed) (assoc :citizen/carpentry-rate
                                (adjusted-rate (hourly-rate (d/entity town e))
                                               days))))]
    (if (seq changes) (d/db-with town changes) town)))
