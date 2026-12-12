(ns learning-lord.town.household
  (:require [datascript.core :as d]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.room :as room]))

(def ^:private home-id :alice-home)
(def ^:private owner :alice)

(defn install
  [town]
  (d/db-with
    town
    [[:db/retractEntity [:place/id :hugh-home]]
     [:db/retractEntity [:household/id :hugh]]
     {:town/id :town, :town/room-home home-id, :town/furniture-grid? true}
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
     {:place/id :alice-table,
      :place/kind :table,
      :place/position [232.0 95.0],
      :place/owner owner,
      :fixture/home home-id}
     {:place/id :alice-chair,
      :place/kind :chair,
      :place/position [230.5 95.0],
      :place/owner owner,
      :fixture/home home-id}
     {:place/id :hugh-chair,
      :place/kind :chair,
      :place/position [233.5 95.0],
      :place/owner owner,
      :fixture/home home-id}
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

(defn room-layout
  [town]
  (when-let [home (room-home town)]
    (let [home-id (:place/id home)]
      (assoc (:home/room home)
        :home home-id
        :owner (:place/owner home)
        :door-width (get (:home/room home) :door-width room/door-width)
        :fixtures
          (into []
                (keep (fn [{:place/keys [id kind position owner]}]
                        (when-let [bounds (room/furniture-bounds kind position)]
                          {:id id,
                           :kind kind,
                           :position position,
                           :bounds bounds,
                           :owner owner})))
                (fixtures town home-id))))))

(defn room-geometry
  [town]
  (some-> (room-layout town)
          room/with-furniture))

(defn workshop-position
  [room {:keys [id position]}]
  (if (and room (= id (:home room)))
    (room/work-position room position)
    position))

(defn migrate-furniture-grid
  [town citizens]
  (let [entity (d/entity town [:town/id :town])]
    (if (and (:town/room-home entity) (not (:town/furniture-grid? entity)))
      (let [{:keys [bounds], :as room} (room-geometry town)]
        (d/db-with
          town
          (into [{:town/id :town, :town/furniture-grid? true}]
                (mapcat
                  (fn [id]
                    (let [{:citizen/keys [position action]} (d/entity town id)]
                      (cond-> []
                        (and (room/interior? (room/outset bounds) position)
                             (not (room/doorway? room position))
                             (not (room/walkable? room position)))
                          (conj [:db/add id :citizen/position
                                 (if (room/interior? bounds position)
                                   (or (room/nearest-walkable room position)
                                       (room/inner-door room))
                                   (room/exterior-position room position))])
                        (= :household-stock (:kind action))
                          (conj [:db/retract id :citizen/action])))))
                citizens)))
      town)))

(defn usable?
  [citizen object]
  (or (nil? (:owner object)) (= (:citizen/household citizen) (:owner object))))

(defn- usable-fixtures
  [town citizen kind]
  (filter #(and (= kind (:place/kind %))
                (usable? citizen {:owner (:place/owner %)}))
    (fixtures town (:citizen/home citizen))))

(defn- chest [town citizen] (first (usable-fixtures town citizen :chest)))

(defn members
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

(defn installation-blocker
  [town room]
  (some (fn [{:keys [e v]}]
          (when (room/interior? (:bounds room) v)
            (let [citizen (d/entity town e)
                  {:keys [from route]} (:citizen/action citizen)]
              (when (or (not (navigation/route room v (room/outer-door room)))
                        (and route (not (room/route-clear? room from route))))
                (:citizen/id citizen)))))
        (d/datoms town :aevt :citizen/position)))

(defn needs
  [purse]
  (cond->> (sort (:household/needs purse))
    (:household/needs-bed? purse) (cons :bed)))

(defn record-shortage
  [town household-id kind day]
  (let [purse (d/entity town [:household/id household-id])
        evidence (:household/shortages purse {})
        last-day (get evidence kind)
        needed (:household/needs purse #{})]
    (if (or (not kind) (not purse) (= last-day day) (needed kind))
      town
      (d/db-with town
                 [(cond-> {:db/id (:db/id purse),
                           :household/shortages (assoc evidence kind day)}
                    (and last-day (<= 1 (- day last-day) 2))
                      (assoc :household/needs (conj needed kind)))]))))

(def outdoor? #{:sawbench :well})

(defn- outdoor-sites
  [town purse]
  (let [home (or (:household/home purse)
                 (:citizen/home (first (members town (:household/id purse)))))
        [x y] (:place/position (d/entity town [:place/id home]))
        [w h] (:town/dimensions (d/entity town [:town/id :town]))
        geometry (room-geometry town)]
    (for [r [4.0 8.0 16.0 24.0 32.0]
          [dx dy] [[0 r] [r 0] [(- r) 0] [0 (- r)]]
          :let [[a b :as site] [(+ x dx) (+ y dy)]]
          :when (and (< 0 a w)
                     (< 0 b h)
                     (or (not geometry)
                         (not (room/interior? (room/outset (:bounds geometry))
                                              site)))
                     (not-any? #(< (navigation/distance (:v %) site) 1.0)
                               (d/datoms town :aevt :place/position)))]
      site)))

(defn object-site
  [town purse kind]
  (if (outdoor? kind)
    (first (outdoor-sites town purse))
    (let [layout (room-geometry town)]
      (when (and layout (= (:home layout) (:household/home purse)))
        (room/object-site layout kind)))))

(defn site-valid?
  [town purse kind position]
  (if (outdoor? kind)
    (some #{position} (outdoor-sites town purse))
    (let [layout (room-geometry town)]
      (and layout
           (= (:home layout) (:household/home purse))
           (room/fits-object? layout kind position)))))

(defn add-object
  [town household-id object-id kind position]
  (let [purse (d/entity town [:household/id household-id])
        fixture (cond-> {:place/id object-id,
                         :place/kind kind,
                         :place/position position,
                         :place/owner household-id}
                  (not (outdoor? kind)) (assoc :fixture/home
                                          (:household/home purse))
                  (#{:chest :wardrobe} kind) (assoc :chest/inventory
                                               {} :chest/costs
                                               {})
                  (= :well kind) (assoc :well/has-water? true))]
    (if-let [existing (d/entity town [:place/id object-id])]
      (if (every? #(= (get existing %) (get fixture %))
                  [:place/kind :place/position :place/owner :fixture/home])
        town
        (throw (ex-info "The object ID is already in use" {:id object-id})))
      (do (when-not (site-valid? town purse kind position)
            (throw (ex-info "The object needs a usable site"
                            {:household household-id, :position position})))
          (when-not (outdoor? kind)
            (when-let [blocked (installation-blocker town
                                                     (room/with-object
                                                       (room-geometry town)
                                                       kind
                                                       position))]
              (throw (ex-info "The object would block a citizen in the room"
                              {:citizen blocked, :position position}))))
          (d/db-with
            town
            (if (= kind :bed)
              [fixture
               [:db/add (:db/id purse) :household/bed-shortage-reset-count
                (count (:household/bed-shortage-nights purse))]
               [:db/retract (:db/id purse) :household/needs-bed?]]
              [fixture
               {:db/id (:db/id purse),
                :household/needs (disj (:household/needs purse #{}) kind),
                :household/shortages (dissoc (:household/shortages purse {})
                                       kind)}]))))))

(defn add-bed
  [town household-id bed-id position]
  (add-object town household-id bed-id :bed position))

(defn inspect
  [town citizen]
  (when-let [home (:household/home (purse town citizen))]
    (let [purse (purse town citizen)
          id (:household/id purse)
          chest (chest town citizen)]
      (cond-> {:id id,
               :home home,
               :members (mapv :citizen/id (members town id)),
               :coins (:household/coins purse),
               :needs-bed? (:household/needs-bed? purse false),
               :needs (vec (needs purse)),
               :order (:household/order purse),
               :inventory (:chest/inventory chest {}),
               :costs (:chest/costs chest {})}
        (:household/bed-order purse) (assoc :bed-order
                                       (:household/bed-order purse))
        (:household/needs-bed? purse)
          (assoc :bed-site (room/bed-site (room-geometry town)))))))

(defn- occupied?
  [town fixture time]
  (some (fn [datom]
          (let [citizen (d/entity town (:e datom))]
            (and (= (:place/id fixture) (:fixture (:v datom)))
                 (> (:citizen/wake-ms citizen 0) time))))
        (d/datoms town :aevt :citizen/sleep-outcome)))

(defn- access-position
  [room citizen fixture]
  (let [from (:citizen/position citizen)]
    (second (first
              (sort (for [position (room/access-points room fixture)
                          :let [distance
                                  (navigation/path-distance room from position)]
                          :when (< distance ##Inf)]
                      [distance position]))))))

(defn sleep-target
  [town citizen time home]
  (if (-> (d/entity town [:place/id (:id home)])
          :home/room)
    (let [room (room-geometry town)]
      (or
        (some (fn [bed]
                (when-not (occupied? town bed time)
                  (let [fixture {:kind :bed,
                                 :bounds (room/furniture-bounds :bed
                                                                (:place/position
                                                                  bed))}]
                    (when-let [position (access-position room citizen fixture)]
                      {:position position,
                       :outcome {:surface :bed, :fixture (:place/id bed)}}))))
              (usable-fixtures town citizen :bed))
        (let [from (:citizen/position citizen)
              preferred (room/work-position room (:position home))
              floor (or (when (and preferred
                                   (navigation/route room from preferred))
                          preferred)
                        from)]
          {:position floor, :outcome {:surface :floor, :reason :no-free-bed}})))
    home))

(defn- pack-kcal [citizen] (food/carried-kcal (:citizen/inventory citizen)))

(defn- breakfast-kcal [members] (* food/meal-kcal (count members)))

(defn- chest-access-points
  [room chest]
  (room/access-points
    room
    {:kind :chest,
     :bounds (room/furniture-bounds :chest (:place/position chest))}))

(defn breakfast-target
  [town citizen members]
  (let [layout (room-geometry town)
        home (:household/home (purse town citizen))
        n (count members)
        shortage (- (breakfast-kcal members)
                    (transduce (map pack-kcal) + members))]
    (when (and home
               (= home (:home layout))
               (every? #(and (= home (:citizen/home %))
                             (room/walkable? layout (:citizen/position %)))
                       members))
      (letfn
        [(target [spots]
           (let [walks (mapv (fn [{from :citizen/position}
                                  {:keys [position], :as spot}]
                               (assoc spot
                                 :from from
                                 :route
                                   (navigation/route layout from position)))
                         members
                         spots)]
             (when (and (= n (count walks)) (every? :route walks))
               {:walks walks})))
         (together [point] (when point (target (repeat n {:position point}))))]
        (if (pos? shortage)
          (some
            (fn [fixture]
              (when (>= (food/carried-kcal (:chest/inventory fixture)) shortage)
                (when-let [meeting (some together
                                         (chest-access-points layout fixture))]
                  (assoc meeting
                    :chest (:place/id fixture)
                    :withdraw shortage))))
            (usable-fixtures town citizen :chest))
          (let [reachable? (fn [point]
                             (every? #(navigation/route layout
                                                        (:citizen/position %)
                                                        point)
                                     members))
                options (room/dining-options layout
                                             (:citizen/household citizen)
                                             reachable?)
                spots (first (sort-by (juxt #(- (count (keep :chair %)))
                                            #(- (count %)))
                                      options))
                meal (when (seq spots)
                       (target (take n
                                     (concat spots
                                             (repeat (dissoc (first spots)
                                                       :chair))))))]
            (or meal
                (together (room/work-position
                            layout
                            (:place/position (d/entity town [:place/id home]))))
                (some (comp together :citizen/position) members))))))))

(defn- eat-from-stocks
  [stocks needed]
  (reduce-kv (fn [[stocks needed] index stock]
               (if (pos? needed)
                 (let [[stock needed] (food/portion stock needed)]
                   [(assoc stocks index stock) needed])
                 (reduced [stocks needed])))
             [stocks needed]
             stocks))

(defn breakfast-food
  [members]
  (let [packs (mapv (juxt :citizen/inventory :citizen/costs) members)]
    (when (and (every? #(= (:citizen/position %)
                           (:position (:citizen/action %)))
                       members)
               (>= (transduce (map pack-kcal) + members)
                   (breakfast-kcal members)))
      (let [portions (mapv #(food/portion % food/meal-kcal) packs)
            [stocks served]
              (reduce (fn [[stocks served] [_ needed]]
                        (let [[stocks remaining] (eat-from-stocks stocks
                                                                  needed)]
                          [stocks (conj served (- food/meal-kcal remaining))]))
                [(mapv first portions) []]
                portions)]
        {:served served,
         :changes (mapv (fn [citizen [inventory costs]]
                          (cond-> {:db/id (:db/id citizen),
                                   :citizen/inventory (or inventory {})}
                            costs (assoc :citizen/costs costs)))
                    members
                    stocks)}))))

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
      (let [fixture {:kind :chest,
                     :bounds (room/furniture-bounds :chest
                                                    (:place/position chest))}]
        (when-let [position
                     (access-position (room-geometry town) citizen fixture)]
          {:kind :household-stock,
           :activity :stocking-home,
           :position position,
           :chest (:place/id chest)})))))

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

(defn collect-breakfast
  [town citizen {:keys [chest withdraw]}]
  (let [fixture (d/entity town [:place/id chest])
        position (:citizen/position citizen)]
    (when (and (= (:fixture/home fixture) (:citizen/home citizen))
               (= :chest (:place/kind fixture))
               (usable? citizen {:owner (:place/owner fixture)})
               (some #{position}
                     (chest-access-points (room-geometry town) fixture))
               (>= (food/carried-kcal (:chest/inventory fixture)) withdraw))
      (let [[[store basis] [pack costs]]
              (move-food [(:chest/inventory fixture) (:chest/costs fixture {})]
                         [(:citizen/inventory citizen {})
                          (:citizen/costs citizen {})]
                         :withdraw
                         withdraw)]
        (d/db-with
          town
          [{:db/id (:db/id fixture), :chest/inventory store, :chest/costs basis}
           {:db/id (:db/id citizen),
            :citizen/inventory pack,
            :citizen/costs costs}])))))

(defn transfer
  [town citizen {:keys [chest position]}]
  (let [fixture (d/entity town [:place/id chest])
        clear [:db/retract (:db/id citizen) :citizen/action]
        [direction kcal-needed]
          (when (and (= :chest (:place/kind fixture))
                     (= (:citizen/home citizen) (:fixture/home fixture))
                     (= position (:citizen/position citizen))
                     (some #{position}
                           (chest-access-points (room-geometry town) fixture))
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
