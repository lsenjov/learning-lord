(ns learning-lord.town.supply
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.household :as household]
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
            (for [[output n] (production/outputs good)]
              [(+ complete-ms
                  (* 3600000 (:passive-hours (production/recipes good) 0)))
               member output n])))))
    members))

(defn processing
  [town citizen]
  (for [{:keys [e v]} (d/datoms town :aevt :place/batch)
        :let [station (d/entity town e)]
        :when (= (:citizen/household citizen) (:place/owner station))]
    [station v]))

(defn passive-output
  [town citizen]
  (for [[_ {:keys [good ready-ms]}] (processing town citizen)
        [output n] (production/outputs good)]
    [ready-ms citizen output n]))

(defn forecast
  "Pool household stock and forecast retained batches in arrival order."
  [town citizen members time]
  (let [stock (reduce #(merge-with + %1 (:citizen/inventory %2))
                (household/storage-total town citizen :chest/inventory)
                members)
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
      {:expected stock, :tomorrow stock, :carry {}}
      (sort-by first
               (filter #(<= (first %) (+ time (* 4 calendar/day-ms)))
                 incoming)))))
