(ns learning-lord.town.demand-comparison
  "Run in a separate JVM. The observation hooks temporarily wrap simulation functions."
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.food :as food]
            [learning-lord.town.household :as household]
            [learning-lord.town.report :as report]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.trade :as trade]))

(defn- entities [db attr] (map #(d/entity db (:e %)) (d/datoms db :aevt attr)))

(defn- sample
  [db houses]
  (let [now (sim/time-ms db)
        fields (frequencies (for [field (entities db :field/owner)
                                  :when (:crop (:field/state field))]
                              (:field/owner field)))]
    (reduce-kv
      (fn [result id members]
        (let [stores
                (household/storage-total db (first members) :chest/inventory)
              stock (apply merge-with + stores (map :citizen/inventory members))
              kcal (food/carried-kcal stock)
              ;; There is no missed-meal event. Count an overdue meal once
              ;; per deadline if an awake resident falls a full portion
              ;; behind.
              missed (for [person members
                           :let [due (:citizen/energy-deadline-ms person)]
                           :when (and due
                                      (not (:citizen/wake-ms person))
                                      (>= now
                                          (food/replenish due food/meal-kcal)))]
                       [(:citizen/id person) due])]
          (-> result
              (update-in [id :minimum-kcal] (fnil min Long/MAX_VALUE) kcal)
              (update-in [id :overdue] (fnil into #{}) missed)
              (update-in [id :section-samples] (fnil + 0) (get fields id 0))
              (assoc-in [id :stock] stock)
              (assoc-in [id :sown]
                        (reduce + (map #(:citizen/plantings % 0) members)))
              (assoc-in [id :planted] (get fields id 0))
              (assoc-in [id :kcal] kcal))))
      houses
      (group-by :citizen/household (entities db :citizen/id)))))

(defn- summary
  [db houses counts]
  (let [entries (remove :agreement (trade/ledger db))
        deals (filter #(= :accepted (:outcome %)) entries)]
    {:day (/ (sim/time-ms db) calendar/day-ms),
     :observations counts,
     :houses (update-vals houses #(update % :overdue count)),
     :ordinary (count (remove :clearance? deals)),
     :clearance (count (filter :clearance? deals)),
     :sold (frequencies (map :good deals)),
     :stockouts (count (filter #(= :out-of-stock (:outcome %)) entries)),
     :materials (count (filter #(= :materials (report/purchase-kind (:good %)))
                         deals))}))

(defn -main
  [& _]
  (let [counts (atom {})
        close report/finish-day
        discount @#'trade/discount
        forage @#'sim/harvest]
    (with-redefs [report/finish-day
                    (fn [db t]
                      (let [result (close db t)]
                        (doseq [p (entities result :household/id)
                                k [:production :travel :blocked :idle]]
                          (swap! counts update
                            k
                            (fnil + 0)
                            (get-in p [:household/economy :yesterday k] 0)))
                        result))
                  trade/discount
                    (fn [town seller source good time]
                      (swap! counts update
                        (if (< (#'trade/stock-hours good (:available source)) 4)
                          :scarce
                          :ample)
                        (fnil inc 0))
                      (discount town seller source good time))
                  sim/harvest
                    (fn [& args]
                      (swap! counts update :forage-batches (fnil inc 0))
                      (apply forage args))]
      (loop [db (sim/initial-town)
             n 0
             houses {}]
        (when (= n (* 86400 16)) (report/finish-day db (sim/time-ms db)))
        (when (zero? (mod n 86400)) (prn (summary db houses @counts)) (flush))
        (when (< n (* 86400 16))
          (let [after (sim/advance db 1000)
                step (inc n)]
            (recur
              after
              step
              (if (zero? (mod step 300)) (sample after houses) houses))))))))
