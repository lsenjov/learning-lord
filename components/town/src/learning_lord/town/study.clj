(ns learning-lord.town.study
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.skills :as skills]))

(defn end-observations
  [town teacher time]
  (reduce (fn [db {:keys [e v]}]
            (if (and (= :observation (:mode v))
                     (= (:citizen/id teacher) (:teacher v))
                     (< time (:study/next-ms (d/entity db e))))
              (d/db-with db [[:db/add e :study/next-ms time]])
              db))
    town
    (d/datoms town :aevt :study/session)))

(defn experience
  [citizen recipe mode start end teacher]
  (let [skill (skills/recipe-skill recipe)
        duration (- end start)
        owner (:db/id citizen)
        practice-mode (case mode
                        :household :instruction
                        :experiment :experimentation
                        mode)
        credit (* duration
                  (case mode
                    (:instruction :household) 1
                    :experiment 1/2
                    :observation 1/4
                    0))]
    (cond-> [(cond-> {:memory/citizen owner,
                      :memory/type :study,
                      :study/pending-for owner,
                      :study/recipe recipe,
                      :study/mode mode,
                      :study/start-ms start,
                      :study/end-ms end,
                      :study/progress-ms credit}
               teacher (assoc :study/teacher teacher))]
      (and skill (pos? duration) (not= mode :conversation))
        (conj {:memory/citizen owner,
               :memory/type :practice,
               :practice/detail-for owner,
               :practice/pending? true,
               :practice/data {:skill skill,
                               :activity recipe,
                               :mode practice-mode,
                               :start-ms start,
                               :end-ms end,
                               :day (calendar/calendar-day start),
                               :duration-ms duration,
                               :experience-ms (skills/contribution
                                                duration
                                                practice-mode)}}))))

(defn- consolidate
  [records item]
  (let [recipe (:study/recipe item)
        mode (:study/mode item)
        prior (records recipe)
        required (knowledge/required-ms recipe)
        amount (+ (:progress-ms prior 0) (:study/progress-ms item))
        teacher (:study/teacher item)]
    (if (or (= mode :teaching)
            (= :known (:state prior))
            (and (= :conversation mode) prior))
      records
      (assoc records
        recipe (cond-> {:state (cond (>= amount required) :known
                                     (pos? amount) :learning
                                     :else :aware),
                        :progress-ms (min amount required),
                        :source mode,
                        :study/id (:db/id item)}
                 teacher (assoc :teacher teacher)
                 (>= amount required) (assoc :learned-ms
                                        (:study/end-ms item)))))))

(defn learn
  [town citizen-id]
  (let [citizen (d/entity town [:citizen/id citizen-id])
        records (knowledge/records citizen)
        pending (sort-by (juxt :study/end-ms :db/id)
                         (:study/_pending-for citizen))
        updated (reduce consolidate records pending)]
    (into (cond-> []
            (not= updated records) (conj [:db/add (:db/id citizen)
                                          :citizen/knowledge updated]))
          (for [item pending] [:db/retract (:db/id item) :study/pending-for]))))
