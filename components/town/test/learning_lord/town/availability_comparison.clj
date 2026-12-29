(ns learning-lord.town.availability-comparison
  "Run in a separate JVM to observe supplier availability over ten days."
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.food :as food]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.trade :as trade]
            [clojure.set :as set]))

(defn- entities [db attr] (map #(d/entity db (:e %)) (d/datoms db :aevt attr)))

(defn- observe-needs
  [db]
  (into {}
        (mapcat (fn [citizen]
                  (let [{:keys [missing fallback]}
                          (economy/material-needs db citizen (sim/time-ms db))]
                    (concat
                      (map (fn [[good n]] [[(:citizen/id citizen) good] n])
                        missing)
                      (map (fn [[good n]] [[(:citizen/id citizen) good] n])
                        fallback))))
          (filter :citizen/profession (entities db :citizen/id)))))

(defn- overdue-meals
  [db]
  (let [now (sim/time-ms db)]
    (into #{}
          (keep (fn [citizen]
                  (let [due (:citizen/energy-deadline-ms citizen)]
                    (when (and due
                               (not (:citizen/wake-ms citizen))
                               (>= now (food/replenish due food/meal-kcal)))
                      [(:citizen/id citizen) due]))))
          (entities db :citizen/id))))

(defn- summary
  [db day needs continuing meal-delays stalled-days output]
  (let [ledger (remove :agreement (trade/ledger db))
        start (* (dec day) calendar/day-ms)
        within? #(<= start % (dec (+ start calendar/day-ms)))
        day-ledger (filter #(within? (:time-ms %)) ledger)
        deals (filter #(= :accepted (:outcome %)) day-ledger)
        continuing-inquiries (filter #(continuing [(:buyer %) (:good %)])
                               day-ledger)
        outcomes (frequencies (map :outcome continuing-inquiries))
        economy (map :household/economy (entities db :household/id))
        memories (entities db :memory/type)
        buyers (filter #(and (= :trade (:memory/type %))
                             (= :buyer (:memory/role %)))
                 memories)
        reports (filter #(and (= :report (:memory/type %))
                              (= :restock (get-in % [:memory/fact :kind]))
                              (within? (:memory/learned-ms %)))
                  memories)
        previous-requesters (into #{}
                                  (map (juxt :buyer :good))
                                  (filter #(< (:time-ms %) start) ledger))
        prospective (filter #(previous-requesters [(:citizen/id (:memory/citizen
                                                                  %))
                                                   (:memory/good %)])
                      reports)]
    {:day day,
     :inquiries (count day-ledger),
     :out-of-stock (count (filter #(= :out-of-stock (:outcome %)) day-ledger)),
     :purchases (count deals),
     :goods-bought (frequencies (map :good deals)),
     :units-bought (reduce (fn [totals {:keys [good quantity]}]
                             (update totals good (fnil + 0) quantity))
                     {}
                     deals),
     :output-units output,
     :travel-hours
       (reduce + 0 (map #(get-in % [:yesterday :travel] 0) economy)),
     :production-hours
       (reduce + 0 (map #(get-in % [:yesterday :production] 0) economy)),
     :continuing-needs (count continuing),
     :continuing-inquiries (count continuing-inquiries),
     :continuing-purchases (get outcomes :accepted 0),
     :continuing-stockouts (get outcomes :out-of-stock 0),
     :needs (count needs),
     :meal-delays (count meal-delays),
     :production-stalled-households
       (count (filter #(zero? (get-in % [:yesterday :production] 0)) economy)),
     :stalled-2plus-days (count (filter #(>= % 2) (vals stalled-days))),
     :buyer-travel-ms (reduce + 0 (keep :memory/travel-ms buyers)),
     :restock-reports (count reports),
     :restock-prior-customers (count prospective),
     :continuing-travel-ms (reduce +
                             0
                             (for [m buyers
                                   :when (and (within? (:memory/occurred-ms m))
                                              (continuing [(:memory/originator
                                                             m)
                                                           (:memory/good m)]))]
                               (:memory/travel-ms m 0)))}))

(defn- stalled
  [db previous]
  (into {}
        (for [house (entities db :household/id)
              :let [id (:household/id house)]
              :when (zero? (get-in house
                                   [:household/economy :yesterday :production]
                                   0))]
          [id (inc (get previous id 0))])))

(defn -main
  [& _]
  (let [collect tax/collect-output]
    ;; Simulated slices can be discarded and replayed. Keep counters on
    ;; their snapshots.
    (with-redefs [tax/collect-output
                    (fn [db citizen good quantity]
                      (let [[after kept] (collect db citizen good quantity)]
                        [(vary-meta after
                                    update-in
                                    [::output good]
                                    (fnil + 0)
                                    quantity) kept]))]
      (loop [db (sim/initial-town)
             step 1
             previous (set (keys (observe-needs db)))
             meal-delays #{}
             stalls {}]
        (when (<= step (* 10 86400))
          (let [after (sim/advance db 1000)
                meals (if (zero? (mod step 300))
                        (into meal-delays (overdue-meals after))
                        meal-delays)]
            (if (zero? (mod step 86400))
              (let [needs (set (keys (observe-needs after)))
                    stalls (stalled after stalls)]
                (prn (summary after
                              (quot step 86400)
                              needs
                              (set/intersection previous needs)
                              meals
                              stalls
                              (::output (meta after))))
                (flush)
                (recur (vary-meta after dissoc ::output)
                       (inc step)
                       needs
                       meals
                       stalls))
              (recur after (inc step) previous meals stalls))))))))
