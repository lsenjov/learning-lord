(ns learning-lord.town.study
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.techniques :as tech]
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

(defn practice
  ([citizen method technique mode start end]
   (practice citizen method technique mode start end nil))
  ([citizen method technique mode start end teacher]
   (let [duration (- end start)
         owner (:db/id citizen)
         practice-mode (case mode
                         :household :instruction
                         (:experiment :experiment-success :experiment-failure)
                           :experimentation
                         mode)
         credit (* duration
                   (case mode
                     (:instruction :household :supervised :experiment-success) 1
                     (:independent :experiment :experiment-failure) 1/2
                     :observation 1/4
                     0))]
     (cond-> [(cond-> {:memory/citizen owner,
                       :memory/type :study,
                       :study/pending-for owner,
                       :study/mode mode,
                       :study/start-ms start,
                       :study/end-ms end,
                       :study/progress-ms credit}
                method (assoc :study/recipe method)
                technique (assoc :study/technique technique)
                teacher (assoc :study/teacher teacher))]
       (and technique (pos? duration) (not= mode :conversation))
         (conj {:memory/citizen owner,
                :memory/type :practice,
                :practice/detail-for owner,
                :practice/pending? true,
                :practice/staged? true,
                :practice/data {:skill technique,
                                :activity (or method technique),
                                :mode practice-mode,
                                :start-ms start,
                                :end-ms end,
                                :day (calendar/calendar-day start),
                                :duration-ms duration,
                                :experience-ms (skills/contribution
                                                 duration
                                                 practice-mode)}})))))

(defn experience
  [citizen recipe mode start end teacher]
  (practice citizen
            recipe
            (or (knowledge/study-target citizen recipe)
                (skills/recipe-skill recipe))
            mode
            start
            end
            teacher))

(defn- consolidate
  [[records techniques] item]
  (let [method (:study/recipe item)
        technique (:study/technique item)
        mode (:study/mode item)
        prior (records method)
        credit (:study/progress-ms item)
        permitted? (and technique (tech/can-learn? techniques technique))
        techniques (if (= mode :teaching)
                     techniques
                     (tech/credit techniques technique credit mode))
        explained? (or (:understood? prior)
                       (#{:instruction :household :independent :supervised
                          :experiment-success}
                        mode)
                       (and (= mode :observation)
                            (= 1 (count (tech/practised method))))
                       (and (#{:experiment :experiment-failure} mode)
                            (:understood? prior)))
        record (cond-> {:state
                          (if (and permitted? (pos? credit)) :learning :aware),
                        :progress-ms (+ (:progress-ms prior 0)
                                        (if permitted? credit 0)),
                        :source mode,
                        :study/id (:db/id item),
                        :last-ms (:study/end-ms item)}
                 explained? (assoc :understood? true)
                 (:study/teacher item) (assoc :teacher (:study/teacher item)))]
    [(if (or (nil? method)
             (= mode :teaching)
             (= :known (:state prior))
             (and (= mode :conversation) prior))
       records
       (assoc records method record)) techniques]))

(defn- capabilities
  [records techniques]
  (reduce-kv (fn [m method record]
               (if (and (:understood? record)
                        (not= :known (:state record))
                        (every? #(tech/knows? techniques %)
                                (tech/required method)))
                 (assoc m
                   method (assoc record
                            :state :known
                            :learned-ms (:last-ms record)))
                 m))
             records
             records))

(defn learn
  [town citizen-id]
  (let [citizen (d/entity town [:citizen/id citizen-id])
        id (:db/id citizen)
        records (knowledge/records citizen)
        old (:citizen/techniques citizen {})
        practised (reduce
                    (fn [records entry]
                      (let [{:keys [skill mode duration-ms]} (:practice/data
                                                               entry)]
                        (if (and (:practice/pending? entry)
                                 (= mode :independent)
                                 (not (:practice/staged? entry)))
                          (tech/credit records skill (/ duration-ms 2) mode)
                          records)))
                    old
                    (:practice/_detail-for citizen))
        pending (sort-by (juxt :study/end-ms :db/id)
                         (:study/_pending-for citizen))
        [studied techniques] (reduce consolidate [records practised] pending)
        updated (capabilities studied techniques)]
    (into (cond-> []
            (not= updated records) (conj [:db/add id :citizen/knowledge
                                          updated])
            (not= techniques old) (conj [:db/add id :citizen/techniques
                                         techniques]))
          (for [item pending] [:db/retract (:db/id item) :study/pending-for]))))
