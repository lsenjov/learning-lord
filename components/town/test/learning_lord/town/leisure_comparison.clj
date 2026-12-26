(ns learning-lord.town.leisure-comparison
  (:require [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.needs :as needs]))

(defn- people [db] (map #(d/entity db (:e %)) (d/datoms db :aevt :citizen/id)))

(defn- checkpoint
  [db]
  (let [t (town/time-ms db)
        states (map #(needs/current % t) (people db))]
    {:hour (quot t 3600000),
     :social-cap (count (filter #(>= (:social-ms %) needs/max-social-ms)
                          states)),
     :boredom-cap (count (filter #(>= (:boredom %) 100) states)),
     :contacts (reduce +
                 (for [s states]
                   (count (filter #(and (vector? %) (= :person (first %)))
                            (keys (:exposure-ms s))))))}))

(defn- summary
  [db]
  (let [citizens (people db)
        reports (for [{:keys [v]} (d/datoms db :aevt :household/id)]
                  (:yesterday (town/household-economy db v)))
        visits (for [c citizens
                     [id g] (:gatherings
                              (town/inspect-citizen db (:citizen/id c)))]
                 {id (get-in g [:overall :visits])})
        outings (for [c citizens [_ result] (:citizen/outcomes c)] result)]
    {:hours (apply merge-with
              +
              (map #(select-keys % [:production :travel :blocked :idle])
                reports)),
     :visits (apply merge-with + visits),
     :social-outings (apply merge-with
                       +
                       {:visits 0, :successes 0}
                       (map #(select-keys % [:visits :successes]) outings)),
     :repeat-failures
       (reduce + (map #(max 0 (dec (- (:visits %) (:successes %)))) outings)),
     :conversations (count (d/datoms db :aevt :conversation/start-ms))}))

(defn run-day
  []
  (loop [db (town/initial-town)
         second 0]
    (when (zero? (mod second 7200)) (prn (checkpoint db)) (flush))
    (if (= second 86400)
      (summary (town/finish-learning db))
      (recur (town/advance db 1000) (inc second)))))
