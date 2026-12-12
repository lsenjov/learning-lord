(ns learning-lord.town.growth
  (:require [datascript.core :as d]
            [learning-lord.town.land :as land]
            [learning-lord.town.household :as household]
            [learning-lord.town.buildings :as buildings]))

(defn- field-site
  [town owner]
  (let [plots (get (land/grants town) owner)
        occupied
          (concat
            (map :bounds (mapcat buildings/rooms (household/room-layouts town)))
            (for [{:keys [e v]} (d/datoms town :aevt :place/position)
                  :let [kind (:place/kind (d/entity town e))]
                  :when (not (:fixture/home (d/entity town e)))]
              (if (= kind :field)
                (land/field-bounds v)
                (let [[x y] v] [(- x 1) (- y 1) (+ x 1) (+ y 1)])))
            (for [{:keys [v]} (d/datoms town :aevt :household/order)]
              (or (:bounds (:shell v)) (land/field-bounds (:position v)))))]
    (first (for [[l t r b] plots
                 y (range (+ t 4) b 4)
                 x (range (+ l 4) r 4)
                 :let [bounds (land/field-bounds [x y])]
                 :when (and (land/covers? town owner bounds)
                            (not-any? #(land/overlaps? bounds %) occupied))]
             [x y]))))

(defn add-field
  [town citizen]
  (if-let [position (field-site town (:citizen/household citizen))]
    (let [fields (:citizen/fields citizen {})
          id (keyword (str (name (:citizen/id citizen))
                           "-field-"
                           (inc (count fields))))]
      (d/db-with town
                 [{:place/id id,
                   :place/kind :field,
                   :place/position position,
                   :field/owner (:citizen/household citizen),
                   :field/state {:at (:town/time-ms
                                       (d/entity town [:town/id :town])),
                                 :growth 0,
                                 :water 0,
                                 :weeded? false}}
                  {:db/id (:db/id citizen),
                   :citizen/fields (assoc fields id {:position position})}]))
    town))

(defn- totals
  [{:keys [since activity today], :or {today {}}} time]
  (if (and since (not= :personal activity) (> time since))
    (update today activity (fnil + 0) (- time since))
    today))

(defn record-time
  [town citizen start end activity]
  (let [state (:citizen/capacity citizen {})]
    (if (or (>= start end) (= activity (:activity state)))
      town
      (d/db-with
        town
        [[:db/add (:db/id citizen) :citizen/capacity
          {:since start, :activity activity, :today (totals state start)}]]))))

(defn- finish-household
  [town purse time]
  (let [members (household/members town (:household/id purse))
        today (into {}
                    (for [c members]
                      [(:citizen/id c) (totals (:citizen/capacity c) time)]))
        days (vec (take-last 7 (conj (:household/workdays purse []) today)))
        totals (apply merge-with + {} (mapcat vals days))
        work (reduce + (vals totals))
        reason (when (and (= 7 (count days))
                          (not-any? #{:loom :sawbench}
                                    (:household/needs purse)))
                 (some #(when (> (* 5 (get totals % 0)) work) %)
                       [:field :loom :sawbench]))
        town (d/db-with town
                        (cons {:db/id (:db/id purse), :household/workdays days}
                              (for [c members]
                                [:db/retract (:db/id c) :citizen/capacity])))]
    (case reason
      :field
        (let [farmer (apply max-key
                       (fn [c]
                         (reduce +
                           (map #(get-in % [(:citizen/id c) :field] 0) days)))
                       members)
              larger (add-field town farmer)]
          (if (identical? larger town)
            town
            (d/db-with larger
                       [[:db/retract (:db/id purse) :household/workdays]])))
      (:loom :sawbench) (d/db-with town
                                   [[:db/add (:db/id purse) :household/needs
                                     (conj (:household/needs purse #{})
                                           reason)]])
      town)))

(defn finish-day
  [town time]
  (reduce (fn [db {:keys [e]}]
            (let [purse (d/entity db e)]
              (if (and (:household/home purse)
                       (some :citizen/capacity
                             (household/members db (:household/id purse))))
                (finish-household db purse time)
                db)))
    town
    (d/datoms town :aevt :household/id)))
