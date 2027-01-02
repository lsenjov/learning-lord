(ns learning-lord.town.skills
  (:require [learning-lord.town.techniques :as tech]
            [learning-lord.town.tools :as tools]
            [learning-lord.town.industry :as industry]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]))

(def ^:private core-skills
  {:farmer [:cultivation :harvesting :irrigation],
   :potter [:clay-digging :pottery],
   :weaver [:spinning :weaving],
   :tailor [:cutting :sewing],
   :domestic [:gathering],
   :woodcutter [:felling :sawing :splitting],
   :carpenter [:woodworking :construction]})
(def ^:private professions
  (merge-with into
              core-skills
              (into {}
                    (for [[p rs] (group-by :profession (vals industry/recipes))]
                      [p
                       (tech/closure (into #{}
                                           (mapcat tech/practised)
                                           (for [[m r] industry/recipes
                                                 :when (and (= p
                                                               (:profession r))
                                                            (not= p :domestic))]
                                             m)))]))))

(def ^:private hour-ms 3600000)
(defn hours-ms [hours] (Math/round (double (* hours hour-ms))))

(def ^:private curve
  [[0 :novice 3] [10 :beginner 2] [50 :competent 3/2] [200 :skilled 1]
   [500 :expert 17/20] [2000 :master 7/10]])

(defn- proficiency
  [experience-ms]
  (let [hours (/ experience-ms hour-ms)
        [below above] (split-with #(<= (first %) hours) curve)
        [lo level slow] (last below)
        [hi next-level fast] (first above)]
    {:proficiency level,
     :multiplier
       (if hi (+ slow (* (- fast slow) (/ (- hours lo) (- hi lo)))) slow),
     :next-proficiency next-level,
     :to-next-ms (when hi (- (hours-ms hi) experience-ms))}))

(defn- record
  [starting acquired]
  (let [total (+ starting acquired)]
    (merge {:starting-ms starting,
            :acquired-ms acquired,
            :experience-ms total,
            :last-gain-ms 0,
            :last-improvement 0}
           (proficiency total))))

(def ^:private novice (record 0 0))
(def ^:private skilled (record (hours-ms 200) 0))

(defn initial
  ([profession] (initial profession 4))
  ([profession stage]
   (let [ids (keys (industry/training stage profession))
         techniques (tech/closure (into (set (core-skills profession))
                                        (mapcat tech/practised)
                                        ids))]
     (zipmap techniques (repeat skilled)))))

(defn- skill-multiplier
  [citizen skill]
  (if-let [records (:citizen/skills citizen)]
    (:multiplier (get records skill novice))
    1))

(defn stage-ms
  [method hours]
  (let [duration (max 1 (hours-ms hours))]
    (if (= :salad method) (min duration 300000) duration)))

(defn staged-hours
  [citizen method stages]
  (let [[elapsed _]
          (reduce (fn [[elapsed held] {:keys [technique hours]}]
                    (let [base (* hours (skill-multiplier citizen technique))
                          [duration remaining]
                            (tools/estimate held technique base)]
                      [(+ elapsed (stage-ms method duration)) remaining]))
            [0 (tools/held-tools citizen)]
            stages)]
    (/ elapsed hour-ms)))

(defn- work-hours
  [citizen skill base]
  (tools/hours citizen skill (* base (skill-multiplier citizen skill))))

(def ^:private recipes
  (merge (into {}
               (for [[id recipe] industry/recipes
                     :when (not= :farmer (:profession recipe))]
                 [id (:skill recipe)]))
         {:clay :clay-digging,
          :bowl :pottery,
          :water-jug :pottery,
          :thread :spinning,
          :cloth :weaving,
          :clothing-block :cutting,
          :garment :sewing,
          :gather-firewood :gathering,
          :firewood :splitting,
          :logs :felling,
          :planks :sawing}))

(defn recipe-skill
  [recipe]
  (case recipe
    (:potatoes :onions :flax :wheat) :cultivation
    :carpentry :woodworking
    (recipes recipe)))

(def farm-skills
  {:sow :cultivation,
   :weed :cultivation,
   :harvest :harvesting,
   :water :irrigation})

(defn farm-ms
  [citizen job]
  (hours-ms (work-hours citizen (farm-skills job) (if (= :water job) 1/12 1))))

(defn good-hours
  [citizen good base-hours]
  (if-let [skill (recipes good)]
    (work-hours citizen skill base-hours)
    (if (#{:potatoes :onions :flax :wheat} good)
      (/ (+ (* 2 (farm-ms citizen :sow))
            (farm-ms citizen :harvest)
            (* 6 (farm-ms citizen :water)))
         hour-ms)
      base-hours)))

(defn project-skill
  [kind]
  (if (#{:building :extension :well} kind) :construction :woodworking))

(defn project-hours
  [citizen kind base-hours]
  (work-hours citizen (project-skill kind) base-hours))

(defn project-work-ms
  "Return base project work achieved in elapsed real working time."
  [citizen kind elapsed-ms]
  (let [skill (project-skill kind)
        elapsed (/ elapsed-ms hour-ms)
        multiplier (skill-multiplier citizen skill)]
    (hours-ms (/ (tools/base-hours citizen skill elapsed) multiplier))))

(def ^:private weights
  {:independent 1,
   :supervised 3/2,
   :experimentation 3/4,
   :failed 3/4,
   :instruction 1/2,
   :observation 1/4,
   :teaching 1/10,
   :conversation 0})

(defn contribution [duration mode] (* duration (weights mode)))

(defn- practice
  [town citizen time]
  (let [{:keys [kind job good stage project customer complete-ms
                waiting-for-site?]}
          (:citizen/action citizen)]
    (when (and complete-ms
               (not (:project? (:citizen/action citizen)))
               (not waiting-for-site?))
      (when-let [[skill activity]
                   (case kind
                     :craft [(recipes good) good]
                     :farm [(farm-skills job) (if (= stage :fill) :fill job)]
                     (:build-bed :build-object)
                       (let [kind (or project
                                      (get-in
                                        (d/entity town [:household/id customer])
                                        [:household/order :kind])
                                      :bed)]
                         [(project-skill kind) kind])
                     nil)]
        (when skill
          {:skill skill,
           :activity activity,
           :mode :independent,
           :start-ms time,
           :complete-ms complete-ms})))))

(defn- experience
  [{:keys [start-ms complete-ms mode], :as work} time]
  (let [end (min time complete-ms)
        duration (- end start-ms)]
    (when (pos? duration)
      (assoc (dissoc work :complete-ms)
        :end-ms end
        :duration-ms duration
        :experience-ms (contribution duration mode)
        :day (calendar/calendar-day start-ms)))))

(defn sync-practice
  "Open or finish a practice interval only at a change of work."
  [town citizen time]
  (let [active (:citizen/practice citizen)
        action (:citizen/action citizen)]
    (when (or active (:complete-ms action))
      (let [work (when-not (or (:citizen/wake-ms citizen)
                               (:citizen/stopped-to-talk? citizen))
                   (practice town citizen time))]
        (when (not= (dissoc active :start-ms) (dissoc work :start-ms))
          (let [id (:db/id citizen)
                completed (when active (experience active time))]
            (d/db-with town
                       (cond-> [(if work
                                  [:db/add id :citizen/practice work]
                                  [:db/retract id :citizen/practice])]
                         completed (conj {:memory/citizen id,
                                          :memory/type :practice,
                                          :practice/detail-for id,
                                          :practice/pending? true,
                                          :practice/data completed})))))))))

(defn- improve
  [{:keys [starting-ms acquired-ms multiplier]} gain]
  (let [updated (record starting-ms (+ acquired-ms gain))]
    (assoc updated
      :last-gain-ms gain
      :last-improvement (- multiplier (:multiplier updated)))))

(defn- records
  [citizen]
  (or (:citizen/skills citizen) (initial (:citizen/profession citizen))))

(defn- learn-skills
  [citizen pending]
  (let [gains (reduce (fn [out {:keys [skill experience-ms]}]
                        (update out skill (fnil + 0) experience-ms))
                {}
                (map :practice/data pending))
        prior (records citizen)]
    (into {}
          (for [skill (distinct (concat (keys prior) (keys gains)))]
            [skill (improve (get prior skill novice) (get gains skill 0))]))))

(def ^:private detail-days 7)
(def ^:private month-days 30)
(def ^:private year-days 360)

(defn- period
  [today item]
  (let [day (or (:memory/start-day item) (:day (:practice/data item)))
        start #(inc (* % (quot (dec day) %)))]
    (cond (< today (+ day month-days)) [:day day]
          (< today (+ (start month-days) year-days)) [:month (start month-days)]
          :else [:year (start year-days)])))

(defn- totals
  [item]
  (or (:practice/totals item)
      (let [{:keys [skill activity mode duration-ms experience-ms]}
              (:practice/data item)]
        {[skill activity mode] {:duration-ms duration-ms,
                                :experience-ms experience-ms,
                                :count 1}})))

(defn- summarize
  [town id [unit day] sources]
  (let [key [id :practice unit day]
        existing (:e (first (d/datoms town :avet :memory/key key)))
        items (cond-> sources existing (conj (d/entity town existing)))
        due (case unit
              :day (+ day month-days)
              :month (+ day year-days)
              :year nil)
        summary (cond-> {:memory/citizen id,
                         :memory/type :practice-summary,
                         :memory/key key,
                         :memory/period unit,
                         :memory/start-day day,
                         :practice/totals (apply merge-with
                                            #(merge-with + %1 %2)
                                            (map totals items))}
                  existing (assoc :db/id existing)
                  due (assoc :practice/due [id due]))]
    (into [summary] (map #(vector :db/retractEntity (:db/id %)) sources))))

(defn- add-practice
  [prior items]
  (reduce (fn [out [[_ activity mode] {:keys [duration-ms]}]]
            (if (#{:independent :supervised :experimentation :failed} mode)
              (update out activity (fnil + 0) duration-ms)
              out))
    prior
    (mapcat totals items)))

(defn- prior-practice
  [citizen]
  (or (:citizen/activity-experience citizen)
      ;; Older saves retain both recent details and compacted practice.
      (add-practice {}
                    (filter #(and (#{:practice :practice-summary}
                                   (:memory/type %))
                                  (not (:practice/pending? %)))
                      (:memory/_citizen citizen)))))

(defn learn
  [town citizen-id]
  (let [citizen (d/entity town [:citizen/id citizen-id])
        id (:db/id citizen)
        today (calendar/calendar-day
                (:town/time-ms (d/entity town [:town/id :town]) 0))
        details (:practice/_detail-for citizen)
        pending (filter :practice/pending? details)
        activity-experience (add-practice (prior-practice citizen) pending)
        updated (learn-skills citizen pending)
        old (filter #(<= (+ (:day (:practice/data %)) detail-days) today)
              details)
        due (map #(d/entity town (:e %))
              (d/index-range town :practice/due [id 0] [id today]))
        groups (group-by #(period today %) (concat old due))]
    (into (cond-> []
            (not= updated (records citizen)) (conj [:db/add id :citizen/skills
                                                    updated])
            (not= activity-experience (:citizen/activity-experience citizen))
              (conj [:db/add id :citizen/activity-experience
                     activity-experience]))
          (concat (for [item pending]
                    [:db/retract (:db/id item) :practice/pending?])
                  (mapcat (fn [[bucket items]] (summarize town id bucket items))
                    groups)))))

(def ^:private activity-skills
  (let [projects [:bed :table :chair :chest :wardrobe :loom :sawbench :building
                  :extension :well]]
    (merge recipes
           farm-skills
           {:fill :irrigation}
           (zipmap projects (map project-skill projects)))))

(defn activity-experience
  [citizen]
  (let [prior (records citizen)
        starting (into {}
                       (for [[activity skill] activity-skills
                             :let [amount (get-in prior [skill :starting-ms] 0)]
                             :when (pos? amount)]
                         [activity amount]))]
    (merge-with + starting (prior-practice citizen))))

(def ^:private labels
  {:potatoes "Growing potatoes",
   :onions "Growing onions",
   :flax "Growing flax",
   :carpentry "Carpentry",
   :sow "Sowing",
   :weed "Weeding",
   :harvest "Harvesting",
   :fill "Collecting irrigation water",
   :water "Watering crops",
   :clay "Digging clay",
   :bowl "Making bowls",
   :water-jug "Making water jugs",
   :thread "Spinning thread",
   :cloth "Weaving cloth",
   :clothing-block "Cutting clothing blocks",
   :garment "Sewing garments",
   :gather-firewood "Gathering firewood",
   :firewood "Splitting firewood",
   :logs "Felling trees",
   :planks "Sawing planks",
   :bed "Making a bed",
   :table "Making a table",
   :chair "Making a chair",
   :chest "Making a chest",
   :wardrobe "Making a wardrobe",
   :loom "Making a loom",
   :sawbench "Making a sawbench",
   :building "Constructing a building",
   :extension "Extending a building",
   :well "Building a well"})

(defn inspect
  [town citizen-id]
  (let [citizen (d/entity town [:citizen/id citizen-id])
        time (:town/time-ms (d/entity town [:town/id :town]) 0)
        action (:citizen/action citizen)
        work (if (:project? action)
               {:skill (:technique action),
                :activity (:good action),
                :mode (if (:experiment? action) :experimentation :independent),
                :start-ms (:started-ms action),
                :complete-ms (:complete-ms action)}
               (:citizen/practice citizen))
        active (when work (experience work time))
        entries (for [memory (:practice/_detail-for citizen)]
                  (assoc (:practice/data memory)
                    :pending? (boolean (:practice/pending? memory))))
        recent (group-by :skill
                         (sort-by :start-ms
                                  >
                                  (cond-> entries
                                    active (conj (assoc active
                                                   :pending? true)))))
        learned (records citizen)]
    (->> (distinct (concat (mapcat val
                             (if (:town/expansion (d/entity town
                                                            [:town/id :town]))
                               professions
                               core-skills))
                           (keys learned)
                           (keys recent)))
         (map
           (fn [skill]
             (let [history (recent skill)]
               (assoc (get learned skill novice)
                 :skill skill
                 :pending-ms (reduce +
                               (map :experience-ms (filter :pending? history)))
                 :recent (mapv (fn [{:keys [mode activity], :as item}]
                                 (assoc item
                                   :activity
                                     (str (case mode
                                            :observation "Observation - "
                                            :teaching "Teaching - "
                                            :instruction "Instruction - "
                                            :experimentation "Experiment - "
                                            "")
                                          (or (labels activity)
                                              (industry/label activity)))))
                           history)))))
         (sort-by (juxt (comp - :experience-ms) :skill))
         vec)))
