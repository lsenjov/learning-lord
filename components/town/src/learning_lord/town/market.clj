(ns learning-lord.town.market
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.comfort :as comfort]
            [learning-lord.town.household :as household]
            [learning-lord.town.market-learning :as learning]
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

(defn- arrival-ms
  [town citizen time position]
  (+ time
     (/ (navigation/path-distance (household/room-geometry town)
                                  (:citizen/position citizen)
                                  position)
        0.0014)))

(defn- trip
  [town citizen time]
  (when-let [position (get-in (:citizen/discovered-places citizen)
                              [:market-square :position])]
    (let [[open close] (hours time)]
      (when (and (< time close) (d/entity town [:place/id :market-square]))
        (let [arrival (arrival-ms town citizen time position)]
          (when (and (<= open (+ arrival check-ms)) (< arrival close))
            {:kind :market,
             :position position,
             :activity :going-to-market,
             :open-ms open,
             :close-ms close}))))))

(defn departure-check-ms
  "Earliest time a walk could put arrival inside the market window."
  [town citizen time]
  (when (and (:citizen/household citizen)
             (not (:citizen/market citizen))
             (not= (calendar/calendar-day time)
                   (:citizen/market-shopping-day citizen)))
    (when-let [position (get-in (:citizen/discovered-places citizen)
                                [:market-square :position])]
      (let [[open _] (hours time)
            earliest (- open check-ms)]
        (when (and (< time earliest) (d/entity town [:place/id :market-square]))
          ;; Walking directly away increases travel time while the clock
          ;; advances.
          (let [gap (- earliest (arrival-ms town citizen time position))
                rate (+ 1.0 (comfort/speed-factor town citizen))]
            (when (pos? gap) (+ time (long (Math/ceil (/ gap rate)))))))))))

(declare prefer-market? attendance-score)

(defn nomination
  [town citizen time]
  (when (and (:citizen/household citizen)
             (not (:citizen/market citizen))
             (not= (calendar/calendar-day time)
                   (:citizen/market-shopping-day citizen))
             (learning/attendance-eligible? citizen time))
    (when-let [target (trip town citizen time)]
      (assoc target :representative? true))))

(defn shopping-trip
  [town citizen time order]
  (when (and (not (:citizen/market citizen))
             (not= (calendar/calendar-day time)
                   (:citizen/market-shopping-day citizen)))
    (when (or (nil? order) (prefer-market? citizen time order false))
      (when-let [target (trip town citizen time)]
        (assoc target :order order)))))

(defn depart
  [town citizen target time]
  (let [day (calendar/calendar-day time)
        representative? (:representative? target false)
        load (when representative?
               (reduce (fn [stock store]
                         (merge-with + stock (:chest/inventory store {})))
                 {}
                 (household/known-stores town citizen)))]
    (d/db-with town
               [{:db/id (:db/id citizen),
                 :citizen/market {:day day,
                                  :representative? representative?,
                                  :trip {:started-ms time,
                                         :sales 0,
                                         :proceeds 0,
                                         :sold {},
                                         :load load,
                                         :representative? representative?,
                                         :order (:order target)}},
                 :citizen/action (assoc target :started-ms time),
                 :citizen/activity :going-to-market,
                 :citizen/market-shopping-day day}])))

(declare leave)
(declare sale-update)

(defn record-sale
  [town seller good quantity amount]
  (if-let [trip (get-in seller [:citizen/market :trip])]
    (d/db-with town [(sale-update seller good quantity amount)])
    town))

(defn sale-update
  [seller good quantity amount]
  (let [trip (get-in seller [:citizen/market :trip])]
    (when trip
      {:db/id (:db/id seller),
       :citizen/market (assoc (:citizen/market seller)
                         :trip (-> trip
                                   (update :sales inc)
                                   (update-in [:sold good] (fnil + 0) quantity)
                                   (update :proceeds + amount)))})))

(defn record-buyer-outcome
  [town buyer good seller outcome time]
  (let [memory (learning/record-buyer-outcome (:citizen/trade-memory buyer)
                                              good
                                              seller
                                              outcome
                                              time)
        trip (get-in buyer [:citizen/market :trip])]
    (d/db-with town
               [(cond-> {:db/id (:db/id buyer), :citizen/trade-memory memory}
                  trip (assoc :citizen/market
                         (assoc (:citizen/market buyer)
                           :trip (assoc trip :attempted? true))))])))

(defn- en-route?
  [citizen]
  (and (= :going-to-market (:citizen/activity citizen))
       (not= (:citizen/position citizen) (:place/position square))))

(defn finish-trip
  [town citizen time]
  (let [citizen (d/entity town (:db/id citizen))
        trip (when-not (en-route? citizen)
               (get-in citizen [:citizen/market :trip]))
        town (if (and trip (:representative? trip))
               (d/db-with town
                          [{:db/id (:db/id citizen),
                            :citizen/trade-memory (learning/record-trip
                                                    (:citizen/trade-memory
                                                      citizen)
                                                    trip
                                                    time)}])
               town)
        town (if (and trip (:order trip) (not (:attempted? trip)))
               (record-buyer-outcome town
                                     (d/entity town (:db/id citizen))
                                     (:good (:order trip))
                                     (:seller (:order trip))
                                     :missed-market
                                     time)
               town)]
    (leave town (d/entity town (:db/id citizen)))))

(defn prefer-market?
  [citizen time target urgent?]
  (learning/prefer-market? citizen time target urgent?))

(defn attendance-score [citizen] (learning/attendance-score citizen))

(defn leave
  [town citizen]
  (if (:citizen/market citizen)
    (d/db-with town
               (cond-> [[:db/retract (:db/id citizen) :citizen/market]]
                 (en-route? citizen) (conj [:db/retract (:db/id citizen)
                                            :citizen/market-shopping-day])))
    town))

(defn wait-action
  [time]
  (let [[_ close] (hours time)]
    {:kind :market,
     :activity :at-market,
     :position (:place/position square),
     :close-ms close,
     :complete-ms (min close (+ time check-ms))}))
