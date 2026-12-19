(ns learning-lord.town.planning
  (:require [learning-lord.town.exploration :as exploration]
            [clojure.string :as str]
            [learning-lord.town.economy :as economy]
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

(defn- production-question?
  [q]
  (= :production (:purpose (peek (:question/causes q)))))

(defn- current-spec
  [town plan]
  (let [{:keys [task requester goal], :as spec} (:commitment/spec plan)]
    (if (= :material task)
      ;; Older promises copied the target without linking the question.
      ;; A later shortage must not revive an earlier errand.
      (let [person (d/entity town [:citizen/id requester])
            created (:commitment/created-ms plan)
            original (filter #(and (= goal (:question/good %))
                                   (some (fn [cause]
                                           (and (= :production (:purpose cause))
                                                (<= (:time-ms
                                                      cause
                                                      (:question/opened-ms %))
                                                    created)))
                                         (:question/causes %))
                                   (<= (:question/opened-ms %) created)
                                   (or (not (:question/closed-ms %))
                                       (<= created (:question/closed-ms %))))
                       (:question/_citizen person))]
        (if (seq original)
          (assoc spec
            :target (reduce max
                      0
                      (keep :question/target-stock
                            (filter #(and (:question/active-for %)
                                          (production-question? %))
                              original))))
          spec))
      spec)))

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
                  :let [stock (household/planning-stock town member)]
                  [good qs] (sort-by (fn [[_ qs]] (apply min (map :db/id qs)))
                                     (group-by :question/good
                                               (filter production-question?
                                                 (questions/active member))))
                  :let [target (apply max (map :question/target-stock qs))]
                  :when (> target (get stock good 0))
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
        requester (let [person (d/entity town [:citizen/id requester])]
                    (max 0
                         (- target
                            (get (:citizen/inventory person) goal 0)
                            (household/pending-collection person goal))))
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
                        (if requester? (+ target held) target))))))))

(defn work
  [town person time]
  (when (seq (:memory/_expecting person))
    (some (fn [plan]
            (let [{:keys [task goal], :as spec} (current-spec town plan)]
              (when (and task (pos? (:target spec)))
                (if-let [action (:action
                                  (supply-choice town person spec time :work))]
                  (cond-> (assoc action :responsibility goal)
                    (= task :material) (dissoc :domestic)
                    (not= task :material) (assoc :domestic goal))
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
      (some (fn [{:keys [goal intent reason], :as spec}]
              (when-not (or (some #(plans/expecting % goal time) people)
                            (some #(= goal (:goal (:commitment/spec %)))
                                  (plans/active town person)))
                (when-let [[_ helper baseline]
                             (volunteer town people spec time)]
                  (let [other (first (remove #{helper} people))]
                    {:kind :request,
                     :speaker (if (= (:requester spec) (:citizen/id helper))
                                (:citizen/id other)
                                (or (:requester spec) (:citizen/id other))),
                     :owner (:citizen/id helper),
                     :spec (assoc spec :baseline-ms baseline),
                     :text (str reason " Could you " intent " today?"),
                     :occurred-ms time,
                     :relevant? true}))))
            (concat (essentials town person) (supplies town people time))))))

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
             :report (str (str/capitalize (name (:citizen/id owner)))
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

(defn- enough
  [goal]
  (case goal
    :food "The household has enough food."
    :water "The jug is full."
    :water-jug "The water jug is in place."
    :bowl "Everyone has a bowl."
    :garment "There are enough fresh clothes."
    (str "We have enough " (speech/goods goal nil) " for work.")))

(defn- blocked
  [town citizen {:keys [goal task], :as spec} time]
  (cond (= goal :water)
          (when-not (and (:household/jug? (household/purse town citizen))
                         (estimate town citizen spec time))
            "I couldn't refill the jug. I can't reach a well with water.")
        (= goal :food) (when-not (or (household/unload-food town citizen)
                                     (food-route town citizen time))
                         "I couldn't find a way to bring home more food.")
        (and task
             (not (supply-choice town citizen spec time :work))
             (not (economy/waiting-for-station?
                    town
                    citizen
                    time
                    goal
                    (cond (= task :ware) 1
                          (= (:requester spec) (:citizen/id citizen)) (:target
                                                                        spec)
                          :else (stock-target town spec time)))))
          (str "I couldn't "
               (:intent spec)
               ". I ran out of ways to get what we need.")))

(defn- progress-text
  [goal current target]
  (str current
       " of "
       target
       (case goal
         :food " kcal"
         :water " ml"
         "")))

(defn complete-action
  "Credit the assignee only when their own action met the target."
  [before after citizen time]
  (if (and (not (identical? before after))
           (seq (:memory/_expecting citizen))
           (let [action (:citizen/action (d/entity after (:db/id citizen)))]
             ;; Payment can satisfy a material need before the buyer
             ;; collects it.
             (or (nil? action)
                 (and (= :trade (:kind (:citizen/action citizen)))
                      (= :collect (:kind action))))))
    (reduce (fn [db plan]
              (let [{:keys [goal target], :as spec} (current-spec before plan)
                    current (progress db citizen spec time)]
                (if (and (= :in-progress (:commitment/status plan))
                         (>= current target)
                         (< (progress before citizen spec time) target))
                  (-> db
                      (plans/note plan (progress-text goal current target))
                      (plans/close plan :fulfilled time (enough goal)))
                  db)))
      after
      (plans/assigned before citizen))
    after))

(defn- check-promise
  [db citizen memory time]
  (let [plan (:memory/commitment memory)
        {:keys [goal target], :as spec} (current-spec db plan)
        current (progress db citizen spec time)
        done? (>= current target)]
    (if (plans/mine? citizen plan)
      (let [db (plans/note db plan (progress-text goal current target))]
        (cond
          (and (= :material (:task spec)) (zero? target))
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
          (and (= goal :food)
               (zero? (household/food-needed db citizen))
               (<= (food/carried-kcal (:citizen/inventory citizen))
                   food/meal-kcal))
            (plans/close
              db
              plan
              :superseded
              time
              "Someone else is carrying the remaining food. We don't need to buy more.")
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
