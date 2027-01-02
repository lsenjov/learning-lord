(ns learning-lord.town.supply
  (:require [learning-lord.town.food :as food]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.requirement :as requirement]
            [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.production :as production]
            [learning-lord.town.tax :as tax]))

(defn- deliveries
  [members time]
  (mapcat
    (fn [member]
      (let [{:keys [kind good quantity complete-ms]} (:citizen/action member)]
        (when (and (or (= kind :collect) (and (= kind :craft) complete-ms))
                   (<= (or complete-ms time) (+ time calendar/day-ms)))
          (if (= kind :collect)
            [[(or complete-ms time) member good quantity :paid]]
            (for [[output n] (production/finishing-outputs member)]
              [(+ complete-ms
                  (* 3600000 (:passive-hours (production/recipes good) 0)))
               member output n])))))
    members))

(defn processing
  [town citizen]
  (for [{:keys [e v]} (d/datoms town :aevt :place/batch)
        :let [station (d/entity town e)]
        :when (if-let [producer (:producer v)]
                (= (:citizen/id citizen) producer)
                ;; Batches started before producer tracking need a local
                ;; inspection.
                (and (= (:citizen/household citizen) (:place/owner station))
                     (navigation/visible? (household/room-geometry town)
                                          (:citizen/position citizen)
                                          (:place/position station)
                                          (:fixture/home station))))]
    [station v]))

(defn passive-output
  [town citizen]
  (for [[_ {:keys [good ready-ms]}] (processing town citizen)
        [output n] (production/outputs good)]
    [ready-ms citizen output n]))

(defn- with-orders
  [town citizen stock]
  (reduce (fn [s o] (update s (:good o) (fnil + 0) (advance/anticipated o)))
    stock
    (advance/pending town citizen)))

(defn planned-stock
  [town citizen]
  (with-orders town citizen (household/planning-stock town citizen)))

(defn clothing-needed?
  [citizen time stock]
  (and (plans/available? citizen :garment time)
       (pos? (requirement/shortfall :clothing 1 stock))))

(defn seek-clothing?
  [town citizen time]
  (and (goods/clothing-due? (:citizen/clothing-until-ms citizen) time)
       (clothing-needed? citizen time (planned-stock town citizen))))

(defn energy-deadline
  [town citizen]
  (or (:citizen/energy-deadline-ms citizen)
      (let [world (d/entity town [:town/id :town])]
        (food/initial-deadline (:town/food-start-ms world
                                                    (:town/time-ms world 0))))))

(defn can-provision?
  [town citizen time]
  (or (plans/available? citizen :food time)
      (>= time (energy-deadline town citizen))))

(defn food-to-buy
  [town citizen time]
  (if (can-provision? town citizen time)
    (household/food-needed town citizen)
    0))

(defn forecast-from
  [town citizen time stock]
  (let [members [citizen]
        anticipated (with-orders town citizen stock)
        incoming (concat (deliveries members time)
                         (passive-output town citizen)
                         (farming/expected-harvests town members time))]
    (reduce (fn [{:keys [carry], :as result} [at member good n paid?]]
              (let [[carry kept]
                      (if paid?
                        [carry n]
                        ((tax/forecast-output town member) carry good n))]
                (cond-> (assoc result :carry carry)
                  (pos? kept) (update-in [:expected good] (fnil + 0) kept)
                  (and (pos? kept) (<= at (+ time calendar/day-ms)))
                    (-> (update-in [:tomorrow good] (fnil + 0) kept)
                        (update-in [:incoming (:db/id member) good]
                                   (fnil + 0)
                                   kept)))))
      {:expected anticipated, :tomorrow anticipated, :carry {}}
      (sort-by first
               (filter #(<= (first %) (+ time (* 4 calendar/day-ms)))
                 incoming)))))

(defn forecast
  "Forecast the citizen's carried, stored, and committed supply."
  [town citizen time]
  (forecast-from town citizen time (household/stock town citizen)))
