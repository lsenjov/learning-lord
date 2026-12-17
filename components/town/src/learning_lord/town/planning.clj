(ns learning-lord.town.planning
  (:require [learning-lord.town.economy :as economy]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.questions :as questions]
            [datascript.core :as d]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.water :as water]))

(defn- essentials
  [town citizen]
  (let [purse (household/purse town citizen)
        members (count (household/members town (:citizen/household citizen)))
        target (* 4800 members)
        missing (household/food-needed town citizen)
        ml (:household/water-ml purse 0)]
    (cond-> []
      (and (:household/jug? purse) (< ml (min water/capacity (* members 600))))
        (conj {:goal :water,
               :title "Fill the jug",
               :intent "refill the water jug",
               :reason "There isn't enough water for everyone to have a drink.",
               :progress (str ml " ml left"),
               :target water/capacity})
      (or (> missing (/ target 2))
          (and (:household/restocking? purse) (pos? missing)))
        (conj {:goal :food,
               :title "Restock food",
               :intent "bring home more food",
               :reason "We're running low on food.",
               :progress (str (- target missing) " of " target " kcal"),
               :target target}))))

(defn- needs-clothes?
  [person time]
  (and (goods/clothing-due? (:citizen/clothing-until-ms person) time)
       (zero? (get (:citizen/inventory person) :garment 0))))

(defn- supplies
  [town people time]
  (let [person (first people)
        members (count (household/members town (:citizen/household person)))
        stored (household/storage-total town person :chest/inventory)
        wearers (mapv :citizen/id (filter #(needs-clothes? % time) people))]
    (concat (when (> (count wearers) (get stored :garment 0))
              [{:goal :garment,
                :task :clothing,
                :wearers wearers,
                :title "Replace worn clothing",
                :intent "get us some fresh clothes",
                :reason "Our clothes are wearing out.",
                :target (count wearers)}])
            (for [good (household/ware-needs town person)]
              (if (= good :bowl)
                {:goal good,
                 :task :ware,
                 :title "Get bowls",
                 :intent "get more bowls",
                 :reason "We don't have a bowl each.",
                 :target members}
                {:goal good,
                 :task :ware,
                 :title "Get a water jug",
                 :intent "get a water jug",
                 :reason "We have nowhere to keep drinking water.",
                 :target 1}))
            (for [member people
                  q (sort-by :db/id (questions/active member))
                  :let [cause (peek (:question/causes q))
                        good (:question/good q)
                        target (:question/target-stock q)]
                  :when (and (= :production (:purpose cause))
                             (> target
                                (get (household/stock town member) good 0)))
                  :let [label (speech/goods good target)]]
              {:goal good,
               :task :material,
               :title (str "Restock " label),
               :intent (str "bring home more " label),
               :reason (str "We're short of " label " for work."),
               :target target,
               :requester (:citizen/id member)}))))

(defn- stock-target
  [town {:keys [goal target wearers requester]} time]
  (cond wearers (count (filter #(needs-clothes? (d/entity town [:citizen/id %])
                                                time)
                         wearers))
        requester (max 0
                       (- target
                          (get (:citizen/inventory
                                 (d/entity town [:citizen/id requester]))
                               goal
                               0)))
        :else target))

(defn- supply-choice
  [town person {:keys [goal task], :as spec} time mode]
  (if (= :ware task)
    (let [quantity (if (= :bowl goal)
                     (- (:target spec)
                        (:household/bowls (household/purse town person) 0))
                     1)]
      (when (and (pos? quantity)
                 (some #{goal} (household/ware-needs town person)))
        (economy/ware-choice town
                             person
                             time
                             goal
                             (if (= mode :bid) quantity 1))))
    (let [target (stock-target town spec time)
          needed (- target
                    (get (household/storage-total town person :chest/inventory)
                         goal
                         0))]
      (when (pos? needed)
        (let [requester? (= (:requester spec) (:citizen/id person))
              held (get (:citizen/inventory person) goal 0)]
          (cond (and (pos? held)
                     (if (= mode :bid)
                       (and (not requester?) (>= held needed))
                       (or (not requester?)
                           (zero? (goods/pack-space person goal)))))
                  (when-let [delivery
                               (household/delivery town person goal needed)]
                    {:action delivery})
                :else (economy/domestic-choice
                        town
                        person
                        time
                        goal
                        (if requester? (:target spec) target))))))))

(defn work
  [town person time]
  (when (seq (:memory/_expecting person))
    (some (fn [plan]
            (let [{:keys [task goal], :as spec} (:commitment/spec plan)]
              (when task
                (when-let [action
                             (:action
                               (supply-choice town person spec time :work))]
                  (cond-> (assoc action :responsibility goal)
                    (= task :material) (dissoc :domestic)
                    (not= task :material) (assoc :domestic goal))))))
          (plans/assigned town person))))

(defn- journey
  [town person position]
  (let [room (household/room-geometry town)
        home (household/home-point town person)]
    (when (and home position)
      (let [distance (+ (navigation/path-distance room
                                                  (:citizen/position person)
                                                  position)
                        (navigation/path-distance room position home))]
        (when (< distance ##Inf) (/ distance (* 1.4 3600)))))))

(defn- shopping
  [town person action]
  (when (= :trade (:kind action))
    (when-let [hours (journey town person (:position action))]
      {:hours (+ hours (/ (* 6 trade/turn-ms) 3600000)),
       :uncertain? (not (or (:workshop action)
                            (get-in person
                                    [:citizen/trade-memory :people
                                     (:seller action)])))})))

(defn- food-route
  [town person time]
  (let [space (delay (household/food-space-after-unloading town person))]
    (or (some (fn [[_ {:keys [state position]}]]
                (when (and (#{:potatoes :onions} (:crop state))
                           (knowledge/known? person (:crop state))
                           (<= (farming/yields (:crop state)) @space)
                           (= farming/maturity-ms
                              (:growth (farming/project state time))))
                  (when-let [hours (journey town person position)]
                    {:hours (+ hours
                               (/ (skills/farm-ms person :harvest) 3600000))})))
              (:citizen/fields person))
        (shopping town person (economy/food-purchase town person time))
        (when (and (knowledge/known? person :forage)
                   (>= @space (goods/weight food/harvest)))
          (let [walks (keep #(when (= :forest (:kind %))
                               (journey town person (:position %)))
                            (vals (:citizen/discovered-places person)))]
            {:hours (+ 1 (or (first (sort walks)) 0)),
             :uncertain? (empty? walks)})))))

(defn- estimate
  [town person {:keys [goal], :as spec} time]
  (case goal
    :water (when (knowledge/known? person :water)
             (when-let [home (household/home-point town person)]
               (when-let [well (water/target town person home)]
                 (let [room (household/room-geometry town)]
                   {:hours
                      (/ (+ (navigation/path-distance room
                                                      (:citizen/position person)
                                                      home)
                            (* 2
                               (navigation/path-distance room
                                                         home
                                                         (:position well))))
                         (* 1.4 3600))}))))
    :food (food-route town person time)
    (when-let [{:keys [action hours expenses]}
                 (supply-choice town person spec time :bid)]
      (let [trade? (= :trade (:kind action))
            route (when trade? (shopping town person action))]
        (when (or (not trade?) (and route (not (:uncertain? route))))
          {:hours
             (+ (or hours 0)
                (or (:hours route) (journey town person (:position action)) 0)),
           :expenses (or expenses 0)})))))

(defn- volunteer
  [town people spec time]
  (let [bids (for [person people
                   :let [{:keys [hours uncertain? expenses]}
                           (estimate town person spec time)]
                   :when hours
                   :let [rate (economy/opportunity-rate town person time)
                         load (count (plans/assigned town person))]]
               [[(boolean uncertain?) load (+ (or expenses 0) (* hours rate))
                 hours (:citizen/id person)] person])]
    (second (first (sort-by first bids)))))

(defn topic
  [town people time]
  (let [person (first people)]
    (when (and (next people)
               (household/managed? town person)
               (apply = (map :citizen/household people)))
      (some (fn [{:keys [goal intent reason], :as spec}]
              (when-not (some #(= goal (:goal (:commitment/spec %)))
                              (plans/active town person))
                (when-let [helper (volunteer town people spec time)]
                  (let [other (first (remove #{helper} people))]
                    {:kind :request,
                     :speaker (if (= (:requester spec) (:citizen/id helper))
                                (:citizen/id other)
                                (or (:requester spec) (:citizen/id other))),
                     :owner (:citizen/id helper),
                     :spec spec,
                     :text (str reason " Could you " intent " today?"),
                     :occurred-ms time,
                     :relevant? true}))))
            (concat (essentials town person) (supplies town people time))))))

(defn promise-turn
  [{:keys [owner spec]}]
  {:kind :promise,
   :speaker owner,
   :spec spec,
   :text (str "I'll " (:intent spec) ".")})

(defn own
  [citizen goal time]
  (when-let [plan (plans/expecting citizen goal time)]
    (when (plans/mine? citizen plan) plan)))

(defn start
  [town citizen activity action time]
  (let [goal (cond (:responsibility action) (:responsibility action)
                   (= :water-run (:kind action)) :water
                   (or (#{:seeking-food :shopping-for-home} activity)
                       (and (= :trade (:kind action))
                            (pos? (food/kcal-per-unit (:good action))))
                       (= :harvest (:job action)))
                     :food)]
    (if-let [plan (and goal (own citizen goal time))]
      (-> town
          (plans/begin plan time)
          (plans/note plan
                      (case goal
                        :water "Fetching water."
                        :food "Gathering provisions."
                        (str "Getting " (speech/goods goal nil) "."))))
      town)))

(defn- delivered-food
  [town citizen]
  ;; Each resident keeps a meal. Surplus carried home only becomes shared
  ;; once it actually reaches a store.
  (+ (food/carried-kcal (household/storage-total town citizen :chest/inventory))
     (reduce +
       (for [member (household/members town (:citizen/household citizen))]
         (min food/meal-kcal
              (food/carried-kcal (:citizen/inventory member)))))))

(defn- progress
  [town citizen {:keys [goal target], :as spec} time]
  (let [purse (household/purse town citizen)]
    (case goal
      :water (:household/water-ml purse 0)
      :food (delivered-food town citizen)
      :bowl (:household/bowls purse 0)
      :water-jug (if (:household/jug? purse) 1 0)
      (+
        (- target (stock-target town spec time))
        (get (household/storage-total town citizen :chest/inventory) goal 0)))))

(defn reconcile
  [town citizen time]
  (if (and (seq (:memory/_expecting citizen)) (household/at-home? town citizen))
    (reduce (fn [db plan]
              (let [{:keys [goal target], :as spec} (:commitment/spec plan)
                    current (progress db citizen spec time)
                    unit (case goal
                           :food " kcal"
                           :water " ml"
                           "")
                    db (plans/note db plan (str current " of " target unit))]
                (if (>= current target)
                  (if (= :in-progress (:commitment/status plan))
                    (plans/close db
                                 plan
                                 :fulfilled
                                 time
                                 (case goal
                                   :food "The household has enough food."
                                   :water "The jug is full."
                                   :water-jug "The water jug is in place."
                                   :bowl "Everyone has a bowl."
                                   :garment "There are enough fresh clothes."
                                   (str "We have enough "
                                        (speech/goods goal nil)
                                        " for work.")))
                    (plans/close db
                                 plan
                                 :superseded
                                 time
                                 "The household already has enough."))
                  db)))
      town
      (plans/assigned town citizen))
    town))
