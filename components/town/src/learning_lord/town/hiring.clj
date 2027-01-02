(ns learning-lord.town.hiring
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.commitments :as commitments]
            [learning-lord.town.domestic :as domestic]
            [learning-lord.town.household :as household]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.production :as production]
            [learning-lord.town.treasury :as treasury]
            [learning-lord.town.trade :as trade]))

(def ^:private hour 3600000)
(def ^:private baseline (* 4 pricing/baseline-hourly-return))

(defn- lord? [person] (= household/estate-id (:citizen/household person)))
(defn- orders [town] (:town/hiring-request (d/entity town [:town/id :town])))
(defn- person [town id] (d/entity town [:citizen/id id]))

(defn- priorities
  [duties]
  (when-not (and (map? duties)
                 (every? #{:hiring :water} (keys duties))
                 (every? #{:high :low :off} (vals duties)))
    (throw (ex-info "Choose high, low or off for each duty." {})))
  (merge {:hiring :off, :water :off} duties))

(defn- assigned
  [citizen]
  (or (:citizen/duties citizen)
      (if (lord? citizen)
        {:hiring :high, :water :high}
        {:hiring :off, :water :off})))

(defn request
  ([town candidate duties] (request town candidate duties baseline))
  ([town candidate duties cap]
   (let [worker (person town candidate)
         current (orders town)
         duties (priorities duties)]
     (when (or (not (household/purse town worker)) (lord? worker))
       (throw (ex-info "Choose a resident outside the estate household." {})))
     (when-not (and (pos-int? cap) (some #{:high :low} (vals duties)))
       (throw (ex-info "Choose a duty and a positive wage cap." {})))
     (when (#{:negotiating :seeking} (:status current))
       (throw (ex-info "A recruiter is already out on a visit." {})))
     (d/db-with town
                [{:town/id :town,
                  :town/hiring-request {:candidate candidate,
                                        :duties duties,
                                        :cap cap,
                                        :id (inc (:id current 0)),
                                        :status :pending}}]))))

(defn set-duties
  [town worker duties]
  (let [citizen (person town worker)]
    (when-not (or (lord? citizen) (:citizen/shift citizen))
      (throw (ex-info "Choose the ruler or a hired worker." {})))
    (d/db-with town
               [{:db/id (:db/id citizen),
                 :citizen/duties (priorities duties)}])))

(defn staff
  [town]
  (mapv (fn [{:keys [e v]}]
          (let [citizen (d/entity town e)]
            {:name v,
             :lord? (lord? citizen),
             :duties (assigned citizen),
             :activity (:citizen/activity citizen),
             :request (when (lord? citizen) (orders town)),
             :shift (:citizen/shift citizen),
             :next-shift (:citizen/next-shift citizen)}))
    (sort-by :v (d/datoms town :aevt :citizen/id))))

(defn on-duty?
  [citizen time]
  (or (lord? citizen)
      (when-let [{:keys [start-ms end-ms]} (:citizen/shift citizen)]
        (and (<= start-ms time) (< time end-ms)))))

(defn- estate-home
  [town]
  (:household/home (d/entity town [:household/id household/estate-id])))

(defn estate-position
  [town]
  (when-let [home (estate-home town)]
    (let [place (d/entity town [:place/id home])]
      (or (:door (:home/room place)) (:place/position place)))))

(defn at-estate?
  [town citizen]
  (when-let [home (estate-home town)]
    (let [position (:citizen/position citizen)]
      (or (= position (estate-position town))
          (household/at-home? town
                              {:citizen/home home,
                               :citizen/position position})))))

(defn read-orders
  [town citizen time]
  (if (and (on-duty? citizen time) (at-estate? town citizen))
    (let [order (orders town)]
      (d/db-with town
                 [{:db/id (:db/id citizen),
                   :citizen/reported-ms time,
                   :citizen/estate-orders
                     {:duties (assigned citizen),
                      :construction (when (= household/estate-id
                                             (:citizen/id citizen))
                                      (:household/construction-request
                                        (household/purse town citizen))),
                      :request (when (= :pending (:status order)) order)}}]))
    town))

(defn priority
  [citizen duty time]
  (when (on-duty? citizen time)
    (get-in citizen [:citizen/estate-orders :duties duty] :off)))

(defn- visible-position
  [town recruiter candidate]
  (let [point (:citizen/position candidate)]
    (when (and point
               (navigation/visible? (household/room-geometry town)
                                    (:citizen/position recruiter)
                                    point
                                    true))
      point)))

(defn target
  [town citizen time]
  (when-let [{:keys [candidate id]} (get-in citizen
                                            [:citizen/estate-orders :request])]
    (when (and (#{:high :low} (priority citizen :hiring time))
               (not= (:citizen/id citizen) candidate))
      (when-let [position
                   (or (visible-position town citizen (person town candidate))
                       (get-in citizen
                               [:citizen/trade-memory :people candidate
                                :position]))]
        {:kind :recruit, :activity :hiring, :request id, :position position}))))

(defn- available?
  [town candidate {:keys [duties]} start]
  (and (household/purse town candidate)
       (not (lord? candidate))
       (or (= :off (:water duties)) (knowledge/known? candidate :water))
       (<= (get-in candidate [:citizen/shift :end-ms] 0) start)
       (nil? (:citizen/next-shift candidate))
       (not-any? #(> (:commitment/deadline-ms %) start)
                 (commitments/assigned town candidate))))

(defn- authorized?
  [recruiter time]
  (and (on-duty? recruiter time) (not= :off (:hiring (assigned recruiter)))))

(defn- valid-request?
  [order citizen action]
  (and (= (:id order) (:request action))
       (or (= :pending (:status order))
           (and (= :seeking (:status order))
                (= (:recruiter order) (:citizen/id citizen))))))

(defn- update-order [order] {:town/id :town, :town/hiring-request order})

(defn approach
  [town citizen action time end move-towards urgent?]
  (let [order (orders town)
        id (:db/id citizen)
        clear [[:db/retract id :citizen/action]
               [:db/add id :citizen/estate-orders
                (dissoc (:citizen/estate-orders citizen) :request)]]]
    (if-not (valid-request? order citizen action)
      [(d/db-with town clear) time]
      (let [order (assoc order
                    :recruiter (:citizen/id citizen)
                    :status :seeking)
            candidate (person town (:candidate order))
            target (or (visible-position town citizen candidate)
                       (:position action))
            cancel (fn [status] [(d/db-with town
                                            (conj clear
                                                  (update-order (assoc order
                                                                  :status
                                                                    status))))
                                 time])]
        (cond (or (not (on-duty? citizen time)) (urgent? town citizen time))
                (cancel :interrupted)
              (:arrived? action) [town end]
              (or (= target (:citizen/position citizen))
                  (and (= target (:citizen/position candidate))
                       (trade/in-talking-range? (household/room-geometry town)
                                                (:citizen/position citizen)
                                                target)))
                [(d/db-with town
                            [(update-order order)
                             [:db/add id :citizen/action
                              (assoc action :arrived? true)]]) time]
              :else
                (let [town (if (= target (:position action))
                             town
                             (d/db-with town
                                        [[:db/add id :citizen/action
                                          (assoc action :position target)]]))
                      [moved until]
                        (move-towards town (d/entity town id) target time end)]
                  (if (and (< time end) (identical? moved town))
                    (cancel :missed)
                    [(if (= order (orders moved))
                       moved
                       (d/db-with moved [(update-order order)])) until])))))))

(defn- line [speaker time text] {:speaker speaker, :time-ms time, :text text})

(defn- start-talk
  [town recruiter candidate order time]
  (let
    [names [(:citizen/id recruiter) (:citizen/id candidate)]
     members [(:db/id recruiter) (:db/id candidate)]
     start (+ time
              (- calendar/day-ms
                 (mod (calendar/civil-time-ms time) calendar/day-ms))
              (* 8 hour))
     jobs (str/join
            " and "
            (keep (fn [[duty words]]
                    (when (not= :off (get-in order [:duties duty])) words))
                  [[:hiring "hire workers"] [:water "fill the estate jug"]]))
     question
       (str
         "Will you "
         jobs
         " at the estate tomorrow from 8 am to noon? I'll show you where to report.")
     minimum (long (Math/ceil
                     (double (* 4
                                (max production/minimum-hourly-return
                                     (domestic/hourly-value town candidate))))))
     rate (max baseline minimum)
     talk {:kind :hiring-talk,
           :seller (second names),
           :next-turn (+ time trade/turn-ms),
           :shift {:start-ms start,
                   :end-ms (+ start (* 4 hour)),
                   :estate-position (estate-position town)},
           :terms {:turns [],
                   :minimum minimum,
                   :maximum (:cap order),
                   :ask (+ rate (quot rate 10)),
                   :sell-baseline rate,
                   :bid (min (:cap order) (quot (* 9 baseline) 10)),
                   :buy-baseline baseline}}
     {:keys [db-after tempids]}
       (d/with town
               [{:db/id "talk",
                 :conversation/kind :hiring,
                 :conversation/start-ms time,
                 :conversation/location {:position (:citizen/position
                                                     recruiter)},
                 :conversation/participants names,
                 :conversation/members members,
                 :conversation/turns [(line (first names) time question)]}])]
    (d/db-with db-after
               [(update-order (assoc order :status :negotiating))
                [:db/add (first members) :citizen/action
                 (assoc talk :dialogue (tempids "talk"))]
                [:db/add (first members) :citizen/activity :hiring]
                [:db/retract (second members) :citizen/idle-until-ms]
                [:db/retract (second members) :citizen/idle-since-ms]
                [:db/add (second members) :citizen/action {:kind :hiring-talk}]
                [:db/add (second members) :citizen/activity
                 :negotiating-pay]])))

(defn- book-shift
  [candidate time shift duties]
  (if (< time (get-in candidate [:citizen/shift :end-ms] 0))
    {:db/id (:db/id candidate),
     :citizen/next-shift (assoc shift :duties duties)}
    {:db/id (:db/id candidate), :citizen/duties duties, :citizen/shift shift}))

(defn- finish-shifts
  [town time]
  (reduce (fn [db {:keys [e v]}]
            (let [worker (d/entity db e)]
              (if (< time (get-in worker [:citizen/shift :end-ms]))
                db
                (d/db-with
                  db
                  [[:db/retract e :citizen/next-shift]
                   (book-shift worker time (dissoc v :duties) (:duties v))]))))
    town
    (d/datoms town :aevt :citizen/next-shift)))

(defn- close-talk
  [town recruiter candidate order time status wage]
  (let [id (:db/id recruiter)
        worker (:db/id candidate)
        {:keys [dialogue shift]} (:citizen/action recruiter)
        recipient (household/purse town candidate)
        hired? (= :accepted status)
        tx [(update-order (assoc order :status status))
            {:db/id dialogue,
             :conversation/end-ms time,
             :conversation/end-reason status} [:db/retract id :citizen/action]
            [:db/retract worker :citizen/action]
            [:db/add id :citizen/estate-orders
             (dissoc (:citizen/estate-orders recruiter) :request)]]
        db (d/db-with town
                      (cond-> tx
                        hired? (conj (treasury/coin-change town (- wage))
                                     {:db/id (:db/id recipient),
                                      :household/coins
                                        (+ (:household/coins recipient) wage)}
                                     (book-shift candidate
                                                 time
                                                 (assoc shift :wage wage)
                                                 (:duties order)))))]
    (if hired?
      (cond-> (household/record-payment db candidate wage)
        (lord? recruiter) (household/record-payment recruiter (- wage)))
      db)))

(defn- negotiate
  [town recruiter candidate order time urgent?]
  (let [{:keys [terms dialogue next-turn shift]} (:citizen/action recruiter)
        finish (fn [db status wage]
                 (close-talk db recruiter candidate order time status wage))]
    (cond (or (not (on-duty? recruiter time))
              (urgent? town recruiter time)
              (urgent? town candidate time))
            (finish town :interrupted nil)
          (< time next-turn) town
          :else (let [turns (:turns terms)
                      worker? (even? (count turns))
                      speaker (if worker? (:candidate order) (:recruiter order))
                      {:keys [action coins], :as turn}
                        (if (available? town candidate order (:start-ms shift))
                          (trade/negotiation-turn terms (count turns))
                          {:action :reject})
                      wage (:coins (peek turns))
                      message (case action
                                :reject "I must decline."
                                :accept "Agreed."
                                (str (if worker? "I ask " "I can pay ")
                                     coins
                                     " coins for the shift."))
                      record (d/entity town dialogue)
                      db (d/db-with town
                                    [[:db/add dialogue :conversation/turns
                                      (conj (:conversation/turns record)
                                            (line speaker time message))]])]
                  (case action
                    :accept
                      (finish
                        db
                        (cond (not (authorized? recruiter time)) :interrupted
                              (> wage (:coins (treasury/balances db))) :unfunded
                              :else :accepted)
                        wage)
                    :reject (finish db :declined nil)
                    (d/db-with db
                               [[:db/add (:db/id recruiter) :citizen/action
                                 (->
                                   (:citizen/action recruiter)
                                   (update-in [:terms :turns] conj turn)
                                   (update :next-turn + trade/turn-ms))]]))))))

;; Resolve contact only after both citizens have advanced to the same instant.
(defn progress
  [town time urgent?]
  (let [town (finish-shifts town time)
        {:keys [candidate recruiter status], :as order} (orders town)]
    (if (#{:seeking :negotiating} status)
      (let [worker (person town candidate)
            agent (person town recruiter)]
        (cond (= status :negotiating)
                (negotiate town agent worker order time urgent?)
              (not (get-in agent [:citizen/action :arrived?])) town
              (and (not (:citizen/action worker))
                   (not (:citizen/foraging worker))
                   (not (:citizen/wake-ms worker))
                   (not (:citizen/conversation worker))
                   (not-any? (trade/negotiating town) [candidate recruiter])
                   (not (urgent? town worker time))
                   (trade/in-talking-range? (household/room-geometry town)
                                            (:citizen/position agent)
                                            (:citizen/position worker)))
                (start-talk town agent worker order time)
              :else (d/db-with town
                               [(update-order (assoc order :status :missed))
                                [:db/retract (:db/id agent) :citizen/action]
                                [:db/add (:db/id agent) :citizen/estate-orders
                                 (dissoc (:citizen/estate-orders agent)
                                   :request)]])))
      town)))
