(ns learning-lord.town.benefits
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.household :as household]))

(def ^:private goods
  {:axe {:purpose :chop-wood, :skill :felling, :hours 20.0, :life-units 100},
   :rope {:purpose :haul, :hours 10.0, :life-units 100},
   :pickaxe {:purpose :mine, :skill :mining, :hours 20.0, :life-units 100},
   :sickle
     {:purpose :harvest, :skill :cultivation, :hours 20.0, :life-units 100},
   :hoe
     {:purpose :cultivate, :skill :cultivation, :hours 20.0, :life-units 100},
   :shears
     {:purpose :shear-animals, :skill :shearing, :hours 20.0, :life-units 100},
   :knife {:purpose :cut, :skill :cooking, :hours 20.0, :life-units 100},
   :hammer
     {:purpose :build, :skill :blacksmithing, :hours 20.0, :life-units 100},
   :candle {:purpose :light, :hours 1.0, :life-units 6},
   :shoes {:purpose :protect-feet, :hours 2.0, :life-units 60000},
   :boots {:purpose :protect-feet, :hours 5.0, :life-units 150000},
   :blanket {:purpose :keep-warm, :hours 45.0, :life-units 120}})

(def ^:private profession-knowledge
  {:woodcutter #{:axe},
   :miner #{:pickaxe :rope},
   :farmer #{:sickle :hoe},
   :shepherd #{:shears},
   :blacksmith #{:hammer},
   :butcher #{:knife},
   :shoemaker #{:shoes :boots},
   :carpenter #{:hammer :axe},
   :tanner #{:knife},
   :cook #{:knife},
   :tailor #{:shears :blanket},
   :chandler #{:candle}})

(defn- entry
  [good]
  (let [{:keys [skill hours life-units]} (get goods good)]
    (cond-> {:exists? true,
             :expected-hours-saved (or hours 1.0),
             :uses 0,
             :observations 0,
             :life-units (or life-units 100)}
      skill (assoc :production-skill skill))))

(defn- residents
  [town]
  (map #(d/entity town (first %))
    (d/q '[:find ?e :where [?e :citizen/id]] town)))

(defn- distance
  [a b]
  (when (and (sequential? a) (sequential? b))
    (Math/hypot (- (double (first a)) (double (first b)))
                (- (double (second a)) (double (second b))))))

(defn- home-of
  [town citizen]
  (or (:citizen/household citizen)
      (some (fn [h]
              (when (= (:citizen/home citizen) (:household/home h))
                (:household/id h)))
            (map #(d/entity town (first %))
              (d/q '[:find ?e :where [?e :household/id]] town)))))

(defn- visible
  [town citizen time]
  (let [h (d/entity town [:household/id (home-of town citizen)])
        room (household/room-at town (:citizen/position citizen))
        used (for [[_ item] (:household/items h)
                   :when (and (goods (:good item))
                              (pos? (:remaining item 0))
                              (= (:holder item) (:citizen/id citizen)))]
               (:good item))]
    {:room (:id room),
     :position (:citizen/position citizen),
     :goods (cond-> (set used)
              (and room
                   (= (:home room) (:household/home h))
                   (> (:household/lit-until-ms h 0) time))
                (conj :candle))}))

(defn- conversation-goods
  [town citizen]
  (when-let [cid (:citizen/conversation citizen)]
    (let [conv (if (:conversation/subject cid)
                 cid
                 (d/entity town (or (:db/id cid) cid)))]
      (when (some #{(:citizen/id citizen)} (:conversation/participants conv))
        (let [{:keys [kind good]} (:conversation/subject conv)]
          (cond-> #{} good (conj good)))))))

(defn observe
  [town time]
  (let [people (vec (residents town))
        sights (mapv #(visible town % time) people)
        updates
          (for [[observer here] (map vector people sights)
                :let [own (:citizen/benefits observer {})
                      seen (into #{}
                                 (comp (filter
                                         #(and (= (:room here) (:room %))
                                               (or (:room here)
                                                   (<= (or (distance
                                                             (:position here)
                                                             (:position %))
                                                           ##Inf)
                                                       24.0))))
                                       (mapcat :goods))
                                 sights)
                      trained (profession-knowledge (:citizen/profession
                                                      observer)
                                                    #{})
                      talked (conversation-goods town observer)
                      benefits
                        (reduce (fn [m good]
                                  (let [old (get m good (entry good))
                                        n (if (seen good)
                                            (min 3 (inc (:observations old 0)))
                                            (:observations old 0))
                                        understands? (or (trained good)
                                                         (contains? talked good)
                                                         (>= n 2))]
                                    (assoc m
                                      good (cond-> (assoc old :observations n)
                                             understands? (assoc :purpose
                                                            (:purpose (goods
                                                                        good)))
                                             (and understands?
                                                  (>= (get-in observer
                                                              [:citizen/traits
                                                               :openness]
                                                              0.5)
                                                      0.5))
                                               (assoc :trial? true)))))
                          own
                          (filter goods (into (into seen trained) talked)))]
                :when (not= own benefits)]
            {:db/id (:db/id observer), :citizen/benefits benefits})]
    (if (seq updates) (d/db-with town (vec updates)) town)))

(defn record-use
  "Updates one citizen's learned lifetime savings estimate from personal use."
  [town citizen good actual-saved-hours units]
  (let [n (max 1e-9 (double units))
        sample (* (max 0.0 (/ (double actual-saved-hours) n))
                  (double (:life-units (get goods good)
                                       (:life-units (entry good)))))
        old (get (:citizen/benefits citizen) good (entry good))
        uses (:uses old 0)
        expected (if (zero? uses)
                   sample
                   (/ (+ (* (:expected-hours-saved old 0.0) uses) sample)
                      (inc uses)))
        failed? (zero? sample)
        failures (if failed? (inc (:failures old 0)) 0)
        updated (assoc old
                  :exists? true
                  :expected-hours-saved expected
                  :uses (inc uses)
                  :failures failures
                  :abandoned? (>= failures 2)
                  :trial? true)]
    (d/db-with town
               [{:db/id (:db/id citizen),
                 :citizen/benefits (assoc (:citizen/benefits citizen {})
                                     good updated)}])))

(defn worthwhile?
  "Compares the learned lifetime savings with the price at the citizen's hourly value."
  [citizen good expected-price hourly-value]
  (when-let [item (get (:citizen/benefits citizen) good)]
    (and (or (:purpose item) (:trial? item) (pos? (:uses item 0)))
         (not (:abandoned? item))
         (> (* (max 0.0 (double (:expected-hours-saved item 0.0)))
               (max 0.0 (double hourly-value)))
            (max 0.0 (double expected-price))))))

(defn illuminate
  "Applies a darkness penalty to detailed indoor work and lights from household stock."
  [town citizen time hours]
  (let [work-hours (max 0.0 (double hours))
        civil-hour (mod (/ (calendar/civil-time-ms time) 3600000.0) 24.0)
        daylight? (and (<= 6.0 civil-hour) (< civil-hour 18.0))
        hid (home-of town citizen)
        h (when hid (d/entity town [:household/id hid]))
        location (:home (household/room-at town (:citizen/position citizen)))
        at-home? (and h (= location (:household/home h)))
        lit-until (if (and at-home? h) (:household/lit-until-ms h 0) 0)
        lit? (and at-home? (> lit-until time))
        stock (max 0 (long (if h (:household/candles h 0))))
        [db lit?] (cond (or daylight? lit?) [town lit?]
                        (and at-home? (pos? stock))
                          [(d/db-with town
                                      [{:db/id (:db/id h),
                                        :household/candles (dec stock),
                                        :household/lit-until-ms
                                          (+ time (* 6 3600000))}]) true]
                        :else [town false])]
    [(if (and lit? (not daylight?))
       (record-use db citizen :candle (* 0.5 work-hours) work-hours)
       db)
     (if (or daylight? lit? (not at-home?)) work-hours (* 1.5 work-hours))]))
