(ns learning-lord.town.planning
  (:require [learning-lord.town.economy :as economy]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.trade :as trade]
            [datascript.core :as d]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.water :as water]))

(defn- needs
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
  [town person {:keys [goal]} time]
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
    :food (food-route town person time)))

(defn- volunteer
  [town people spec time]
  (let [bids (for [person people
                   :let [{:keys [hours uncertain?]}
                           (estimate town person spec time)]
                   :when hours
                   :let [rate (economy/opportunity-rate town person time)
                         load (count (plans/assigned town person))]]
               [[(boolean uncertain?) load (* hours rate) hours
                 (:citizen/id person)] person])]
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
                     :speaker (:citizen/id other),
                     :owner (:citizen/id helper),
                     :spec spec,
                     :text (str reason " Could you " intent " today?"),
                     :occurred-ms time,
                     :relevant? true}))))
            (needs town person)))))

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

(defn available?
  [citizen goal time]
  (if-let [plan (plans/expecting citizen goal time)]
    (plans/mine? citizen plan)
    true))

(defn start
  [town citizen activity action time]
  (let [goal (cond (= :water-run (:kind action)) :water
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
                        :food "Gathering provisions.")))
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

(defn reconcile
  [town citizen time]
  (if (and (seq (:memory/_expecting citizen)) (household/at-home? town citizen))
    (reduce
      (fn [db plan]
        (let [{:keys [goal target]} (:commitment/spec plan)
              current (case goal
                        :food (delivered-food db citizen)
                        :water (:household/water-ml (household/purse db citizen)
                                                    0))]
          (if (>= current target)
            (if (= :in-progress (:commitment/status plan))
              (plans/close db
                           plan
                           :fulfilled
                           time
                           (case goal
                             :food "The household has enough food."
                             :water "The jug is full."))
              (plans/close db
                           plan
                           :superseded
                           time
                           "The household already has enough."))
            (plans/note
              db
              plan
              (str current " of " target (if (= goal :food) " kcal" " ml"))))))
      town
      (plans/assigned town citizen))
    town))
