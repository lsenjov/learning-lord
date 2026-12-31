(ns learning-lord.town.repairs
  (:require [datascript.core :as d]
            [learning-lord.town.benefits :as benefits]
            [learning-lord.town.equipment :as equipment]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.report :as report]
            [learning-lord.town.tax :as tax]))

(def ^:private services
  {:garment [:tailor :cloth],
   :woollen-garment [:tailor :woollen-cloth],
   :reinforced-garment [:tailor :cloth],
   :shoes [:shoemaker :leather],
   :boots [:shoemaker :leather],
   :axe [:blacksmith :tool-head],
   :pickaxe [:blacksmith :tool-head],
   :hoe [:blacksmith :tool-head],
   :sickle [:blacksmith :tool-head],
   :hammer [:blacksmith :tool-head],
   :knife [:blacksmith :charcoal],
   :shears [:blacksmith :charcoal]})

(defn- worn?
  [citizen item]
  (and (services (:good item))
       (= (:citizen/household citizen) (:owner item))
       (= (:citizen/id citizen) (:holder item))
       (equipment/assigned? citizen item)
       (< (:remaining item) (* 0.35 (:life item)))))

(defn- quote-price
  [material]
  (long (Math/ceil (double (+ (pricing/baseline material) 20)))))

(defn decision
  [town citizen time]
  (when (seq (get-in citizen [:citizen/trade-memory :people]))
    (let [h (household/purse town citizen)]
      (first
        (for [item (sort-by :id (vals (:household/items h)))
              :when (worn? citizen item)
              :let [good (:good item)
                    [trade material] (services good)
                    price (quote-price material)]
              :when (and (<= price (household/known-balance town citizen))
                         (< price (pricing/baseline good))
                         (or (= :days (:unit item))
                             (benefits/worthwhile? citizen good price 20)))
              [id memory]
                (sort-by key (get-in citizen [:citizen/trade-memory :people]))
              :when (and (= trade (:profession memory))
                         (>= time (get (:citizen/repair-retries citizen) id 0)))
              :let [maker (d/entity town [:citizen/id id])
                    point (when (and maker
                                     (not= (:household/id h)
                                           (:citizen/household maker)))
                            (household/home-point town maker))]
              :when (and point
                         (navigation/route (household/room-geometry town)
                                           (:citizen/position citizen)
                                           point))]
          {:kind :repair,
           :activity :repair,
           :phase :dropoff,
           :item (:id item),
           :good good,
           :repairer id,
           :position point,
           :material material,
           :price price})))))

(defn- material-change
  [town maker good]
  (some (fn [[source inventory costs]]
          (when (pos? (get (inventory source) good 0))
            (let [[stock basis] (goods/remove-stock (inventory source)
                                                    (costs source {})
                                                    good
                                                    1)]
              {:db/id (:db/id source), inventory stock, costs basis})))
        (cons [maker :citizen/inventory :citizen/costs]
              (map #(vector % :chest/inventory :chest/costs)
                (household/stores town maker)))))

(defn- cancel
  [town citizen action time]
  (d/db-with town
             [[:db/retract (:db/id citizen) :citizen/action]
              [:db/add (:db/id citizen) :citizen/repair-retries
               (assoc (:citizen/repair-retries citizen {})
                 (:repairer action) (+ time 21600000))]]))

(defn- handover
  [town citizen {:keys [position repairer material price good], :as action}
   time]
  (let [maker (d/entity town [:citizen/id repairer])
        h (household/purse town citizen)
        item (get (:household/items h) (:item action))
        material-tx (when maker (material-change town maker material))]
    (if (and material-tx
             (worn? citizen item)
             (= good (:good item))
             (= (services good) [(:citizen/profession maker) material])
             (not= (:household/id h) (:citizen/household maker))
             (>= (:household/coins h) price)
             (not (:citizen/action maker))
             (not (:citizen/wake-ms maker))
             (not (:citizen/foraging maker))
             (not (:citizen/conversation maker))
             (< (navigation/path-distance (household/room-geometry town)
                                          (:citizen/position maker)
                                          position)
                10))
      (let [finish (+ time 3600000)
            [town net] (tax/collect-revenue town maker price)]
        (let [town (d/db-with town
                              [material-tx
                               (assoc (report/payment
                                        (household/purse town citizen)
                                        {(report/purchase-kind good) (- price)})
                                 :household/items (assoc-in (:household/items h)
                                                    [(:id item) :holder]
                                                    repairer))
                               (report/payment (household/purse town maker)
                                               {:commissions price,
                                                :revenue-tax (- net price)})
                               {:db/id (:db/id maker),
                                :citizen/action
                                  {:kind :repair, :phase :work, :finish finish},
                                :citizen/activity :repair}
                               {:db/id (:db/id citizen),
                                :citizen/action (assoc action
                                                  :phase :pickup
                                                  :finish finish)}])
              source (d/entity town (:db/id material-tx))]
          (cond-> (-> town
                      (household/record-payment citizen (- price))
                      (household/record-payment maker net))
            (:place/id source) (household/record-withdrawal maker
                                                            (:place/id source)
                                                            material
                                                            1
                                                            false))))
      (cancel town citizen action time))))

(defn- collect-item
  [town citizen action time]
  (let [h (household/purse town citizen)
        item (get (:household/items h) (:item action))]
    (if (and item
             (= (:repairer action) (:holder item))
             (= (:citizen/id citizen) (:user item)))
      (d/db-with town
                 (cond-> [[:db/retract (:db/id citizen) :citizen/action]
                          [:db/add (:db/id h) :household/items
                           (assoc (:household/items h)
                             (:id item) (assoc item
                                          :holder (:citizen/id citizen)
                                          :remaining (:life item)))]]
                   (= :days (:unit item))
                     (conj [:db/add (:db/id citizen) :citizen/clothing-until-ms
                            (+ time (* 86400000 (:life item)))])))
      (cancel town citizen action time))))

(defn step
  [town citizen {:keys [phase position finish], :as action} time end
   move-towards]
  (cond (and finish (< time finish)) [town (min end finish)]
        (= phase :work) [(d/db-with town
                                    [[:db/retract (:db/id citizen)
                                      :citizen/action]]) time]
        (not= position (:citizen/position citizen))
          (let [[moved next-time] (move-towards town citizen position time end)]
            (if (and (< time end)
                     (= (:citizen/position citizen)
                        (:citizen/position (d/entity moved (:db/id citizen)))))
              [(cancel moved citizen action next-time) next-time]
              [moved next-time]))
        (= phase :dropoff) [(handover town citizen action time) time]
        :else [(collect-item town citizen action time) time]))
