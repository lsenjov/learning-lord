(ns learning-lord.town.construction
  (:require [datascript.core :as d]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.room :as room]
            [learning-lord.town.trade :as trade]))

(def ^:private planks-per-bed 2)
(def ^:private plank-cost (pricing/baseline :planks))
(def ^:private work-ms (* 2 3600000))
(def ^:private bed-quote (+ (* planks-per-bed plank-cost) 80))
(def ^:private retry-ms 60000)

(defn- purses-with-orders
  [town]
  (map #(d/entity town (:e %)) (d/datoms town :aevt :household/bed-order)))

(defn- has-planks?
  [carpenter]
  (>= (get (:citizen/inventory carpenter) :planks 0) planks-per-bed))

(defn- customer-room
  [town purse]
  (let [layout (household/room-geometry town)]
    (when (and layout (= (:home layout) (:household/home purse))) layout)))

(defn- can-order-bed?
  [town purse citizen]
  (and (:household/needs-bed? purse)
       (nil? (:household/bed-order purse))
       (>= (- (:household/coins purse) bed-quote)
           (* (pricing/baseline :roots) (household/food-needed town citizen)))))

(defn- bed-site
  [town purse]
  (some-> (customer-room town purse)
          room/bed-site))

(defn bed-demand?
  [town carpenter]
  (some (fn [{:keys [e]}]
          (let [purse (d/entity town e)
                customer (:household/id purse)]
            (when (not= customer (:citizen/household carpenter))
              (when-let [resident (first (household/members town customer))]
                (and (can-order-bed? town purse resident)
                     (bed-site town purse))))))
        (d/datoms town :aevt :household/needs-bed?)))

(defn plank-purchase
  [town carpenter time coins]
  (let [missing (- planks-per-bed
                   (get (:citizen/inventory carpenter) :planks 0))]
    (when (and (pos? missing)
               (>= coins (* missing plank-cost))
               (bed-demand? town carpenter))
      (if-let [action (trade/decision town carpenter time :planks missing)]
        (assoc action
          :activity :buying-planks
          :unit-price-limit plank-cost)
        {:activity :explore-commerce}))))

(defn- available-carpenter
  [town customer]
  (let [booked (into #{}
                     (map #(get-in % [:household/bed-order :carpenter]))
                     (purses-with-orders town))]
    (some (fn [{:keys [e v]}]
            (when (= v :carpenter)
              (let [citizen (d/entity town e)]
                (when (and (not= customer (:citizen/household citizen))
                           (not (booked (:citizen/id citizen)))
                           (has-planks? citizen))
                  citizen))))
          (d/datoms town :aevt :citizen/profession))))

(defn commission-bed
  [town citizen time]
  (let [customer (:citizen/household citizen)
        purse (when customer (d/entity town [:household/id customer]))]
    (if (can-order-bed? town purse citizen)
      (if-let [carpenter (available-carpenter town customer)]
        (if-let [site (bed-site town purse)]
          (d/db-with town
                     [{:db/id (:db/id purse),
                       :household/coins (- (:household/coins purse) bed-quote),
                       :household/bed-order
                         {:bed (keyword "commissioned-bed"
                                        (str (name customer) "-" time)),
                          :carpenter (:citizen/id carpenter),
                          :position site,
                          :coins bed-quote,
                          :ordered-ms time}}])
          town)
        town)
      town)))

(defn decision
  [town citizen]
  (when (= :carpenter (:citizen/profession citizen))
    (when-let [customer
                 (some #(when (= (:citizen/id citizen)
                                 (get-in % [:household/bed-order :carpenter]))
                          (:household/id %))
                       (purses-with-orders town))]
      {:kind :build-bed, :activity :building-bed, :customer customer})))

(defn- clear-action
  [carpenter]
  [:db/retract (:db/id carpenter) :citizen/action])

(defn- cancel
  [town carpenter purse order time]
  [(d/db-with town
              [(clear-action carpenter)
               [:db/retract (:db/id purse) :household/bed-order]
               [:db/add (:db/id purse) :household/coins
                (+ (:household/coins purse) (:coins order))]]) time])

(defn- construction-position
  [layout site]
  (let [furnished (room/with-bed layout site)
        entry (room/inner-door furnished)]
    (some #(when (room/route furnished entry %) %)
          (room/access-points furnished (peek (:fixtures furnished))))))

(defn- finish-bed
  [town carpenter purse {:keys [bed position coins]}]
  (let [payee (d/entity town [:household/id (:citizen/household carpenter)])
        [inventory costs] (goods/remove-stock (:citizen/inventory carpenter)
                                              (:citizen/costs carpenter {})
                                              :planks
                                              planks-per-bed)]
    (d/db-with (household/add-bed town (:household/id purse) bed position)
               [(clear-action carpenter)
                [:db/retract (:db/id purse) :household/bed-order]
                [:db/add (:db/id payee) :household/coins
                 (+ (:household/coins payee) coins)]
                {:db/id (:db/id carpenter),
                 :citizen/inventory inventory,
                 :citizen/costs costs}])))

(defn- update-action
  [town carpenter action]
  (d/db-with town [[:db/add (:db/id carpenter) :citizen/action action]]))

(defn step
  [town carpenter {:keys [customer work-position complete-ms], :as action} time
   end move-towards]
  (let [purse (d/entity town [:household/id customer])
        {:keys [ordered-ms position], :as order} (:household/bed-order purse)]
    (cond (not= (:citizen/id carpenter) (:carpenter order))
            [(d/db-with town [(clear-action carpenter)]) time]
          (< time ordered-ms) [town (min ordered-ms end)]
          (or (not (:household/needs-bed? purse)) (not (has-planks? carpenter)))
            (cancel town carpenter purse order time)
          (and complete-ms (> complete-ms end)) [town end]
          complete-ms
            (let [layout (customer-room town purse)
                  time (max time complete-ms)]
              (cond (not (and layout (room/bed-fits? layout position)))
                      (cancel town carpenter purse order time)
                    (household/installation-blocker town
                                                    (room/with-bed layout
                                                                   position))
                      [(update-action town
                                      carpenter
                                      (assoc action
                                        :complete-ms (+ time retry-ms))) time]
                    :else [(finish-bed town carpenter purse order) time]))
          (nil? work-position)
            (let [layout (customer-room town purse)]
              (if-let [work-position
                         (when (and layout (room/bed-fits? layout position))
                           (construction-position layout position))]
                [(update-action town
                                carpenter
                                (assoc action :work-position work-position))
                 time]
                (cancel town carpenter purse order time)))
          (= work-position (:citizen/position carpenter))
            [(update-action town
                            carpenter
                            (assoc action :complete-ms (+ time work-ms))) time]
          :else (let [[moved next-time]
                        (move-towards town carpenter work-position time end)]
                  (if (and (< time end) (identical? moved town))
                    (cancel town carpenter purse order time)
                    [moved next-time])))))
