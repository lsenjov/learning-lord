(ns learning-lord.town.planning
  (:require [learning-lord.town.supply :as supply]
            [learning-lord.town.industry :as industry]
            [learning-lord.town.equipment :as equipment]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.names :as names]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.requirement :as requirement]
            [datascript.core :as d]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.water :as water]))

(defn- essentials
  [town citizen]
  (let [purse (household/known-purse town citizen)
        members (household/member-count town citizen)
        {:keys [target missing], :as reserve} (household/food-reserve town
                                                                      citizen)
        prepared (household/prepared-reserve town citizen)
        ml (:household/water-ml purse 0)]
    (cond-> []
      (and (:household/jug? purse) (< ml (min water/capacity (* members 600))))
        (conj {:goal :water,
               :shared? true,
               :title "Fill the jug",
               :intent "refill the water jug",
               :reason "There isn't enough water for everyone to have a drink.",
               :progress (str ml " ml left"),
               :target water/capacity})
      (:needed? prepared)
        (conj {:goal :prepare-meals,
               :shared? true,
               :title "Prepare meals",
               :intent "prepare meals",
               :reason "We need more food ready to eat.",
               :progress
                 (str (:ready prepared) " of " (:target prepared) " kcal"),
               :target (:target prepared)})
      (household/restocking? citizen reserve)
        (conj {:goal :food,
               :shared? true,
               :title "Restock food",
               :intent "bring home more food",
               :reason "We're running low on food.",
               :progress (str (- target missing) " of " target " kcal"),
               :target target}))))

(defn- supplies
  [town person time]
  (let [members (household/member-count town person)
        stored (household/known-storage-total town person :chest/inventory)
        material-questions (->> (questions/active person)
                                (filter plans/production-question?)
                                (group-by :question/good)
                                (sort-by key))]
    (concat (when (supply/seek-clothing? town person time)
              [{:goal :garment,
                :task :clothing,
                :requester (:citizen/id person),
                :title "Replace worn clothing",
                :intent "get a fresh garment",
                :reason "My clothes are wearing out.",
                :target 1}])
            (for [[good qs] material-questions
                  :let [asked (apply max (map :question/target-stock qs))
                        carried (+ (get (:citizen/inventory person) good 0)
                                   (household/pending-collection person good))
                        communal (get stored good 0)
                        target (- asked carried)]
                  :when (> target communal)
                  :let [label (speech/goods good (- target communal))]]
              {:goal good,
               :task :material,
               :requester (:citizen/id person),
               :title (str "Restock " label),
               :intent (str "bring home more " label),
               :reason (str "I'm short of " label " for work."),
               :target target})
            (for [good (household/ware-needs town person)]
              (case good
                :bowl {:goal good,
                       :shared? true,
                       :task :ware,
                       :title "Get bowls",
                       :intent "get more bowls",
                       :reason "We don't have a bowl each.",
                       :target members}
                :water-jug {:goal good,
                            :shared? true,
                            :task :ware,
                            :title "Get a water jug",
                            :intent "get a water jug",
                            :reason "We have nowhere to keep drinking water.",
                            :target 1}
                {:goal good,
                 :shared? true,
                 :task :ware,
                 :title (str "Get " (industry/label good)),
                 :intent (str "get " (name good)),
                 :reason "We need it for our work.",
                 :target 1})))))

(defn- supply-goal [{:keys [task goal]}] (if (= task :clothing) :clothing goal))

(defn- supply-choice
  [town person {:keys [goal task], :as spec} time mode]
  (if (= :ware task)
    (let [quantity (if (= :bowl goal)
                     (- (:target spec)
                        (:household/bowls (household/known-purse town person)
                                          0))
                     1)]
      (when (and (pos? quantity)
                 (some #{goal} (household/ware-needs town person)))
        (economy/ware-choice town
                             person
                             time
                             goal
                             (if (= mode :bid) quantity 1))))
    (let [target (:target spec)
          requirement (supply-goal spec)
          stored (household/known-storage-total town person :chest/inventory)
          needed (requirement/shortfall requirement target stored)]
      (when (pos? needed)
        (let [requester? (= (:requester spec) (:citizen/id person))
              pack (:citizen/inventory person)
              held (requirement/deliverable requirement pack)]
          (cond (and (pos? held)
                     (if (= mode :bid)
                       (and (not requester?) (>= held needed))
                       (or (not requester?)
                           (zero? (goods/pack-space person goal)))))
                  (some (fn [item]
                          (when (pos? (get pack item 0))
                            (when-let [delivery (household/delivery
                                                  town
                                                  person
                                                  item
                                                  (min held needed))]
                              {:action delivery})))
                        (if (= :clothing task) goods/garments [goal]))
                (= :clothing task) (economy/clothing-choice town person time)
                :else
                  (economy/domestic-choice town person time goal target)))))))

(defn- awaiting-clothing?
  [town person task]
  (and (= :clothing task)
       (zero? (goods/clothing-count (household/stock town person)))
       (pos? (goods/clothing-count (supply/planned-stock town person)))))

(defn work
  [town person time]
  (when (seq (:memory/_expecting person))
    (some (fn [plan]
            (let [{:keys [task goal], :as spec} (:commitment/spec plan)]
              (when (and task
                         (pos? (:target spec))
                         (not (awaiting-clothing? town person task)))
                (if-let [action (:action
                                  (supply-choice town person spec time :work))]
                  (cond-> (assoc action :responsibility goal)
                    (= task :material) (dissoc :domestic)
                    (= task :ware) (assoc :domestic goal))
                  (when-not (household/at-home? town person)
                    (when-let [home (household/home-point town person)]
                      (when (navigation/route (household/room-geometry town)
                                              (:citizen/position person)
                                              home)
                        {:activity :going-home, :position home})))))))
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
          (when-let [target (exploration/forage-target town
                                                       person
                                                       (:citizen/position
                                                         person))]
            (when-let [hours (journey town person (:position target))]
              {:hours (+ 1 hours),
               :uncertain? (not= :forest (:kind target))}))))))

(defn- estimate
  [town person {:keys [goal], :as spec} time]
  (case goal
    :water (when (knowledge/known? person :water)
             (when-let [home (household/home-point town person)]
               (when-let [well (water/target town person home)]
                 (let [room (household/room-geometry town)
                       walk (partial navigation/path-distance room)
                       metres (+ (walk (:citizen/position person) home)
                                 (* 2 (walk home (:position well))))]
                   {:hours (+ (/ metres (* 1.4 3600))
                              (/ water/jug-ms 3600000))}))))
    :prepare-meals (when-let [a (economy/prepare-food town person time)]
                     (select-keys a [:hours]))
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
                   :when (>= time
                             (get (:citizen/retry-after person) (:goal spec) 0))
                   :let [{:keys [hours uncertain? expenses]}
                           (estimate town person spec time)]
                   :when hours
                   :let [baseline (max 1 (skills/hours-ms hours))
                         hours (* hours (plans/time-factor person (:goal spec)))
                         rate (economy/opportunity-rate town person time)
                         load (count (plans/assigned town person))]]
               [[(boolean uncertain?) load (+ (or expenses 0) (* hours rate))
                 hours (:citizen/id person)] person baseline])]
    (first (sort-by first bids))))

(defn topic
  [town people time]
  (let [person (first people)]
    (when (and (next people)
               (household/managed? town person)
               (apply = (map :citizen/household people)))
      (some
        (fn [{:keys [goal intent reason requester shared?], :as spec}]
          (when-not (some #(plans/expecting % goal time) people)
            (when-let [[_ helper baseline] (volunteer town people spec time)]
              (let [speaker (if (= requester (:citizen/id helper))
                              (when shared?
                                (:citizen/id (first (remove #{helper} people))))
                              requester)]
                (when speaker
                  {:kind :request,
                   :speaker speaker,
                   :owner (:citizen/id helper),
                   :spec (assoc spec :baseline-ms baseline),
                   :text (str reason " Could you " intent " today?"),
                   :occurred-ms time,
                   :relevant? true})))))
        (mapcat (fn [requester]
                  (let [id (:citizen/id requester)]
                    (concat (map #(assoc % :requester id)
                              (essentials town requester))
                            (map #(assoc % :requester id)
                              (supplies town requester time)))))
          (sort-by :citizen/id people))))))

(defn production-topic
  [town people time]
  (some (fn [speaker]
          (let [id (:citizen/id speaker)
                plan (economy/production-intention town speaker time)
                listeners (remove #(= id (:citizen/id %)) people)]
            (when (and plan
                       (some #(not
                                (plans/knows-production-plan? % id time plan))
                             listeners))
              (assoc plan
                :kind :production-plan
                :speaker id
                :day (calendar/calendar-day time)
                :relevant? true))))
        (sort-by :citizen/id people)))

(defn encounter
  [town people time]
  (when (and (:citizen/household (first people))
             (apply = (map :citizen/household people)))
    (or (first
          (for [listener people
                memory (sort-by :db/id (:memory/_expecting listener))
                :let [plan (:memory/commitment memory)
                      owner (:commitment/citizen plan)]
                :when (and (:commitment/ended-ms plan)
                           (<= (:commitment/ended-ms plan) time)
                           (< time (:commitment/deadline-ms plan))
                           (some #(plans/mine? % plan) people))]
            {:kind :outcome,
             :speaker (:citizen/id owner),
             :listener (:citizen/id listener),
             :memory (:db/id memory),
             :event (:commitment/status plan),
             :text (:commitment/outcome plan),
             :report (str (names/citizen-name town (:citizen/id owner))
                          " told me, “"
                          (:commitment/outcome plan)
                          "”"),
             :occurred-ms (:commitment/ended-ms plan),
             :relevant? true}))
        (when (every? #(household/at-home? town %) people)
          (topic town people time)))))

(defn hear
  [town {:keys [memory report event]} conversation time]
  (let [record (d/entity town memory)]
    (if (:memory/expecting record)
      (plans/notify-participant town record time event report conversation)
      town)))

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
                       (and (= :harvest (:job action))
                            (#{:potatoes :onions}
                             (get-in citizen
                                     [:citizen/fields (:section action) :state
                                      :crop]))))
                     :food)]
    (if-let [plan (and goal (own citizen goal time))]
      (-> town
          (plans/begin plan time)
          (plans/note plan
                      (case goal
                        :water "Fetching water."
                        :prepare-meals "Preparing meals."
                        :food "Gathering provisions."
                        (str "Getting " (speech/goods goal nil) "."))))
      town)))

(defn- delivered-food
  [town citizen]
  (+ (min food/meal-kcal (food/carried-kcal (:citizen/inventory citizen)))
     (food/carried-kcal
       (household/known-storage-total town citizen :chest/inventory))))

(defn- progress
  [town citizen plan]
  (let [{:keys [goal requester], :as spec} (:commitment/spec plan)
        purse (household/known-purse town citizen)]
    (case goal
      :water (:household/water-ml purse 0)
      :prepare-meals (:ready (household/prepared-reserve town citizen))
      :food (delivered-food town citizen)
      :bowl (:household/bowls purse 0)
      :water-jug (if (:household/jug? purse) 1 0)
      (:net :cooking-pot :storage-jar :crucible)
        (if (household/known-equipment town citizen goal) 1 0)
      (requirement/amount
        (supply-goal spec)
        (if (and (= requester (:citizen/id citizen)) (plans/mine? citizen plan))
          (household/planning-stock town citizen)
          (household/known-storage-total town citizen :chest/inventory))))))

(defn- enough
  [goal]
  (case goal
    :prepare-meals "There are enough meals ready to eat."
    :food "The household has enough food."
    :water "The jug is full."
    :water-jug "The water jug is in place."
    :bowl "Everyone has a bowl."
    :garment "There are enough fresh clothes."
    (str "We have enough " (speech/goods goal nil) " for work.")))

(defn- blocked
  [town citizen {:keys [goal task], :as spec} time]
  (cond (= goal :water)
          (when-not (and (:household/jug? (household/known-purse town citizen))
                         (estimate town citizen spec time))
            "I couldn't refill the jug. I can't reach a well with water.")
        (= goal :prepare-meals)
          (when-not (or (:citizen/project citizen)
                        (economy/prepare-food town citizen time))
            "I have nothing I can prepare.")
        (= goal :food) (when-not (or (household/unload-food town citizen)
                                     (food-route town citizen time))
                         "I couldn't find a way to bring home more food.")
        (and task
             (not (awaiting-clothing? town citizen task))
             (not (supply-choice town citizen spec time :work))
             (not-any? #(economy/waiting-for-station?
                          town
                          citizen
                          time
                          %
                          (if (= task :ware) 1 (:target spec)))
                       (if (= :clothing task)
                         (economy/clothing-options town citizen)
                         [goal])))
          (str "I couldn't "
               (:intent spec)
               ". I ran out of ways to get what we need.")))

(defn- progress-text
  [goal current target]
  (str current
       " of "
       target
       (case goal
         (:food :prepare-meals) " kcal"
         :water " ml"
         "")))

(defn complete-action
  "Credit the assignee only when their own action met the target."
  [before after citizen time]
  (if (or (identical? before after) (empty? (:memory/_expecting citizen)))
    after
    (let [person (d/entity after (:db/id citizen))
          action (:citizen/action person)]
      ;; Paid material is already ours while waiting to collect it.
      (if (or (nil? action)
              (and (= :trade (:kind (:citizen/action citizen)))
                   (= :collect (:kind action))))
        (reduce (fn [db plan]
                  (let [{:keys [goal target]} (:commitment/spec plan)
                        current (progress db person plan)]
                    (if (and (= :in-progress (:commitment/status plan))
                             (>= current target)
                             (< (progress before citizen plan) target))
                      (-> db
                          (plans/note plan (progress-text goal current target))
                          (plans/close plan :fulfilled time (enough goal)))
                      db)))
          after
          (plans/assigned before citizen))
        after))))

(defn- check-promise
  [db citizen memory time]
  (let [plan (:memory/commitment memory)
        {:keys [goal target], :as spec} (:commitment/spec plan)
        current (progress db citizen plan)
        done? (>= current target)]
    (if (plans/mine? citizen plan)
      (let [db (plans/note db plan (progress-text goal current target))]
        (cond (and (= :material (:task spec)) (zero? target))
                (plans/close db
                             plan
                             :superseded
                             time
                             "We no longer need this errand.")
              done? (plans/close db
                                 plan
                                 :superseded
                                 time
                                 "The household already has enough.")
              :else (if-let [reason (blocked db citizen spec time)]
                      (plans/close db plan :failed time reason)
                      db)))
      (if done?
        (plans/notify-participant
          db
          memory
          time
          :observed
          (if (zero? target) "We no longer need this errand." (enough goal)))
        db))))

(defn reconcile
  [town citizen time]
  (if (and (seq (:memory/_expecting citizen)) (household/at-home? town citizen))
    (reduce #(check-promise %1 citizen %2 time)
      town
      (sort-by :db/id (:memory/_expecting citizen)))
    town))

(defn bedtime
  [town citizen time]
  (if (seq (:memory/_expecting citizen))
    (let [town (reconcile town citizen time)]
      (reduce (fn [db plan]
                (plans/close db
                             plan
                             :failed
                             time
                             (str "I ran out of time to "
                                  (:intent (:commitment/spec plan))
                                  ".")))
        town
        (plans/assigned town citizen)))
    town))
