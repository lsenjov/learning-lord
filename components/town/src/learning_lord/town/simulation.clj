(ns learning-lord.town.simulation
  (:require
    [learning-lord.town.project :as project]
    [learning-lord.town.advance :as advance]
    [learning-lord.town.repairs :as repairs]
    [learning-lord.town.decision :as decision]
    [learning-lord.town.tools :as tools]
    [learning-lord.town.benefits :as benefits]
    [learning-lord.town.equipment :as equipment]
    [learning-lord.town.comfort :as comfort]
    [learning-lord.town.production :as production]
    [learning-lord.town.availability :as availability]
    [learning-lord.town.gathering :as gathering]
    [learning-lord.town.demand-sales :as sales]
    [learning-lord.town.exploration :as exploration]
    [learning-lord.town.planning :as planning]
    [learning-lord.town.supply :as supply]
    [learning-lord.town.water :as water]
    [learning-lord.town.commitments :as commitments]
    [learning-lord.town.instruction :as instruction]
    [learning-lord.town.knowledge :as knowledge]
    [learning-lord.town.skills :as skills]
    [learning-lord.town.personality :as personality]
    [learning-lord.town.needs :as needs]
    [learning-lord.town.leisure :as leisure]
    [learning-lord.town.engagement :as engagement]
    [learning-lord.town.company :as company]
    [clojure.java.io :as io]
    [learning-lord.town.calendar :as calendar]
    [learning-lord.town.caravan :as caravan]
    [learning-lord.town.tax :as tax]
    [learning-lord.town.growth :as growth]
    [datascript.core :as d]
    [learning-lord.town.woodland :as woodland]
    [learning-lord.town.construction :as construction]
    [learning-lord.town.commissioning :as commissioning]
    [learning-lord.town.conversation :as conversation]
    [learning-lord.town.food :as food]
    [learning-lord.town.learning :as learning]
    [learning-lord.town.memory :as memory]
    [learning-lord.town.market :as market]
    [learning-lord.town.market-volumes :as volumes]
    [learning-lord.town.navigation :as navigation]
    [learning-lord.town.farming :as farming]
    [learning-lord.town.goods :as goods]
    [learning-lord.town.household :as household]
    [learning-lord.town.techniques :as techniques]
    [learning-lord.town.hiring :as hiring]
    [learning-lord.town.economy :as economy]
    [learning-lord.town.trade :as trade]
    [learning-lord.town.questions :as questions]
    [learning-lord.town.workload :as workload]
    [learning-lord.town.report :as report]
    [learning-lord.town.world :as world]
    [learning-lord.town.files :as files]))

(defn dimensions [town] (:town/dimensions (d/entity town [:town/id :town])))

(def ^:private interval-ms 100)
(def ^:private walking-speed 1.4)
(def ^:private max-step-ms 1000)
(def ^:private quiet-window-ms 60000)
(def ^:private idle-wait-ms leisure/wait-ms)
(def ^:private hour-ms 3600000)
(def ^:private day-ms calendar/day-ms)
(def ^:private first-bedtime-ms (* 16 hour-ms))
(def ^:private full-water-ml 900)
(def ^:private thirsty-water-ml 300)
(def ^:private ms-per-ml (/ hour-ms 100))
(def ^:private sleep-ms (* 8 hour-ms))
(def ^:private breakfast-ms (* 15 60 1000))

(defn- entities
  [town identity-attribute]
  (map #(d/entity town (:e %)) (d/datoms town :aevt identity-attribute)))

(declare time-ms)

(defn- landmark
  [place]
  (let [{:place/keys [id kind position profession]} place]
    (cond-> {:id id, :kind kind, :position position}
      (:fixture/home place) (assoc :home (:fixture/home place))
      (:woodland/bounds place) (assoc :bounds (:woodland/bounds place))
      (:market/hours place) (assoc :hours (:market/hours place))
      profession (assoc :profession profession))))

(defn places
  [town]
  (let [time (time-ms town)]
    (mapv (fn [place]
            (let [kind (:place/kind place)]
              (cond-> (landmark place)
                (= kind :well) (assoc :has-water? (:well/has-water? place))
                (= kind :field) (merge (select-keys
                                         (farming/project (:field/state place)
                                                          time)
                                         [:crop :growth :water :weeded?])))))
      (entities town :place/id))))

(def ^:private last-landmarks (atom nil))

(defn- nearby-landmarks
  [town geometry position]
  ;; Geometry changes whenever the location or description of a place
  ;; changes.
  (let [cached @last-landmarks]
    (if (and geometry (identical? geometry (:geometry cached)))
      (navigation/sight-candidates (:index cached) position)
      (let [places (mapv landmark (entities town :place/id))]
        (if-not geometry
          places
          (let [index (navigation/sight-point-index places :position)]
            (reset! last-landmarks {:geometry geometry, :index index})
            (navigation/sight-candidates index position)))))))

(defn sight
  [town position citizen]
  (let [room (household/room-geometry town)
        in-view? (fn [{point :position, indoor? :home}]
                   (navigation/visible? room position point indoor?))
        visible (into {}
                      (comp (filter in-view?) (map (juxt :id identity)))
                      (nearby-landmarks town room position))
        old (:citizen/discovered-places citizen {})
        remembered (reduce-kv (fn [m id place]
                                (if (and (not (contains? visible id))
                                         (in-view? place))
                                  (dissoc m id)
                                  m))
                              old
                              old)
        known (reduce-kv (fn [m id place]
                           (if (= place (get m id)) m (assoc m id place)))
                         remembered
                         visible)
        explored (for [{:keys [center corners]}
                         (exploration/nearby-regions town position)
                       :when (and (navigation/visible? position center)
                                  (every? #(navigation/visible? position %)
                                          corners))]
                   center)]
    {:citizen/explored-regions
       (into (or (:citizen/explored-regions citizen) #{}) explored),
     :citizen/discovered-places known}))

(defn initial-town
  ([] (initial-town :households))
  ([scenario] (initial-town scenario 0))
  ([scenario seed] (initial-town scenario seed seed))
  ([scenario seed naming-seed]
   (world/initial-town scenario
                       sight
                       thirsty-water-ml
                       day-ms
                       seed
                       naming-seed)))

(defn time-ms
  "Return elapsed simulation time in milliseconds."
  [town]
  (or (:town/time-ms (d/entity town [:town/id :town])) 0))

(def civil-time-ms calendar/civil-time-ms)

(def calendar-day calendar/calendar-day)

(defn clock-minute
  "Return the civil minute of the day."
  [town]
  (quot (mod (civil-time-ms (time-ms town)) day-ms) 60000))

(defn- hydration
  [citizen time]
  (if-some [thirsty? (:citizen/thirsty? citizen)]
    [(if thirsty? thirsty-water-ml full-water-ml) time]
    (or (:citizen/hydration citizen)
        (when-let [last-drink (:citizen/last-drink-ms citizen)]
          [full-water-ml last-drink])
        [thirsty-water-ml 0])))

(defn- water-ml
  [citizen time]
  (let [[ml since] (hydration citizen time)]
    (- ml (/ (- time since) ms-per-ml))))

(defn- thirst-time
  [citizen time]
  (let [[ml since] (hydration citizen time)]
    (+ since (* (- ml thirsty-water-ml) ms-per-ml))))

(defn household-balances
  "Return each household's purse once, keyed by household ID."
  [town]
  (into {}
        (map (juxt :household/id :household/coins))
        (entities town :household/id)))

(defn peasants
  "Return residents with their household ID and its available coins."
  [town]
  (let [time (time-ms town)
        purses (household-balances town)]
    (mapv (fn [citizen]
            (let [ml (water-ml citizen time)
                  inventory (:citizen/inventory citizen {})]
              {:id (:db/id citizen),
               :name (:citizen/id citizen),
               :home (:citizen/home citizen),
               :position (:citizen/position citizen),
               :profession (:citizen/profession citizen),
               :household (:citizen/household citizen),
               :coins (purses (:citizen/household citizen)),
               :water-ml ml,
               :inventory inventory,
               :carried-kcal (food/carried-kcal inventory),
               :energy-kcal
                 (food/energy-kcal (supply/energy-deadline town citizen) time),
               :thirsty? (<= ml thirsty-water-ml),
               :activity (cond (:citizen/stopped-to-talk? citizen) :talking
                               (:citizen/company citizen) :socialising
                               :else (:citizen/activity citizen :idle))}))
      (entities town :citizen/id))))

(defn explored-regions
  "Return the centers of regions the citizen has fully seen."
  [town citizen]
  (or (:citizen/explored-regions (d/entity town [:citizen/id citizen])) #{}))

(defn discovered-places
  "Return features the citizen has seen."
  [town citizen]
  (vals (:citizen/discovered-places (d/entity town [:citizen/id citizen]))))

(defn set-well-water
  "Set whether the well currently has water."
  [town has-water?]
  (d/db-with town
             [[:db/add [:place/id :chapel-well] :well/has-water? has-water?]]))

(defn- well-at
  [town citizen]
  (some #(when (and (= :well (:kind %))
                    (= (:citizen/position citizen) (:position %))
                    (water/permitted-well? town citizen %))
           %)
        (places town)))

(defn- inspection
  [citizen well time]
  {:observation/citizen [:citizen/id citizen],
   :observation/activity :draw,
   :observation/place [:place/id (:id well)],
   :observation/good :water,
   :observation/available? (:has-water? well),
   :observation/time-ms time})

(defn observe-well
  "Record the well at the citizen's current position, if any."
  [town citizen]
  (if-let [well (well-at town (d/entity town [:citizen/id citizen]))]
    (d/db-with town
               [(inspection citizen well (time-ms town))
                [:db/retract [:citizen/id citizen] :citizen/walk]])
    town))

(defn- nearest
  [position targets]
  (first (sort-by (juxt #(navigation/distance position %) identity) targets)))

(def ^:private drink-ml (- full-water-ml thirsty-water-ml))

(defn- drink-target
  [town citizen position]
  (let [room (household/room-geometry town)
        well (water/target town citizen position room)
        purse (household/known-purse town citizen)
        home (when (and (not (:household/jug-away? purse))
                        (>= (:household/water-ml purse 0) drink-ml))
               (household/home-point town citizen))]
    (if (and home
             (or (nil? well)
                 (<=
                   (navigation/path-distance room position home)
                   (navigation/path-distance room position (:position well)))))
      {:kind :jug, :position home}
      well)))

(defn- water-run
  [town citizen time]
  (let [purse (household/known-purse town citizen)]
    (when (and (:household/jug? purse)
               (or (not= household/estate-id (:citizen/household citizen))
                   (planning/own citizen :water time))
               (not (:household/jug-away? purse))
               (commitments/available? citizen :water time)
               (or (< (:household/water-ml purse 0) drink-ml)
                   (and (< (:household/water-ml purse 0) water/capacity)
                        (planning/own citizen :water time)))
               (knowledge/known? citizen :water))
      (when-let [home (household/home-point town citizen)]
        (when-let [well (water/target town citizen home)]
          {:kind :water-run,
           :activity :fetching-water,
           :stage :collect,
           :home home,
           :well well,
           :position home})))))

(defn- bedtime
  [time]
  (+ first-bedtime-ms
     (* day-ms (Math/floorDiv (long (- time first-bedtime-ms)) (long day-ms)))))

(defn- sleep-deadline
  [citizen time]
  (let [due (bedtime time)]
    (if (and (>= due first-bedtime-ms)
             (< (:citizen/last-bedtime-ms citizen -1) due))
      due
      (+ due day-ms))))

(defn- urgent?
  [town citizen time]
  (or (and (not (water/waiting? (:citizen/action citizen)))
           (>= time (thirst-time citizen time)))
      (>= time (supply/energy-deadline town citizen))
      (>= time (sleep-deadline citizen time))))

(defn inspect-citizen
  [town name]
  (when-let [citizen (d/entity town [:citizen/id name])]
    (let [time (time-ms town)
          thirst (thirst-time citizen time)
          hunger (supply/energy-deadline town citizen)
          clothing (:citizen/clothing-until-ms citizen)
          sleep (sleep-deadline citizen time)
          wake (:citizen/wake-ms citizen)
          action (:citizen/action citizen)
          project (or (:citizen/cold-project citizen)
                      (:citizen/project citizen))
          assigned (construction/assigned-order town citizen)
          techniques (into {}
                           (for [[id record] (:citizen/techniques citizen {})]
                             [id
                              (assoc record
                                :required-ms (techniques/required-ms id))]))]
      (cond-> {:profession (:citizen/profession citizen),
               :traits (personality/traits citizen),
               :activity-experience (skills/activity-experience citizen),
               :motivation (needs/current citizen time),
               :inventory (:citizen/inventory citizen {}),
               :techniques techniques,
               :products (:citizen/products citizen #{}),
               :ideas (:citizen/ideas citizen {}),
               :experiments (:citizen/experiments citizen {}),
               :meal-history (vec (:citizen/meal-history citizen)),
               :needs
                 {:thirst
                    (if (>= time thirst) {:status :thirsty} {:due-ms thirst}),
                  :hunger
                    (if (>= time hunger) {:status :hungry} {:due-ms hunger}),
                  :clothing (if (goods/clothing-due? clothing time)
                              {:status :needs-clothes}
                              {:due-ms clothing}),
                  :sleep (cond (and wake (< time wake)) {:status :sleeping,
                                                         :wake-ms wake}
                               (>= time sleep) {:status :needs-sleep}
                               :else {:due-ms sleep})}}
        (:citizen/company citizen) (assoc :company (:citizen/company citizen))
        (seq (:citizen/inventory citizen))
          (assoc :lots (or (get (meta (:citizen/inventory citizen)) :lots) {}))
        project (assoc :project project)
        (or (:remaining-ms action)
            (:remaining-ms assigned)
            (:remaining-ms project))
          (assoc :remaining-work-ms
            (or (:remaining-ms action)
                (:remaining-ms assigned)
                (:remaining-ms project)))
        (:citizen/leisure citizen) (assoc :leisure
                                     (:citizen/leisure citizen) :outcomes
                                     (:citizen/outcomes citizen {}))
        (:citizen/social-visits citizen) (assoc :gatherings
                                           (gathering/estimates citizen))
        (:citizen/benefits citizen) (assoc :benefits
                                      (:citizen/benefits citizen))
        (:citizen/meals citizen) (assoc :meals (:citizen/meals citizen))
        (:citizen/resource-memory citizen) (assoc :resources
                                             (:citizen/resource-memory citizen))
        (:citizen/woodland citizen) (assoc :woodland
                                      (:citizen/woodland citizen))
        (= :eating-breakfast (:citizen/activity citizen))
          (assoc :breakfast
            (select-keys (:citizen/action citizen) [:table :chair]))
        (household/managed? town citizen)
          (assoc :household
            (household/inspect town citizen) :floor-sleep-nights
            (:citizen/floor-sleep-nights citizen 0))
        (:citizen/sleep-outcome citizen) (assoc :sleep-outcome
                                           (:citizen/sleep-outcome citizen))))))

(defn- forage-decision
  [town citizen position]
  (when (knowledge/known? citizen :forage)
    (if (< (goods/pack-space citizen :roots) (goods/weight food/harvest))
      (when-let [target (household/unload town citizen)]
        [(:activity target) target])
      (when-let [target (exploration/forage-target town citizen position)]
        [:seeking-food target]))))

(defn- walking-ms
  [town citizen distance]
  ;; Match navigation/walk's tolerance so rounding across ticks cannot swap
  ;; turns.
  (long (Math/ceil (- (comfort/travel-ms town citizen distance) 1e-9))))

(defn- travel-ms
  [room from to]
  (walking-ms nil nil (navigation/path-distance room from to)))

(defn- farming-only?
  [town]
  (= :farming (:town/scenario (d/entity town [:town/id :town]))))

(defn- farm-job
  [town citizen time provision?]
  (when (and (some #(knowledge/known? citizen %) (keys farming/yields))
             (farming/could-produce-job? (:citizen/fields citizen) time))
    (let [position (:citizen/position citizen)
          room (household/room-geometry town)
          well (water/target town citizen position room)
          travel-ms (partial travel-ms room)
          comparison? (farming-only? town)
          score (when-not (or provision? comparison?)
                  (first (economy/crop-options
                           town
                           citizen
                           time
                           (economy/hauling-hours town citizen well))))
          crop (when-not provision?
                 (if comparison?
                   (first (filter #(knowledge/known? citizen %)
                            [(farming/crop-to-sow citizen) :potatoes :onions
                             :flax]))
                   (last score)))]
      (let [unload (delay (household/unload town citizen))
            fits? (fn [crop]
                    (<= (farming/yields crop) (goods/pack-space citizen crop)))
            citizen
              (assoc (into {} citizen)
                :citizen/fields
                  (into
                    {}
                    (remove
                      (fn [[_ {:keys [state]}]]
                        (and (:crop state)
                             (or (not (knowledge/known? citizen (:crop state)))
                                 (and (= farming/maturity-ms
                                         (:growth (farming/project state time)))
                                      (not (fits? (:crop state)))
                                      (not @unload))))))
                    (:citizen/fields citizen)))
            job (farming/choose citizen
                                time
                                well
                                travel-ms
                                provision?
                                (when (or well comparison?) crop))
            dry-field (when (and (not well) (not provision?))
                        (farming/choose citizen
                                        time
                                        {:position position}
                                        travel-ms
                                        false
                                        crop))]
        (or (when (or (and (= :water (:job dry-field))
                           (= 0 (first (:priority dry-field))))
                      (and (not comparison?)
                           (= :sow (:job dry-field))
                           (nil? job)))
              (when-let [target (exploration/target town citizen position)]
                (assoc target
                  :activity :seeking-water
                  :purpose :work-travel)))
            (if (and (= :harvest (:job job))
                     (not (fits? (get-in citizen
                                         [:citizen/fields (:section job) :state
                                          :crop]))))
              @unload
              (cond-> job
                (and score (= :sow (:job job))) (assoc :score score))))))))

(defn- return-home
  [town {:citizen/keys [position home activity idle-since-ms]} memory time]
  (let [walking? (= :going-home activity)]
    (when (and (or walking?
                   (and idle-since-ms (>= (- time idle-since-ms) idle-wait-ms)))
               (= :home (:kind memory))
               (= home (:id memory))
               (not= position (:position memory))
               (or walking?
                   (not= home (:home (household/room-at town position)))))
      (let [world (household/room-geometry town)
            destination (household/workshop-position world memory)]
        (when (and destination
                   (not= position destination)
                   (navigation/route world position destination))
          [:going-home {:position destination, :purpose :idle}])))))

(defn- free-for-market?
  [town citizen time]
  (not (or (urgent? town citizen time)
           (seq (commitments/assigned town citizen))
           (construction/assigned-order town citizen))))

(defn- spare-time
  [town citizen home-memory time]
  (let [home (return-home town citizen home-memory time)
        waited (:citizen/idle-since-ms citizen)]
    (if (and waited
             (>= (- time waited) idle-wait-ms)
             (free-for-market? town citizen time)
             (not (:citizen/conversation citizen)))
      (let [options
              (leisure/options town citizen (:position (second home)) travel-ms)
            choice (leisure/choose citizen time options)]
        (if (= :home (:kind choice))
          [:going-home (assoc (second home) :choice choice)]
          [:idle {:choice choice}]))
      (or home [:idle nil]))))

(defn- market-choice
  [town citizen time]
  (when (and (get-in citizen [:citizen/discovered-places :market-square])
             (free-for-market? town citizen time))
    (when-let [target (if (market/representative? town citizen time)
                        (market/wait-action time)
                        (market/nomination town citizen time))]
      [(:activity target) target])))

(defn- provisioning?
  [town citizen time]
  (and (or (:citizen/restocking? citizen)
           (>= time (supply/energy-deadline town citizen)))
       (supply/can-provision? town citizen time)))

(defn- estate-water
  [town citizen]
  (when (and (hiring/at-estate? town citizen) (knowledge/known? citizen :water))
    (let [estate (d/entity town [:household/id household/estate-id])
          home (hiring/estate-position town)]
      (when (and home
                 (:household/jug? estate)
                 (not (:household/jug-away? estate))
                 (< (:household/water-ml estate 0) drink-ml))
        (when-let [well (water/target town citizen home)]
          {:kind :water-run,
           :jug-owner household/estate-id,
           :activity :fetching-water,
           :stage :collect,
           :home home,
           :well well,
           :position home})))))

(defn- duty
  [town citizen time rank]
  (when (and (hiring/on-duty? citizen time)
             (not (urgent? town citizen time))
             (empty? (commitments/assigned town citizen)))
    (let [{:keys [estate-position start-ms]} (:citizen/shift citizen)
          target
            (cond
              (and estate-position
                   (< (:citizen/reported-ms citizen -1) start-ms))
                (when (and (= rank :high)
                           (not= estate-position (:citizen/position citizen))
                           (navigation/route (household/room-geometry town)
                                             (:citizen/position citizen)
                                             estate-position))
                  {:position estate-position, :activity :reporting-for-work})
              :else (or (when (= rank (hiring/priority citizen :hiring time))
                          (or (hiring/target town citizen time)
                              (when (= household/estate-id
                                       (:citizen/id citizen))
                                (commissioning/target town citizen time))))
                        (when (= rank (hiring/priority citizen :water time))
                          (estate-water town citizen))))]
      (when target [(:activity target) target]))))

(defn- decision
  [town citizen time]
  (let [{:citizen/keys [position home discovered-places]} citizen
        thirsty? (>= time (thirst-time citizen time))
        sleep-due? (>= time (sleep-deadline citizen time))
        home-memory (get discovered-places home)
        managed? (household/managed? town citizen)
        provision? (provisioning? town citizen time)
        can-collect? (and (:citizen/household citizen)
                          (not provision?)
                          (not (urgent? town citizen time)))
        farm (delay (when (:citizen/household citizen)
                      (farm-job town citizen time false)))
        check (delay (when can-collect? (advance/idle-check town citizen time)))
        fallback (fn []
                   (or (when-let [job @farm] [(:activity job) job])
                       (duty town citizen time :low)
                       (when-let [job @check] [(:activity job) job])
                       (spare-time town citizen home-memory time)))]
    (or
      (when sleep-due?
        (if (= :home (:kind home-memory))
          (if-let [target (household/unload-food town citizen)]
            [(:activity target) target]
            [:going-home
             (household/sleep-target town citizen time home-memory)])
          [:idle nil]))
      (when (and (not thirsty?) (< time (supply/energy-deadline town citizen)))
        (when-let [job (economy/resume-project town citizen)]
          [(:activity job) job]))
      (when (and (not thirsty?)
                 (not (:citizen/project citizen))
                 (< time (supply/energy-deadline town citizen))
                 (knowledge/known? citizen :carpentry)
                 (:remaining-ms (construction/assigned-order town citizen)))
        (when-let [job (construction/decision town citizen)]
          [(:activity job) job]))
      (when (and (not thirsty?)
                 (not provision?)
                 (< time (supply/energy-deadline town citizen))
                 (seq (advance/active town citizen)))
        (when-let [job (advance/delivery
                         town
                         citizen
                         time
                         (economy/production-context town citizen time))]
          [(:activity job) job]))
      (when (and (:citizen/paused-jug citizen)
                 (not (urgent? town citizen time)))
        [:fetching-water (:citizen/paused-jug citizen)])
      (duty town citizen time :high)
      ;; At home, choose the next job before putting away its ingredients.
      (when (or (< (food/prepared-kcal (:citizen/inventory citizen))
                   food/meal-kcal)
                (not (household/at-home? town citizen)))
        (when-let [target (household/stock-target
                            town
                            citizen
                            (>= time (supply/energy-deadline town citizen)))]
          [(:activity target) target]))
      (when (and (not thirsty?)
                 (or (>= time (supply/energy-deadline town citizen))
                     (and (:citizen/preparing-meals? citizen)
                          (or (household/at-home? town citizen)
                              (planning/own citizen :prepare-meals time))
                          (commitments/available? citizen
                                                  :prepare-meals
                                                  time))))
        (when-let [job (economy/prepare-food town citizen time)]
          [(:activity job) job]))
      (when (and (not thirsty?) (get-in citizen [:citizen/project :lot]))
        (when-let [job (economy/resume-project town citizen)]
          [(:activity job) job]))
      (when thirsty?
        (when-let [target (exploration/target town citizen position)]
          [:seeking-water target]))
      (when-let [target (when-not thirsty? (water-run town citizen time))]
        [:fetching-water target])
      (when (and (not thirsty?)
                 (not provision?)
                 (not (:citizen/project citizen)))
        (when-let [job (economy/refill-water town citizen)]
          [(:activity job) job]))
      (when (and (commitments/expecting citizen :food time)
                 (not (:citizen/restocking? citizen)))
        (when-let [delivery (household/unload-food town citizen)]
          [(:activity delivery) delivery]))
      (if (:citizen/household citizen)
        (or (when-let [task (when can-collect?
                              (advance/collection town citizen time))]
              [(:activity task) task])
            (market-choice town citizen time)
            (when provision?
              (if-let [job (farm-job town citizen time true)]
                [(:activity job) job]
                (when (farming-only? town)
                  (forage-decision town citizen position))))
            (when-let [job (when-not (or provision? (:citizen/project citizen))
                             (or (when-not (farming-only? town)
                                   (or (repairs/decision town citizen time)
                                       (economy/clothing-action town
                                                                citizen
                                                                time)))
                                 (planning/work town citizen time)
                                 (construction/decision town citizen)
                                 (when (and (not= household/estate-id
                                                  (:citizen/household citizen))
                                            (not (urgent? town citizen time)))
                                   (commissioning/target town citizen time))))]
              [(:activity job) job])
            (when-let [{:keys [activity questions], :as choice}
                         (when-not (or (farming-only? town)
                                       (and (not provision?)
                                            (:citizen/project citizen)))
                           (economy/decision town
                                             citizen
                                             time
                                             provision?
                                             (when-not provision? @farm)))]
              (let [action (dissoc choice :questions)]
                (conj
                  (or (when (and (not provision?)
                                 (#{:explore-forest :explore-commerce} activity)
                                 (or @farm @check))
                        (fallback))
                      (case activity
                        :forage (or (forage-decision town citizen position)
                                    (fallback))
                        :explore-forest
                          (if-let [target
                                     (exploration/target town citizen position)]
                            [:exploring (assoc target :purpose :work-travel)]
                            (fallback))
                        :explore-commerce
                          (or (when-let [target (exploration/target town
                                                                    citizen
                                                                    position)]
                                [:exploring
                                 (assoc target
                                   :purpose (:purpose action)
                                   :looking-for (mapv :good questions))])
                              (when (= :forage (:fallback action))
                                (forage-decision town citizen position))
                              (fallback))
                        (if (and managed? provision? (= :trade (:kind action)))
                          [:shopping-for-home action]
                          [activity action])))
                  questions))))
        (when (< (food/carried-kcal (:citizen/inventory citizen {}))
                 food/provision-kcal)
          (forage-decision town citizen position)))
      (fallback))))

(defn- keep-for-work
  [town citizen time
   {:keys [kind good recipe production-target deliver quantity keep
           keep-inputs]}]
  (let [batch (or recipe (when (= :craft kind) good) production-target)
        project (when (knowledge/known? citizen :carpentry)
                  (construction/assigned-order town citizen))]
    (merge-with max
                keep
                (when (and (not batch)
                           (not (provisioning? town citizen time))
                           (seq (:citizen/inventory citizen)))
                  (economy/workshop-inputs town citizen time))
                (when project (construction/required-materials town project))
                (or keep-inputs (:inputs (production/recipes batch)))
                (cond deliver {deliver quantity}
                      (= kind :fulfil)
                        {good (get (:citizen/inventory citizen) good 0)}
                      (#{:dress :install-ware} kind) {good 1}))))

(defn- work-choice
  [town citizen time]
  (let [[activity target problems :as result]
          (decision/reuse town citizen time decision)
        store
          (when (and (not (#{:household-stock :fulfil :take-water}
                           (:kind target)))
                     (not (or (:batch target)
                              (:resuming? target)
                              (:experiment? target)))
                     (household/at-home? town citizen))
            (let [put-away (if (< time (:citizen/preparing-until citizen 0))
                             household/stow
                             household/unload)]
              (put-away town citizen (keep-for-work town citizen time target))))
        trip (when (and (not store)
                        (or (= :trade (:kind target))
                            (some #(= :supplier (:type %)) problems))
                        (free-for-market? town citizen time))
               (market/shopping-trip town
                                     citizen
                                     time
                                     (when (= :trade (:kind target)) target)))]
    (cond store [(:activity store) store]
          trip [(:activity trip) trip problems]
          :else result)))

(defn- interrupt-outing?
  [town citizen time]
  (or (not (free-for-market? town citizen time))
      (and (zero? (mod time quiet-window-ms))
           (< (:citizen/idle-since-ms citizen) time)
           (not= :idle
                 (first (decision/within town citizen time work-choice))))))

(defn- update-citizen
  [town citizen attributes]
  (let [changes (into {}
                      (remove (fn [[attribute value]]
                                (= value (get citizen attribute))))
                      attributes)]
    (if (seq changes)
      (d/db-with town [(assoc changes :db/id (:db/id citizen))])
      town)))

(defn- update-restocking
  [town citizen]
  (if (:citizen/household citizen)
    (household/update-restocking town citizen)
    town))

(defn- meal
  [citizen eaten time]
  (when (seq eaten)
    (let [[history benefit] (reduce (fn [[history benefit] lot]
                                      [(food/record-meal history lot)
                                       (+ benefit
                                          (* (/ (:kcal lot) food/meal-kcal)
                                             (food/satisfaction
                                               {:citizen/meal-history history}
                                               lot)))])
                              [(:citizen/meal-history citizen []) 0]
                              eaten)]
      {:citizen/meal-history history,
       :citizen/meals (vec (take-last 3
                                      (concat (:citizen/meals citizen)
                                              (map :good eaten)))),
       :citizen/needs (-> (needs/current citizen time)
                          (dissoc :stimulation)
                          (update :boredom #(max 0.0 (- % benefit))))})))

(defn- eat
  [town citizen time]
  (let [deadline (supply/energy-deadline town citizen)
        stock [(:citizen/inventory citizen {}) (:citizen/costs citizen)]
        [[inventory costs] replenished-deadline eaten]
          (food/eat-while-hungry citizen stock deadline time)]
    (if (= deadline replenished-deadline)
      town
      (update-citizen (if (household/at-home? town citizen)
                        (equipment/wear town citizen :bowl 1)
                        town)
                      citizen
                      (merge (meal citizen eaten time)
                             (cond-> {:citizen/inventory inventory,
                                      :citizen/energy-deadline-ms
                                        replenished-deadline}
                               costs (assoc :citizen/costs costs)))))))

(defn- harvest
  [town citizen forest-id time first-batch? completed?]
  (let [id (:db/id citizen)
        costs (:citizen/costs citizen)
        [town kept] (reduce-kv
                      (fn [[town kept] good quantity]
                        (let [[town n]
                                (tax/collect-output town citizen good quantity)]
                          [town (cond-> kept (pos? n) (assoc good n))]))
                      [town {}]
                      food/harvest)
        known-goods (when first-batch?
                      (for [good (keys food/harvest)
                            :when (not (contains? (memory/remembered-sources
                                                    town
                                                    (:citizen/id citizen)
                                                    good)
                                                  forest-id))]
                        {:observation/citizen id,
                         :observation/activity :forage,
                         :observation/place [:place/id forest-id],
                         :observation/good good,
                         :observation/available? true,
                         :observation/time-ms time}))]
    (d/db-with
      town
      (into (cond->
              [(cond-> {:db/id id,
                        :citizen/inventory
                          (merge-with + (:citizen/inventory citizen) kept)}
                 costs (assoc :citizen/costs
                         (merge-with +
                                     costs
                                     (select-keys {:roots 10/3, :berries 5/3}
                                                  (keys kept)))))]
              completed? (conj [:db/retract id :citizen/foraging]))
            known-goods))))

(defn- place-at
  [town {:keys [id kind position]}]
  (when id
    (let [place (d/entity town [:place/id id])]
      (when (and (= kind (:place/kind place)) (woodland/site? place position))
        place))))

(defn- jug-purse
  [town citizen]
  (if-let [owner (get-in citizen [:citizen/action :jug-owner])]
    (d/entity town [:household/id owner])
    (household/purse town citizen)))

(defn- return-jug
  [town citizen]
  [:db/retract (:db/id (jug-purse town citizen)) :household/jug-away?])

(defn- return-empty
  [action]
  (-> action
      (dissoc :queued-ms :complete-ms)
      (assoc :stage :return-empty
             :position (:home action))))

(defn- failed-draw
  [town citizen action]
  (let [id (:db/id citizen)]
    (if (:jug-owner action)
      [[:db/add id :citizen/action (return-empty action)]]
      (cond-> [[:db/retract id :citizen/action]]
        (= :water-run (:kind action)) (conj (return-jug town citizen))))))

(defn- join-well
  [town citizen {:keys [well], :as action} time]
  (let [permitted? (water/permitted-well? town citizen well)
        wet? (and permitted? (true? (:well/has-water? (place-at town well))))
        id (:db/id citizen)]
    (d/db-with town
               (cond-> (if wet?
                         [[:db/add id :citizen/action
                           (assoc action :queued-ms time)]]
                         (failed-draw town citizen action))
                 (and wet? (= :drink (:kind action)))
                   (conj [:db/add id :citizen/activity :seeking-water])
                 permitted? (conj (inspection (:citizen/id citizen)
                                              (assoc well :has-water? wet?)
                                              time))))))

(defn- draws
  [town]
  (filter (comp water/draw? :v) (d/datoms town :aevt :citizen/action)))

(defn- release-invalid-draws
  [town time]
  (reduce (fn [db {:keys [e v]}]
            (let [citizen (d/entity db e)
                  well (:well v)
                  present? (and (= (:citizen/position citizen) (:position well))
                                (water/permitted-well? db citizen well))
                  dry? (and present?
                            (not (:well/has-water? (place-at db well))))]
              (if (or (not present?) dry? (:citizen/wake-ms citizen))
                (d/db-with db
                           (cond-> (failed-draw db citizen v)
                             dry? (conj (inspection (:citizen/id citizen)
                                                    (assoc well
                                                      :has-water? false)
                                                    time))))
                db)))
    town
    (draws town)))

(defn- start-draw
  [town {:keys [e v]} time]
  (let [citizen (d/entity town e)
        duration (case (:kind v)
                   :drink water/drink-ms
                   (:water-run :work-water) water/jug-ms
                   :farm (skills/farm-ms citizen :water))
        db (update-citizen town
                           citizen
                           {:citizen/action (assoc v
                                              :complete-ms (+ time duration))})]
    (or (skills/sync-practice db (d/entity db e) time) db)))

(defn- start-draws
  [town time]
  (let [order (fn [{:keys [e v]}] [(:queued-ms v)
                                   (:citizen/id (d/entity town e))])]
    (reduce (fn [db line]
              (if (some #(get-in % [:v :complete-ms]) line)
                db
                (start-draw db (first (sort-by order line)) time)))
      town
      (vals (group-by #(get-in % [:v :well :id]) (draws town))))))

(defn- draw-step
  [town citizen {:keys [kind complete-ms home], :as action} end]
  (if (and complete-ms (<= complete-ms end))
    (let [next-action (dissoc action :queued-ms :complete-ms)
          id (:db/id citizen)]
      [(case kind
         :drink (d/db-with town
                           [[:db/retract id :citizen/action]
                            [:db/add id :citizen/hydration
                             [full-water-ml complete-ms]]])
         (:work-water :water-run) (update-citizen town
                                                  citizen
                                                  {:citizen/action
                                                     (assoc next-action
                                                       :stage :full
                                                       :position home)})
         :farm (update-citizen town
                               citizen
                               {:citizen/action (assoc next-action
                                                  :stage :deliver)}))
       complete-ms])
    [town end]))

(defn- begin-experience
  [town citizen time activity]
  (let [sleep? (= :sleeping activity)
        {:keys [arrival-ms serve-ms position open-ms], :as action}
          (:citizen/action citizen)
        at-market? (and (= :market activity)
                        (= position (:citizen/position citizen)))
        source (when-not (or sleep?
                             (and (= :breakfast activity)
                                  (<= arrival-ms time)
                                  (< time serve-ms))
                             (and at-market? (< time (or open-ms 0)))
                             (#{:idle :talking} activity)
                             (water/waiting? action)
                             (:waiting-for-site? action))
                 (or (:activity (:citizen/practice citizen))
                     (when at-market? [:place :market-square])
                     activity))]
    (if-let [state
               (needs/transition
                 citizen
                 time
                 (if (= :idle activity)
                   (when-let [outing (leisure/active citizen)]
                     (when (:place outing)
                       (if (:arrived-ms outing)
                         [:place (:place outing)]
                         :walking)))
                   source)
                 (if sleep? #{} (get-in citizen [:citizen/needs :partners] #{}))
                 sleep?)]
      (d/db-with town [[:db/add (:db/id citizen) :citizen/needs state]])
      town)))

(defn- arrive
  [town citizen target time]
  (let [{:citizen/keys [id position]} citizen
        place (place-at town target)]
    (case (cond (:outcome target) :home
                (= :jug (:kind target)) :jug
                :else (:place/kind place))
      :jug (let [purse (household/purse town citizen)]
             (d/db-with town
                        [{:db/id (:db/id purse),
                          :household/water-ml (- (:household/water-ml purse)
                                                 drink-ml)}
                         {:db/id (:db/id citizen),
                          :citizen/hydration [full-water-ml time]}]))
      :well (join-well town
                       citizen
                       {:kind :drink, :well target, :started-ms time}
                       time)
      :forest (update-citizen (woodland/begin town citizen place)
                              citizen
                              {:citizen/activity :foraging,
                               :citizen/foraging [(:id target) time]})
      :home (let [night (bedtime time)
                  outcome (:outcome target)
                  floor? (= :floor (:surface outcome))]
              (cond-> (-> town
                          (begin-experience citizen time :sleeping)
                          (planning/bedtime citizen time)
                          (update-citizen
                            citizen
                            (cond-> {:citizen/activity :sleeping,
                                     :citizen/last-bedtime-ms night,
                                     :citizen/wake-ms (+ time sleep-ms)}
                              outcome (assoc :citizen/sleep-outcome
                                        (assoc outcome :night-ms night))
                              floor? (assoc :citizen/floor-sleep-nights
                                       (inc (:citizen/floor-sleep-nights citizen
                                                                         0)))))
                          (learning/start citizen time (civil-time-ms time)))
                (:citizen/occupied-beds citizen)
                  (d/db-with [[:db/retract (:db/id citizen)
                               :citizen/occupied-beds]])
                (and floor? (= :no-free-bed (:reason outcome)))
                  (household/record-bed-shortage citizen (calendar-day night))))
      (update-citizen town citizen (sight town position citizen)))))

(defn- next-decision
  [town citizen time end]
  (let [thirst (thirst-time citizen time)
        hunger (supply/energy-deadline town citizen)
        {:keys [start-ms end-ms]} (:citizen/shift citizen)]
    (cond-> (min end (+ (bedtime time) day-ms))
      (and start-ms (< time start-ms)) (min start-ms)
      (and end-ms (< time end-ms)) (min end-ms)
      (< time thirst) (min thirst)
      (< time hunger) (min hunger))))

(defn- project-break
  [town citizen action]
  (when (:project? action)
    (let [at (:started-ms action)
          stop (min (next-decision town citizen at Long/MAX_VALUE)
                    (max at (sleep-deadline citizen at)))]
      (when (project/interruptible? citizen stop) stop))))

(defn- construction-break
  [town citizen action]
  (when-let [start (:started-ms action)]
    (if (and (= start (thirst-time citizen start))
             (or (and (knowledge/known? citizen :water)
                      (drink-target town citizen (:citizen/position citizen)))
                 (exploration/target town citizen (:citizen/position citizen))))
      start
      (next-decision town citizen start Long/MAX_VALUE))))

(defn move-towards
  ([town citizen destination time end]
   (move-towards town
                 citizen
                 destination
                 time
                 end
                 (navigation/route (household/room-geometry town)
                                   (:citizen/position citizen)
                                   destination)))
  ([town citizen destination time end route]
   (if route
     (let [position (:citizen/position citizen)
           distance (navigation/route-length position route)
           arrival (+ time (walking-ms town citizen distance))
           next-time (min end arrival)
           travelled
             (if (<= arrival end)
               distance
               (min distance
                    (comfort/travel-distance town citizen (- next-time time))))
           [town _] (comfort/travel town citizen travelled)
           next-position (if (<= arrival end)
                           destination
                           (navigation/walk position route travelled))]
       [(update-citizen
          town
          citizen
          (merge (sight town next-position citizen)
                 (household/leaving-home town citizen position next-position)
                 {:citizen/position next-position})) next-time])
     [town end])))

(defn- craft-step
  [town citizen action time end]
  (let [stop (project-break town citizen action)
        left (:started-ms action time)
        ;; Only new needs interrupt travel. A hungry cook can still start a
        ;; meal.
        deadline (when-not (:complete-ms action)
                   (min (next-decision town citizen left Long/MAX_VALUE)
                        (sleep-deadline citizen left)))]
    (cond (and stop (<= time stop end))
            [(economy/advance-project town citizen stop) stop]
          (and deadline (< left deadline) (<= deadline time))
            [(d/db-with town [[:db/retract (:db/id citizen) :citizen/action]])
             time]
          :else (economy/step
                  town
                  citizen
                  action
                  time
                  (if (and deadline (> deadline time)) (min deadline end) end)
                  move-towards))))

(defn- market-step
  [town citizen {:keys [position order close-ms complete-ms open-ms]} time end]
  (let [id (:db/id citizen)
        finish #(d/db-with % [[:db/retract id :citizen/action]])
        stop (min close-ms (next-decision town citizen time end))]
    (cond (or (>= time close-ms) (not (free-for-market? town citizen time)))
            [(finish (market/finish-trip town citizen time)) time]
          (not= position (:citizen/position citizen))
            (let [[moved until] (move-towards town citizen position time stop)]
              (if (and (< time stop) (identical? town moved))
                [(finish (market/finish-trip town citizen time)) time]
                [moved until]))
          (< time (or complete-ms open-ms))
            [(update-citizen town citizen {:citizen/activity :at-market})
             (min stop (or complete-ms open-ms))]
          :else
            ;; Waiting shoppers decide at opening before the slice commits.
            (let [town (cond-> town (= time open-ms) (caravan/sync-visit time))
                  town (availability/see-stalls town citizen time)
                  citizen (d/entity town id)
                  choice
                    (if order
                      (when-let [offer (trade/market-decision town
                                                              citizen
                                                              time
                                                              (:good order)
                                                              (:wanted order))]
                        (merge (dissoc order :workshop :quote) offer))
                      (economy/decision town
                                        citizen
                                        time
                                        (provisioning? town citizen time)))]
              (cond (:market? choice) [(update-citizen
                                         town
                                         citizen
                                         {:citizen/activity :shopping,
                                          :citizen/action (dissoc choice
                                                            :questions)}) time]
                    (market/representative? town citizen time)
                      [(or (when complete-ms
                             (trade/request-export town citizen time))
                           (update-citizen town
                                           citizen
                                           {:citizen/activity :at-market,
                                            :citizen/action
                                              (assoc (market/wait-action time)
                                                :started-ms time)})) time]
                    :else [(finish (market/finish-trip town citizen time))
                           time])))))

(defn- market-trade-step
  [town resident action time end]
  (let [locals (if (trade/caravan-trade? action)
                 [resident]
                 [resident (d/entity town [:citizen/id (:seller action)])])
        stop (max time
                  (min end (market/closing-time time) (:next-turn action end)))
        ;; Either participant may be advanced first in this slice.
        due (fn [person]
              (if (free-for-market? town person time)
                (next-decision town person time stop)
                time))
        until (reduce min stop (map due locals))]
    (if (every? #(free-for-market? town % until) locals)
      (if (= :caravan (:buyer action))
        (trade/caravan-step town resident action time until nil)
        (economy/step town resident action time until move-towards))
      [(cond-> (-> town
                   (trade/cancel-inquiry resident action until)
                   (d/db-with [[:db/retract (:db/id resident)
                                :citizen/action]]))
         (not (free-for-market? town resident until))
           (market/finish-trip resident until)) until])))

(defn- jug-step
  [town citizen {:keys [stage home well position], :as action} time end]
  (let [purse (jug-purse town citizen)
        id (:db/id citizen)
        clear [:db/retract id :citizen/action]
        next-leg (fn [stage point] [:db/add id :citizen/action
                                    (assoc action
                                      :stage stage
                                      :position point)])]
    (cond (not= position (:citizen/position citizen))
            (let [[db until] (move-towards town citizen position time end)]
              [(if (and (< time end) (identical? db town))
                 (d/db-with town
                            (cond-> [clear]
                              (and (= :water-run (:kind action))
                                   (not= :collect stage))
                                (conj (return-jug town citizen))))
                 db) until])
          (= stage :collect)
            (let [jug? (= :water-run (:kind action))]
              [(d/db-with town
                          (if (and jug?
                                   (or (not (:household/jug? purse))
                                       (:household/jug-away? purse)
                                       (>= (:household/water-ml purse 0)
                                           water/capacity)))
                            [clear]
                            (cond-> [(next-leg :fill (:position well))]
                              jug? (conj [:db/add (:db/id purse)
                                          :household/jug-away? true])))) time])
          (= stage :fill) [(join-well town citizen action time) time]
          :else
            (let [town (case (:kind action)
                         :water-run
                           (if (= stage :full)
                             (equipment/wear-at town purse citizen :water-jug 1)
                             town)
                         :work-water
                           (equipment/wear town citizen :storage-jar 1)
                         town)]
              [(d/db-with
                 town
                 (cond-> [clear]
                   (= :water-run (:kind action)) (conj (return-jug town
                                                                   citizen))
                   (and (= stage :full) (= :work-water (:kind action)))
                     (conj [:db/add (:db/id purse) :household/production-water
                            (let [held (:household/production-water purse 0)
                                  space (- (household/production-water-capacity
                                             town
                                             citizen
                                             true)
                                           held)]
                              (+ held (min (:load action) (max 0 space))))])
                   (and (= stage :full)
                        (= :water-run (:kind action))
                        (:household/jug? (jug-purse town citizen)))
                     (conj [:db/add (:db/id purse) :household/water-ml
                            water/capacity]))) time]))))

(defn- estate-jug-step
  [town citizen {:keys [stage], :as action} time end]
  (let [id (:db/id citizen)
        stop (next-decision town citizen time end)
        clear [:db/retract id :citizen/action]]
    (cond (or (urgent? town citizen time) (>= time (thirst-time citizen time)))
            [(d/db-with town
                        (cond-> [clear]
                          (not= stage :collect)
                            (conj [:db/add id :citizen/paused-jug
                                   (dissoc action :queued-ms :complete-ms)])))
             time]
          (and (not (hiring/on-duty? citizen time)) (#{:collect :fill} stage))
            [(d/db-with town
                        [(if (= :collect stage)
                           clear
                           [:db/add id :citizen/action (return-empty action)])])
             time]
          (water/draw? action) (draw-step town citizen action stop)
          :else (jug-step town citizen action time stop))))

(defn- farm-step
  [town citizen
   {:keys [job section stage well position complete-ms], :as action} time end]
  (let [here (:citizen/position citizen)
        field (d/entity town [:place/id section])
        clear-action
          #(d/db-with % [[:db/retract (:db/id citizen) :citizen/action]])
        change-action #(update-citizen %1 citizen {:citizen/action %2})]
    (cond complete-ms (if (> complete-ms end)
                        [town end]
                        [(farming/finish town citizen action complete-ms)
                         complete-ms])
          (and (= job :water) (nil? stage))
            (if (= here (:position well))
              [(join-well town citizen (assoc action :stage :fill) time) time]
              (if (< time end)
                (move-towards town citizen (:position well) time end)
                [town end]))
          (not= here position) (if (< time end)
                                 (move-towards town citizen position time end)
                                 [town end])
          :else
            (let [town (farming/remember town citizen field time)
                  state (farming/project (:field/state field) time)]
              [(if (and (not= job :inspect)
                        (farming/possible? state job)
                        (or (not= job :sow)
                            (farming-only? town)
                            (and (water/target town citizen here)
                                 (some #{(:crop action)}
                                       (economy/crop-order
                                         town
                                         citizen
                                         time
                                         (economy/hauling-hours town
                                                                citizen
                                                                well))))))
                 (let [ms (skills/farm-ms citizen job)
                       town (tools/work town
                                        citizen
                                        (skills/farm-skills job)
                                        (/ ms 3600000))
                       action (assoc action :complete-ms (+ time ms))]
                   (if (= :sow job)
                     (update-citizen
                       (if (farming-only? town)
                         town
                         (sales/record-start town citizen (:crop action) time))
                       citizen
                       {:citizen/action action,
                        :citizen/plantings (inc (:citizen/plantings citizen
                                                                    0))})
                     (change-action town action)))
                 (clear-action town)) time]))))

(defn- gather
  [town members time {:keys [walks], :as plan}]
  (let [walks (mapv (fn [member {:keys [from route], :as walk}]
                      (assoc walk
                        :arrival-ms (+ time
                                       (walking-ms town
                                                   member
                                                   (navigation/route-length
                                                     from
                                                     route)))))
                members
                walks)
        serve-ms (apply max (map :arrival-ms walks))
        action {:kind :breakfast,
                :started-ms time,
                :serve-ms serve-ms,
                :complete-ms (+ serve-ms
                                (if (>= (:household/bowls
                                          (household/purse town (first members))
                                          0)
                                        (count members))
                                  (* 12 60000)
                                  breakfast-ms))}
        household-id (:citizen/household (first members))]
    (d/db-with town
               (into [{:household/id household-id,
                       :household/breakfast (assoc (dissoc plan :walks)
                                              :members (mapv :db/id members)
                                              :serve-ms serve-ms)}]
                     (map (fn [member walk]
                            (cond-> {:db/id (:db/id member),
                                     :citizen/action (merge action walk)}
                              (:citizen/wake-ms member) (assoc :citizen/wake-ms
                                                          time)))
                       members
                       walks)))))

(defn- schedule-breakfast
  [town citizen time]
  (let [household-id (:citizen/household citizen)
        night (:night-ms (:citizen/sleep-outcome citizen))
        members (when (and night household-id)
                  (sort-by :citizen/id (household/members town household-id)))]
    (if-let [plan (when (and (< 1 (count members))
                             (every? (fn [{:citizen/keys [wake-ms sleep-outcome
                                                          action foraging]}]
                                       (and wake-ms
                                            (<= time wake-ms (+ time hour-ms))
                                            (= night (:night-ms sleep-outcome))
                                            (nil? action)
                                            (nil? foraging)))
                                     members))
                    (household/breakfast-target town citizen members))]
      (gather town members time plan)
      town)))

(defn- schedule-breakfasts
  [town start stop]
  (reduce (fn [town {:keys [e v]}]
            (if (<= start v stop)
              (schedule-breakfast town (d/entity town e) v)
              town))
    town
    (d/datoms town :aevt :citizen/wake-ms)))

(defn- breakfast-step
  [town citizen
   {:keys [from route started-ms arrival-ms position serve-ms complete-ms]} time
   end]
  (if (>= time complete-ms)
    [(d/db-with town [[:db/retract (:db/id citizen) :citizen/action]]) time]
    (let [until (cond-> (min end complete-ms)
                  (< time arrival-ms) (min arrival-ms)
                  (< time serve-ms) (min serve-ms))
          walked (:travelled (:citizen/action citizen) 0)
          remaining (if route (- (navigation/route-length from route) walked) 0)
          distance (if (>= until arrival-ms)
                     remaining
                     (min
                       remaining
                       (comfort/travel-distance town citizen (- until time))))
          town (if (pos? distance)
                 (first (comfort/travel town citizen distance))
                 town)
          here (if (>= until arrival-ms)
                 position
                 (navigation/walk from route (+ walked distance)))
          activity
            (if (< until serve-ms) :gathering-for-breakfast :eating-breakfast)]
      [(update-citizen
         town
         citizen
         (cond-> {:citizen/activity activity}
           (and route (< until arrival-ms)) (assoc :citizen/action
                                              (assoc (:citizen/action citizen)
                                                :travelled (+ walked distance)))
           (and route (>= until arrival-ms))
             (assoc :citizen/action
               (dissoc (:citizen/action citizen) :route :from :travelled))
           (not= here (:citizen/position citizen))
             (merge (sight town here citizen) {:citizen/position here})))
       until])))

(defn- cancel-breakfast
  [town members]
  (d/db-with
    town
    (mapcat (fn [citizen] [[:db/retract (:db/id citizen) :citizen/action]
                           [:db/add (:db/id citizen) :citizen/activity :idle]])
      members)))

(defn- serve-breakfast
  [town purse-id {:keys [members chest serve-ms], :as plan}]
  (let [town (d/db-with town [[:db/retract purse-id :household/breakfast]])
        residents (mapv #(d/entity town %) members)
        citizen (first residents)
        household-id (:citizen/household citizen)]
    (if chest
      (if-let [stocked (household/collect-breakfast town citizen plan)]
        (let [residents (mapv #(d/entity stocked %) members)
              meal (household/breakfast-target stocked
                                               (first residents)
                                               residents)]
          (if meal
            (gather stocked residents serve-ms meal)
            (cancel-breakfast stocked residents)))
        (cancel-breakfast town residents))
      (if-let [{:keys [served served-lots changes]} (household/breakfast-food
                                                      residents)]
        (let [places (map :citizen/action residents)
              missing (cond (not-any? :table places) :table
                            (not-every? :chair places) :chair)
              changes (mapv (fn [attrs citizen kcal portions]
                              (assoc (merge attrs
                                            (meal citizen portions serve-ms))
                                :citizen/energy-deadline-ms
                                  (food/replenish
                                    (supply/energy-deadline town citizen)
                                    kcal)))
                        changes
                        residents
                        served
                        served-lots)]
          (-> (reduce #(equipment/wear %1 %2 :bowl 1)
                      (d/db-with town changes)
                      residents)
              (household/record-shortage household-id
                                         missing
                                         (calendar-day serve-ms))
              (conversation/breakfast members serve-ms)))
        (cancel-breakfast town residents)))))

(defn- serve-breakfasts
  [town time]
  (reduce (fn [town {:keys [e v]}]
            (if (= time (:serve-ms v)) (serve-breakfast town e v) town))
    town
    (d/datoms town :aevt :household/breakfast)))

(defn- record-object-shortage
  [town citizen time]
  (if (and (:citizen/household citizen)
           (= :households (:town/scenario (d/entity town [:town/id :town]))))
    (let [kind (cond (>= time (thirst-time citizen time)) :well
                     (household/missing-storage?
                       town
                       citizen
                       (keep-for-work
                         town
                         citizen
                         time
                         (second (decision/reuse town citizen time decision))))
                       :chest
                     :else (economy/missing-workstation town citizen time))]
      (if kind
        (household/record-shortage town
                                   (:citizen/household citizen)
                                   kind
                                   (calendar-day time))
        town))
    town))

(defn- blocked-field?
  [town citizen time]
  (let [fields (:citizen/fields citizen)]
    (and (every? #(get-in % [:state :crop]) (vals fields))
         (let [room (household/room-geometry town)
               well
                 (water/target town citizen (:citizen/position citizen) room)]
           (and well
                (or (farming-only? town)
                    (seq (economy/crop-order
                           town
                           citizen
                           time
                           (economy/hauling-hours town citizen well)))))))))

(defn- report-category
  [citizen activity blocked-reason]
  (let [{:keys [complete-ms good fetch store deliver position
                waiting-for-site?]}
          (:citizen/action citizen)]
    (case activity
      :repair (if (= :work (get-in citizen [:citizen/action :phase]))
                :production
                :personal)
      :study (if (and (= :teaching (:citizen/activity citizen))
                      (:paid? (:citizen/action citizen)))
               :production
               :personal)
      :idle (if blocked-reason :blocked :idle)
      (:farm :craft :build-bed :build-object)
        (cond (or waiting-for-site? (water/waiting? (:citizen/action citizen)))
                :blocked
              complete-ms :production
              (and (= :craft activity) (= position (:citizen/position citizen)))
                :blocked
              :else :travel)
      (:shopping :collect :check-order)
        (if (= :materials (report/purchase-kind good)) :travel :personal)
      :fulfil :travel
      :household-stock
        (if (or store
                deliver
                (and fetch (= :materials (report/purchase-kind fetch))))
          :travel
          :personal)
      (:commission :buying-planks :buying-material :work-travel) :travel
      :personal)))

(defn- track-time
  [town citizen start end activity]
  (let [town
          (if (< start end) (begin-experience town citizen start activity) town)
        fields? (seq (:citizen/fields citizen))
        capacity? (and (< start end)
                       (:citizen/household citizen)
                       (or fields?
                           (some #(knowledge/known? citizen %)
                                 production/workstation-recipes)))
        managed-work? (and capacity? (household/managed? town citizen))
        blocked-reason
          (when (and capacity?
                     (= :idle activity)
                     (not (:citizen/restocking? citizen)))
            (or (when (and fields? (blocked-field? town citizen start)) :field)
                (economy/blocked-station town citizen start)))
        town (if (and (:citizen/household citizen) (< start end))
               (report/record-time
                 town
                 citizen
                 start
                 end
                 (if (:domestic (:citizen/action citizen))
                   :personal
                   (report-category citizen activity blocked-reason)))
               town)]
    (cond-> town
      (knowledge/known? citizen :carpentry)
        (workload/record-time
          citizen
          start
          end
          (case activity
            (:build-bed :build-object :buying-planks :buying-material) :busy
            :idle :idle
            :personal))
      managed-work? (growth/record-time
                      citizen
                      start
                      end
                      (case activity
                        (:farm :craft :shopping :collect :household-stock) :busy
                        :idle (or blocked-reason :idle)
                        :personal)))))

(defn- forage-batch [started time] (inc (quot (- time started) food/batch-ms)))

(def ^:private same-time-iteration-limit 100)

(defn- recent-action
  [action]
  (if (map? action)
    (select-keys action [:kind :activity :good :fetch :store :chest :quantity])
    action))

(defn- citizen-loop-failure
  [citizen time actions]
  (let [file (.toFile (files/workspace-path "logs/simulation-errors.log"))
        seconds (quot (civil-time-ms time) 1000)
        id (:citizen/id citizen)
        details {:citizen-loop true,
                 :citizen id,
                 :time-ms time,
                 :iterations (count actions),
                 :recent-actions (mapv recent-action (take-last 10 actions)),
                 :day (calendar-day time),
                 :clock (format "%02d:%02d:%02d"
                                (mod (quot seconds 3600) 24)
                                (mod (quot seconds 60) 60)
                                (mod seconds 60))}
        message (str (or (:citizen/name citizen) (name id))
                     " completed "
                     (count actions)
                     " iterations without advancing simulation time.")]
    (try (io/make-parents file)
         (spit file (str (pr-str details) "\n") :append true)
         (ex-info (str message " See " file) details)
         (catch Exception log-error
           (binding [*out* *err*] (prn details))
           (ex-info
             (str message " Could not write " file ". " (.getMessage log-error))
             details
             log-error)))))

(defn- trade-sight
  [town entity-id before]
  (let [moved (d/entity town entity-id)
        position (:citizen/position moved)]
    (if (= before position)
      town
      (update-citizen town
                      moved
                      (merge
                        (sight town position moved)
                        (household/leaving-home town moved before position))))))

(defn- prepare-work
  [town citizen time]
  (let [id (:db/id citizen)
        checked (record-object-shortage town citizen time)
        updated (construction/remember-plan checked (d/entity checked id))]
    (if (identical? town updated)
      [town citizen (work-choice town citizen time)]
      (let [current (d/entity updated id)]
        [updated current (decision/within updated current time work-choice)]))))

(defn- walk-needs
  [town citizen time]
  {:thirsty? (>= time (thirst-time citizen time)),
   :hungry? (>= time (supply/energy-deadline town citizen)),
   :sleep-due? (>= time (sleep-deadline citizen time))})

(defn- known-provisions
  [citizen walk]
  (into #{}
        (filter #(or (and (get-in walk [:needs :thirsty?]) (= :well (:kind %)))
                     (and (:sleep-walk? walk) (= :bed (:kind %)))
                     (and (= :seeking-food (:activity walk))
                          (= :forest (:kind %)))
                     (= (:citizen/home citizen) (:id %))
                     (household/storage? (:kind %))))
        (vals (:citizen/discovered-places citizen))))

(defn- at-home-supplies
  [town citizen]
  (when (household/at-home? town citizen)
    ;; Wearing shoes while walking changes their remaining life every step.
    (update (household/home-memory town citizen)
            :purse
            dissoc
            :household/items)))

(defn- next-opportunity
  "Recheck at a decision boundary without splitting movement for a possible trade."
  [town citizen time]
  (reduce min
    Long/MAX_VALUE
    (filter #(and % (< time %))
      (concat [(market/departure-check-ms town citizen time)
               (:citizen/clothing-until-ms citizen)
               (:citizen/preparing-until citizen)]
              (vals (:citizen/repair-retries citizen))
              (vals (:citizen/construction-retries citizen))
              (for [[_ suppliers] (:citizen/availability citizen)
                    [_ evidence] suppliers]
                (:wait-until evidence))
              (map (comp :ready-ms second) (supply/processing town citizen))))))

(defn- responsibilities
  [town citizen]
  [(into #{} (map :db/id) (:memory/_expecting citizen))
   (when (knowledge/known? citizen :carpentry)
     (:object (construction/assigned-order town citizen)))])

(defn- begin-walk
  [town citizen time activity target]
  (when (#{:seeking-water :seeking-food :going-home :exploring} activity)
    (let [needs (walk-needs town citizen time)
          walk {:activity activity,
                :target (dissoc target :choice),
                :sleep-walk? (and (= :going-home activity) (:sleep-due? needs)),
                :day (calendar-day time),
                :needs needs,
                :home (at-home-supplies town citizen),
                :deadline (reduce min
                            Long/MAX_VALUE
                            (filter #(< time %)
                              (farming/field-deadlines citizen)))}]
      (if (or (and (= activity :seeking-water)
                   (not= :work-travel (:purpose target)))
              (and (not (:citizen/household citizen))
                   (not (:looking-for target))))
        (assoc walk :provisions (known-provisions citizen walk))
        (assoc walk
          :contacts (trade/visible-contacts town citizen)
          :responsibilities (responsibilities town citizen)
          :opportunity-ms (next-opportunity town citizen time))))))

(defn- same-opportunities?
  [town citizen time walk learned?]
  (if (:provisions walk)
    (or (not (learned? :citizen/discovered-places))
        (= (:provisions walk) (known-provisions citizen walk)))
    (and (< time (:opportunity-ms walk))
         (not-any? learned?
                   [:citizen/discovered-places :citizen/availability
                    :citizen/trade-memory :citizen/fields
                    :citizen/production-plans])
         (= (:responsibilities walk) (responsibilities town citizen))
         (= (:contacts walk) (trade/visible-contacts town citizen)))))

(defn- resume-walk
  [town citizen time end]
  (when-let [walk (:citizen/walk citizen)]
    (let [point (get-in walk [:target :position])
          here (:citizen/position citizen)
          id (:db/id citizen)
          ;; Compare observation times without copying the citizen's map
          ;; into each walk.
          started (:tx (d/find-datom town :eavt id :citizen/walk))
          learned? #(> (:tx (d/find-datom town :eavt id %) 0) started)]
      (when (and (= (:activity walk) (:citizen/activity citizen))
                 (not= point here)
                 (not (and (nil? (:kind (:target walk)))
                           (not= :going-home (:activity walk))
                           (contains? (:citizen/explored-regions citizen)
                                      point)))
                 (= (:day walk) (calendar-day time))
                 (< time (:deadline walk))
                 (= (:needs walk) (walk-needs town citizen time))
                 (if-let [home (at-home-supplies town citizen)]
                   (= (:home walk) home)
                   true)
                 (not-any? learned?
                           [:citizen/inventory :citizen/last-conversations
                            :citizen/knowledge])
                 (or (not (:sleep-walk? walk))
                     (= (:citizen/occupied-beds citizen #{})
                        (household/occupied-beds town citizen time)))
                 (same-opportunities? town citizen time walk learned?))
        (if (= time end)
          walk
          (when-let [route (navigation/route (household/room-geometry town)
                                             here
                                             point)]
            (assoc walk :route route)))))))

(defn- choose-task
  [town citizen time]
  (let [entity-id (:db/id citizen)
        position (:citizen/position citizen)
        idle-until-ms (:citizen/idle-until-ms citizen)
        town (if (:citizen/walk citizen)
               (d/db-with town [[:db/retract entity-id :citizen/walk]])
               town)
        well (when (and (knowledge/known? citizen :water)
                        (>= time (thirst-time citizen time)))
               (drink-target town citizen position))
        leaving-home? (and (= :well (:kind well))
                           (household/at-home? town citizen))
        town (if (and well (not leaving-home?)) town (eat town citizen time))
        town (update-restocking town (d/entity town entity-id))
        town (planning/reconcile town (d/entity town entity-id) time)
        town (if (hiring/on-duty? citizen time)
               (hiring/read-orders town (d/entity town entity-id) time)
               town)
        citizen (d/entity town entity-id)
        [town citizen [activity target problems]]
          (if well
            [town citizen
             (if-let [target (when leaving-home?
                               (household/stock-target town citizen))]
               [(:activity target) target]
               [:seeking-water well])]
            (decision/within town citizen time prepare-work))
        ;; Losing sight of an occupied bed on the way home is not evidence
        ;; that it has become free.
        town
          (if (and (= :going-home activity)
                   (>= time (sleep-deadline citizen time)))
            (let [occupied (household/occupied-beds town citizen time)]
              (if (or (seq occupied) (:citizen/occupied-beds citizen))
                (update-citizen town citizen {:citizen/occupied-beds occupied})
                town))
            town)
        choice (:choice target)
        town (if choice
               (update-citizen town citizen {:citizen/leisure choice})
               town)
        town (if (= :market (:kind target))
               town
               (market/finish-trip town citizen time))
        town (if (:jug-owner target)
               (d/db-with town [[:db/retract entity-id :citizen/paused-jug]])
               (planning/start town citizen activity target time))
        tx (when (seq problems)
             (mapcat (fn [{:keys [type good cause]}]
                       (when (pos? (goods/pack-space citizen good))
                         (questions/raise citizen type good time cause)))
               problems))
        town (if (seq tx) (d/db-with town tx) town)
        town (if (and idle-until-ms (not= :idle activity))
               (d/db-with town
                          [[:db/retract entity-id :citizen/idle-until-ms]
                           [:db/retract entity-id :citizen/idle-since-ms]])
               town)]
    [town citizen activity target]))

(defn- waiting-past?
  [town citizen action end]
  (case (:kind action)
    :craft (and (not (:project? action)) (> (or (:complete-ms action) 0) end))
    :market (and (= (:citizen/position citizen) (:position action))
                 (< end (:close-ms action))
                 (< end (or (:complete-ms action) (:open-ms action)))
                 (not (urgent? town citizen end)))
    false))

(defn- order-step
  [town citizen action time end]
  (let [selling? (= :fulfil (:kind action))
        order (advance/order town (:order action))
        stop (min (next-decision town citizen time end)
                  (sleep-deadline citizen time)
                  (if selling? (:deadline-ms order) end))
        clear (delay [(d/db-with town
                                 [[:db/retract (:db/id citizen)
                                   :citizen/action]]) time])]
    (cond
      (or (urgent? town citizen time)
          (and selling?
               (or (not= :active (:status order))
                   (>= time (:deadline-ms order)))))
        @clear
      (not selling?) (advance/visit town citizen action time stop move-towards)
      (= (:citizen/position citizen) (:position action))
        [(advance/fulfil town
                         citizen
                         action
                         time
                         (economy/production-context town citizen time)) time]
      :else (let [[moved until]
                    (move-towards town citizen (:position action) time stop)]
              (if (and (< time stop) (identical? moved town))
                @clear
                [moved until])))))

(defn- advance-citizen
  [town entity-id start end & [boundary origin pending]]
  (loop [town town
         time start
         instant-actions []]
    (let [{:citizen/keys [position wake-ms foraging action idle-until-ms],
           :as citizen}
            (d/entity town entity-id)
          practice-change (skills/sync-practice town citizen time)]
      ;; A participant may finish waiting or change direction mid-walk.
      (when (and origin (< start time end) (empty? instant-actions))
        (vswap! pending update-in [:changes entity-id] #(or % time)))
      (when (= (count instant-actions) same-time-iteration-limit)
        (throw (citizen-loop-failure citizen time instant-actions)))
      (cond
        practice-change (recur practice-change time instant-actions)
        (and (get-in citizen [:citizen/leisure :prior-contact-ms])
             (or action wake-ms (not idle-until-ms) (<= idle-until-ms time)))
          (recur (leisure/finish town citizen time) time instant-actions)
        (and wake-ms (< time wake-ms))
          (let [town (track-time town citizen time (min end wake-ms) :sleeping)]
            (if (<= wake-ms end) (recur town wake-ms []) town))
        wake-ms (let [learned (learning/finish town (:citizen/id citizen))
                      awake (d/db-with
                              (begin-experience learned
                                                (d/entity learned entity-id)
                                                time
                                                :idle)
                              [[:db/retract entity-id :citizen/wake-ms]])]
                  (recur (trade/wake awake (d/entity awake entity-id))
                         time
                         (conj instant-actions :wake)))
        (and (:citizen/stopped-to-talk? citizen)
             (not (urgent? town citizen time)))
          (track-time town citizen time end :talking)
        (and origin
             (> time start)
             (= :trade (:kind action))
             (not (:market? action)))
          (do (if (< time end)
                (vswap! boundary #(min (or % time) time))
                (vswap! pending update :buyers conj entity-id))
              town)
        action
          (let [[next-town next-time]
                  (case (cond (:jug-owner action) :estate-jug
                              (water/draw? action) :draw
                              (:market? action) :market-trade
                              :else (:kind action))
                    :trade
                      (economy/trade-step town citizen action time end origin)
                    :market-trade
                      (market-trade-step town citizen action time end)
                    :market (market-step town citizen action time end)
                    :draw (draw-step town citizen action end)
                    :estate-jug (estate-jug-step town citizen action time end)
                    :commission (commissioning/approach
                                  town
                                  citizen
                                  action
                                  time
                                  (next-decision town citizen time end)
                                  move-towards
                                  urgent?)
                    :recruit (hiring/approach
                               town
                               citizen
                               action
                               time
                               (next-decision town citizen time end)
                               move-towards
                               urgent?)
                    :hiring-talk [town end]
                    (:experiment-trip :study-trip)
                      (instruction/approach town
                                            citizen
                                            action
                                            time
                                            end
                                            move-towards
                                            urgent?
                                            economy/experiment-location)
                    (:water-run :work-water)
                      (jug-step town citizen action time end)
                    :craft (craft-step town citizen action time end)
                    :study [town end]
                    :breakfast (breakfast-step town citizen action time end)
                    :repair
                      (repairs/step town citizen action time end move-towards)
                    :farm (farm-step town citizen action time end)
                    (:build-bed :build-object)
                      (construction/step
                        town
                        citizen
                        action
                        time
                        end
                        move-towards
                        (construction-break town citizen action))
                    (:fulfil :check-order)
                      (order-step town citizen action time end)
                    :household-stock
                      (if (= position (:position action))
                        [(if (or (:commission action)
                                 (and (:fetch action)
                                      (when-let [order
                                                   (construction/assigned-order
                                                     town
                                                     citizen)]
                                        (contains?
                                          (construction/required-materials
                                            town
                                            order)
                                          (:fetch action)))))
                           (construction/fetch-materials town
                                                         citizen
                                                         action
                                                         time)
                           (household/transfer town citizen action)) time]
                        (let [[moved until] (move-towards town
                                                          citizen
                                                          (:position action)
                                                          time
                                                          end)]
                          (if (and (< time end) (identical? moved town))
                            [(d/db-with town
                                        [[:db/retract entity-id
                                          :citizen/action]]) time]
                            [moved until])))
                    (economy/step town citizen action time end move-towards))
                next-town (if (= :trade (:kind action))
                            (trade-sight next-town entity-id position)
                            next-town)
                next-town
                  (planning/complete-action town next-town citizen next-time)]
            ;; Turns may start or be cancelled between scheduled deadlines.
            ;; Replay both parties to the first change before crediting
            ;; time.
            (when (and boundary
                       (#{:recruit :commission} (:kind action))
                       (not (:arrived? action))
                       (get-in (d/entity next-town entity-id)
                               [:citizen/action :arrived?]))
              (vswap! boundary #(min (or % next-time) next-time)))
            (when (and boundary
                       (= :trade (:kind action))
                       (not= (boolean (:next-turn action))
                             (boolean (get-in (d/entity next-town entity-id)
                                              [:citizen/action :next-turn]))))
              (vswap! boundary #(min (or % next-time) next-time)))
            (if (and (= time end) (identical? next-town town))
              town
              (let [tracked (track-time
                              next-town
                              citizen
                              time
                              next-time
                              (cond (< time (:ordered-ms action time)) :idle
                                    (or (and (= :collect (:kind action))
                                             (= :planks (:good action)))
                                        (= :planks (:fetch action)))
                                      :buying-planks
                                    (= :trade (:kind action)) (:activity action)
                                    :else (:kind action)))]
                ;; A zero-time pass still resolves arrivals, interruptions
                ;; and negotiation turns at the boundary.
                (if (and (= next-time end)
                         (identical? next-town town)
                         (waiting-past? town citizen action end))
                  tracked
                  (recur tracked
                         next-time
                         (if (= time next-time)
                           (conj instant-actions action)
                           []))))))
        foraging
          (let [[forest-id started] foraging
                batch (forage-batch started time)
                next-time (+ started (* batch food/batch-ms))
                town
                  (track-time town citizen time (min end next-time) :foraging)]
            (if (<= next-time end)
              (recur (if (< (goods/pack-space citizen :roots)
                            (goods/weight food/harvest))
                       (d/db-with town
                                  [[:db/retract entity-id :citizen/foraging]])
                       (harvest town
                                citizen
                                forest-id
                                next-time
                                (= batch 1)
                                (= next-time (+ started food/block-ms))))
                     next-time
                     [])
              town))
        (and idle-until-ms (< time idle-until-ms))
          (let [outing (leisure/active citizen)
                destination (:position outing)
                town (begin-experience town citizen time :idle)
                town (if (zero? (mod (civil-time-ms time) day-ms))
                       (track-time town citizen time idle-until-ms :idle)
                       town)]
            (cond (and (or (:place outing) (:citizen/company citizen))
                       (interrupt-outing? town citizen time))
                    (recur (d/db-with
                             town
                             [[:db/retract entity-id :citizen/idle-until-ms]
                              [:db/retract entity-id :citizen/idle-since-ms]])
                           time
                           instant-actions)
                  (and destination
                       (not (:arrived-ms outing))
                       (= position destination))
                    (recur (leisure/arrive town (d/entity town entity-id) time)
                           time
                           instant-actions)
                  (and destination (not (:arrived-ms outing)) (< time end))
                    (let [[moved until] (move-towards town
                                                      citizen
                                                      destination
                                                      time
                                                      (min end idle-until-ms))]
                      (recur moved until []))
                  (<= idle-until-ms end) (recur town idle-until-ms [])
                  :else town))
        ;; Publish every carpenter's rate together before any midnight
        ;; quotes.
        (and (= time end)
             (< start end)
             (zero? (mod (civil-time-ms end) day-ms)))
          town
        :else
          (let [walk (resume-walk town citizen time end)
                [town citizen activity target]
                  (if walk
                    [town citizen (:activity walk) (:target walk)]
                    (choose-task town citizen time))
                choice (:choice target)
                deadline (next-decision town citizen time end)
                destination (:position target)]
            (cond
              (= :idle activity)
                (let [until
                        (next-decision town citizen time (+ time idle-wait-ms))
                      town (update-citizen
                             town
                             citizen
                             {:citizen/activity
                                (if (:place choice) :walking :idle),
                              :citizen/idle-since-ms time,
                              :citizen/idle-until-ms until})
                      town (track-time town
                                       (d/entity town entity-id)
                                       time
                                       until
                                       :idle)]
                  ;; Resolve invitations before either participant starts
                  ;; walking.
                  (when (and boundary choice)
                    (vswap! boundary #(min (or % time) time)))
                  (recur town time (conj instant-actions :idle)))
              (= :market (:kind target))
                (recur (if (:complete-ms target)
                         (update-citizen town
                                         citizen
                                         {:citizen/action (assoc target
                                                            :started-ms time),
                                          :citizen/activity :at-market})
                         (market/depart town citizen target time))
                       time
                       (conj instant-actions :market))
              (#{:repair :farm :trade :dress :craft :install-ware :water-run
                 :recruit :commission :work-water :abandon :take-water
                 :household-stock :fulfil :check-order :build-bed :build-object}
               (:kind target))
                (recur (update-citizen town
                                       citizen
                                       {:citizen/action (assoc target
                                                          :started-ms time),
                                        :citizen/activity activity})
                       time
                       (conj instant-actions :decide))
              (and destination (= position destination))
                (if (:outcome target)
                  (update-citizen town citizen {:citizen/sleep-arrival-ms time})
                  (recur (arrive town citizen target time)
                         time
                         (conj instant-actions activity)))
              (and destination (< time deadline))
                (let [task (or walk
                               (begin-walk town citizen time activity target))
                      deadline (min deadline (:deadline task Long/MAX_VALUE))
                      town (if walk
                             town
                             (update-citizen
                               town
                               citizen
                               (cond-> {:citizen/activity activity}
                                 task (assoc :citizen/walk task))))
                      [moved next-time]
                        (if walk
                          (move-towards town
                                        citizen
                                        destination
                                        time
                                        deadline
                                        (:route walk))
                          (move-towards town citizen destination time deadline))
                      here (:citizen/position (d/entity moved entity-id))
                      tracked (track-time moved
                                          citizen
                                          time
                                          next-time
                                          (or (:purpose target) activity))]
                  ;; Let other residents advance before reconsidering work.
                  ;; An urgent walker may have just spotted a resource.
                  (if (and (= next-time end)
                           (not= next-time (:deadline task))
                           (not= position here)
                           (not= destination here)
                           (not (urgent? moved citizen end)))
                    tracked
                    (recur tracked
                           next-time
                           (if (= time next-time)
                             (conj instant-actions activity)
                             []))))
              (< time deadline)
                (recur (track-time town citizen time deadline activity)
                       deadline
                       [])
              :else
                (update-citizen town citizen {:citizen/activity activity})))))))

(defn- commit-sleep-arrivals
  [town arrivals]
  (reduce (fn [town {:keys [e v]}]
            (let [town (d/db-with town
                                  [[:db/retract e :citizen/sleep-arrival-ms]])
                  citizen (d/entity town e)
                  home (get (:citizen/discovered-places citizen)
                            (:citizen/home citizen))
                  target (household/sleep-target town citizen v home)]
              (if (= (:citizen/position citizen) (:position target))
                (arrive town citizen target v)
                (update-citizen town citizen {:citizen/activity :going-home}))))
    town
    arrivals))

(defn- finish-trade-movement
  [town moved {:keys [buyers changes]} start stop boundary]
  (let [room (household/room-geometry moved)
        pending (volatile! (set buyers))
        ;; Sellers can be following another seller. Mark the buyer first
        ;; so mutual negotiations cannot recurse indefinitely.
        follow
          (fn follow [db id]
            (if-not (contains? @pending id)
              db
              (let [buyer (d/entity db id)
                    {:keys [seller next-turn]} (:citizen/action buyer)]
                (vswap! pending disj id)
                (if-not next-turn
                  db
                  (let [target (:db/id (d/entity db [:citizen/id seller]))
                        db (follow db target)
                        destination (:citizen/position (d/entity db target))]
                    (if (= destination
                           (:citizen/position (d/entity town target)))
                      db
                      (->
                        (trade/follow db buyer room destination (- stop start))
                        (trade-sight id (:citizen/position buyer)))))))))
        followed (reduce follow moved buyers)]
    (doseq [id buyers]
      (when-let [at (trade/contact-change town
                                          followed
                                          room
                                          id
                                          start
                                          stop
                                          changes)]
        (vswap! boundary #(min (or % at) at))))
    (if (< (or @boundary stop) stop)
      followed
      (reduce #(advance-citizen %1 %2 stop stop boundary) followed buyers))))

(defn- advance-to-event
  [town citizens start end]
  (let [;; A draw can start only after all arrivals at that instant are
        ;; known.
        arrival (fn [snapshot]
                  (first (sort (for [{:keys [e v]} (draws snapshot)
                                     :let [at (:queued-ms v)]
                                     :when (and at
                                                (not= at
                                                      (:queued-ms
                                                        (:citizen/action
                                                          (d/entity town e)))))]
                                 at))))
        walk (fn [stop]
               (let [boundary (volatile! nil)
                     pending (volatile! {:buyers []})
                     origin (when (< start stop) town)
                     moved (reduce #(advance-citizen %1
                                                     %2
                                                     start
                                                     stop
                                                     boundary
                                                     origin
                                                     pending)
                             (schedule-breakfasts town start stop)
                             citizens)
                     snapshot (if (and (seq (:buyers @pending))
                                       (<= stop (or @boundary stop)))
                                (finish-trade-movement town
                                                       moved
                                                       @pending
                                                       start
                                                       stop
                                                       boundary)
                                moved)]
                 [snapshot @boundary]))
        arrivals (fn [snapshot]
                   (sort-by
                     (juxt :v :e)
                     (d/datoms snapshot :aevt :citizen/sleep-arrival-ms)))]
    ;; Movement order must not delay another citizen's sleep or a
    ;; negotiation interrupting a conversation.
    (loop [stop end]
      (let [[snapshot interaction] (walk stop)
            pending (arrivals snapshot)
            earliest (some->> [(:v (first pending)) interaction
                               (arrival snapshot)
                               (woodland/first-check town snapshot start)]
                              (keep identity)
                              seq
                              (apply min))
            serving (reduce (fn [boundary {:keys [v]}]
                              (min boundary (:serve-ms v)))
                      stop
                      (d/datoms snapshot :aevt :household/breakfast))]
        (cond (< serving stop) (recur serving)
              (nil? earliest) [snapshot stop]
              (= earliest stop) [(commit-sleep-arrivals snapshot pending) stop]
              (> earliest start) (recur earliest)
              :else
                (let [[snapshot-at-start immediate-contact] (walk start)
                      immediate (arrivals snapshot-at-start)]
                  (if (or (seq immediate)
                          immediate-contact
                          (arrival snapshot-at-start)
                          (woodland/first-check town snapshot-at-start start))
                    [(commit-sleep-arrivals snapshot-at-start immediate) start]
                    ;; An action can resolve differently when its slice
                    ;; shrinks.
                    (if (> stop (inc start))
                      (recur (if interaction
                               (+ start (quot (- stop start) 2))
                               (inc start)))
                      [(commit-sleep-arrivals snapshot pending) stop]))))))))

(defn- interactions
  [town time]
  (-> town
      (company/reconcile time free-for-market?)
      (engagement/sync-partners time)))

(defn- advance-slice
  [town citizens start end]
  (let [scheduled (instruction/schedule town
                                        citizens
                                        start
                                        urgent?
                                        economy/experiment-location)
        town
          (if (identical? town scheduled) town (interactions scheduled start))
        end (reduce (fn [limit {:keys [v]}] (min limit (:complete-ms v limit)))
              (instruction/deadline town start end)
              (draws town))
        end (reduce (fn [limit {:keys [v]}]
                      (if (< start v) (min limit v) limit))
              end
              (d/datoms town :aevt :citizen/wake-ms))
        ;; A later departure must not erase a sale due earlier in this
        ;; slice.
        buyers (when (seq (d/datoms town :aevt :citizen/market))
                 (for [{:keys [e v]} (d/datoms town :aevt :citizen/action)
                       :when (and (:market? v) (:next-turn v))]
                   [e (:next-turn v)]))
        end (reduce (fn [stop {:keys [e v]}]
                      (let [turn (:next-turn v)
                            stop (if (and turn (< start turn))
                                   (min stop turn)
                                   stop)]
                        (if (= :hiring-talk (:kind v))
                          (next-decision town (d/entity town e) start stop)
                          stop)))
              end
              (d/datoms town :aevt :citizen/action))
        citizens (if (seq buyers)
                   (let [active (set (map first buyers))]
                     (concat (filter active citizens) (remove active citizens)))
                   citizens)
        active (conversation/active town)
        end (advance/deadline town (company/deadline town start end))
        end (conversation/deadline town active start end false next-decision)
        [snapshot stop] (household/with-movement-room-geometry
                          town
                          #(advance-to-event town citizens start end))
        midnight? (and (> stop start) (zero? (mod (civil-time-ms stop) day-ms)))
        ;; Midnight defers decisions until rates are published. Collect
        ;; those arrivals at the same instant before breaking any ties.
        served (cond-> (instruction/finish (serve-breakfasts snapshot stop)
                                           stop)
                 (not midnight?) (start-draws stop))
        served (hiring/progress served stop urgent?)
        served (commissioning/progress served stop urgent?)
        served (advance/expire served stop)
        served (availability/restocks town served stop)
        town (if (and (> stop start) (not midnight?))
               (conversation/advance served active stop urgent?)
               (conversation/progress-active served active stop urgent?))
        town (cond-> town
               (and (> stop start)
                    (zero? (mod stop instruction/interval))
                    (or (>= (:town/expansion (d/entity town [:town/id :town]) 0)
                            3)
                        (seq (d/datoms town :aevt :household/candles))
                        (seq (d/datoms town :aevt :flock/state))))
                 (benefits/observe stop)
               midnight? (-> (equipment/age-clothing stop)
                             (commitments/expire stop)
                             (workload/finish-day stop)
                             (growth/finish-day stop)
                             (tax/finish-day (dec (calendar-day stop)))
                             (report/finish-day stop)
                             (volumes/finish-day stop)))]
    (if midnight?
      ;; Offer new conversations only once the next drawer is known.
      (let [[settled _] (advance-slice town citizens stop stop)]
        [(interactions (conversation/advance settled [] stop urgent?) stop)
         stop])
      [(interactions town stop) stop])))

(defn- migrate-food
  [town citizens start]
  (if (:town/food-start-ms (d/entity town [:town/id :town]))
    town
    (let [town (d/db-with town
                          [{:town/id :town, :town/food-start-ms start}
                           world/forest])
          forest-position (:place/position world/forest)
          region (nearest forest-position
                          (map :center (exploration/regions town)))]
      (reduce (fn [town id]
                (let [{:citizen/keys [position explored-regions], :as citizen}
                        (d/entity town id)]
                  (update-citizen town
                                  citizen
                                  (if (navigation/visible? position
                                                           forest-position)
                                    (sight town position citizen)
                                    {:citizen/explored-regions
                                       (disj explored-regions region)}))))
        town
        citizens))))

(defn- migrate-citizens
  [town citizens start]
  (let [homes (into {} world/initial-homes)
        changes
          (for [entity-id citizens
                :let [{:citizen/keys [id home thirsty? profession skills
                                      knowledge action],
                       :as citizen}
                        (d/entity town entity-id)
                      missing-jug (when (and (= :water-run (:kind action))
                                             (#{:fill :full} (:stage action)))
                                    (let [purse (jug-purse town citizen)]
                                      (when-not (:household/jug-away? purse)
                                        (:db/id purse))))]
                :when (or missing-jug
                          (some? thirsty?)
                          (and profession
                               (or (nil? skills)
                                   (nil? knowledge)
                                   (and (:forage knowledge)
                                        (not (:gather-firewood knowledge))))))
                :let [original-home (homes id)]]
            (cond-> []
              missing-jug (conj [:db/add missing-jug :household/jug-away? true])
              (and profession
                   (:forage knowledge)
                   (not (:gather-firewood knowledge)))
                (conj [:db/add entity-id :citizen/knowledge
                       (merge (select-keys (knowledge/initial profession)
                                           [:gather-firewood :firewood])
                              knowledge)]
                      [:db/add entity-id :citizen/skills
                       (merge (select-keys (skills/initial profession)
                                           [:splitting])
                              skills)])
              (and profession (nil? knowledge))
                (conj [:db/add entity-id :citizen/knowledge
                       (knowledge/initial profession)])
              (and profession (nil? skills))
                (conj [:db/add entity-id :citizen/skills
                       (skills/initial profession)])
              (some? thirsty?) (conj [:db/retract entity-id :citizen/thirsty?]
                                     [:db/add entity-id :citizen/hydration
                                      (hydration citizen start)])
              (and (some? thirsty?)
                   (nil? home)
                   original-home
                   (= :home
                      (:place/kind (d/entity town [:place/id original-home]))))
                (conj [:db/add entity-id :citizen/home original-home])))]
    (if (seq changes) (d/db-with town (into [] cat changes)) town)))

(defn make-thirsty
  [town citizen]
  (let [id [:citizen/id citizen]
        town (migrate-citizens town [id] (time-ms town))]
    (d/db-with town
               [[:db/retract id :citizen/idle-until-ms]
                [:db/retract id :citizen/idle-since-ms]
                [:db/add id :citizen/hydration
                 [thirsty-water-ml (time-ms town)]]])))

(defn- waiting-until
  [town start
   {:citizen/keys [wake-ms action foraging idle-until-ms activity],
    :as citizen}]
  (cond wake-ms wake-ms
        action
          (case (:kind action)
            (:build-bed :build-object)
              (min (:complete-ms action start)
                   (or (construction-break town citizen action) Long/MAX_VALUE))
            (:study :farm) (:complete-ms action start)
            :craft (or (project-break town citizen action)
                       (:complete-ms action start))
            :breakfast (if (<= (:arrival-ms action) (:serve-ms action) start)
                         (:complete-ms action)
                         start)
            start)
        foraging (let [[_ since] foraging]
                   (+ since (* (forage-batch since start) food/batch-ms)))
        (= :walking activity) start
        idle-until-ms idle-until-ms
        :else start))

(defn- quiet-until
  [town start]
  (when (and (empty? (d/datoms town :aevt :household/breakfast))
             (empty? (d/datoms town :aevt :citizen/sleep-arrival-ms))
             (not-any? #(> (:ordered-ms (:v %) 0) start)
                       (concat (d/datoms town :aevt :household/order)
                               (d/datoms town :aevt :household/bed-order))))
    (let [midnight (+ start (- day-ms (mod (civil-time-ms start) day-ms)))]
      (reduce (fn [limit citizen]
                (let [until (waiting-until town start citizen)]
                  (if (<= until start) (reduced start) (min limit until))))
        (conversation/deadline
          town
          (conversation/active town)
          start
          (instruction/deadline
            town
            start
            (company/deadline
              town
              start
              (advance/deadline town (min midnight (+ start quiet-window-ms)))))
          true
          next-decision)
        (entities town :citizen/id)))))

(defn- advance-residents
  [town start end]
  (let [citizens (mapv :db/id (entities town :citizen/id))]
    (loop [town (-> town
                    (caravan/sync-visit start)
                    memory/with-schema
                    (advance/expire start)
                    world/with-workstations
                    (household/migrate-furniture-grid citizens)
                    (migrate-citizens citizens start)
                    (migrate-food citizens start)
                    (release-invalid-draws start)
                    (start-draws start)
                    ;; Direct town edits can interrupt a conversation
                    ;; before either participant spends another tick
                    ;; talking.
                    (conversation/progress-active (conversation/active town)
                                                  start
                                                  urgent?)
                    (interactions start))
           time start]
      (if (= time end)
        town
        (let [[next-town next-time]
                (advance-slice
                  (learning/drain town)
                  citizens
                  time
                  (min end
                       (caravan/deadline time (+ time max-step-ms))
                       (+ time (- day-ms (mod (civil-time-ms time) day-ms)))))]
          ;; Sampling a tentative walk or splitting a slice can change
          ;; handoffs.
          (recur (cond-> (caravan/sync-visit next-town next-time)
                   (< (quot time 1000) (quot next-time 1000)) (gathering/sample
                                                                next-time))
                 next-time))))))

;; Only the exact snapshot returned by a quiet step can reuse its decisions.
(def ^:private quiet-clock (atom nil))

(defn advance
  "Advance the simulation by a nonnegative integer number of milliseconds."
  [town elapsed-ms]
  {:pre [(nat-int? elapsed-ms)]}
  (if (zero? elapsed-ms)
    town
    (let [start (time-ms town)
          end (+ start elapsed-ms)
          full-step? (= elapsed-ms max-step-ms)
          [cached until] (when full-step? @quiet-clock)
          waiting? (and (identical? town cached) (< end until))
          snapshot (if waiting?
                     (learning/drain town)
                     (advance-residents town start end))
          result (d/db-with snapshot
                            [[:db/add [:town/id :town] :town/time-ms end]])]
      (when (and full-step? (identical? town snapshot))
        (when-let [deadline (if waiting?
                              until
                              (some->> (quiet-until town start)
                                       (caravan/deadline start)))]
          (when (< end deadline) (reset! quiet-clock [result deadline]))))
      result)))

(defn tick
  "Advance the simulation one interval."
  [town]
  (advance town interval-ms))
