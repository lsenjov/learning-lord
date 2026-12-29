(ns learning-lord.town.conversation
  "Only active conversations have state. Completed turns stand alone so
  later changes to personal memories cannot rewrite a conversation."
  (:require [learning-lord.town.planning :as planning]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.knowledge :as knowledge]
            [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.woodland :as woodland]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.question-needs :as needs]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.water :as water]))

(def ^:private cooldown-ms 3600000)
(def ^:private opportunity-ms 10000)
(def ^:private stationary-ms 60000)

(defn- location-text
  [{:keys [home landmark position]}]
  (if-let [place (or home landmark)]
    (-> (name place)
        (str/replace #"-home$" "'s home")
        (str/replace "-" " ")
        str/capitalize)
    (apply format "Outdoors at (%.1f, %.1f)" (map double position))))

(defn- summary
  [{:conversation/keys [participants start-ms end-ms kind location end-reason
                        subject],
    id :db/id}]
  {:id id,
   :participants participants,
   :start-ms start-ms,
   :end-ms end-ms,
   :location (location-text location),
   :status (if end-ms :finished :ongoing),
   :subject (case kind
              :breakfast "Breakfast"
              :instruction (str (first (knowledge/catalogue (:good subject)))
                                " lesson")
              (if (#{:request :outcome} (:kind subject))
                "Household plans"
                (speech/subject subject))),
   :end-reason (case end-reason
                 :left "They moved out of earshot."
                 :urgent "Someone had a more pressing need."
                 :trading "A negotiation began."
                 :breakfast "Breakfast ended."
                 :activity "They went back to what they were doing."
                 :finished "They had nothing more to share."
                 nil)})

(defn conversations
  [town citizen-id]
  (->> (:conversation/_members (d/entity town [:citizen/id citizen-id]))
       (sort-by :conversation/start-ms >)
       (mapv summary)))

(defn conversation
  [town id]
  (let [record (d/entity town id)]
    (when (:conversation/start-ms record)
      (let [turns (:conversation/turns record)]
        (assoc (summary record)
          :turns (mapv (fn [{:keys [speaker time-ms], :as turn}]
                         {:speaker speaker,
                          :time-ms time-ms,
                          :text (or (:text turn) (speech/spoken turn time-ms))})
                   turns)
          :learned (reduce (fn [by-person turn]
                             (reduce #(update %1
                                              %2
                                              conj
                                              (case (:kind turn)
                                                :outcome (:report turn)
                                                :promise
                                                  (str
                                                    (if (= %2 (:speaker turn))
                                                      "I"
                                                      (str/capitalize
                                                        (name (:speaker turn))))
                                                    " promised to "
                                                    (:intent (:spec turn))
                                                    ".")
                                                (speech/learned turn)))
                               by-person
                               (:learners turn)))
                     (zipmap (:conversation/participants record) (repeat []))
                     turns))))))

(defn- pairs
  [people]
  (for [[person & others] (take-while seq (iterate next people))
        other others]
    [person other]))

(defn- production-topic
  [town people time]
  (when (and (household/managed? town (first people))
             (apply = (map :citizen/household people)))
    (planning/production-topic town people time)))

(defn- drawing?
  [citizen]
  (let [action (:citizen/action citizen)]
    (and (:complete-ms action) (water/draw? action))))

(defn- available?
  [citizen]
  (let [action (:citizen/action citizen)
        activity (:citizen/activity citizen)]
    (not (or (:citizen/wake-ms citizen)
             (:citizen/conversation citizen)
             (#{:sleeping :seeking-food} activity)
             (and (= :seeking-water activity) (not (water/waiting? action)))
             (drawing? citizen)
             (#{:breakfast :study :experiment-trip} (:kind action))))))

(def negotiating trade/negotiating)

(defn- recent?
  [time [a b]]
  (< time
     (+ cooldown-ms
        (get (:citizen/last-conversations a) (:citizen/id b) (- cooldown-ms)))))

(defn- activity
  [citizen]
  (let [{:keys [kind started-ms complete-ms]} (:citizen/action citizen)]
    [(:citizen/activity citizen) kind started-ms complete-ms
     (:citizen/foraging citizen)]))

(defn- walking?
  [citizen]
  (and (not (water/waiting? (:citizen/action citizen)))
       (not (:citizen/foraging citizen))
       (or (= :walking (:citizen/activity citizen))
           (not (:citizen/idle-until-ms citizen)))
       (not (:complete-ms (:citizen/action citizen)))))

(defn- start
  [town citizens time kind topic stop?]
  (let [position (:citizen/position (first citizens))
        home (:home (household/room-at town position))
        landmark (when-not home
                   (or (some #(when (= position (:v %))
                                (:place/id (d/entity town (:e %))))
                             (d/datoms town :aevt :place/position))
                       (when (woodland/inside? (d/entity town
                                                         [:place/id :forest])
                                               position)
                         :forest)))
        place {:home home, :landmark landmark, :position position}
        scheduled-ends (keep #(get-in % [:citizen/action :complete-ms])
                             citizens)
        state {:until-ms (when (seq scheduled-ends) (apply min scheduled-ends)),
               :pending (dissoc topic :relevant?),
               :due-ms (+ time trade/turn-ms),
               :activities (mapv activity citizens)}
        record {:db/id "conversation",
                :conversation/start-ms time,
                :conversation/kind kind,
                :conversation/subject (select-keys topic [:kind :good]),
                :conversation/location place,
                :conversation/participants (mapv :citizen/id citizens),
                :conversation/members (mapv :db/id citizens),
                :conversation/turns [],
                :conversation/state state}]
    (d/db-with
      town
      (into [record]
            (mapcat
              (fn [citizen]
                (let [e (:db/id citizen)]
                  (cond-> [[:db/add e :citizen/conversation "conversation"]]
                    stop? (conj [:db/add e :citizen/stopped-to-talk? true]
                                [:db/retract e :citizen/idle-since-ms]
                                [:db/retract e :citizen/idle-until-ms])))))
            citizens))))

(defn breakfast
  [town members time]
  (let [citizens (mapv #(d/entity town %) members)
        busy (negotiating town)
        room (household/room-geometry town)]
    ;; Seats at opposite ends of a table can be over two metres apart.
    (if-let [topic (when (and (not-any? #(or (:citizen/wake-ms %)
                                             (:citizen/conversation %)
                                             (busy (:citizen/id %)))
                                        citizens)
                              (not-any? #(recent? time %) (pairs citizens))
                              (every? (fn [[a b]]
                                        (navigation/direct?
                                          room
                                          (:citizen/position a)
                                          (:citizen/position b)))
                                      (pairs citizens)))
                     (or (planning/topic town citizens time)
                         (questions/topic citizens time)
                         (production-topic town citizens time)))]
      (start town citizens time :breakfast topic false)
      town)))

(defn nearby
  [town]
  ;; Sweep positions by x so only neighbours need a distance and wall
  ;; check.
  (let [window (+ trade/talking-distance 1e-8)]
    (for [[a & others] (take-while
                         seq
                         (iterate next
                                  (sort-by
                                    (comp first :v)
                                    (d/datoms town :aevt :citizen/position))))
          b others
          :while (<= (- (first (:v b)) (first (:v a))) window)
          :when (<= (abs (- (second (:v b)) (second (:v a)))) window)]
      [(:e a) (:e b)])))

(defn- opportunities
  [town time urgent?]
  (let [busy (delay (negotiating town))
        room (delay (household/room-geometry town))]
    (reduce (fn [town pair]
              (let [[a b :as citizens] (mapv #(d/entity town %) pair)
                    roll (mod (hash [pair time]) 100)]
                (if-let [topic (when (and (< roll 30)
                                          (every? available? citizens)
                                          (every?
                                            (fn [[person other]]
                                              (let [partner (get-in
                                                              person
                                                              [:citizen/company
                                                               :partner])]
                                                (or (nil? partner)
                                                    (= partner
                                                       (:citizen/id other)))))
                                            [[a b] [b a]])
                                          (or (zero? (mod time stationary-ms))
                                              (some walking? citizens))
                                          (not (recent? time citizens))
                                          (not-any? #(or (@busy (:citizen/id %))
                                                         (urgent? town % time))
                                                    citizens)
                                          (trade/in-talking-range?
                                            @room
                                            (:citizen/position a)
                                            (:citizen/position b)))
                                 (or (planning/encounter town citizens time)
                                     (questions/topic citizens time)))]
                  (let [fresh? (< (- time (:occurred-ms topic)) calendar/day-ms)
                        interesting? (:relevant? topic)
                        stop? (and (or interesting? fresh?)
                                   (< roll 12)
                                   (some walking? citizens)
                                   (not-any? #(#{:walking :visiting}
                                                (:citizen/activity %))
                                             citizens)
                                   (every? #(or (walking? %)
                                                (:citizen/idle-until-ms %))
                                           citizens))]
                    (if (< roll (+ 4 (if fresh? 8 0) (if interesting? 18 0)))
                      (start town citizens time :encounter topic stop?)
                      town))
                  town)))
      town
      (nearby town))))

(defn- finish
  [town record citizens time reason]
  (let [id (:db/id record)]
    (d/db-with town
               (into [[:db/add id :conversation/end-ms time]
                      [:db/add id :conversation/end-reason reason]
                      [:db/retract id :conversation/state]]
                     (mapcat (fn [citizen]
                               (let [e (:db/id citizen)
                                     others (remove #{(:citizen/id citizen)}
                                              (:conversation/participants
                                                record))]
                                 [[:db/retract e :citizen/conversation]
                                  [:db/retract e :citizen/stopped-to-talk?]
                                  [:db/add e :citizen/last-conversations
                                   (merge (:citizen/last-conversations citizen)
                                          (zipmap others (repeat time)))]])))
                     citizens))))

(defn- supply-question
  [town
   {:keys [speaker recipient good question-id question-type excluding],
    :as turn} time]
  (let [buyer (d/entity town [:citizen/id speaker])
        seller (d/entity town [:citizen/id recipient])
        q (d/entity town question-id)]
    (when (and (#{:supplier :availability} question-type)
               (not= recipient excluding)
               (= :open (:question/status q))
               (trade/known-supplier? buyer seller good time)
               (availability/seller-knows-good? seller good))
      (when-let [n (needs/shortfall town q time)]
        (when (pos? n) (assoc turn :wanted n))))))

(defn- stock-answer
  [town {:keys [speaker good wanted], :as turn} time]
  (let [seller (d/entity town [:citizen/id speaker])
        stock (:available
                (availability/sale-stock town seller good :choose time false)
                0)
        estimate (when (zero? stock)
                   (economy/restock-estimate town seller good time))]
    (cond-> (assoc turn :available (min wanted stock))
      estimate (assoc :restock-ms estimate))))

(defn- enquiry-memory
  [town {:keys [kind speaker recipient good wanted], :as turn} id time]
  (let [listener (d/entity town [:citizen/id recipient])
        eid (:db/id listener)
        memory {:memory/citizen eid,
                :memory/conversation id,
                :memory/good good,
                :memory/wanted wanted,
                :memory/occurred-ms time,
                :memory/learned-ms time,
                :memory/trade-at [eid time]}]
    (if (= kind :question)
      (cond-> (assoc memory
                :memory/type :enquiry
                :memory/role :seller
                :memory/partner speaker)
        (not (availability/on-sale? town listener good)) (assoc :memory/outcome
                                                           :out-of-stock))
      (assoc memory
        :memory/type :stock-answer
        :memory/originator speaker
        :memory/fact (select-keys turn [:available :restock-ms])))))

(defn- recheck
  [town {:keys [kind speaker originator interaction answer-to], :as pending}
   time]
  (cond (= kind :question) (or (supply-question town pending time) pending)
        (= kind :stock-answer) (stock-answer town pending time)
        (and (= kind :restock) (= speaker originator))
          (let [seller (d/entity town [:citizen/id speaker])]
            (cond (some #(= interaction (:db/id %))
                        (availability/current-restocks seller time))
                    (assoc pending :occurred-ms time)
                  answer-to
                    {:kind :unknown, :speaker speaker, :answer-to answer-to}
                  :else (speech/acknowledgement speaker)))
        :else pending))

(defn- complete
  [town record citizens time ending]
  (let [id (:db/id record)
        state (:conversation/state record)
        pending (recheck town (:pending state) time)
        utterance
          (speech/utterance pending time (peek (:conversation/turns record)))
        reports (if (and (#{:question :stock-answer} (:kind utterance))
                         (:wanted utterance))
                  [(enquiry-memory town utterance id time)]
                  (speech/reports citizens utterance id time))
        names (into {} (map (juxt :db/id :citizen/id)) citizens)
        turn (assoc utterance
               :time-ms time
               :learners (case (:kind utterance)
                           :outcome [(:listener utterance)]
                           (:promise :production-plan)
                             (:conversation/participants record)
                           (mapv #(names (:memory/citizen %)) reports)))
        turns (conj (:conversation/turns record) turn)
        town (d/db-with town
                        (conj reports [:db/add id :conversation/turns turns]))
        town (availability/hear town reports)
        town
          (case (:kind turn)
            :outcome (planning/hear town turn id time)
            :promise
              (plans/accept town citizens (:speaker turn) (:spec turn) id time)
            :production-plan (plans/announce-production
                               town
                               citizens
                               (:speaker turn)
                               (select-keys turn [:good :quantity :inputs])
                               id
                               time)
            town)
        updates (questions/record-turn town turn id (dec (count turns)))
        town (if (seq updates) (d/db-with town updates) town)
        people (mapv #(d/entity town (:db/id %)) citizens)
        breakfast? (= :breakfast (:conversation/kind record))
        reply (when-not ending
                (or (cond (= :request (:kind turn)) (planning/promise-turn turn)
                          (#{:promise :outcome} (:kind turn))
                            (or (if breakfast?
                                  (planning/topic town people time)
                                  (planning/encounter town people time))
                                (questions/topic people time))
                          (= :production-plan (:kind turn))
                            (questions/topic people time)
                          (or (:question-id turn) (:answer-to turn))
                            (questions/reply town turn time)
                          (:interaction turn)
                            (let [other (first (remove #{(:speaker turn)}
                                                 (:conversation/participants
                                                   record)))
                                  next-topic (speech/topic people time turn)]
                              (if (and next-topic
                                       (or (= :breakfast
                                              (:conversation/kind record))
                                           (< (mod (hash [id time]) 100) 55)))
                                next-topic
                                (cond-> (speech/acknowledgement other)
                                  next-topic (assoc :return? true)))))
                    (when breakfast? (production-topic town people time))))]
    (if reply
      (d/db-with town
                 [[:db/add id :conversation/state
                   (assoc state
                     :pending (dissoc reply :relevant?)
                     :due-ms (+ time trade/turn-ms))]])
      (finish town
              record
              people
              time
              (or ending (if (:return? turn) :activity :finished))))))

(defn- progress
  [town record time busy urgent?]
  (let [citizens (mapv #(d/entity town [:citizen/id %])
                   (:conversation/participants record))
        breakfast? (= :breakfast (:conversation/kind record))
        {:keys [activities due-ms until-ms]} (:conversation/state record)
        [a b] citizens
        reason (cond (some #(@busy (:citizen/id %)) citizens) :trading
                     (some :citizen/wake-ms citizens) :urgent
                     (and (not breakfast?)
                          (some #(urgent? town % time) citizens))
                       :urgent
                     (not= activities (mapv activity citizens))
                       (if breakfast? :breakfast :activity)
                     (and (not breakfast?)
                          (not (trade/in-talking-range? (household/room-geometry
                                                          town)
                                                        (:citizen/position a)
                                                        (:citizen/position b))))
                       :left)]
    ;; A scheduled activity can finish at the same instant as a full turn.
    (cond (and (= due-ms time)
               (or (nil? reason)
                   (and (= until-ms time) (#{:breakfast :activity} reason))
                   (and (#{:urgent :activity} reason)
                        (some drawing? citizens))))
            (complete town record citizens time reason)
          reason (finish town record citizens time reason)
          :else town)))

(defn active [town] (d/datoms town :aevt :conversation/state))

(defn deadline
  [town active time end quiet? next-decision]
  (let [interval (if quiet? stationary-ms opportunity-ms)]
    (reduce (fn [limit {:keys [e v]}]
              (reduce (fn [until citizen]
                        (next-decision town citizen time until))
                (min limit
                     (:due-ms v)
                     (if (> (or (:until-ms v) 0) time) (:until-ms v) limit))
                (:conversation/members (d/entity town e))))
      (min end (+ time (- interval (mod time interval))))
      active)))

(defn progress-active
  [town active time urgent?]
  (if (seq active)
    (let [busy (delay (negotiating town))]
      (reduce #(progress %1 (d/entity %1 (:e %2)) time busy urgent?)
        town
        active))
    town))

(defn advance
  [town active time urgent?]
  (let [town (progress-active town active time urgent?)]
    (if (and (zero? (mod time opportunity-ms))
             (or (seq (d/datoms town :aevt :memory/interaction))
                 (seq (d/datoms town :aevt :question/active-for))
                 (seq (d/datoms town :aevt :household/home))))
      (opportunities town time urgent?)
      town)))
