(ns learning-lord.town.market
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]))

(def square
  {:place/id :market-square,
   :place/kind :market-square,
   :place/position [576.0 550.0],
   :market/hours [8 10]})

(def ^:private check-ms 300000)

(defn- hours
  [time]
  (let [midnight (- time (mod (calendar/civil-time-ms time) calendar/day-ms))]
    (mapv #(+ midnight (* % 3600000)) (:market/hours square))))

(defn closing-time [time] (second (hours time)))

(defn present?
  [town citizen time]
  (let [[open close] (hours time)]
    (and (<= open time)
         (< time close)
         (= (calendar/calendar-day time) (:day (:citizen/market citizen)))
         (some? (:citizen/position citizen))
         (= (:citizen/position citizen)
            (:place/position (d/entity town [:place/id :market-square]))))))

(defn representative?
  [town citizen time]
  (and (:representative? (:citizen/market citizen))
       (present? town citizen time)))

(defn- trip
  [town citizen time]
  (when-let [position (get-in (:citizen/discovered-places citizen)
                              [:market-square :position])]
    (let [[open close] (hours time)]
      (when (and (< time close) (d/entity town [:place/id :market-square]))
        (let [walk (/ (navigation/path-distance (household/room-geometry town)
                                                (:citizen/position citizen)
                                                position)
                      0.0014)
              arrival (+ time walk)]
          (when (and (<= open (+ arrival check-ms)) (< arrival close))
            {:kind :market,
             :position position,
             :activity :going-to-market,
             :open-ms open,
             :close-ms close}))))))

(defn nomination
  [town citizen time opportunity-rate available?]
  (when (and (:citizen/household citizen)
             (not (:citizen/market citizen))
             (not= (calendar/calendar-day time)
                   (:household/market-day (household/purse town citizen))))
    (when-let [target (trip town citizen time)]
      (let [members (household/members town (:citizen/household citizen))
            candidates (filter #(or (= (:db/id %) (:db/id citizen))
                                    (and (not (:citizen/wake-ms %))
                                         (not (:citizen/action %))
                                         (not (:citizen/foraging %))
                                         (not (:citizen/stopped-to-talk? %))
                                         (<= (:citizen/idle-until-ms % 0) time)
                                         (available? %)
                                         (trip town % time)))
                         members)
            rank (juxt #(opportunity-rate town % time) :citizen/id)]
        (when (= (:db/id citizen) (:db/id (first (sort-by rank candidates))))
          (assoc target :representative? true))))))

(defn shopping-trip
  [town citizen time order]
  (when (and (not (:citizen/market citizen))
             (not= (calendar/calendar-day time)
                   (:citizen/market-shopping-day citizen)))
    (when-let [target (trip town citizen time)] (assoc target :order order))))

(defn depart
  [town citizen target time]
  (let [day (calendar/calendar-day time)
        representative? (:representative? target false)]
    (d/db-with
      town
      (cond-> [{:db/id (:db/id citizen),
                :citizen/market {:day day, :representative? representative?},
                :citizen/action (assoc target :started-ms time),
                :citizen/activity :going-to-market}]
        representative? (conj {:db/id (:db/id (household/purse town citizen)),
                               :household/market-day day})
        (not representative?) (conj {:db/id (:db/id citizen),
                                     :citizen/market-shopping-day day})))))

(defn leave
  [town citizen]
  (if (:citizen/market citizen)
    (d/db-with town
               (cond-> [[:db/retract (:db/id citizen) :citizen/market]]
                 (and (get-in citizen [:citizen/market :representative?])
                      (= :going-to-market (:citizen/activity citizen))
                      (not= (:citizen/position citizen)
                            (:place/position square)))
                   (conj [:db/retract (:db/id (household/purse town citizen))
                          :household/market-day])))
    town))

(defn wait-action
  [time]
  (let [[_ close] (hours time)]
    {:kind :market,
     :activity :at-market,
     :position (:place/position square),
     :close-ms close,
     :complete-ms (min close (+ time check-ms))}))
