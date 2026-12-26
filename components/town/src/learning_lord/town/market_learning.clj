(ns learning-lord.town.market-learning
  (:require [learning-lord.town.calendar :as calendar]))

(def ^:private evidence-window-ms (* 7 calendar/day-ms))

(defn record-trip
  [memory trip time]
  (let [{:keys [started-ms sales proceeds load sold]} trip
        unsold (when load
                 (into {}
                       (keep (fn [[good quantity]]
                               (let [remaining
                                       (max 0 (- quantity (get sold good 0)))]
                                 (when (pos? remaining) [good remaining]))))
                       load))
        result {:time-ms time,
                :away-ms (max 0 (- time started-ms)),
                :sales (or sales 0),
                :proceeds (or proceeds 0),
                :unsold (or unsold {}),
                :unsold? (if load (boolean (seq unsold)) (zero? (or sales 0))),
                :unsuccessful? (zero? (or sales 0))}]
    (update-in (or memory {})
               [:market :attendance]
               (fn [history]
                 (-> (or history {:trips 0, :sales 0, :proceeds 0, :unsold 0})
                     (update :trips inc)
                     (update :sales + (:sales result))
                     (update :proceeds + (:proceeds result))
                     (update :unsold + (reduce + (vals unsold)))
                     (update :misses
                             (fn [_]
                               (if (:unsuccessful? result)
                                 (inc (or (:misses history) 0))
                                 0)))
                     (assoc :last result))))))

(defn attendance-eligible?
  [citizen time]
  (let [{:keys [misses last]}
          (get-in citizen [:citizen/trade-memory :market :attendance])
        last-time (:time-ms last)]
    (or (nil? last-time)
        (< (or misses 0) 2)
        (>= (- time last-time) (* 3 calendar/day-ms)))))

(defn record-buyer-outcome
  [memory good seller outcome time]
  (let [kind (case outcome
               :accepted :purchase
               (:rejected :unaffordable) :price-refusal
               :out-of-stock :stock-shortage
               :unavailable-at-settlement :stock-shortage
               :cancelled :missed-market
               :lost-contact :missed-market
               :missed-market)
        path [:market :goods good]
        source-path (conj path :suppliers seller)]
    (-> (or memory {})
        (update-in (conj path :attempts) (fnil inc 0))
        (update-in (conj path kind) (fnil inc 0))
        (assoc-in (conj path :last) {:time-ms time, :outcome kind})
        (update-in (conj source-path kind) (fnil inc 0))
        (assoc-in (conj source-path :last) {:time-ms time, :outcome kind}))))

(defn prefer-market?
  [citizen time {:keys [good seller]} urgent?]
  (let [state (get-in citizen [:citizen/trade-memory :market :goods good])
        last-time (get-in state [:last :time-ms])
        successes (:purchase state 0)
        failures (+ (:price-refusal state 0)
                    (:stock-shortage state 0)
                    (:missed-market state 0))
        direct (get-in citizen [:citizen/availability good seller])
        sources (:suppliers state)
        reliable-market-source? (if (seq sources)
                                  (some (fn [[_ source]]
                                          (and (pos? (:purchase source 0))
                                               (> (:purchase source 0)
                                                  (+ (:price-refusal source 0)
                                                     (:stock-shortage source 0)
                                                     (:missed-market source
                                                                     0)))))
                                        sources)
                                  (pos? successes))]
    (and (not urgent?)
         reliable-market-source?
         (pos? successes)
         (> successes failures)
         last-time
         (<= (- time last-time) evidence-window-ms)
         (or (:market? direct) (not= :deal (:kind direct))))))

(defn attendance-score
  [citizen]
  (let [{:keys [trips sales]}
          (get-in citizen [:citizen/trade-memory :market :attendance])]
    (if (pos? (or trips 0)) (/ (+ 1 (or sales 0)) (+ 2 trips)) 1)))
