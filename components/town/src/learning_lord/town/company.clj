(ns learning-lord.town.company
  (:require [datascript.core :as d]
            [learning-lord.town.conversation :as conversation]
            [learning-lord.town.household :as household]
            [learning-lord.town.leisure :as leisure]
            [learning-lord.town.needs :as needs]
            [learning-lord.town.trade :as trade]))

(defn deadline
  [town time end]
  (reduce (fn [limit {:keys [v]}]
            (if (< time (:until-ms v)) (min limit (:until-ms v)) limit))
    end
    (d/datoms town :aevt :citizen/company)))

(defn- available?
  [town citizen other time free?]
  (and citizen
       (< time (:citizen/idle-until-ms citizen 0))
       (leisure/active citizen)
       (not (:citizen/action citizen))
       (not (:citizen/wake-ms citizen))
       (or (not= :walking (:citizen/activity citizen))
           (= time (:citizen/idle-since-ms citizen)))
       (or (not (:citizen/conversation citizen))
           (some #{(:citizen/id other)}
                 (:conversation/participants (:citizen/conversation citizen))))
       (free? town citizen time)))

(defn- preference
  [citizen partner time]
  (let [choice (leisure/choose citizen
                               time
                               [{:kind :company,
                                 :partner (:citizen/id partner)}])
        alternative (leisure/active citizen)
        leaving? (and (= :walking (:citizen/activity citizen))
                      (> (:score alternative) (:score choice)))]
    (when-not leaving? choice)))

(defn- invite
  [town [a b] time free? busy]
  (let [left (d/entity town a)
        right (d/entity town b)]
    (if-let [[x y] (when (and (not (:citizen/company left))
                              (not (:citizen/company right))
                              (available? town left right time free?)
                              (available? town right left time free?)
                              (not-any? @busy
                                        [(:citizen/id left)
                                         (:citizen/id right)])
                              (trade/in-talking-range?
                                (household/room-geometry town)
                                (:citizen/position left)
                                (:citizen/position right)))
                     (let [x (preference left right time)
                           y (preference right left time)]
                       (when (and x y (>= (max (:score x) (:score y)) 0.2))
                         [x y])))]
      (let [until (reduce min
                    (min (:citizen/idle-until-ms left)
                         (:citizen/idle-until-ms right))
                    (filter #(> % time)
                      (map #(needs/satisfied-at % time) [left right])))
            join (fn [c choice]
                   (cond-> {:db/id (:db/id c),
                            :citizen/company (assoc choice :until-ms until)}
                     (= :walking (:citizen/activity c)) (assoc :citizen/activity
                                                          :idle :citizen/leisure
                                                          choice)))]
        (d/db-with town [(join left x) (join right y)]))
      town)))

(defn reconcile
  [town time free?]
  (let [busy (delay (trade/negotiating town))
        leaving (for [{:keys [e v]} (d/datoms town :aevt :citizen/company)
                      :let [c (d/entity town e)
                            other (d/entity town [:citizen/id (:partner v)])]
                      :when (or (>= time (:until-ms v))
                                (not= (:citizen/id c)
                                      (get-in other
                                              [:citizen/company :partner]))
                                (not (available? town c other time free?))
                                (not (available? town other c time free?))
                                (some @busy [(:citizen/id c) (:partner v)])
                                (not (trade/in-talking-range?
                                       (household/room-geometry town)
                                       (:citizen/position c)
                                       (:citizen/position other))))]
                  [:db/retract e :citizen/company])
        town (if (seq leaving) (d/db-with town leaving) town)]
    (if (or (seq leaving)
            (zero? (mod time 60000))
            (some #(= time (:v %))
                  (d/datoms town :aevt :citizen/idle-since-ms)))
      (reduce #(invite %1 %2 time free? busy) town (conversation/nearby town))
      town)))
