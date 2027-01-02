(ns learning-lord.town.household
  (:require [learning-lord.town.requirement :as requirement]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.equipment :as equipment]
            [learning-lord.town.industry :as industry]
            [learning-lord.town.land :as land]
            [datascript.core :as d]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.lots :as lots]
            [learning-lord.town.warehouse :as warehouse]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.room :as room]))

(def estate-id :lord)

(defn half-size [profession] (if (= profession :weaver) [6 4] [4 3]))

(defn furnish
  [owner home [x y] profession]
  (let [shared? (= profession :weaver)
        [w h] (half-size profession)
        furniture (if shared?
                    [[:bed -4 -2] [:chest -4 1.5] [:loom 3 -2] [:table 1 1]
                     [:chair -0.5 1]
                     [:chair 2.5 1
                      (if (= owner :alice)
                        :hugh
                        (keyword (str (name owner) "-second")))]]
                    [[:bed -2.5 -1] [:chest -2.5 1.5] [:table 2 -1]
                     [:chair 0.5 -1]])]
    (into [{:place/id home,
            :place/owner owner,
            :home/room {:bounds [(- x w) (- y h) (+ x w) (+ y h)],
                        :door [x (+ y h)]}}
           {:household/id owner,
            :household/home home,
            :household/profession profession}]
          (for [[kind dx dy resident] furniture]
            (cond-> {:place/id (keyword (str (name (or resident owner))
                                             "-"
                                             (name kind))),
                     :place/kind kind,
                     :place/position [(+ x dx) (+ y dy)],
                     :place/owner owner,
                     :fixture/home home}
              (= kind :chest) (assoc :chest/inventory
                                {} :chest/costs
                                {}))))))

(defn install
  [town]
  (let [shared-home (d/entity town [:place/id :alice-home])
        shared-position (:place/position shared-home)
        alice-position (mapv + shared-position [-2.0 -0.5])
        hugh-position (mapv + shared-position [4.5 2.5])
        shared (d/db-with town
                          [[:db/retractEntity [:place/id :hugh-home]]
                           [:db/retractEntity [:household/id :hugh]]
                           {:town/id :town,
                            :town/room-home :alice-home,
                            :town/furniture-grid? true}
                           {:household/id :alice, :household/coins 20000}
                           {:citizen/id :alice,
                            :citizen/position alice-position}
                           {:citizen/id :hugh,
                            :citizen/position hugh-position,
                            :citizen/home :alice-home,
                            :citizen/household :alice}])]
    (d/db-with shared
               (mapcat (fn [{owner :v}]
                         (let [citizen (d/entity shared [:citizen/id owner])
                               home (:citizen/home citizen)]
                           (furnish owner
                                    home
                                    (:place/position
                                      (d/entity shared [:place/id home]))
                                    (:citizen/profession citizen))))
                 (d/datoms shared :aevt :household/id)))))

(defn- fixtures
  [town home]
  (->> (d/datoms town :aevt :fixture/home)
       (keep #(when (= home (:v %)) (d/entity town (:e %))))))

(defn- furniture
  [{:place/keys [id kind position owner], :as fixture}]
  (when-let [bounds (room/furniture-bounds kind position)]
    {:id id,
     :kind kind,
     :position position,
     :bounds bounds,
     :room (:fixture/room fixture),
     :owner owner}))

(defn room-layouts
  [town]
  (let [by-home (group-by :v (d/datoms town :aevt :fixture/home))]
    (mapv (fn [{:keys [e]}]
            (let [home (d/entity town e)]
              (buildings/layout home
                                (keep #(furniture (d/entity town (:e %)))
                                      (by-home (:place/id home))))))
      (d/datoms town :aevt :home/room))))

(defn room-layout
  ([town] (room-layout town (:v (first (d/datoms town :aevt :town/room-home)))))
  ([town home-id]
   (when home-id
     (let [home (d/entity town [:place/id home-id])]
       (when (:home/room home)
         (buildings/layout home (keep furniture (fixtures town home-id))))))))

(def ^:private room-geometry-inputs
  [:home/room :home/additions :fixture/home :fixture/room :place/id :place/owner
   :place/kind :place/position :place/profession :market/hours
   :woodland/bounds])

(def ^:private room-geometry-cache (atom nil))
(def ^:dynamic ^:private *movement-room-geometry* nil)

(defn- town-geometry
  [town]
  (let [layouts (mapv buildings/geometry (room-layouts town))]
    (case (count layouts)
      0 nil
      1 (first layouts)
      {:rooms (into [] (mapcat buildings/rooms) layouts)})))

(defn room-geometry
  ([town]
   (or (some-> *movement-room-geometry*
               deref)
       (let [cached @room-geometry-cache]
         (cond (identical? town (:town cached)) (:geometry cached)
               (empty? (d/datoms town :aevt :home/room)) nil
               :else (let [inputs (into []
                                        (mapcat #(d/datoms town :aevt %))
                                        room-geometry-inputs)
                           geometry (if (= inputs (:inputs cached))
                                      (:geometry cached)
                                      (town-geometry town))]
                       (reset! room-geometry-cache {:town town,
                                                    :inputs inputs,
                                                    :geometry geometry})
                       geometry)))))
  ([town home-id]
   (some-> (room-layout town home-id)
           buildings/geometry)))

(defn with-movement-room-geometry
  "Snapshots in f must share the initial rooms and landmarks until invalidated."
  [town f]
  (let [geometry (room-geometry town)]
    (binding [*movement-room-geometry* (volatile! geometry)] (f))))

(defn invalidate-movement-room-geometry!
  []
  (when *movement-room-geometry*
    ;; Keep speculative layouts from replacing the base geometry after
    ;; rollback.
    (vreset! *movement-room-geometry* nil)))

(defn expansion-site
  [town home-id]
  (buildings/expansion town (room-geometry town home-id) (room-geometry town)))

(def estate-kinds
  [:building :extension :bed :table :chair :chest :wardrobe :loom])

(defn- warehouse-site? [town id] (and id (= id (warehouse/room town))))

(defn- allowed-furniture?
  [town id kind]
  (or (warehouse/storage? kind) (not (warehouse-site? town id))))

(defn designate-warehouse
  [town id]
  (let [estate (d/entity town [:household/id estate-id])
        home (:household/home estate)
        rooms (buildings/rooms (room-layout town home))
        current (warehouse/room town)
        grouped (group-by #(or (:fixture/room %) home) (fixtures town home))
        promised (set (for [{:keys [e]} (d/datoms town :aevt :advance/due)]
                        (:chest (:advance/order (d/entity town e)))))]
    (when-not (and id (some #(= id (:id %)) rooms))
      (throw (ex-info "Choose a completed room on the estate." {})))
    (when (or (:household/order estate) (:household/bed-order estate))
      (throw (ex-info "Finish or cancel the estate order first." {})))
    (doseq [room (remove nil? [current id])
            store (grouped room)]
      (when-not (and (warehouse/storage? (:place/kind store))
                     (= (if (= current room) warehouse/owner estate-id)
                        (:place/owner store))
                     (not-any? pos? (vals (:chest/inventory store)))
                     (zero? (:chest/reserved-grams store 0))
                     (not (promised (:place/id store))))
        (throw
          (ex-info
            "Both rooms must be empty or contain only empty, unreserved storage."
            {}))))
    (warehouse/retry-pending
      (d/db-with town
                 (concat [{:town/id :town, :town/warehouse-room id}]
                         (for [store (grouped current)
                               :when (not= current id)]
                           {:db/id (:db/id store), :place/owner estate-id})
                         (for [store (grouped id)]
                           {:db/id (:db/id store),
                            :place/owner warehouse/owner,
                            :fixture/room id}))))))

(defn estate-sites
  [town kind]
  (let [home (:household/home (d/entity town [:household/id estate-id]))
        layout (room-geometry town home)]
    (cond (or (nil? layout) (not (some #{kind} estate-kinds))) []
          (#{:extension :building} kind)
            (vec
              (for [shell
                      (buildings/expansions town layout (room-geometry town))
                    :when (= (= :extension kind) (boolean (:parent shell)))]
                {:kind kind, :shell shell, :position (room/outer-door shell)}))
          :else (vec (for [r (buildings/rooms layout)
                           :when (allowed-furniture? town (:id r) kind)
                           :let [site (room/object-site r kind)]
                           :when site]
                       {:kind kind, :room (:id r), :position site})))))

(defn estate-site-valid?
  [town {:keys [kind], :as project}]
  (let [site (select-keys project [:kind :shell :room :position])]
    (boolean (some #{site} (estate-sites town kind)))))

(defn room-at [town point] (buildings/containing (room-geometry town) point))

(defn workshop-position
  [room {:keys [id position]}]
  (if-let [home (some #(when (= id (:id %)) %) (buildings/rooms room))]
    (room/work-position home position)
    position))

(defn home-point
  [town citizen]
  (when-let [home (get (:citizen/discovered-places citizen)
                       (:citizen/home citizen))]
    (let [world (room-geometry town)
          point (workshop-position world home)]
      (when (and point
                 (navigation/route world (:citizen/position citizen) point))
        point))))

(defn migrate-furniture-grid
  [town citizens]
  (let [entity (d/entity town [:town/id :town])]
    (if (and (:town/room-home entity) (not (:town/furniture-grid? entity)))
      (let [{:keys [bounds], :as room} (some-> (room-layout town)
                                               buildings/geometry)]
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

(defn- known-public-fixtures
  [town citizen kinds]
  (for [[id {:keys [kind position]}] (:citizen/discovered-places citizen)
        :when (kinds kind)
        :let [fixture (d/entity town [:place/id id])]
        :when (and (= kind (:place/kind fixture))
                   (= position (:place/position fixture))
                   (:fixture/home fixture)
                   (not= (:citizen/home citizen) (:fixture/home fixture))
                   (nil? (:place/owner fixture)))]
    fixture))

(def storage? warehouse/storage?)

(defn stores
  [town citizen]
  (filter #(and (storage? (:place/kind %))
                (usable? citizen {:owner (:place/owner %)}))
    (fixtures town (:citizen/home citizen))))

(defn storage-total
  [town citizen attr]
  (reduce #(merge-with + %1 (attr %2)) {} (stores town citizen)))

(defn members
  [town household-id]
  (->> (d/datoms town :aevt :citizen/household)
       (keep #(when (= household-id (:v %)) (d/entity town (:e %))))))

(defn member-count
  [town citizen]
  (let [owner (:citizen/household citizen)]
    (reduce (fn [n datom] (if (= owner (:v datom)) (inc n) n))
      0
      (d/datoms town :aevt :citizen/household))))

(defn purse
  [town citizen]
  (when-let [id (:citizen/household citizen)]
    (d/entity town [:household/id id])))

(defn managed? [town citizen] (boolean (:household/home (purse town citizen))))

(defn- home-at?
  [town citizen position]
  (when-let [id (:citizen/home citizen)]
    (let [home (d/entity town [:place/id id])]
      (and position
           (:home/room home)
           (or (room/interior? (:bounds (:home/room home)) position)
               (some #(room/interior? (:bounds %) position)
                     (:home/additions home)))))))

(defn at-home?
  [town citizen]
  (boolean (home-at? town citizen (:citizen/position citizen))))

(def ^:private purse-fields
  [:db/id :household/id :household/home :household/profession :household/coins
   :household/jug? :household/jug-away? :household/water-ml :household/bowls
   :household/items :household/production-water :household/candles
   :household/lit-until-ms :household/needs :household/needs-bed?
   :household/bed-shortage-nights :household/bed-shortage-reset-count
   :household/shortage-counts :household/order :household/bed-order
   :household/economy])

(defn- store-record
  [fixture]
  (select-keys fixture
               [:db/id :place/id :place/kind :place/owner :place/position
                :fixture/home :fixture/room :chest/inventory :chest/costs
                :chest/reserved-grams]))

(defn- socage
  [town citizen]
  (get-in (d/entity town [:town/id :town])
          [:town/tax-carry (:citizen/household citizen) :socage]
          {}))

(defn home-memory
  [town citizen]
  (let [known (select-keys (purse town citizen) purse-fields)]
    {:purse (cond-> known
              (:household/items known)
                (update :household/items
                        #(into {}
                               (filter (fn [[_ item]]
                                         (equipment/assigned? citizen item)))
                               %))),
     :socage (socage town citizen),
     :stores (mapv store-record (stores town citizen))}))

(defn leaving-home
  "Take a last look before crossing the doorway."
  [town citizen from to]
  (when (and (home-at? town citizen from) (not (home-at? town citizen to)))
    {:citizen/home-memory (home-memory town citizen)}))

(defn- remembered
  [citizen]
  (let [memory (:citizen/home-memory citizen)]
    (when (= (:citizen/household citizen)
             (get-in memory [:purse :household/id]))
      memory)))

(defn- household-identity
  [actual]
  (select-keys actual
               [:db/id :household/id :household/home :household/profession]))

(defn known-purse
  [town citizen]
  (let [actual (purse town citizen)]
    (if (and (:household/home actual) (not (at-home? town citizen)))
      (or (:purse (remembered citizen)) (household-identity actual))
      actual)))

(defn known-pen
  [town citizen]
  (let [pen (flock/pen-for town (:citizen/household citizen))
        memory (:citizen/known-pen citizen {})
        position (:citizen/position citizen)
        pen-position (:place/position pen)]
    (if (or (at-home? town citizen)
            (and position pen-position (= position pen-position)))
      pen
      (or (get memory (:place/id pen))
          (select-keys pen
                       [:db/id :place/id :place/kind :place/owner
                        :place/position :pasture/bounds])))))

(defn known-balance
  [town citizen]
  (:household/coins (known-purse town citizen) 0))

(defn known-stores
  [town citizen]
  (if (and (managed? town citizen) (not (at-home? town citizen)))
    (:stores (remembered citizen) [])
    (stores town citizen)))

(defn known-storage-total
  [town citizen attr]
  (reduce #(merge-with + %1 (attr %2)) {} (known-stores town citizen)))

(defn known-equipment
  [town citizen good]
  (if (equipment/shared-goods good)
    (equipment/active-at (known-purse town citizen) citizen good)
    (equipment/active town citizen good)))

(defn production-water-capacity
  [town citizen delivery?]
  (let [barrel?
          (some (fn [{:keys [e v]}]
                  (when (= :water-barrel v)
                    (let [place (d/entity town e)]
                      (and (= (:citizen/household citizen) (:place/owner place))
                           (or delivery?
                               (contains? (:citizen/discovered-places citizen)
                                          (:place/id place)))))))
                (d/datoms town :aevt :place/kind))
        jar ((if delivery? equipment/active known-equipment)
              town
              citizen
              :storage-jar)]
    (+ (if barrel? 12000 3000) (if jar 3000 0))))

(defn- revise-memory
  [town citizen revise]
  (let [current (d/entity town (:db/id citizen))]
    (if (managed? town current)
      (let [old (remembered current)
            base (or old
                     {:purse (household-identity (purse town current)),
                      :stores []})
            updated (revise base)]
        (if (= old updated)
          town
          (d/db-with town
                     [[:db/add (:db/id current) :citizen/home-memory
                       updated]])))
      town)))

(defn known-socage
  [town citizen]
  (if (and (managed? town citizen) (not (at-home? town citizen)))
    (:socage (remembered citizen) {})
    (socage town citizen)))

(defn observe-socage
  [town citizen good]
  (if (and (:db/id citizen) (not (at-home? town citizen)))
    (revise-memory
      town
      citizen
      #(assoc-in % [:socage good] (get (socage town citizen) good 0)))
    town))

(defn observe-work-supplies
  "A worker discovers stale estimates when trying to use a shared input."
  [town citizen {:keys [water-ml requires]}]
  (let [shared (equipment/shared-goods requires)]
    (if (and (or water-ml shared) (not (at-home? town citizen)))
      (let [actual (purse town citizen)]
        (revise-memory
          town
          citizen
          (fn [memory]
            (cond-> memory
              water-ml (assoc-in [:purse :household/production-water]
                         (:household/production-water actual 0))
              shared (update-in [:purse :household/items]
                                (fn [known]
                                  (let [matches? #(= shared (:good (val %)))]
                                    (into (into {} (remove matches?) known)
                                          (filter matches?)
                                          (:household/items actual)))))))))
      town)))

(defn record-payment
  "Away from home only the signed amount of this transaction is known."
  [town citizen amount]
  (if (or (zero? amount) (at-home? town citizen))
    town
    (revise-memory town
                   citizen
                   #(update-in % [:purse :household/coins] (fnil + 0) amount))))

(defn- withdraw-from-store
  [store place-id good quantity reserve?]
  (if (= place-id (:place/id store))
    (let [inventory (:chest/inventory store)
          n (min quantity (get inventory good 0))
          [stock costs]
            (goods/remove-stock inventory (:chest/costs store {}) good n)]
      (cond-> (assoc store
                :chest/inventory stock
                :chest/costs costs)
        reserve? (update :chest/reserved-grams
                         (fnil + 0)
                         (* quantity (goods/grams good)))))
    store))

(defn record-withdrawal
  [town citizen place-id good quantity reserve?]
  (if (at-home? town citizen)
    town
    (revise-memory
      town
      citizen
      (fn [memory]
        (update
          memory
          :stores
          #(mapv (fn [store]
                   (withdraw-from-store store place-id good quantity reserve?))
             %))))))

(defn observe-payment
  [town citizen]
  (revise-memory town
                 citizen
                 #(assoc-in %
                    [:purse :household/coins]
                    (:household/coins (purse town citizen) 0))))

(defn unavailable-stock
  "A failed sale rules out the offered good until the next stock check."
  [town citizen place-id good]
  (let [store (some #(when (= place-id (:place/id %)) %)
                    (known-stores town citizen))]
    (record-withdrawal town
                       citizen
                       place-id
                       good
                       (get (:chest/inventory store) good 0)
                       false)))

(defn ware-needs
  [town citizen]
  (let [purse (known-purse town citizen)]
    (when (:household/home purse)
      (cond-> []
        (and (some #(knowledge/known? citizen %)
                   [:porridge :pottage :vegetable-soup :meat-stew])
             (not (known-equipment town citizen :cooking-pot)))
          (conj :cooking-pot)
        (and (or (knowledge/known? citizen :iron)
                 (knowledge/known? citizen :small-smelt))
             (not (known-equipment town citizen :crucible)))
          (conj :crucible)
        (and (knowledge/known? citizen :net-fishing)
             (not (known-equipment town citizen :net)))
          (conj :net)
        (and (:household/production-water purse)
             (not (known-equipment town citizen :storage-jar)))
          (conj :storage-jar)
        (not (:household/jug? purse)) (conj :water-jug)
        (< (:household/bowls purse 0) (member-count town citizen)) (conj
                                                                     :bowl)))))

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
  [town furnished]
  (let [obstacle (peek (:obstacles furnished))]
    (some
      (fn [{:keys [e v]}]
        (let [citizen (d/entity town e)
              {:keys [from route]} (:citizen/action citizen)]
          (when
            (or (and (room/interior? (:bounds furnished) v)
                     (not (room/route furnished v (room/inner-door furnished))))
                (and route
                     (some (fn [[a b]] (room/crosses-interior? obstacle a b))
                           (partition 2 1 (cons from route)))))
            (:citizen/id citizen))))
      (d/datoms town :aevt :citizen/position))))

(defn needs
  [purse]
  (cond->> (sort (:household/needs purse))
    (:household/needs-bed? purse) (cons :bed)))

(defn shortage-days
  [purse kind]
  (if (= kind :bed)
    (- (count (:household/bed-shortage-nights purse))
       (:household/bed-shortage-reset-count purse 0))
    (get (:household/shortage-counts purse) kind 0)))

(defn record-shortage
  [town household-id kind day]
  (let [purse (d/entity town [:household/id household-id])
        evidence (:household/shortages purse {})
        last-day (get evidence kind)
        needed (:household/needs purse #{})]
    (if (or (not kind) (not purse) (= last-day day))
      town
      (d/db-with town
                 [(cond-> {:db/id (:db/id purse),
                           :household/shortages (assoc evidence kind day),
                           :household/shortage-counts
                             (update (:household/shortage-counts purse {})
                                     kind
                                     (fnil inc 0))}
                    (and last-day (<= 1 (- day last-day) 2))
                      (assoc :household/needs (conj needed kind)))]))))

(def outdoor? (into #{:sawbench :well :kiln} industry/stations))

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
                     (land/buildable? town
                                      (:household/id purse)
                                      [(- a 1) (- b 1) (+ a 1) (+ b 1)])
                     (not-any? #(room/interior? (room/outset (:bounds %)) site)
                               (buildings/rooms geometry))
                     (not-any? #(< (navigation/distance (:v %) site) 1.0)
                               (d/datoms town :aevt :place/position)))]
      site)))

(defn- purpose
  [kind]
  (case kind
    :bed :sleep
    (:chest :wardrobe) :storage
    (:chair :table) :common
    :work))

(defn- preference
  [kind room]
  (let [uses (set (map (comp purpose :kind) (:fixtures room)))]
    (cond (= uses #{(purpose kind)}) 0
          (empty? uses) 1
          (uses (purpose kind)) 2
          :else 3)))

(defn object-site
  [town purse kind]
  (if (outdoor? kind)
    (first (outdoor-sites town purse))
    (let [layout (room-geometry town (:household/home purse))]
      (when layout
        (some #(room/object-site % kind)
              (sort-by (partial preference kind)
                       (remove #(warehouse-site? town (:id %))
                         (buildings/rooms layout))))))))

(defn site-valid?
  [town purse kind position]
  (if (outdoor? kind)
    (some #{position} (outdoor-sites town purse))
    (let [layout (room-geometry town (:household/home purse))]
      (and layout
           (when-let [r (buildings/containing layout position)]
             (and (allowed-furniture? town (:id r) kind)
                  (room/fits-object? r kind position)))))))

(defn add-object
  [town household-id object-id kind position]
  (let [purse (d/entity town [:household/id household-id])
        room-id (when-not (outdoor? kind) (:id (room-at town position)))
        warehouse? (warehouse-site? town room-id)
        fixture (cond-> {:place/id object-id,
                         :place/kind kind,
                         :place/position position,
                         :place/owner
                           (if warehouse? warehouse/owner household-id)}
                  (not (outdoor? kind)) (assoc :fixture/home
                                          (:household/home purse) :fixture/room
                                          room-id)
                  (#{:chest :wardrobe} kind) (assoc :chest/inventory
                                               {} :chest/costs
                                               {})
                  (= :well kind) (assoc :well/has-water? true))]
    (if-let [existing (d/entity town [:place/id object-id])]
      (if (every? #(= (get existing %) (get fixture %))
                  [:place/kind :place/position :place/owner :fixture/home])
        town
        (throw (ex-info "The object ID is already in use" {:id object-id})))
      (do
        (when-not (site-valid? town purse kind position)
          (throw (ex-info "The object needs a usable site"
                          {:household household-id, :position position})))
        (when-not (outdoor? kind)
          (when-let [blocked (installation-blocker town
                                                   (room/with-object
                                                     (room-at town position)
                                                     kind
                                                     position))]
            (throw (ex-info "The object would block a citizen in the room"
                            {:citizen blocked, :position position}))))
        (if warehouse?
          (warehouse/retry-pending (d/db-with town [fixture]))
          (d/db-with
            town
            (if (= kind :bed)
              [fixture
               [:db/add (:db/id purse) :household/bed-shortage-reset-count
                (count (:household/bed-shortage-nights purse))]
               [:db/retract (:db/id purse) :household/needs-bed?]]
              (into [fixture
                     {:db/id (:db/id purse),
                      :household/needs (disj (:household/needs purse #{}) kind),
                      :household/shortage-counts
                        (dissoc (:household/shortage-counts purse {}) kind),
                      :household/shortages
                        (dissoc (:household/shortages purse {}) kind)}]
                    (when (or (= kind :loom) (outdoor? kind))
                      (concat (when (or (industry/stations kind)
                                        (#{:loom :sawbench} kind))
                                [[:db/retract (:db/id purse)
                                  :household/workdays]])
                              (for [resident (members town household-id)
                                    :let [here (:citizen/position resident)]
                                    :when (and here
                                               (navigation/visible?
                                                 (room-geometry town)
                                                 here
                                                 position
                                                 (:fixture/home fixture)))]
                                {:db/id (:db/id resident),
                                 :citizen/discovered-places
                                   (assoc (:citizen/discovered-places resident)
                                     object-id (cond-> {:id object-id,
                                                        :kind kind,
                                                        :position position}
                                                 (:fixture/home fixture)
                                                   (assoc :home
                                                     (:fixture/home
                                                       fixture))))})))))))))))

(defn add-bed
  [town household-id bed-id position]
  (add-object town household-id bed-id :bed position))

(defn inspect
  [town citizen]
  (when-let [home (:household/home (purse town citizen))]
    (let [purse (purse town citizen)
          id (:household/id purse)
          time (:town/time-ms (d/entity town [:town/id :town]) 0)
          pen (flock/pen-for town id)
          lots (reduce (fn [result store]
                         (reduce-kv
                           (fn [lots good batch-lots]
                             (update lots good (fnil into []) batch-lots))
                           result
                           (or (get (meta (:chest/inventory store)) :lots) {})))
                 {}
                 (stores town citizen))
          processing (for [{:keys [e v]} (d/datoms town :aevt :place/batch)
                           :when (= id (:place/owner (d/entity town e)))]
                       (select-keys v [:good :ready-ms]))]
      (cond-> {:id id,
               :home home,
               :members (mapv :citizen/id (members town id)),
               :coins (:household/coins purse),
               :needs-bed? (:household/needs-bed? purse false),
               :needs (vec (needs purse)),
               :order (:household/order purse),
               :inventory (storage-total town citizen :chest/inventory),
               :costs (storage-total town citizen :chest/costs)}
        (:household/jug? purse) (assoc :water-ml (:household/water-ml purse 0))
        (seq processing) (assoc :processing (vec processing))
        (:flock/state pen) (assoc :flock
                             (assoc (:flock/state (flock/project pen time))
                               :capacity (flock/capacity pen)))
        (:household/candles purse) (assoc :candles (:household/candles purse))
        (> (:household/lit-until-ms purse 0) time)
          (assoc :lit-until-ms (:household/lit-until-ms purse))
        (:household/items purse) (assoc :items
                                   (vec (vals (:household/items purse))))
        (seq lots) (assoc :lots lots)
        (:household/production-water purse)
          (assoc :production-water (:household/production-water purse))
        (:household/bowls purse) (assoc :bowls (:household/bowls purse))
        (:household/bed-order purse) (assoc :bed-order
                                       (:household/bed-order purse))
        (:household/needs-bed? purse) (assoc :bed-site
                                        (object-site town purse :bed))))))

(defn- occupied?
  [town fixture time]
  (some (fn [datom]
          (let [citizen (d/entity town (:e datom))]
            (and (= (:place/id fixture) (:fixture (:v datom)))
                 (> (:citizen/wake-ms citizen 0) time))))
        (d/datoms town :aevt :citizen/sleep-outcome)))

(defn- access-points
  [layout fixture]
  (when-let [r (buildings/containing layout (:place/position fixture))]
    (room/access-points r (furniture fixture))))

(defn workstation-position
  [town citizen fixture]
  (when (and fixture (usable? citizen {:owner (:place/owner fixture)}))
    (let [world (room-geometry town)
          from (:citizen/position citizen)
          choices (if (:fixture/home fixture)
                    (access-points world fixture)
                    [(:place/position fixture)])]
      (second (first
                (sort (for [point choices
                            :let [distance
                                    (navigation/path-distance world from point)]
                            :when (< distance ##Inf)]
                        [distance point])))))))

(defn collection-position
  [town buyer fixture]
  (when fixture
    (workstation-position town buyer (dissoc (into {} fixture) :place/owner))))

(defn- beds
  [town citizen]
  (concat (usable-fixtures town citizen :bed)
          (known-public-fixtures town citizen #{:bed})))

(defn- seen-occupied?
  [town citizen bed time]
  (if (navigation/visible? (room-geometry town)
                           (:citizen/position citizen)
                           (:place/position bed)
                           true)
    (occupied? town bed time)
    (contains? (:citizen/occupied-beds citizen) (:place/id bed))))

(defn occupied-beds
  [town citizen time]
  (into #{}
        (comp (filter #(seen-occupied? town citizen % time)) (map :place/id))
        (beds town citizen)))

(defn sleep-target
  [town citizen time home]
  (or (some (fn [bed]
              (when-not (seen-occupied? town citizen bed time)
                (when-let [position (workstation-position town citizen bed)]
                  {:position position,
                   :outcome {:surface :bed, :fixture (:place/id bed)}})))
            (beds town citizen))
      (if (:home/room (d/entity town [:place/id (:id home)]))
        (let [room (room-geometry town (:citizen/home citizen))
              world (room-geometry town)
              from (:citizen/position citizen)
              preferred (room/work-position room (:position home))
              floor (or (when (and preferred
                                   (navigation/route world from preferred))
                          preferred)
                        from)]
          {:position floor, :outcome {:surface :floor, :reason :no-free-bed}})
        home)))

(defn- pack-kcal [citizen] (food/carried-kcal (:citizen/inventory citizen)))

(defn- breakfast-kcal [members] (* food/meal-kcal (count members)))

(defn breakfast-target
  [town citizen members]
  (let [home (:household/home (purse town citizen))
        layout (room-geometry town home)
        world (room-geometry town)
        n (count members)
        shortage (- (breakfast-kcal members)
                    (transduce (map #(food/prepared-kcal (:citizen/inventory
                                                           %)))
                               +
                               members))]
    (when (and home
               (= home (:home layout))
               (every? #(and (= home (:citizen/home %))
                             (when-let [r (buildings/containing
                                            layout
                                            (:citizen/position %))]
                               (room/walkable? r (:citizen/position %))))
                       members))
      (letfn
        [(target [spots]
           (let [walks (mapv (fn [{from :citizen/position}
                                  {:keys [position], :as spot}]
                               (assoc spot
                                 :from from
                                 :route (navigation/route world from position)))
                         members
                         spots)]
             (when (and (= n (count walks)) (every? :route walks))
               {:walks walks})))
         (together [point] (when point (target (repeat n {:position point}))))]
        (if (pos? shortage)
          (let [sources (for [fixture (stores town citizen)
                              :let [kcal (food/prepared-kcal (:chest/inventory
                                                               fixture))]
                              :when (pos? kcal)
                              :let [meeting (some together
                                                  (access-points layout
                                                                 fixture))]
                              :when meeting]
                          (assoc meeting
                            :chest (:place/id fixture)
                            :withdraw kcal))]
            (when (>= (transduce (map :withdraw) + sources) shortage)
              (update (first sources) :withdraw min shortage)))
          (let [reachable? (fn [point]
                             (every? #(navigation/route world
                                                        (:citizen/position %)
                                                        point)
                                     members))
                options (mapcat #(room/dining-options %
                                                      (:citizen/household
                                                        citizen)
                                                      reachable?)
                          (buildings/rooms layout))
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

(defn- serve-portion
  [stocks citizen]
  (loop [stocks stocks
         needed food/meal-kcal
         served []
         citizen citizen]
    (if-not (pos? needed)
      [stocks needed served]
      (let [options (for [i (range (count stocks))
                          lot (food/meal-lots (first (stocks i)))]
                      {:i i, :lot lot, :score (food/satisfaction citizen lot)})
            {:keys [i lot]} (first (sort-by (fn [{:keys [lot score]}]
                                              [(- score) (:prepared-ms lot 0)])
                                            options))]
        (if-not lot
          [stocks needed served]
          (let [quantity (min needed (:kcal lot))
                [inventory costs _ taken] (goods/remove-stock (first (stocks i))
                                                              (second (stocks
                                                                        i))
                                                              (:good lot)
                                                              quantity
                                                              [lot])]
            (let [portions (if (seq taken) taken [(lots/scale lot quantity)])]
              (recur (assoc stocks i [inventory costs])
                     (- needed quantity)
                     (into served portions)
                     (update
                       (into {} citizen)
                       :citizen/meal-history
                       #(reduce food/record-meal (or % []) portions))))))))))

(defn breakfast-food
  [members]
  (let [packs (mapv (juxt :citizen/inventory :citizen/costs) members)]
    (when (and (every? #(= (:citizen/position %)
                           (:position (:citizen/action %)))
                       members)
               (>= (transduce (map #(food/prepared-kcal (:citizen/inventory %)))
                              +
                              members)
                   (breakfast-kcal members)))
      (let [[stocks served served-lots]
              (reduce (fn [[stocks served served-lots] citizen]
                        (let [[stocks remaining lots] (serve-portion stocks
                                                                     citizen)]
                          [stocks (conj served (- food/meal-kcal remaining))
                           (conj served-lots lots)]))
                [packs [] []]
                members)]
        {:served served,
         :served-lots served-lots,
         :changes (mapv (fn [citizen [inventory costs]]
                          (cond-> {:db/id (:db/id citizen),
                                   :citizen/inventory (or inventory {})}
                            costs (assoc :citizen/costs costs)))
                    members
                    stocks)}))))

(defn stock
  [town citizen]
  (merge-with +
              (:citizen/inventory citizen {})
              (known-storage-total town citizen :chest/inventory)))

(defn stock-costs
  [town citizen]
  (merge-with +
              (:citizen/costs citizen {})
              (known-storage-total town citizen :chest/costs)))

(defn pending-collection
  [citizen requested-good]
  (let [{:keys [kind good quantity]} (:citizen/action citizen)]
    (if (and (= :collect kind) (= requested-good good)) quantity 0)))

(defn- with-collection
  [inventory citizen]
  (let [{:keys [kind good quantity]} (:citizen/action citizen)]
    (cond-> inventory (= :collect kind) (update good (fnil + 0) quantity))))

(defn planning-stock
  [town citizen]
  (with-collection (stock town citizen) citizen))

(def storage-space warehouse/storage-space)

(defn- stock-action
  [town citizen store]
  (when-let [position (workstation-position town citizen store)]
    {:kind :household-stock,
     :activity :stocking-home,
     :position position,
     :chest (:place/id store)}))

(defn fetch
  [town citizen good quantity]
  (when (and (pos? quantity) (pos? (goods/pack-space citizen good)))
    (some (fn [store]
            (when (pos? (get (:chest/inventory store) good 0))
              (when-let [action (stock-action town citizen store)]
                (assoc action
                  :fetch good
                  :quantity quantity))))
          (known-stores town citizen))))

(defn delivery
  [town citizen good quantity]
  (some (fn [store]
          (when (and (= (:citizen/home citizen) (:fixture/home store))
                     (pos? (storage-space store good)))
            (when-let [action (stock-action town citizen store)]
              (assoc action
                :deliver good
                :quantity quantity))))
        (known-stores town citizen)))

(defn- pending-good
  [citizen]
  (let [good (:citizen/deposit citizen)]
    (when (and good
               (pos? (get (:citizen/inventory citizen) good 0))
               (zero? (food/kcal-per-unit good)))
      good)))

(defn- spare-food
  [citizen extra retained]
  (when (>= extra 1)
    (filter #(and (> (get (:citizen/inventory citizen) % 0) (get retained % 0))
                  (<= (food/kcal-per-unit %) extra))
      food/edible)))

(defn- can-deposit-food?
  [citizen chest extra retained]
  (some #(if-let [physical (seq (goods/meal-lots (:citizen/inventory citizen)
                                                 %))]
           (pos? (lots/fitting physical (warehouse/free-grams chest)))
           (pos? (storage-space chest %)))
        (spare-food citizen extra retained)))

(defn- transfer-plan
  [citizen chest]
  (let [good (pending-good citizen)
        home? (= (:fixture/home chest) (:citizen/home citizen))
        extra (- (pack-kcal citizen) food/meal-kcal)
        ready (food/prepared-kcal (:citizen/inventory citizen))]
    (cond (and home? good (pos? (storage-space chest good))) [:store good]
          (and home? (can-deposit-food? citizen chest extra {})) [:deposit
                                                                  extra]
          (and (< ready food/meal-kcal)
               (some #(pos? (lots/fitting
                              (goods/meal-lots (:chest/inventory chest) %)
                              (goods/free-grams citizen)))
                     food/prepared))
            [:withdraw (- food/meal-kcal ready)])))

(defn- short-of-meals?
  [town citizen]
  (let [others (dec (member-count town citizen))]
    (and (pos? others)
         (< (food/prepared-kcal
              (known-storage-total town citizen :chest/inventory))
            (* others food/meal-kcal)))))

(defn- home-transfer
  [town citizen food?]
  (some (fn [store]
          (when-let [[direction good] (transfer-plan citizen store)]
            (when (or food? (= direction :store))
              (when-let [action (stock-action town citizen store)]
                (cond-> action (= direction :store) (assoc :store good))))))
        (known-stores town citizen)))

(defn- spare-kcal
  [citizen retained]
  (reduce-kv (fn [extra good n]
               (- extra
                  (* (food/kcal-per-unit good)
                     (min n (get (:citizen/inventory citizen) good 0)))))
             (- (pack-kcal citizen) food/meal-kcal)
             retained))

(defn- spare-food? [citizen] (>= (- (pack-kcal citizen) food/meal-kcal) 1))

(defn- storable-surplus
  [citizen retained]
  (sort-by #(vector (not= (:citizen/deposit citizen) %) %)
           (for [[good n] (:citizen/inventory citizen)
                 :when (and (> n (get retained good 0))
                            (not= good :sheep)
                            (zero? (food/kcal-per-unit good)))]
             good)))

(defn stow
  [town citizen retained]
  (when (managed? town citizen)
    (some (fn [good]
            (some (fn [store]
                    (when (and (= (:fixture/home store) (:citizen/home citizen))
                               (pos? (storage-space store good)))
                      (some-> (stock-action town citizen store)
                              (assoc :store
                                good :keep
                                retained))))
                  (known-stores town citizen)))
          (storable-surplus citizen retained))))

(defn unload
  ([town citizen] (unload town citizen {}))
  ([town citizen retained]
   (or (stow town citizen retained)
       (when (and (managed? town citizen) (spare-food? citizen))
         (let [extra (spare-kcal citizen retained)]
           (some (fn [store]
                   (when (and (= (:fixture/home store) (:citizen/home citizen))
                              (can-deposit-food? citizen store extra retained))
                     (some-> (stock-action town citizen store)
                             (assoc :keep (or retained {})))))
                 (known-stores town citizen)))))))

(defn missing-storage?
  ([town citizen] (missing-storage? town citizen {}))
  ([town citizen retained]
   (and (managed? town citizen)
        (or (seq (storable-surplus citizen retained))
            (seq (spare-food citizen (spare-kcal citizen retained) retained)))
        (not (unload town citizen retained)))))

(defn unload-food
  [town citizen]
  (when (and (spare-food? citizen) (managed? town citizen))
    (home-transfer town citizen true)))

(defn stock-target
  ([town citizen] (stock-target town citizen false))
  ([town citizen hungry?]
   (let [short? (< (food/prepared-kcal (:citizen/inventory citizen))
                   food/meal-kcal)
         food? (or (and short?
                        (or hungry? (at-home? town citizen))
                        (pos? (food/prepared-kcal (known-storage-total
                                                    town
                                                    citizen
                                                    :chest/inventory))))
                   (and (spare-food? citizen)
                        (<= (:citizen/preparing-until citizen 0)
                            (:town/time-ms (d/entity town [:town/id :town]) 0))
                        (or (at-home? town citizen)
                            (short-of-meals? town citizen))))]
     (when-not (< (:town/time-ms (d/entity town [:town/id :town]) 0)
                  (:citizen/preparing-until citizen 0))
       (or (when (or food? (pending-good citizen))
             (home-transfer town citizen food?))
           (when short?
             (let [here (:home (room-at town (:citizen/position citizen)))]
               (some (fn [store]
                       (when (and (or hungry? (= (:fixture/home store) here))
                                  (transfer-plan citizen store))
                         (stock-action town citizen store)))
                     (known-public-fixtures town citizen storage?)))))))))

(defn- move-food
  ([source target direction kcal-needed space]
   (move-food source target direction kcal-needed space {} food/edible))
  ([source target direction kcal-needed space keep]
   (move-food source target direction kcal-needed space keep food/edible))
  ([source target direction kcal-needed space keep candidates]
   (let [take? (= direction :withdraw)
         batches (filter #(some #{(:good %)} candidates)
                   (food/meal-lots (first source)))
         ready (sort-by (if take? #(/ (:grams %) (:kcal %)) :prepared-ms)
                        batches)
         raw (when-not take?
               (for [good food/staples
                     :when (some #{good} candidates)]
                 {:good good, :grams 1, :raw? true}))]
     (reduce (fn [[source target remaining room]
                  {:keys [good kcal grams raw?], :as lot}]
               (let [energy (food/kcal-per-unit good)
                     limit (if raw?
                             (min (quot remaining energy) (quot room grams))
                             (min remaining (lots/fitting [lot] room)))
                     n (min limit
                            (- (get (first source) good 0)
                               (if take? 0 (get keep good 0))))]
                 (if (pos? n)
                   (let [[stock costs cost taken] (goods/remove-stock
                                                    (first source)
                                                    (second source)
                                                    good
                                                    n
                                                    (when-not raw? [lot]))
                         weight
                           (if raw? (* n grams) (reduce + (map :grams taken)))]
                     [[stock costs]
                      (goods/add-stock (first target)
                                       (second target)
                                       good
                                       n
                                       cost
                                       taken) (- remaining (* n energy))
                      (- room weight)])
                   [source target remaining room])))
       [source target kcal-needed space]
       (concat raw ready)))))

(defn unloading-plan
  [town citizen]
  (let [goods (storable-surplus citizen {})]
    (reduce (fn [[pack stops :as plan] store]
              (if-let [action (when (= (:fixture/home store)
                                       (:citizen/home citizen))
                                (stock-action town citizen store))]
                (let [[stock space] (reduce (fn [[stock space] good]
                                              (let [grams (goods/grams good)
                                                    n (min (get stock good 0)
                                                           (quot space grams))]
                                                [(update stock good - n)
                                                 (- space (* grams n))]))
                                      [pack (storage-space store :roots)]
                                      goods)
                      remaining (ffirst (move-food [stock {}]
                                                   [{} {}]
                                                   :deposit
                                                   (- (food/carried-kcal stock)
                                                      food/meal-kcal)
                                                   space))]
                  (if (= pack remaining)
                    plan
                    [remaining (conj stops (:position action))]))
                plan))
      [(:citizen/inventory citizen {}) []]
      (when (managed? town citizen) (known-stores town citizen)))))

(defn pack-after-unloading [town citizen] (first (unloading-plan town citizen)))

(defn food-space-after-unloading
  [town citizen]
  (goods/fits (pack-after-unloading town citizen) :pack :roots))

(defn collect-breakfast
  [town citizen {:keys [chest withdraw]}]
  (let [fixture (d/entity town [:place/id chest])
        position (:citizen/position citizen)]
    (when (and (pos? (goods/pack-space citizen :roots))
               (= (:fixture/home fixture) (:citizen/home citizen))
               (storage? (:place/kind fixture))
               (usable? citizen {:owner (:place/owner fixture)})
               (some #{position} (access-points (room-geometry town) fixture))
               (>= (food/prepared-kcal (:chest/inventory fixture)) withdraw))
      (let [[[store basis] [pack costs]]
              (move-food [(:chest/inventory fixture) (:chest/costs fixture {})]
                         [(:citizen/inventory citizen {})
                          (:citizen/costs citizen {})]
                         :withdraw
                         withdraw
                         (goods/pack-space citizen :roots)
                         {}
                         food/prepared)]
        (d/db-with
          town
          [{:db/id (:db/id fixture), :chest/inventory store, :chest/costs basis}
           {:db/id (:db/id citizen),
            :citizen/inventory pack,
            :citizen/costs costs}])))))

(defn clear-deposit
  [tx citizen]
  (cond-> (conj tx [:db/retract (:db/id citizen) :citizen/deposit])
    (seq (:citizen/byproducts citizen))
      (conj {:db/id (:db/id citizen),
             :citizen/deposit (first (:citizen/byproducts citizen)),
             :citizen/byproducts (vec (rest (:citizen/byproducts citizen)))})))

(defn transfer
  [town citizen {:keys [chest position fetch deliver quantity store keep]}]
  (let [fixture (d/entity town [:place/id chest])
        clear [:db/retract (:db/id citizen) :citizen/action]
        [direction amount]
          (when (and (storage? (:place/kind fixture))
                     (= position (:citizen/position citizen))
                     (some #{position}
                           (access-points (room-geometry town) fixture))
                     (usable? citizen {:owner (:place/owner fixture)}))
            (cond fetch [:fetch fetch]
                  (or deliver store) (when (= (:fixture/home fixture)
                                              (:citizen/home citizen))
                                       [:store (or deliver store)])
                  keep (when (= (:fixture/home fixture) (:citizen/home citizen))
                         [:deposit (spare-kcal citizen keep)])
                  :else (transfer-plan citizen fixture)))]
    (if direction
      (let [pack [(:citizen/inventory citizen {}) (:citizen/costs citizen {})]
            store [(:chest/inventory fixture {}) (:chest/costs fixture {})]
            take? (#{:withdraw :fetch} direction)
            [source target] (if take? [store pack] [pack store])
            [source target]
              (if (#{:store :fetch} direction)
                (let [available (if deliver
                                  (requirement/deliverable amount
                                                           (first source))
                                  (- (get (first source) amount 0)
                                     (if take? 0 (get keep amount 0))))
                      physical (goods/meal-lots (first source) amount)
                      n (min available
                             (if take?
                               (min quantity
                                    (goods/pack-space citizen amount physical))
                               (cond-> (if (seq physical)
                                         (lots/fitting physical
                                                       (warehouse/free-grams
                                                         fixture))
                                         (storage-space fixture amount))
                                 deliver (min quantity))))]
                  (if (pos? n)
                    (goods/move source target amount n)
                    [source target]))
                (move-food source
                           target
                           direction
                           amount
                           (if take?
                             (goods/pack-space citizen :roots)
                             (storage-space fixture :roots))
                           keep))
            [[pack pack-costs] [store store-costs]]
              (if take? [target source] [source target])
            clear-deposit?
              (case direction
                :store (and (= amount (:citizen/deposit citizen))
                            (zero? (get pack amount 0)))
                :fetch (and (= fetch (:citizen/deposit citizen))
                            (> (get pack fetch 0)
                               (get (:citizen/inventory citizen) fetch 0)))
                false)]
        (d/db-with town
                   (cond-> [clear
                            {:db/id (:db/id citizen),
                             :citizen/inventory pack,
                             :citizen/costs pack-costs}
                            {:db/id (:db/id fixture),
                             :chest/inventory store,
                             :chest/costs store-costs}]
                     (and fetch (pos? (food/kcal-per-unit fetch)))
                       (conj [:db/add (:db/id citizen) :citizen/preparing-until
                              (+ 600000
                                 (:town/time-ms (d/entity town [:town/id :town])
                                                0))])
                     clear-deposit? (clear-deposit citizen))))
      (d/db-with town [clear]))))

(defn- reserve-with
  [town citizen storage]
  (let [shared? (managed? town citizen)
        target (* food/reserve-kcal (if shared? (member-count town citizen) 1))
        pack (:citizen/inventory citizen {})
        stock (if shared?
                (merge-with + pack (storage town citizen :chest/inventory))
                pack)]
    {:target target,
     :missing
       (requirement/shortfall :food target (with-collection stock citizen))}))

(defn food-reserve
  [town citizen]
  (reserve-with town citizen known-storage-total))
(defn food-needed [town citizen] (:missing (food-reserve town citizen)))

(defn actual-food-needed
  "Only for validating a payment at settlement."
  [town citizen]
  (:missing (reserve-with town citizen storage-total)))

(defn restocking?
  [citizen {:keys [target missing]}]
  (or (> missing (/ target 2))
      (and (true? (:citizen/restocking? citizen)) (pos? missing))))

(defn prepared-reserve
  [town citizen]
  (let [shared? (managed? town citizen)
        target (* 1200 (if shared? (member-count town citizen) 1))
        ready (food/prepared-kcal (if shared?
                                    (planning-stock town citizen)
                                    (:citizen/inventory citizen)))]
    {:target target,
     :ready ready,
     :needed? (or (< ready (/ target 2))
                  (and (:citizen/preparing-meals? citizen false)
                       (< ready target)))}))

(defn update-restocking
  [town citizen]
  (let [needed? (restocking? citizen (food-reserve town citizen))
        meals? (:needed? (prepared-reserve town citizen))]
    (if (and (= (:citizen/restocking? citizen false) needed?)
             (= (:citizen/preparing-meals? citizen false) meals?))
      town
      (d/db-with town
                 [{:db/id (:db/id citizen),
                   :citizen/restocking? needed?,
                   :citizen/preparing-meals? meals?}]))))
