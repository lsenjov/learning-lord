(ns learning-lord.town.commissioning
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.household :as household]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.names :as names]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.trade :as trade]))

(def ^:private hour 3600000)

(defn- carpenter?
  [contact]
  (or (:carpentry? contact)
      (= :carpenter (:profession contact))
      (contains? (:goods contact) :carpentry)))

(defn- contacts [citizen] (get-in citizen [:citizen/trade-memory :people]))

(defn- builder-visible?
  [customer other]
  (or (= :carpenter (:citizen/profession other))
      (carpenter? (get (contacts customer) (:citizen/id other)))))

(defn- ready?
  [citizen id request time]
  (let [until (:citizen/construction-retries citizen)]
    (<= (max (get until id 0) (get until [id (:kind request)] 0)) time)))

(defn- nearest
  [room from choices]
  (first (sort-by (juxt :distance :target)
                  (for [{:keys [position], :as lead} choices
                        :when position
                        :let [distance
                                (navigation/path-distance room from position)]
                        :when (< distance ##Inf)]
                    (assoc lead :distance distance)))))

(defn- destination
  [town citizen request time]
  (let [room (household/room-geometry town)
        here (:citizen/position citizen)
        visible (for [eid (trade/visible-contacts town citizen)
                      :let [other (d/entity town eid)
                            id (:citizen/id other)]
                      :when (ready? citizen id request time)]
                  {:target id,
                   :position (:citizen/position other),
                   :ask? (not (builder-visible? citizen other))})
        known (for [[id contact] (contacts citizen)
                    :when (and (carpenter? contact)
                               (not= id (:citizen/id citizen))
                               (or (nil? (:home contact))
                                   (not= (:home contact)
                                         (:citizen/home citizen)))
                               (ready? citizen id request time))]
                {:target id, :position (:position contact)})
        workshops (for [[id place] (:citizen/discovered-places citizen)
                        :when (and (= :carpenter (:profession place))
                                   (not= id (:citizen/home citizen))
                                   (ready? citizen id request time))]
                    {:target id,
                     :workshop? true,
                     :position (household/workshop-position room place)})]
    (or (nearest room here (remove :ask? visible))
        (nearest room here (concat known workshops))
        (nearest room
                 here
                 (filter #(and
                            (:ask? %)
                            (trade/in-talking-range? room here (:position %)))
                   visible)))))

(defn- pursuing?
  [town home]
  (some (fn [{:keys [v]}]
          (and (= :commission (:kind v)) (= home (:customer v))))
        (d/datoms town :aevt :citizen/action)))

(defn- requests
  [town citizen]
  (if (= household/estate-id (:citizen/household citizen))
    (when-let [request (get-in citizen [:citizen/estate-orders :construction])]
      (when (and (= household/estate-id (:citizen/id citizen))
                 (not= :off (get-in citizen [:citizen/duties :hiring] :high))
                 (or (not (household/at-home? town citizen))
                     (household/estate-site-valid? town request)))
        [request]))
    (if (household/at-home? town citizen)
      (construction/household-requests town citizen)
      (:citizen/construction-plan citizen))))

(defn target
  [town citizen time]
  (let [home (:citizen/household citizen)]
    (when-let [plans (requests town citizen)]
      (when-not (pursuing? town home)
        (let [visits (for [request plans
                           :let [lead (destination town citizen request time)]
                           :when lead]
                       (assoc (dissoc lead :distance)
                         :kind :commission
                         :activity :finding-carpenter
                         :customer home
                         :request request))]
          (or (first (remove :ask? visits)) (first visits)))))))

(defn- authorized?
  [citizen action]
  (or (not (:player-order? (:request action)))
      (and (= household/estate-id (:citizen/id citizen))
           (not= :off (get-in citizen [:citizen/duties :hiring] :high))
           (= (:request action)
              (get-in citizen [:citizen/estate-orders :construction])))))

(defn- clear
  [town citizen]
  (d/db-with town [[:db/retract (:db/id citizen) :citizen/action]]))

(defn- finish
  [town buyer]
  (d/db-with (clear town buyer)
             [[:db/retract (:db/id buyer) :citizen/construction-plan]]))

(defn- retry
  [town citizen ids status until]
  (let [retries (reduce #(assoc %1 %2 until)
                  (:citizen/construction-retries citizen {})
                  (remove nil? ids))]
    (d/db-with (clear town citizen)
               [{:db/id (:db/id citizen),
                 :citizen/construction-retries retries,
                 :citizen/construction-status status}])))

(defn- seen
  [town citizen {:keys [target workshop? request]} time]
  (if workshop?
    (some (fn [eid]
            (let [other (d/entity town eid)]
              (when (and (builder-visible? citizen other)
                         (ready? citizen (:citizen/id other) request time))
                other)))
          (sort (trade/visible-contacts town citizen)))
    (let [other (d/entity town [:citizen/id target])]
      (when (and other
                 (navigation/visible? (household/room-geometry town)
                                      (:citizen/position citizen)
                                      (:citizen/position other)
                                      true))
        other))))

(defn approach
  [town citizen action time end move-towards urgent?]
  (cond (or (urgent? town citizen time) (not (authorized? citizen action)))
          [(clear town citizen) time]
        (:arrived? action) [town end]
        :else
          (let [other (seen town citizen action time)
                destination (or (:citizen/position other) (:position action))
                here (:citizen/position citizen)
                current (if other
                          (assoc action
                            :target (:citizen/id other)
                            :position destination
                            :workshop? false)
                          action)
                update-action #(d/db-with town
                                          [[:db/add (:db/id citizen)
                                            :citizen/action %]])]
            (if (or (= here destination)
                    (and other
                         (trade/in-talking-range? (household/room-geometry town)
                                                  here
                                                  destination)))
              [(update-action (assoc current :arrived? true)) time]
              (let [db (if (= action current) town (update-action current))
                    [moved stop] (move-towards db
                                               (d/entity db (:db/id citizen))
                                               destination
                                               time
                                               end)]
                (if (and (< time end) (identical? db moved))
                  [(retry db citizen [(:target current)] :missed (+ time hour))
                   time]
                  [moved stop]))))))

(defn- dialogue
  [town buyer other time lines]
  (d/db-with
    town
    [{:conversation/kind :construction,
      :conversation/start-ms time,
      :conversation/end-ms time,
      :conversation/location {:position (:citizen/position buyer)},
      :conversation/participants [(:citizen/id buyer) (:citizen/id other)],
      :conversation/members [(:db/id buyer) (:db/id other)],
      :conversation/turns
        (mapv (fn [[speaker text]]
                {:speaker (:citizen/id speaker), :time-ms time, :text text})
          lines)}]))

(defn- ask
  [town buyer other time]
  (let [[id contact]
          (first (for [[id contact] (sort-by key (contacts other))
                       :when (and (carpenter? contact)
                                  (:position contact)
                                  (not= (:home contact) (:citizen/home buyer))
                                  (not= id (:citizen/id buyer))
                                  (let [known (get (contacts buyer) id)]
                                    (or (not (carpenter? known))
                                        (not= (:position known)
                                              (:position contact)))))]
                   [id contact]))
        answer (if id
                 (str "Try "
                      (names/citizen-name town id)
                      ". I can show you where I saw them.")
                 "I don't know anyone else to suggest.")]
    (cond-> (-> town
                (dialogue buyer
                          other
                          time
                          [[buyer "Do you know a carpenter?"] [other answer]])
                (retry buyer
                       [(:citizen/id other)]
                       :searching
                       (+ time calendar/day-ms)))
      id (d/db-with [[:db/add (:db/id buyer) :citizen/trade-memory
                      (update-in (:citizen/trade-memory buyer {})
                                 [:people id]
                                 merge
                                 (select-keys contact
                                              [:profession :position :home])
                                 {:carpentry? true})]]))))

(defn- discussion
  [customer builder request {:keys [rate asking bid status hours]}]
  (let [kind (str/replace (name (:kind request)) "-" " ")
        question [customer
                  (str "Could you build the "
                       kind
                       " at "
                       (str/join ", " (:position request))
                       "?")]]
    (if asking
      (cond-> [question
               [builder
                (str "I charge "
                     rate
                     " coins an hour. That comes to "
                     asking
                     " coins in all.")]]
        (< bid asking) (conj [customer (str "Would you take " bid " coins?")])
        true (conj
               [(if (< bid asking) builder customer)
                (if (= status :agreed) "Agreed." "I can't agree to that.")]))
      [question
       [builder
        (case status
          :busy (str "I'm on another job. Try me again in about "
                     (if (= 1 hours) "an hour." (str hours " hours.")))
          :unreachable "I can't reach that site."
          :unfunded "Let's discuss that when you can pay."
          "I can't take this on.")]])))

(defn- negotiate
  [town buyer builder request time]
  (let [id (:citizen/id builder)
        home (:citizen/home builder)
        [after {:keys [rate hours status], :as result}]
          (construction/commission town buyer builder request time)
        memory (assoc-in (:citizen/trade-memory buyer {})
                 [:people id]
                 (merge (get (contacts buyer) id)
                        {:profession (:citizen/profession builder),
                         :home home,
                         :carpentry? true,
                         :position (:citizen/position builder)}))
        db (-> after
               (dialogue buyer
                         builder
                         time
                         (discussion buyer builder request result))
               (d/db-with [(cond-> {:db/id (:db/id buyer),
                                    :citizen/trade-memory memory}
                             rate (assoc :citizen/last-carpentry-rate rate))]))]
    (if (= :agreed status)
      (finish db buyer)
      (retry db
             buyer
             (if (= :busy status)
               [id home]
               (map #(vector % (:kind request)) (remove nil? [id home])))
             status
             (+ time
                (case status
                  :busy (* hours hour)
                  :declined calendar/day-ms
                  hour))))))

(defn- arrive
  [town buyer {:keys [target request], :as action} time urgent?]
  (let [other (seen town buyer action time)]
    (cond (or (not (authorized? buyer action)) (urgent? town buyer time))
            (clear town buyer)
          (not (construction/current-request? town buyer request))
            (if (:player-order? request)
              (retry town buyer [target] :blocked (+ time hour))
              (finish town buyer))
          (not (and other
                    (not= (:citizen/household other) (:citizen/household buyer))
                    (trade/in-talking-range? (household/room-geometry town)
                                             (:citizen/position buyer)
                                             (:citizen/position other))
                    (not (:citizen/wake-ms other))
                    (not (urgent? town other time))
                    (not-any? :citizen/conversation [buyer other])
                    (not-any? (trade/negotiating town)
                              [(:citizen/id buyer) (:citizen/id other)])))
            (retry town buyer [target] :missed (+ time (if other 60000 hour)))
          (knowledge/known? other :carpentry)
            (negotiate town buyer other request time)
          :else (ask town buyer other time))))

;; Like hiring, settle only after both participants have moved to the same
;; instant.
(defn progress
  [town time urgent?]
  (reduce (fn [db {:keys [e v]}]
            (if (and (= :commission (:kind v)) (:arrived? v))
              (arrive db (d/entity db e) v time urgent?)
              db))
    town
    (d/datoms town :aevt :citizen/action)))
