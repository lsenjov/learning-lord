(ns learning-lord.town.farming
  (:require [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.water :as water]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.tax :as tax]
            [datascript.core :as d]
            [learning-lord.town.goods :as goods]))

(def hour-ms 3600000)
(def load-ms (* 24 hour-ms))
(def maturity-ms (* 72 hour-ms))

(def yields {:potatoes 3000, :onions 6000, :flax 1000, :wheat 1600})

(defn sections
  [owner [x y]]
  (for [row (range 3)
        column (range 4)
        :let [index (+ (* row 4) column)]]
    {:place/id (keyword (str (name owner) "-section-" (inc index))),
     :place/kind :field,
     :place/position [(+ x (* 8 (- column 1.5))) (- y 16 (* 8 row))],
     :field/owner owner,
     :field/state {:at 0, :growth 0, :water 0, :weeded? false}}))

(defn project
  [{:keys [crop at growth water weeded?], :as section} time]
  (let [limit (if weeded? maturity-ms (* 2 load-ms))
        advance (if crop (max 0 (min (- time at) water (- limit growth))) 0)]
    (assoc section
      :at time
      :growth (+ growth advance)
      :water (- water advance))))

(defn field-deadlines
  "Times when a remembered crop may need watering, weeding or harvesting."
  [citizen]
  (for [{:keys [state]} (vals (:citizen/fields citizen))
        :let [{:keys [at crop water growth weeded?]} state]
        :when (and crop (pos? water))
        delta (concat [water (- water load-ms)]
                      (if weeded?
                        [(- maturity-ms growth)]
                        [(- load-ms growth) (- (* 2 load-ms) growth)]))
        :when (<= 0 delta water)]
    (+ at delta)))

(defn- candidates
  [{:keys [crop growth water weeded?]} well]
  (cond (nil? crop) [[3 :sow]]
        (= growth maturity-ms) [[2 :harvest]]
        :else (cond-> []
                (and (not weeded?) (>= growth load-ms))
                  (conj [(if (= growth (* 2 load-ms)) 0 4) :weed
                         (- (* 2 load-ms) growth)])
                (and well (<= water load-ms) (< water (- maturity-ms growth)))
                  (conj [(if (zero? water) 0 4) :water water]))))

(defn could-produce-job?
  "Assume a well can be found so dry fields can still trigger exploration."
  [fields time]
  (boolean (some (fn [{:keys [state]}]
                   (if state (seq (candidates (project state time) true)) true))
                 (vals fields))))

(defn- maintenance-ms
  [citizen {:keys [job position well]} from travel-ms]
  (if (= job :water)
    (+ (* 2 (skills/farm-ms citizen job))
       (travel-ms from (:position well))
       (travel-ms (:position well) position))
    (+ (skills/farm-ms citizen job) (travel-ms from position))))

(defn choose
  [citizen time well travel-ms provision? crop-to-sow]
  (let [here (:citizen/position citizen)
        jobs (for [[id {:keys [position state]}] (:citizen/fields citizen)
                   :let [state (some-> state
                                       (project time))
                         walk-ms (travel-ms here position)]
                   [priority job remaining]
                     (if state (candidates state well) [[2 :inspect]])
                   :when (or crop-to-sow (not= :sow job))
                   :when (or (not provision?)
                             (and (= job :harvest)
                                  (#{:potatoes :onions} (:crop state))))]
               {:kind :farm,
                :activity :farming,
                :job job,
                :section id,
                :position position,
                :well well,
                :crop crop-to-sow,
                :remaining remaining,
                :priority
                  [priority
                   (if (and (= priority 0) (= job :weed) (= here position)) 0 1)
                   (or remaining 0) walk-ms id]})
        ranked (sort-by :priority jobs)
        ordinary (first (filter #(<= 2 (first (:priority %)) 3) ranked))
        ordinary-ms (when ordinary
                      (+ (travel-ms here (:position ordinary))
                         (if (= :inspect (:job ordinary))
                           0
                           (skills/farm-ms citizen (:job ordinary)))))
        urgent (when ordinary
                 (for [job ranked
                       :when (and (= 4 (first (:priority job)))
                                  (<= (:remaining job)
                                      (+ ordinary-ms
                                         (maintenance-ms citizen
                                                         job
                                                         (:position ordinary)
                                                         travel-ms))))]
                   (update
                     job
                     :priority
                     #(assoc %
                        0 1
                        2 (- (:remaining job)
                             (maintenance-ms citizen job here travel-ms))))))]
    (first (sort-by :priority (concat urgent ranked)))))

(defn- harvest-time
  [member section state time well travel-ms]
  (let [at (max time (:at state))
        {:keys [growth water weeded?]} (project state at)
        remaining (- maturity-ms growth)
        here (:citizen/position member)
        position (get-in member [:citizen/fields section :position] here)
        action (:citizen/action member)
        completion (fn [job]
                     (when (and (= section (:section action))
                                (= job (:job action)))
                       (:complete-ms action)))
        work (fn [job]
               (if-let [done (completion job)]
                 (max 0 (- done at))
                 (maintenance-ms member
                                 {:job job, :position position, :well well}
                                 here
                                 travel-ms)))]
    (or (completion :harvest)
        (when (or (<= remaining water) well)
          ;; Growth overlaps tending until the section runs dry or reaches
          ;; the weed limit.
          (let [refill
                  (if (> remaining water) (max 0 (- (work :water) water)) 0)
                weed (if weeded?
                       0
                       (max 0 (- (work :weed) (- (* 2 load-ms) growth))))]
            (+ at
               (max (+ remaining refill weed) (travel-ms here position))
               (skills/farm-ms member :harvest)))))))

(defn expected-harvests
  "Project remembered growth, assuming future watering and weeding."
  [town members time]
  (let [observed (for [member members
                       [id {:keys [state]}] (:citizen/fields member)
                       :when state]
                   [id member state])
        started (for [member members
                      :let [{:keys [kind job section crop complete-ms]}
                              (:citizen/action member)]
                      :when (and (= kind :farm) (= job :sow) complete-ms)]
                  [section member
                   {:crop crop, :at complete-ms, :growth 0, :water 0}])
        latest (reduce (fn [fields [id member state]]
                         (if (> (:at state) (get-in fields [id 1 :at] -1))
                           (assoc fields id [member state])
                           fields))
                 {}
                 (concat observed started))]
    (let [room (delay (household/room-geometry town))
          travel-ms (fn [from to]
                      (Math/ceil (* 1000.0
                                    (/ (navigation/path-distance @room from to)
                                       1.4))))
          irrigation (into {}
                           (for [member members]
                             [(:db/id member)
                              (delay (water/target town
                                                   member
                                                   (:citizen/position member)
                                                   @room))]))]
      (for [[section [member state]] latest
            :let [crop (:crop state)]
            :when crop
            :let [well (when (< (+ (:growth state) (:water state)) maturity-ms)
                         @(irrigation (:db/id member)))
                  arrival
                    (harvest-time member section state time well travel-ms)]
            :when arrival]
        [arrival member crop (yields crop)]))))

(defn remember
  [town citizen field time]
  (let [id (:place/id field)
        state (project (:field/state field) time)]
    (d/db-with town
               [[:db/add (:db/id citizen) :citizen/fields
                 (assoc (:citizen/fields citizen)
                   id {:position (:place/position field), :state state})]
                {:observation/citizen (:db/id citizen),
                 :observation/activity :field,
                 :observation/place (:db/id field),
                 :observation/state state,
                 :observation/time-ms time}])))

(defn crop-to-sow
  [citizen]
  (let [n (:citizen/plantings citizen 0)]
    (if (= 3 (mod n 4)) :flax (if (even? (- n (quot n 4))) :potatoes :onions))))

(defn finish
  [town citizen action time]
  (let [{:keys [section job crop]} action
        field (d/entity town [:place/id section])
        state (project (:field/state field) time)
        inventory (:citizen/inventory citizen {})
        labour-ms (+ (:labour-ms state 0) (- time (:started-ms action)))
        changes
          (case job
            :sow {:crop crop, :labour-ms labour-ms}
            :water {:water (min (* 2 load-ms) (+ load-ms (:water state))),
                    :labour-ms labour-ms}
            :weed {:weeded? true, :labour-ms labour-ms}
            :harvest
              {:crop nil, :growth 0, :water 0, :weeded? false, :labour-ms 0})
        next-state (merge state changes)
        next-state (if (= job :harvest) (dissoc next-state :crop) next-state)
        [town retained] (if (= job :harvest)
                          (tax/collect-output town
                                              citizen
                                              (:crop state)
                                              (yields (:crop state)))
                          [town 0])
        [inventory costs] (when (pos? retained)
                            (goods/add-stock inventory
                                             (:citizen/costs citizen)
                                             (:crop state)
                                             retained
                                             (* 20 (/ labour-ms hour-ms))))
        tx (cond-> [{:db/id (:db/id field), :field/state next-state}
                    [:db/retract (:db/id citizen) :citizen/action]]
             (pos? retained) (conj {:db/id (:db/id citizen),
                                    :citizen/deposit (:crop state),
                                    :citizen/inventory inventory,
                                    :citizen/costs costs}))
        town (d/db-with town tx)]
    (remember town
              (d/entity town (:db/id citizen))
              (d/entity town (:db/id field))
              time)))

(defn possible?
  [{:keys [crop growth water weeded?]} job]
  (case job
    :sow (nil? crop)
    :harvest (and crop (= growth maturity-ms))
    :water (and crop (<= water load-ms) (< water (- maturity-ms growth)))
    :weed (and crop (not weeded?) (>= growth load-ms))))
