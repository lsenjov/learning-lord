(ns learning-lord.town.household
  (:require [datascript.core :as d]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]))

(def ^:private home-id :alice-home)
(def ^:private owner :alice)

(defn install
  [town]
  (d/db-with
    town
    [[:db/retractEntity [:place/id :hugh-home]]
     [:db/retractEntity [:household/id :hugh]]
     {:town/id :town, :town/room-home home-id}
     {:place/id home-id,
      :place/position [228.0 102.0],
      :place/owner owner,
      :home/room {:bounds [202.0 77.0 254.0 118.0], :door [228.0 118.0]}}
     {:household/id owner, :household/home home-id, :household/coins 20000}
     {:citizen/id :alice, :citizen/position [224.0 102.0]}
     {:citizen/id :hugh,
      :citizen/position [235.0 102.0],
      :citizen/home home-id,
      :citizen/household owner}
     {:place/id :alice-chest,
      :place/kind :chest,
      :place/position [241.0 89.0],
      :place/owner owner,
      :fixture/home home-id,
      :chest/inventory {},
      :chest/costs {}}
     {:place/id :alice-bed,
      :place/kind :bed,
      :place/position [215.0 89.0],
      :place/owner owner,
      :fixture/home home-id}]))

(defn- fixtures
  [town home]
  (->> (d/datoms town :aevt :fixture/home)
       (keep #(when (= home (:v %)) (d/entity town (:e %))))))

(defn- room-home
  [town]
  (when-let [id (:v (first (d/datoms town :aevt :town/room-home)))]
    (d/entity town [:place/id id])))

(defn room-geometry [town] (:home/room (room-home town)))

(defn room-layout
  [town]
  (when-let [home (room-home town)]
    (let [home-id (:place/id home)]
      (assoc (:home/room home)
        :home home-id
        :owner (:place/owner home)
        :fixtures (mapv (fn [fixture]
                          {:id (:place/id fixture),
                           :kind (:place/kind fixture),
                           :position (:place/position fixture),
                           :owner (:place/owner fixture)})
                    (fixtures town home-id))))))

(defn usable?
  [citizen object]
  (or (nil? (:owner object)) (= (:citizen/household citizen) (:owner object))))

(defn- usable-fixtures
  [town citizen kind]
  (filter #(and (= kind (:place/kind %))
                (usable? citizen {:owner (:place/owner %)}))
    (fixtures town (:citizen/home citizen))))

(defn- chest [town citizen] (first (usable-fixtures town citizen :chest)))

(defn- members
  [town household-id]
  (->> (d/datoms town :aevt :citizen/household)
       (keep #(when (= household-id (:v %)) (d/entity town (:e %))))))

(defn- purse
  [town citizen]
  (when-let [id (:citizen/household citizen)]
    (d/entity town [:household/id id])))

(defn managed? [town citizen] (boolean (:household/home (purse town citizen))))

(defn record-bed-shortage
  [town citizen night]
  (let [purse (purse town citizen)
        nights (:household/bed-shortage-nights purse [])]
    (if (and (:household/home purse) (not= night (peek nights)))
      (let [nights (conj nights night)
            reset-count (:household/bed-shortage-reset-count purse 0)
            recent-shortage?
              (and (>= (- (count nights) reset-count) 2)
                   (<= (- night (nth nights (- (count nights) 2))) 2))]
        (d/db-with town
                   [(cond-> {:db/id (:db/id purse),
                             :household/bed-shortage-nights nights}
                      recent-shortage? (assoc :household/needs-bed? true))]))
      town)))

(defn add-bed
  "Add a usable bed to a household's room."
  [town household-id bed-id [x y :as position]]
  (let [purse (d/entity town [:household/id household-id])
        home-id (:household/home purse)
        room (:home/room (when home-id (d/entity town [:place/id home-id])))
        [left top right bottom] (:bounds room)
        bed {:place/id bed-id,
             :place/kind :bed,
             :place/position position,
             :place/owner household-id,
             :fixture/home home-id}]
    (when-not (and room (< left x right) (< top y bottom))
      (throw (ex-info "The bed must be inside the household's room"
                      {:household household-id, :position position})))
    (if-let [existing (d/entity town [:place/id bed-id])]
      (if (every? (fn [[attribute value]] (= value (get existing attribute)))
                  bed)
        town
        (throw (ex-info "The bed ID is already in use" {:id bed-id})))
      (d/db-with town
                 [bed
                  [:db/add (:db/id purse) :household/bed-shortage-reset-count
                   (count (:household/bed-shortage-nights purse))]
                  [:db/retract (:db/id purse) :household/needs-bed?]]))))

(defn inspect
  [town citizen]
  (when-let [home (:household/home (purse town citizen))]
    (let [purse (purse town citizen)
          id (:household/id purse)
          chest (chest town citizen)]
      {:id id,
       :home home,
       :members (mapv :citizen/id (members town id)),
       :coins (:household/coins purse),
       :needs-bed? (:household/needs-bed? purse false),
       :inventory (:chest/inventory chest {}),
       :costs (:chest/costs chest {})})))

(defn- occupied?
  [town fixture time]
  (some (fn [datom]
          (let [citizen (d/entity town (:e datom))]
            (and (= (:place/id fixture) (:fixture (:v datom)))
                 (> (:citizen/wake-ms citizen 0) time))))
        (d/datoms town :aevt :citizen/sleep-outcome)))

(defn sleep-target
  [town citizen time home]
  (if (-> (d/entity town [:place/id (:id home)])
          :home/room)
    (if-let [bed (first (remove #(occupied? town % time)
                          (usable-fixtures town citizen :bed)))]
      {:position (:place/position bed),
       :outcome {:surface :bed, :fixture (:place/id bed)}}
      {:position (:position home),
       :outcome {:surface :floor, :reason :no-free-bed}})
    home))

(defn- pack-kcal [citizen] (food/carried-kcal (:citizen/inventory citizen)))

(defn- transfer-plan
  [town citizen chest]
  (let [pack (pack-kcal citizen)
        stored (food/carried-kcal (:chest/inventory chest))
        hungry-member? (some #(and (not= (:db/id citizen) (:db/id %))
                                   (< (pack-kcal %) 2400))
                             (members town (:citizen/household citizen)))
        minimum (if (and hungry-member? (< stored 2400)) 2400 4800)]
    (cond (and (< pack 2400) (pos? stored)) [:withdraw (- 4800 pack)]
          (>= (- pack minimum) 1) [:deposit (- pack minimum)])))

(defn stock-target
  [town citizen]
  (when-let [chest (chest town citizen)]
    (when (transfer-plan town citizen chest)
      {:kind :household-stock,
       :activity :stocking-home,
       :position (:place/position chest),
       :chest (:place/id chest)})))

(defn- move-food
  [source target direction kcal-needed]
  (reduce (fn [[[stock costs :as source] [target-stock target-costs :as target]
                remaining] good]
            (let [kcal (food/kcal-per-unit good)
                  quantity (min (get stock good 0)
                                (max 0
                                     (if (= :withdraw direction)
                                       (long (Math/ceil (double (/ remaining
                                                                   kcal))))
                                       (quot remaining kcal))))]
              (if (pos? quantity)
                (let [[stock costs moved-cost]
                        (goods/remove-stock stock costs good quantity)]
                  [[stock costs]
                   (goods/add-stock target-stock
                                    target-costs
                                    good
                                    quantity
                                    moved-cost)
                   (- remaining (* quantity kcal))])
                [source target remaining])))
    [source target kcal-needed]
    [:roots :berries :potatoes :onions]))

(defn transfer
  [town citizen {:keys [chest position]}]
  (let [fixture (d/entity town [:place/id chest])
        clear [:db/retract (:db/id citizen) :citizen/action]
        [direction kcal-needed]
          (when (and (= :chest (:place/kind fixture))
                     (= (:citizen/home citizen) (:fixture/home fixture))
                     (= position
                        (:place/position fixture)
                        (:citizen/position citizen))
                     (usable? citizen {:owner (:place/owner fixture)}))
            (transfer-plan town citizen fixture))]
    (if direction
      (let [pack [(:citizen/inventory citizen {}) (:citizen/costs citizen {})]
            store [(:chest/inventory fixture {}) (:chest/costs fixture {})]
            [source target]
              (if (= :withdraw direction) [store pack] [pack store])
            [source target] (move-food source target direction kcal-needed)
            [[pack pack-costs] [store store-costs]]
              (if (= :withdraw direction) [target source] [source target])]
        (d/db-with town
                   [clear
                    {:db/id (:db/id citizen),
                     :citizen/inventory pack,
                     :citizen/costs pack-costs}
                    {:db/id (:db/id fixture),
                     :chest/inventory store,
                     :chest/costs store-costs}]))
      (d/db-with town [clear]))))

(defn food-needed
  [town citizen]
  (if (managed? town citizen)
    (let [other (members town (:citizen/household citizen))]
      (max 0
           (- (* 4800 (count other))
              (transduce (map pack-kcal) + other)
              (food/carried-kcal (:chest/inventory (chest town citizen))))))
    (- 4800 (pack-kcal citizen))))

(defn update-restocking
  [town citizen]
  (let [purse (purse town citizen)
        target (* 4800 (count (members town (:household/id purse))))
        missing (food-needed town citizen)
        restocking? (:household/restocking? purse false)
        needed? (or (> missing (/ target 2)) (and restocking? (pos? missing)))]
    (if (= restocking? needed?)
      town
      (d/db-with town
                 [{:db/id (:db/id purse), :household/restocking? needed?}]))))

(defn- provisioning?
  [{:citizen/keys [action foraging]}]
  (or foraging
      (and (= :trade (:kind action)) (pos? (food/kcal-per-unit (:good action))))
      (and (= :farm (:kind action)) (= :harvest (:job action)))))

(defn provisioner?
  [town citizen]
  (let [purse (purse town citizen)]
    (and (:household/restocking? purse)
         (not-any? provisioning?
                   (remove #(= (:db/id citizen) (:db/id %))
                     (members town (:household/id purse)))))))
