(ns learning-lord.town.instruction
  (:require [learning-lord.town.discovery :as discovery]
            [learning-lord.town.techniques :as tech]
            [learning-lord.town.personality :as personality]
            [learning-lord.town.needs :as needs]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.conversation :as conversation]
            [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.domestic :as domestic]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.production :as production]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.report :as report]
            [learning-lord.town.study :as study]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.trade-experience :as experience]))

(def ^:private hour 3600000)
(def interval 300000)

(defn- purse
  [town person]
  (d/entity town [:household/id (:citizen/household person)]))

(def ^:private week (* 7 calendar/day-ms))

(defn- reliable-affordable-supply?
  [town citizen recipe time]
  (let [reports (experience/supplier-reports citizen time recipe)
        price (trade/expected-price citizen :buy recipe)
        coins (household/known-balance town citizen)]
    (and (pos? coins)
         (pos? (or price 0))
         (<= price (* 3/4 coins))
         (some #{:deal :restock} (vals reports)))))

(defn- need
  [town citizen time]
  (let [stock (household/stock town citizen)
        questions (sort-by :question/opened-ms (questions/active citizen))
        problems
          (concat
            (when (and (zero? (goods/clothing-count stock))
                       (:citizen/clothing-until-ms citizen)
                       (goods/clothing-due? (:citizen/clothing-until-ms citizen)
                                            time))
              [:garment])
            (for [q questions
                  :let [good (:question/good q)
                        pending (if (= :production
                                       (:purpose (peek (:question/causes q))))
                                  (household/pending-collection citizen good)
                                  0)]
                  :when (and (= :open (:question/status q))
                             (<= (- time (:question/opened-ms q)) week)
                             (#{:supplier :availability} (:question/type q))
                             (< (+ (get stock good 0) pending)
                                (:question/target-stock q 1)))]
              good)
            (when (seq (household/needs (household/known-purse town citizen)))
              [:carpentry]))]
    (some (fn [recipe]
            (when (and
                    (knowledge/catalogue recipe)
                    (not (knowledge/known? citizen recipe))
                    (not (reliable-affordable-supply? town citizen recipe time))
                    (< (+ (get-in citizen
                                  [:citizen/techniques
                                   (knowledge/study-target citizen recipe)
                                   :progress-ms]
                                  0)
                          (knowledge/pending citizen recipe))
                       (if-let [target (knowledge/study-target citizen recipe)]
                         (tech/required-ms target)
                         (knowledge/required-ms recipe))))
              recipe))
          problems)))

(defn- willing?
  [town citizen until urgent?]
  (and (:citizen/household citizen)
       (not (:citizen/action citizen))
       (not (:citizen/foraging citizen))
       (not (:citizen/wake-ms citizen))
       (not (:citizen/conversation citizen))
       (not (contains? (conversation/negotiating town) (:citizen/id citizen)))
       (not (urgent? town citizen until))))

(defn- price
  [town pupil teacher recipe time]
  (let [remaining
          (max 1
               (/ (- (knowledge/required-ms recipe)
                     (get-in (knowledge/records pupil) [recipe :progress-ms] 0)
                     (knowledge/pending pupil recipe))
                  hour))
        duration (/ (knowledge/required-ms recipe) hour)
        premium (cond (>= duration 120) 4
                      (>= duration 40) 3
                      :else 2)
        floor (* production/minimum-hourly-return premium)
        ask (long (Math/ceil (double
                               (* premium
                                  (max production/minimum-hourly-return
                                       (domestic/hourly-value town teacher))))))
        ;; Repeat shortages and purchases are evidence that tuition can pay
        ;; off.
        repeats (count (filter #(and (= :buyer (:memory/role %))
                                     (= recipe (:memory/good %)))
                         (experience/recent pupil time)))
        value (if (= recipe :carpentry)
                400
                (trade/expected-price pupil :buy recipe))
        maximum
          (long (max 0
                     (min (household/known-balance town pupil)
                          ;; A family with sufficient savings can fund an
                          ;; entire course from half its purse even before
                          ;; repeated shortages.
                          (- (/ (max (* (+ 2 (min 10 repeats)) value)
                                     (/ (household/known-balance town pupil) 2))
                                remaining)
                             (domestic/hourly-value town pupil)))))]
    {:ask ask, :bid (min ask maximum), :accepted? (>= maximum floor)}))

(defn- dialogue
  [town pupil teacher recipe time]
  (let [same? (= (:citizen/household pupil) (:citizen/household teacher))
        {:keys [ask bid accepted?]} (when-not same?
                                      (price town pupil teacher recipe time))
        name (str/lower-case (first (knowledge/catalogue recipe)))
        lines (cond same? [(str "Could you teach me about " name "?")
                           "Of course. Let's practise together for an hour."]
                    (= ask bid) [(str "Could you teach me about " name "?")
                                 (str "I charge " ask " coins for an hour.")
                                 "Agreed. Let's get started."]
                    :else [(str "Could you teach me about " name "?")
                           (str "I charge " ask " coins for an hour.")
                           (if (pos? bid)
                             (str "Would you take " bid " coins?")
                             "I can't afford that.")
                           (if accepted?
                             "All right. I'll show you."
                             "We'll have to leave it for now.")])]
    {:mode (if same? :household :instruction),
     :teacher (:citizen/id teacher),
     :fee (when (or same? accepted?) (or bid 0)),
     :lines lines}))

(defn- reserve
  [town pupil recipe time {:keys [mode teacher lines duration], :as details}]
  (let [talk? (seq lines)
        next (+ time (if talk? (* (count lines) trade/turn-ms) duration))
        action (merge {:kind :study,
                       :complete-ms next,
                       :recipe recipe,
                       :student (:citizen/id pupil)}
                      (select-keys (:site details) [:workstation :good]))
        hold (fn [person activity]
               (let [id (:db/id person)]
                 [[:db/retract id :citizen/idle-until-ms]
                  [:db/retract id :citizen/idle-since-ms]
                  {:db/id id,
                   :citizen/action action,
                   :citizen/activity activity}]))]
    (d/db-with town
               (concat (hold pupil
                             (case mode
                               :observation :observing
                               :experiment :experimenting
                               :asking-for-instruction))
                       (when talk?
                         (hold (d/entity town [:citizen/id teacher])
                               :discussing-instruction))
                       [{:db/id (:db/id pupil),
                         :study/next-ms next,
                         :study/session (assoc details
                                          :recipe recipe
                                          :start-ms time)}]))))

(defn- experiment
  [town pupil recipe time available?]
  (when (and (seq (:inputs (production/recipes recipe)))
             (or (get (knowledge/records pupil) recipe)
                 (get (:citizen/ideas pupil) recipe))
             (<= (count (knowledge/missing-techniques pupil recipe)) 1)
             (not (get-in pupil [:citizen/experiments recipe :success?]))
             (empty? (production/missing-inputs recipe
                                                (household/stock town pupil))))
    (when-let [site (available? town pupil recipe)]
      (let [inventory (:citizen/inventory pupil {})
            missing (production/missing-inputs recipe inventory)
            target (if (seq missing)
                     (some (fn [[good n]] (household/fetch town pupil good n))
                           missing)
                     site)]
        (cond (nil? target) nil
              (or (seq missing)
                  (not= (:position site) (:citizen/position pupil)))
                (d/db-with town
                           [[:db/retract (:db/id pupil) :citizen/idle-until-ms]
                            [:db/retract (:db/id pupil) :citizen/idle-since-ms]
                            {:db/id (:db/id pupil),
                             :citizen/activity :preparing-experiment,
                             :citizen/action (assoc target
                                               :kind :experiment-trip
                                               :recipe recipe)}])
              :else (let [[stock costs] (production/commit-inputs
                                          inventory
                                          (:citizen/costs pupil {})
                                          recipe)]
                      (reserve
                        (d/db-with town
                                   [{:db/id (:db/id pupil),
                                     :citizen/inventory stock,
                                     :citizen/costs costs}])
                        pupil
                        recipe
                        time
                        {:mode :experiment, :site site, :duration hour})))))))

(defn- personal-contacts
  [pupil]
  (get-in pupil [:citizen/trade-memory :people] {}))

(defn- study-trip
  [town pupil recipe time]
  (let [contacts (personal-contacts pupil)
        room (household/room-geometry town)
        duration (/ (knowledge/required-ms recipe) hour)
        premium (cond (>= duration 120) 4
                      (>= duration 40) 3
                      :else 2)
        minimum-fee (* production/minimum-hourly-return premium)
        coins (household/known-balance town pupil)
        recent (experience/recent pupil time)
        trusted (into #{}
                      (keep (fn [memory]
                              (when (= :study (:memory/type memory))
                                (:study/teacher memory))))
                      (:memory/_citizen pupil))
        teacher
          (->> contacts
               (keep
                 (fn [[id contact]]
                   (let [position (:position contact)
                         talked? (or (contains? trusted id)
                                     (some #(= id (:memory/partner %)) recent))]
                     (let [distance (when position
                                      (navigation/path-distance
                                        room
                                        (:citizen/position pupil)
                                        position))
                           travel-hours (when distance
                                          (/ (* 2 distance) (* 1.4 3600)))
                           travel-cost (* (or travel-hours 0)
                                          (domestic/hourly-value town pupil))]
                       (when (and position
                                  talked?
                                  (contains? (:goods contact) recipe)
                                  (>= coins (+ minimum-fee travel-cost))
                                  (> (navigation/distance (:citizen/position
                                                            pupil)
                                                          position)
                                     trade/talking-distance)
                                  distance
                                  (navigation/route room
                                                    (:citizen/position pupil)
                                                    position))
                         {:id id, :position position, :distance distance})))))
               (sort-by #(navigation/path-distance room
                                                   (:citizen/position pupil)
                                                   (:position %)))
               first)]
    (when teacher
      (d/db-with town
                 [[:db/retract (:db/id pupil) :citizen/idle-until-ms]
                  [:db/retract (:db/id pupil) :citizen/idle-since-ms]
                  {:db/id (:db/id pupil),
                   :citizen/activity :visiting,
                   :citizen/action {:kind :study-trip,
                                    :recipe recipe,
                                    :teacher (:id teacher),
                                    :position (:position teacher)}}]))))

(declare arrange)

(defn approach
  [town pupil {:keys [position recipe fetch], :as action} time end move-towards
   urgent? available?]
  (let [id (:db/id pupil)
        cancel (fn [db] (d/db-with db [[:db/retract id :citizen/action]]))]
    (cond (urgent? town pupil (+ time hour)) [(cancel town) time]
          (= :study-trip (:kind action))
            (let [target (:position action)
                  [moved until]
                    (if (and target (not= target (:citizen/position pupil)))
                      (move-towards town pupil target time end)
                      [town time])
                  current (d/entity moved id)
                  teacher-id (some-> (d/entity moved
                                               [:citizen/id (:teacher action)])
                                     :db/id)
                  db (when (and (<= time end)
                                teacher-id
                                (= target (:citizen/position current)))
                       (arrange moved
                                current
                                recipe
                                until
                                [teacher-id]
                                urgent?
                                available?))]
              [(or db
                   (if (or (and (identical? moved town) (<= until time))
                           (and target (= target (:citizen/position current))))
                     (cancel moved)
                     moved)) until])
          (not= position (:citizen/position pupil))
            (let [[moved until] (move-towards town pupil position time end)]
              [(if (and (< time end) (identical? moved town))
                 (cancel moved)
                 moved) until])
          :else (let [db (if fetch
                           (household/transfer town pupil action)
                           (cancel town))
                      current (d/entity db id)]
                  [(or (when (or (not fetch)
                                 (not= (:citizen/inventory current)
                                       (:citizen/inventory pupil)))
                         (experiment db current recipe time available?))
                       db) time]))))

(defn- demonstration
  [other time]
  (let [{:keys [kind good complete-ms technique waiting-for-site? project job
                crop section customer]}
          (:citizen/action other)
        method (case kind
                 :craft good
                 :farm (when (skills/farm-skills job)
                         (or crop
                             (get-in other
                                     [:citizen/fields section :state :crop])))
                 (:build-bed :build-object) :carpentry
                 nil)]
    (when (and method (not waiting-for-site?) (> (or complete-ms 0) time))
      {:teacher (:citizen/id other),
       :method method,
       :technique (or technique
                      (when (= :farm kind) (skills/farm-skills job))
                      (when (= method :carpentry)
                        (skills/project-skill
                          (or project
                              (get-in (d/entity (d/entity-db other)
                                                [:household/id customer])
                                      [:household/order :kind])
                              :bed)))
                      (skills/recipe-skill method)),
       :duration (min hour (- complete-ms time)),
       :position (:citizen/position other)})))

(defn- nearby
  [town pupil examples]
  (let [room (household/room-geometry town)]
    (filter #(and (not= (:teacher %) (:citizen/id pupil))
                  (trade/in-talking-range? room
                                           (:citizen/position pupil)
                                           (:position %)))
      examples)))

(defn- observe
  [town pupil time example]
  (reserve town
           pupil
           (:method example)
           time
           (assoc example :mode :observation)))

(defn- arrange
  [town pupil recipe time ids urgent? available?]
  (let [near (for [id ids
                   :let [other (d/entity town id)]
                   :when (and (not= id (:db/id pupil))
                              (:citizen/household other)
                              (knowledge/known? other recipe)
                              (trade/in-talking-range?
                                (household/room-geometry town)
                                (:citizen/position pupil)
                                (:citizen/position other)))]
               other)
        teachers (sort-by #(not= (:citizen/household pupil)
                                 (:citizen/household %))
                          near)
        teacher (first
                  (filter
                    #(willing? town % (+ time hour (* 4 trade/turn-ms)) urgent?)
                    teachers))
        offer (when teacher (dialogue town pupil teacher recipe time))
        example (some (fn [other]
                        (when-let [demo (demonstration other time)]
                          (when (and (= recipe (:method demo))
                                     (>= (:duration demo) 60000))
                            demo)))
                      near)]
    (cond (:fee offer) (reserve town pupil recipe time offer)
          example (observe town pupil time example)
          :else (or (experiment town pupil recipe time available?)
                    (when (and offer
                               (<= (:citizen/next-tuition-ms pupil 0) time))
                      (reserve town pupil recipe time offer))
                    (when-not offer (study-trip town pupil recipe time))))))

(defn- opportunistic
  [town pupil time examples]
  (let [openness (:openness (personality/traits pupil))
        boredom (:boredom (needs/current pupil time))]
    (when (and (:citizen/idle-until-ms pupil)
               (> (+ boredom (* openness 50)) 75))
      (when-let [demo (some #(when (and (:technique %)
                                        (>= (:duration %) 60000)
                                        (tech/can-learn? (:citizen/techniques
                                                           pupil)
                                                         (:technique %))
                                        (not (tech/knows? (:citizen/techniques
                                                            pupil)
                                                          (:technique %))))
                               %)
                            examples)]
        (observe town pupil time demo)))))

(defn schedule
  [town ids time urgent? available?]
  (if (and (pos? time) (zero? (mod time interval)))
    (let [examples (into [] (keep #(demonstration (d/entity town %) time)) ids)]
      (reduce
        (fn [db id]
          (let [person (d/entity db id)
                seen (when (and (seq examples) (not (:citizen/wake-ms person)))
                       (seq (nearby db person examples)))
                db (if seen
                     (d/db-with db
                                [[:db/add id :citizen/witnessed
                                  (reduce #(assoc %1 (:method %2) time)
                                    (:citizen/witnessed person {})
                                    seen)]])
                     db)
                pupil (d/entity db id)]
            (or (when (and (not (:citizen/project pupil))
                           (<= (:citizen/next-study-ms pupil 0) time)
                           (willing? db
                                     pupil
                                     (+ time hour (* 4 trade/turn-ms))
                                     urgent?))
                  (or (when-let [method (need db pupil time)]
                        (arrange db pupil method time ids urgent? available?))
                      (when (seq seen) (opportunistic db pupil time seen))
                      (when-let [method (and (seq (:citizen/ideas pupil))
                                             (discovery/investigation pupil
                                                                      time))]
                        (experiment db pupil method time available?))))
                db)))
        town
        ids))
    town))

(defn deadline
  [town time end]
  (reduce min
    (min end (+ time (- interval (mod time interval))))
    (map :v (d/datoms town :aevt :study/next-ms))))

(defn- transcript
  [pupil teacher {:keys [lines recipe start-ms]} time]
  (let [names [(:citizen/id pupil) (:citizen/id teacher)]]
    {:conversation/kind :instruction,
     :conversation/subject {:kind :instruction, :good recipe},
     :conversation/location {:position (:citizen/position pupil)},
     :conversation/start-ms start-ms,
     :conversation/end-ms time,
     :conversation/end-reason :finished,
     :conversation/participants names,
     :conversation/members [(:db/id pupil) (:db/id teacher)],
     :conversation/turns (mapv (fn [n line]
                                 {:kind :instruction,
                                  :text line,
                                  :speaker (names (mod n 2)),
                                  :time-ms (+ start-ms
                                              (* (inc n) trade/turn-ms))})
                           (range)
                           lines)}))

(defn- release
  [town pupil teacher time delay]
  (d/db-with town
             (concat [[:db/retract (:db/id pupil) :study/session]
                      [:db/retract (:db/id pupil) :study/next-ms]
                      [:db/add (:db/id pupil) :citizen/next-study-ms
                       (+ time delay)]]
                     (for [person (remove nil? [pupil teacher])
                           :when (= (:citizen/id pupil)
                                    (:student (:citizen/action person)))]
                       [:db/retract (:db/id person) :citizen/action]))))

(defn- agree
  [town pupil teacher {:keys [recipe fee start-ms mode], :as session} time]
  (let [town (d/db-with town
                        (conj (study/experience pupil
                                                recipe
                                                :conversation
                                                start-ms
                                                time
                                                (:citizen/id teacher))
                              (transcript pupil teacher session time)))]
    (if (or (= :household mode)
            (and (number? fee)
                 (<= fee (:household/coins (purse town pupil) 0))))
      (let [until (+ time hour)
            reserved (if (= mode :household) 0 fee)
            town (if (pos? reserved)
                   (d/db-with town
                              [(report/payment (purse town pupil)
                                               {:tuition (- reserved)})])
                   town)
            town (household/record-payment town pupil (- reserved))
            action (assoc (:citizen/action pupil)
                     :complete-ms until
                     :paid? (pos? reserved))]
        (d/db-with town
                   [{:db/id (:db/id pupil),
                     :citizen/action action,
                     :citizen/activity :receiving-instruction,
                     :study/session (assoc (dissoc session :lines)
                                      :reserved reserved
                                      :start-ms time),
                     :study/next-ms until}
                    {:db/id (:db/id teacher),
                     :citizen/action action,
                     :citizen/activity :teaching}]))
      (d/db-with (release town pupil teacher time interval)
                 [[:db/add (:db/id pupil) :citizen/next-tuition-ms
                   (+ time calendar/day-ms)]]))))

(defn- progress
  [town pupil time]
  (let [{:keys [recipe start-ms mode teacher lines reserved], :as session}
          (:study/session pupil)
        tutor (when (#{:instruction :household} mode)
                (d/entity town [:citizen/id teacher]))]
    (cond
      (or (not= :study (:kind (:citizen/action pupil)))
          (and tutor
               (not= (:citizen/id pupil) (:student (:citizen/action tutor)))))
        (release (if (pos? (or reserved 0))
                   (-> (d/db-with town
                                  [(report/payment (purse town pupil)
                                                   {:tuition reserved})])
                       (household/record-payment pupil reserved))
                   town)
                 pupil
                 tutor
                 time
                 interval)
      lines (agree town pupil tutor session time)
      :else
        (let [elapsed (max 0 (min hour (- time start-ms)))
              fee
                (if (and tutor reserved) (long (/ (* reserved elapsed) hour)) 0)
              refund (- (or reserved 0) fee)
              town (if (pos? refund)
                     (d/db-with town
                                [(report/payment (purse town pupil)
                                                 {:tuition refund})])
                     town)
              [town payment-tx]
                (if (pos? fee)
                  (let [[db net] (tax/collect-revenue town tutor fee)]
                    [(household/record-payment db tutor net)
                     [(report/payment (purse db tutor)
                                      {:commissions fee,
                                       :revenue-tax (- net fee)})]])
                  [town []])
              tx (concat
                   payment-tx
                   (if-let [t (:technique session)]
                     (study/practice pupil recipe t mode start-ms time teacher)
                     (study/experience pupil recipe mode start-ms time teacher))
                   (when tutor
                     (study/experience tutor
                                       recipe
                                       :teaching
                                       start-ms
                                       time
                                       nil)))]
          (-> (d/db-with town tx)
              (household/record-payment pupil refund)
              (release pupil tutor time interval))))))

(defn finish
  [town time]
  (reduce (fn [db {:keys [e v]}]
            (if (<= v time)
              (let [pupil (d/entity db e)]
                (progress
                  db
                  pupil
                  (if (= :observation (:mode (:study/session pupil))) v time)))
              db))
    town
    (d/datoms town :aevt :study/next-ms)))
