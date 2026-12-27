(ns learning-lord.town.gathering
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]))

(def ^:private hour-ms 3600000)
(def ^:private empty-summary
  {:visits 0, :with-company 0, :distinct-total 0, :company-total 0.0})

(defn period
  [time]
  (let [hour (mod (quot (calendar/civil-time-ms time) hour-ms) 24)]
    (cond (<= 6 hour 11) :morning
          (<= 12 hour 17) :afternoon
          :else :evening)))

(defn public-places
  [town]
  (for [{:keys [e v]} (d/datoms town :aevt :place/kind)
        :when (#{:well :market-square} v)
        :let [place (d/entity town e)]
        :when (not (or (:place/owner place) (:fixture/home place)))]
    [(:place/id place) (:place/position place)]))

(defn- assigned-place
  [town places room citizen]
  (let [position (:citizen/position citizen)]
    (when (and position
               (not (:citizen/wake-ms citizen))
               (not (household/room-at town position)))
      (second
        (first (sort (for [[id point] places
                           :let [distance (navigation/distance position point)]
                           :when (and (<= distance 8.0)
                                      (navigation/direct? room position point))]
                       [distance id])))))))

(defn- accumulate
  [acc people time]
  (-> (or acc {:people #{}, :samples 0, :company-sum 0})
      (update :people into people)
      (update :samples inc)
      (update :company-sum + (count people))
      (assoc :last-ms time)))

(defn- record-visit
  [summary acc]
  (let [people (:people acc)
        company (/ (double (:company-sum acc)) (:samples acc))]
    (-> (or summary empty-summary)
        (update :visits inc)
        (update :with-company + (if (seq people) 1 0))
        (update :distinct-total + (count people))
        (update :company-total + company)
        (assoc :last-ms (:last-ms acc)))))

(defn- finish
  [state]
  (if-let [{:keys [place periods]} (:active state)]
    (reduce-kv (fn [s period acc]
                 (update-in s [:places place period] record-visit acc))
               (dissoc state :active)
               periods)
    state))

(defn- estimate
  [{:keys [distinct-total company-total visits], :as summary}]
  (assoc (select-keys summary [:visits :with-company :last-ms])
    :mean-distinct-people (/ (double distinct-total) visits)
    :mean-simultaneous-company (/ company-total visits)))

(defn estimates
  [citizen]
  (update-vals (:places (finish (:citizen/social-visits citizen)))
               #(update-vals % estimate)))

(defn- contact-ids
  [room visitors citizen]
  (into #{}
        (for [other visitors
              :when (and (not= (:db/id citizen) (:db/id other))
                         (navigation/direct? room
                                             (:citizen/position citizen)
                                             (:citizen/position other)))]
          (:citizen/id other))))

(defn- observe
  [state place contacts time-period time]
  (let [state
          (if (= place (get-in state [:active :place])) state (finish state))]
    (if place
      (-> state
          (assoc-in [:active :place] place)
          (update-in [:active :periods :overall] accumulate contacts time)
          (update-in [:active :periods time-period] accumulate contacts time))
      state)))

(defn sample
  [town time]
  (let [places (vec (public-places town))
        room (household/room-geometry town)
        citizens (map #(d/entity town (:e %)) (d/datoms town :aevt :citizen/id))
        groups (group-by #(assigned-place town places room %) citizens)
        current-period (period time)
        tx (for [[place visitors] groups
                 :let [position (:citizen/position (first visitors))
                       shared-ids (when (and place
                                             (every? #(= position
                                                         (:citizen/position %))
                                                     visitors))
                                    (into #{} (map :citizen/id visitors)))]
                 citizen visitors
                 :let [state (:citizen/social-visits citizen)]
                 :when (or place (:active state))
                 :let [contacts (when place
                                  (if shared-ids
                                    (disj shared-ids (:citizen/id citizen))
                                    (contact-ids room visitors citizen)))]]
             [:db/add (:db/id citizen) :citizen/social-visits
              (observe state place contacts current-period time)])]
    (if (seq tx) (d/db-with town tx) town)))
