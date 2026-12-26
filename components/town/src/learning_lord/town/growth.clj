(ns learning-lord.town.growth
  (:require [learning-lord.town.industry :as industry]
            [datascript.core :as d]
            [learning-lord.town.land :as land]
            [learning-lord.town.household :as household]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.production :as production]))

(defn- choose-sites
  [town owner occupied sites amount]
  (loop [sites sites
         occupied occupied
         found []]
    (if (= amount (count found))
      found
      (when-let [position (first sites)]
        (let [bounds (land/field-bounds position)]
          (if (and (not-any? #(land/overlaps? bounds %) occupied)
                   (land/covers? town owner bounds))
            (recur (rest sites) (conj occupied bounds) (conj found position))
            (recur (rest sites) occupied found)))))))

(defn- field-sites
  [town owner amount]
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
              (or (:bounds (:shell v)) (land/field-bounds (:position v)))))
        sites (fn [rows columns]
                (for [[l t r b] plots
                      y (rows (range (+ t 4) b 4))
                      x (columns (range (+ l 4) r 4))]
                  [x y]))]
    ;; A blocked first row can leave too little space for the last one.
    (some (fn [[rows columns]]
            (choose-sites town owner occupied (sites rows columns) amount))
          [[identity identity] [reverse identity] [identity reverse]
           [reverse reverse]])))

(defn- farmer-fields
  [at citizen positions]
  (let [fields (:citizen/fields citizen {})
        start (inc (count fields))
        prefix (str (name (:citizen/id citizen)) "-field-")
        added (mapv (fn [n position]
                      {:place/id (keyword (str prefix n)),
                       :place/kind :field,
                       :place/position position,
                       :field/owner (:citizen/household citizen),
                       :field/state
                         {:at at, :growth 0, :water 0, :weeded? false}})
                (range start (+ start (count positions)))
                positions)
        known (into fields
                    (for [field added]
                      [(:place/id field) {:position (:place/position field)}]))]
    (conj added {:db/id (:db/id citizen), :citizen/fields known})))

(defn add-fields
  [town farmers per-farmer]
  (let [owner (:citizen/household (first farmers))
        amount (* per-farmer (count farmers))]
    (if-let [positions (field-sites town owner amount)]
      (let [at (:town/time-ms (d/entity town [:town/id :town]))]
        (d/db-with town
                   (mapcat (partial farmer-fields at)
                     farmers
                     (partition per-farmer positions))))
      town)))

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
        station-kinds (into #{}
                            (map #(get-in production/recipes [% :workstation]))
                            production/workstation-recipes)
        pending (set (:household/needs purse))
        candidates (remove #(or (pending %) (pending (industry/upgrades %)))
                     (cons :field station-kinds))
        reason (when (= 7 (count days))
                 (some #(when (> (* 5 (get totals % 0)) work) %) candidates))
        town (d/db-with town
                        (cons {:db/id (:db/id purse), :household/workdays days}
                              (for [c members]
                                [:db/retract (:db/id c) :citizen/capacity])))]
    (cond (= :field reason)
            (let [farmer (apply max-key
                           (fn [c]
                             (reduce +
                               (map #(get-in % [(:citizen/id c) :field] 0)
                                 days)))
                           members)
                  larger (add-fields town [farmer] 4)]
              (if (identical? larger town)
                town
                (d/db-with larger
                           [[:db/retract (:db/id purse) :household/workdays]])))
          (station-kinds reason)
            (let [upgrade (industry/upgrades reason)
                  owned (when upgrade
                          (into #{}
                                (for [{:keys [e v]}
                                        (d/datoms town :aevt :place/owner)
                                      :when (= v (:household/id purse))]
                                  (:place/kind (d/entity town e)))))
                  reason (if (and upgrade
                                  (>= (:town/expansion
                                        (d/entity town [:town/id :town])
                                        0)
                                      4)
                                  (owned reason)
                                  (not (owned upgrade)))
                           upgrade
                           reason)]
              (d/db-with town
                         [[:db/add (:db/id purse) :household/needs
                           (conj (:household/needs purse #{}) reason)]]))
          :else town)))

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
