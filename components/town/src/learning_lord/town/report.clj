(ns learning-lord.town.report
  (:require [datascript.core :as d]
            [learning-lord.town.food :as food]))

(defn purchase-kind
  [good]
  (cond (pos? (food/kcal-per-unit good)) :food
        (#{:garment :reinforced-garment :woollen-garment :boots :shoes} good)
          :clothing
        (#{:bowl :water-jug :candle :blanket :storage-jar :cooking-pot} good)
          :housewares
        :else :materials))

(defn payment
  "Apply signed amounts to the purse and its daily totals together."
  [purse amounts]
  {:db/id (:db/id purse),
   :household/coins (reduce + (:household/coins purse) (vals amounts)),
   :household/receipts (merge-with + (:household/receipts purse) amounts)})

(defn- time-totals
  [{:keys [since category totals], :or {totals {}}} time]
  (if (and since (not= category :personal))
    (update totals category (fnil + 0) (- time since))
    totals))

(defn record-time
  [town citizen start end category]
  (let [state (:citizen/report-time citizen)]
    (if (or (>= start end) (= category (:category state)))
      town
      (d/db-with town
                 [{:db/id (:db/id citizen),
                   :citizen/report-time {:since start,
                                         :category category,
                                         :totals (time-totals state
                                                              start)}}]))))

(def ^:private empty-period
  {:sales 0,
   :commissions 0,
   :revenue-tax 0,
   :materials 0,
   :food 0,
   :clothing 0,
   :construction 0,
   :wealth-tax 0,
   :production 0,
   :travel 0,
   :blocked 0,
   :idle 0})

(defn- summary
  [totals]
  (let [{:keys [sales commissions revenue-tax materials food clothing
                construction wealth-tax production travel blocked idle],
         :as period}
          (merge empty-period totals)
        income
          (+ sales commissions revenue-tax materials (:export-tariff period 0))
        productive (+ production travel)
        available (+ productive blocked idle)]
    (assoc period
      :production-income income
      :cash-flow (+ income
                    food
                    clothing
                    construction
                    wealth-tax
                    (:tuition period 0)
                    (:housewares period 0))
      :available available
      :utilisation (when (pos? available) (/ productive available))
      :productive-rate (when (pos? productive) (/ income productive))
      :effective-rate (when (pos? available) (/ income available)))))

(defn- close-household
  [purse elapsed]
  (let [hours (update-vals elapsed #(/ % 3600000))
        today (merge (:household/receipts purse {}) hours)
        days (vec (take-last 14
                             (conj (:household/economy-days purse []) today)))]
    {:db/id (:db/id purse),
     :household/receipts {},
     :household/economy-days days,
     :household/economy {:days (count days),
                         :yesterday (summary today),
                         :rolling (summary (apply merge-with + days))}}))

(defn finish-day
  [town time]
  (let [intervals (d/datoms town :aevt :citizen/report-time)
        elapsed (reduce (fn [by-owner {:keys [e v]}]
                          (let [owner (:citizen/household (d/entity town e))]
                            (update by-owner
                                    owner
                                    #(merge-with + % (time-totals v time)))))
                  {}
                  intervals)]
    (d/db-with town
               (concat (for [{:keys [e v]} (d/datoms town :aevt :household/id)]
                         (close-household (d/entity town e) (elapsed v {})))
                       (for [{:keys [e]} intervals]
                         [:db/retract e :citizen/report-time])))))

(defn household-economy
  [town owner]
  (:household/economy (d/entity town [:household/id owner]) {:days 0}))
