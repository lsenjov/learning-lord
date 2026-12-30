(ns learning-lord.town.market-volumes
  "Town-wide measurements for inspection only."
  (:require [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.commitments :as commitments]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.production :as production]
            [learning-lord.town.requirement :as requirement]
            [learning-lord.town.tax :as tax]))

(defn- outstanding
  [town]
  (reduce (fn [by-home {:keys [e]}]
            (let [{:keys [seller good], :as order} (advance/order town e)
                  owner (:citizen/household (d/entity town
                                                      [:citizen/id seller]))]
              (update-in by-home
                         [owner good]
                         (fnil + 0)
                         (advance/outstanding order))))
    {}
    (d/datoms town :aevt :advance/due)))

(defn- announced-inputs
  [members time]
  ;; Several listeners can remember the same production plan.
  (let [plans (mapcat #(commitments/production-plans % time) members)
        latest
          (into {} (map (juxt :speaker :inputs)) (sort-by :occurred-ms plans))]
    (reduce #(merge-with (partial merge-with +) %1 %2) {} (vals latest))))

(defn- saleable-stock
  [stored sellers member-count good]
  ;; Only the carrier can sell from a pack. After counting those units,
  ;; the largest remaining offer covers the shared stores once.
  (let [kcal (food/kcal-per-unit good)
        shared (get stored good 0)
        stored-kcal (when (pos? kcal) (food/carried-kcal stored))
        offers (for [seller sellers
                     :let [inventory (:citizen/inventory seller {})
                           carried (get inventory good 0)
                           limit (if stored-kcal
                                   (availability/food-limit inventory
                                                            stored-kcal
                                                            member-count
                                                            kcal)
                                   (+ shared carried))
                           limit (max 0
                                      (- limit
                                         (get (availability/active-inputs
                                                seller)
                                              good
                                              0)))
                           pack (min limit carried)]]
                 [pack (min shared (- limit pack))])]
    (+ (reduce + (map first offers)) (reduce max 0 (map second offers)))))

(defn- reserves
  [town members stock time]
  ;; Active agreements and installed wares can differ from what a
  ;; housemate remembers while away from home.
  (let [purse (household/purse town (first members))
        plans (map :commitment/spec (:commitment/_active-for purse))
        targets (into {} (map (juxt :goal :target)) plans)
        clothing (max (get targets :garment 0)
                      (count (filter #(goods/clothing-due?
                                        (:citizen/clothing-until-ms %)
                                        (+ time calendar/day-ms))
                               members)))
        replacements (into {}
                           (for [good goods/garments]
                             [good
                              (requirement/shortfall :clothing
                                                     clothing
                                                     (dissoc stock good))]))
        wares (when (:household/home purse)
                {:bowl (max 0 (- (count members) (:household/bowls purse 0))),
                 :water-jug (if (:household/jug? purse) 0 1)})
        projects (for [member members
                       :let [order (construction/assigned-order town member)]
                       :when order]
                   (construction/required-materials town order))]
    {:needs (merge-with +
                        (merge targets replacements wares)
                        (apply merge-with + projects)),
     :materials
       (into #{} (keep #(when (= :material (:task %)) (:goal %))) plans),
     :ingredients (announced-inputs members time)}))

(defn- household-surplus
  [town members orders pen time]
  (let [stored (household/storage-total town (first members) :chest/inventory)
        stock (reduce #(merge-with + %1 (:citizen/inventory %2)) stored members)
        stock (cond-> (dissoc stock :sheep)
                pen (assoc :sheep
                      (flock/surplus (:flock/state (flock/project pen time)))))
        context (reserves town members stock time)
        vendors (filter #(pos? (tax/revenue-share town %)) members)]
    (into {}
          (for [good (keys stock)
                :when (availability/supplier-profession good)
                :let [sellers (filter #(availability/seller-knows-good? % good)
                                vendors)]
                :when (seq sellers)
                :let [promised (+ (get orders good 0)
                                  (get-in context [:ingredients good 3/2] 0))
                      held
                        (if (= good :sheep)
                          (stock good)
                          (saleable-stock stored sellers (count members) good))
                      n (- held promised (production/own-target context good))]
                :when (pos? n)]
            [good n]))))

(defn snapshot
  [town time]
  (let [orders (outstanding town)
        households (group-by :citizen/household
                             (map #(d/entity town (:e %))
                               (d/datoms town :aevt :citizen/household)))
        pens (into {}
                   (for [{:keys [e]} (d/datoms town :aevt :flock/state)
                         :let [pen (d/entity town e)]]
                     [(:place/owner pen) pen]))]
    {:unfulfilled (reduce #(merge-with + %1 %2) {} (vals orders)),
     :available (reduce #(merge-with + %1 %2)
                  {}
                  (for [[owner members] households]
                    (household-surplus town
                                       members
                                       (orders owner)
                                       (pens owner)
                                       time)))}))

(defn finish-day
  [town time]
  (let [day (dec (calendar/calendar-day time))
        history (:town/market-days (d/entity town [:town/id :town]) {})
        days (select-keys history (range (- day 89) day))]
    (d/db-with town
               [{:town/id :town,
                 :town/market-days (assoc days day (snapshot town time))}])))
