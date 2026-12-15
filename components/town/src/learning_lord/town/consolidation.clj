(ns learning-lord.town.consolidation
  "A summary keeps the newest observation as its entity. Its timestamp, state
  and ID therefore still resolve simultaneous observations exactly as before."
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.memory :as memory]))

(def ^:private daily-days 7)
(def ^:private month-days 30)
(def ^:private year-days (* 12 month-days))

(defn- period-start [day length] (inc (* length (quot (dec day) length))))

(defn- bucket
  [today observation]
  (let [day (calendar/calendar-day (:observation/time-ms observation))
        month (period-start day month-days)]
    (cond (< today (+ day daily-days)) [:day day]
          (< today (+ month year-days)) [:month month]
          :else [:year (period-start day year-days)])))

(defn- subject
  [observation]
  [(:observation/activity observation) (:db/id (:observation/place observation))
   (:observation/good observation)])

(defn- fresh-observations
  [town citizen]
  ;; Observation IDs increase as experiences are recorded. Seek past
  ;; unrelated trade and foraging history that earlier nights have already
  ;; seen.
  (let [id (:db/id citizen)
        start (inc (:citizen/last-observation-id citizen 0))]
    (->> (d/seek-datoms town :avet :observation/citizen id start)
         (take-while #(and (= :observation/citizen (:a %)) (= id (:v %))))
         (mapv #(d/entity town (:e %))))))

(defn- due-summaries
  [town id today]
  (map #(d/entity town (:e %))
    (d/index-range town :memory/due [id 0] [id today])))

(defn- latest-wells
  [citizen observations]
  (let [current
          (into {} (map (juxt subject identity)) (:memory/_current-for citizen))
        latest (reduce (fn [known o] (update known (subject o) memory/newer o))
                 current
                 (filter #(= :draw (:observation/activity %)) observations))]
    (mapcat (fn [[key o]]
              (let [old (get current key)]
                (when (not= (:db/id old) (:db/id o))
                  (cond-> [[:db/add (:db/id o) :memory/current-for
                            (:db/id citizen)]]
                    old (conj [:db/retract (:db/id old)
                               :memory/current-for])))))
      latest)))

(defn- water-stats
  [items]
  (let [successes
          (reduce +
            (map #(get % :memory/successes (if (:observation/available? %) 1 0))
              items))
        last-seen (fn [attr wet?]
                    (reduce max
                      -1
                      (keep #(or (attr %)
                                 (when (= wet? (:observation/available? %))
                                   (:observation/time-ms %)))
                            items)))
        wet (last-seen :memory/last-success-ms true)
        dry (last-seen :memory/last-failure-ms false)]
    (cond-> {:memory/successes successes}
      (>= wet 0) (assoc :memory/last-success-ms wet)
      (>= dry 0) (assoc :memory/last-failure-ms dry))))

(defn- field-stats
  [items]
  {:memory/crop-counts (reduce (fn [counts item]
                                 (if-let [prior (:memory/crop-counts item)]
                                   (merge-with + counts prior)
                                   (if-let [crop (:crop (:observation/state
                                                          item))]
                                     (update counts crop (fnil inc 0))
                                     counts)))
                         {}
                         items)})

(defn- summarize
  [town id [[activity :as subject] [period start]] sources]
  (let [key [id subject period start]
        existing (first (d/datoms town :avet :memory/key key))
        items (cond-> sources existing (conj (d/entity town (:e existing))))
        latest (reduce memory/newer items)
        eid (:db/id latest)
        due (case period
              :day (+ start daily-days)
              :month (+ start year-days)
              :year nil)
        summary (merge {:db/id eid,
                        :memory/citizen id,
                        :memory/key key,
                        :memory/period period,
                        :memory/start-day start,
                        :memory/count (reduce +
                                        (map #(get % :memory/count 1) items)),
                        :memory/first-ms (reduce min
                                           (map #(or (:memory/first-ms %)
                                                     (:observation/time-ms %))
                                             items))}
                       (case activity
                         :draw (water-stats items)
                         :field (field-stats items)))]
    (into (cond-> [(cond-> summary due (assoc :memory/due [id due]))]
            (:observation/citizen latest) (conj [:db/retract eid
                                                 :observation/citizen])
            (and (not due) (:memory/due latest)) (conj [:db/retract eid
                                                        :memory/due]))
          (for [o items
                :when (not= eid (:db/id o))]
            [:db/retractEntity (:db/id o)]))))

(defn transactions
  "Summarize only this citizen's new inspections and periods due for rollup."
  [town citizen-id]
  (let [citizen (d/entity town [:citizen/id citizen-id])
        id (:db/id citizen)
        today (calendar/calendar-day (:town/time-ms
                                       (d/entity town [:town/id :town])))
        fresh (fresh-observations town citizen)
        routine (filter #(or (= :field (:observation/activity %))
                             (and (= :draw (:observation/activity %))
                                  (= :water (:observation/good %))))
                  fresh)
        groups (group-by #(vector (subject %) (bucket today %))
                         (concat routine (due-summaries town id today)))]
    (into (cond-> []
            (seq fresh) (conj [:db/add id :citizen/last-observation-id
                               (:db/id (peek fresh))]))
          (concat (latest-wells citizen routine)
                  (mapcat (fn [[key observations]]
                            (summarize town id key observations))
                    groups)))))
