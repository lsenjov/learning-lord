(ns learning-lord.town.commitments
  "The household record tracks actual outcomes. Participants act on what
  they heard until they learn the outcome or the promise expires."
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.household :as household]))

(defn active
  [town citizen]
  (:commitment/_active-for (household/purse town citizen)))

(defn production-question?
  [q]
  (= :production (:purpose (peek (:question/causes q)))))

(defn mine?
  [citizen plan]
  (= (:db/id citizen) (:db/id (:commitment/citizen plan))))

(defn assigned
  [town citizen]
  (sort-by (juxt :commitment/created-ms :db/id)
           (filter #(mine? citizen %) (active town citizen))))

(defn expecting
  [citizen goal time]
  (some (fn [memory]
          (let [plan (:memory/commitment memory)]
            (when (and (= goal (get-in plan [:commitment/spec :goal]))
                       (< time (:commitment/deadline-ms plan)))
              plan)))
        (:memory/_expecting citizen)))

(defn available?
  [citizen goal time]
  (if-let [plan (expecting citizen goal time)]
    (mine? citizen plan)
    true))

(defn production-plans
  "Return today's production plans this citizen has heard from housemates."
  [citizen time]
  (let [today (calendar/calendar-day time)
        memory (:citizen/production-plans citizen)]
    (->> (when (= today (:day memory)) (:plans memory))
         (remove (fn [[speaker _]] (= speaker (:citizen/id citizen))))
         (map (fn [[speaker plan]]
                (assoc plan
                  :speaker speaker
                  :day today)))
         (sort-by :speaker)
         vec)))

(defn announced-inputs
  [citizen time]
  (reduce (fn [all {:keys [inputs]}]
            (merge-with (fn [a b] (merge-with + a b)) all inputs))
    {}
    (production-plans citizen time)))

(defn knows-production-plan?
  [citizen speaker time plan]
  (let [memory (:citizen/production-plans citizen)
        heard (get-in memory [:plans speaker])]
    (and (= (calendar/calendar-day time) (:day memory))
         (= (select-keys plan [:good :quantity :inputs])
            (select-keys heard [:good :quantity :inputs])))))

(defn announce-production
  [town citizens speaker plan conversation time]
  (let [today (calendar/calendar-day time)
        listeners (remove #(= speaker (:citizen/id %)) citizens)
        update-memory (fn [listener]
                        (let [memory (:citizen/production-plans listener)
                              plans
                                (if (= today (:day memory)) (:plans memory) {})]
                          {:db/id (:db/id listener),
                           :citizen/production-plans
                             {:day today,
                              :plans (assoc plans
                                       speaker (assoc plan
                                                 :conversation conversation
                                                 :occurred-ms time))}}))]
    (if (seq listeners) (d/db-with town (map update-memory listeners)) town)))

(defn- remember
  [citizen plan conversation event time text]
  {:memory/citizen (:db/id citizen),
   :memory/type :commitment,
   :memory/commitment plan,
   :memory/conversation conversation,
   :memory/occurred-ms time,
   :memory/event event,
   :memory/description text})

(defn accept
  [town people owner spec conversation time]
  (let [person (some #(when (= owner (:citizen/id %)) %) people)
        purse (household/purse town person)
        home (:db/id purse)
        deadline (+ time
                    (- calendar/day-ms
                       (mod (calendar/civil-time-ms time) calendar/day-ms)))]
    (if (and home
             (every? #(= (:citizen/household person) (:citizen/household %))
                     people)
             (not-any? #(expecting % (:goal spec) time) people))
      (d/db-with
        town
        (into [{:db/id "promise",
                :commitment/household home,
                :commitment/active-for home,
                :commitment/citizen (:db/id person),
                :commitment/spec spec,
                :commitment/conversation conversation,
                :commitment/created-ms time,
                :commitment/deadline-ms deadline,
                :commitment/status :accepted}]
              (for [listener people
                    :let [self? (= owner (:citizen/id listener))
                          subject (if self? "I" (str/capitalize (name owner)))]]
                (assoc (remember
                         listener
                         "promise"
                         conversation
                         (if self? :promised :heard)
                         time
                         (str subject " promised to " (:intent spec) "."))
                  :memory/expecting (:db/id listener)))))
      town)))

(defn begin
  [town plan time]
  (if (= :accepted (:commitment/status (d/entity town (:db/id plan))))
    (d/db-with town
               [{:db/id (:db/id plan),
                 :commitment/status :in-progress,
                 :commitment/started-ms time}])
    town))

(defn note
  [town plan text]
  (let [current (d/entity town (:db/id plan))]
    (if (and (:commitment/active-for current)
             (not= text (:commitment/progress current)))
      (d/db-with town [[:db/add (:db/id plan) :commitment/progress text]])
      town)))

(defn notify-participant
  ([town memory time event text]
   (notify-participant town
                       memory
                       time
                       event
                       text
                       (:db/id (:commitment/conversation (:memory/commitment
                                                           memory)))))
  ([town memory time event text conversation]
   (let [plan (:memory/commitment memory)]
     (d/db-with town
                [[:db/retract (:db/id memory) :memory/expecting]
                 (cond-> (remember (:memory/citizen memory)
                                   (:db/id plan)
                                   conversation
                                   event
                                   time
                                   text)
                   (and (mine? (:memory/citizen memory) plan)
                        (#{:fulfilled :failed} event))
                     (assoc :memory/review-for
                       (:db/id (:memory/citizen memory))))]))))

(defn close
  [town plan status time text]
  {:pre [(#{:fulfilled :failed :superseded :expired} status)]}
  (let [current (d/entity town (:db/id plan))
        id (:db/id plan)]
    (if (:commitment/active-for current)
      (let [town (d/db-with town
                            [[:db/retract id :commitment/active-for]
                             {:db/id id,
                              :commitment/status status,
                              :commitment/ended-ms time,
                              :commitment/outcome text}])
            owner (:commitment/citizen current)
            memory (some #(when (= id (:db/id (:memory/commitment %))) %)
                         (:memory/_expecting owner))]
        (cond-> town
          memory (notify-participant memory time status text)
          (= :failed status) (d/db-with
                               [[:db/add (:db/id owner) :citizen/retry-after
                                 (assoc (:citizen/retry-after owner {})
                                   (:goal (:commitment/spec current))
                                     (:commitment/deadline-ms current))]])))
      town)))

(defn expire
  [town time]
  (let [town (reduce (fn [db {:keys [e]}]
                       (let [plan (d/entity db e)]
                         (if (<= (:commitment/deadline-ms plan) time)
                           (close db
                                  plan
                                  :expired
                                  time
                                  "The day ended before the task was finished.")
                           db)))
               town
               (d/datoms town :aevt :commitment/active-for))
        expired (for [{:keys [e]} (d/datoms town :aevt :memory/expecting)
                      :when (<= (get-in (d/entity town e)
                                        [:memory/commitment
                                         :commitment/deadline-ms])
                                time)]
                  [:db/retract e :memory/expecting])]
    (if (seq expired) (d/db-with town expired) town)))

(defn time-factor
  [citizen goal]
  (/ (get (:citizen/plan-estimates citizen) goal 100) 100))

(defn- review
  [[estimates tx] memory]
  (let [{:commitment/keys [spec started-ms ended-ms], :as plan}
          (:memory/commitment memory)
        {:keys [goal baseline-ms]} spec
        prior (get estimates goal 100)
        elapsed (when started-ms (- ended-ms started-ms))
        failed? (= :failed (:memory/event memory))
        ;; Elapsed time can include breaks or a detour. Limit the weight of
        ;; any one errand, especially a failure caused by a town-wide
        ;; shortage.
        sample (cond failed? (min 200 (+ prior 50))
                     (and baseline-ms elapsed (pos? elapsed))
                       (max 50 (min 200 (/ (* 100 elapsed) baseline-ms)))
                     :else prior)
        estimate (Math/round (double (/ (+ (* 3 prior) sample) 4)))
        lesson (str (cond failed? "I couldn't finish this errand."
                          (not (and elapsed baseline-ms))
                            "I finished this errand."
                          (and elapsed baseline-ms (> elapsed baseline-ms))
                            "This took longer than the usual estimate."
                          (and elapsed baseline-ms (< elapsed baseline-ms))
                            "I finished faster than the usual estimate."
                          :else "I finished as expected.")
                    (if (= estimate 100)
                      " I'll use the usual time estimate next time."
                      (str " I'll allow "
                           (abs (- estimate 100))
                           "% "
                           (if (> estimate 100) "more" "less")
                           " time than usual next time.")))]
    [(assoc estimates goal estimate)
     (conj tx
           [:db/retract (:db/id memory) :memory/review-for]
           [:db/add (:db/id plan) :commitment/lesson lesson])]))

(defn learn
  [town id]
  (let [person (d/entity town [:citizen/id id])]
    (when-let [pending (seq (:memory/_review-for person))]
      (let [[estimates tx] (reduce review
                             [(:citizen/plan-estimates person {}) []]
                             (sort-by (juxt :memory/occurred-ms :db/id)
                                      pending))]
        (conj tx
              [:db/add (:db/id person) :citizen/plan-estimates estimates])))))

(defn- rows
  [plans]
  (->> plans
       (sort-by (juxt :commitment/created-ms :db/id) #(compare %2 %1))
       (mapv (fn [{:commitment/keys [spec citizen status created-ms deadline-ms
                                     progress outcome conversation lesson],
                   :as plan}]
               {:id (:db/id plan),
                :title (:title spec),
                :reason (:reason spec),
                :citizen (:citizen/id citizen),
                :status status,
                :created-ms created-ms,
                :deadline-ms deadline-ms,
                :progress (or progress (:progress spec)),
                :outcome outcome,
                :lesson lesson,
                :conversation (:db/id conversation)}))))

(defn plans
  [town id]
  (rows (:commitment/_household (d/entity town [:household/id id]))))

(defn citizen-plans
  [town id]
  (rows (:commitment/_citizen (d/entity town [:citizen/id id]))))
