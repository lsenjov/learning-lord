(ns learning-lord.town.caravan
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.market :as market]
            [learning-lord.town.pricing :as pricing]))

(def capacity 15000)

(defn active [town] (:town/caravan (d/entity town [:town/id :town])))

(defn update-visit
  [town visit]
  {:db/id (:db/id (d/entity town [:town/id :town])), :town/caravan visit})

(defn limit-price
  [good quantity]
  (if (pos? quantity)
    (let [lot-value (* (pricing/baseline good) quantity)]
      (case good
        :onions (max 0 (long (Math/floor (double (/ lot-value 2)))))
        :charcoal (max 0 (long (Math/ceil (double (* lot-value 3/2)))))
        0))
    0))

(defn room
  [visit good]
  (max 0
       (quot (- capacity (goods/weight (:cargo visit {})))
             (goods/grams good 1))))

(defn- visit-day? [day] (and (pos? day) (= 1 (mod day 3))))

(defn deadline
  [start end]
  (let [day (calendar/calendar-day start)]
    (if (visit-day? day)
      (let [[open close] (market/hours start)]
        (cond (< start open) (min end open)
              (< start close) (min end close)
              :else end))
      end)))

(defn- summary [visit] (select-keys visit [:coins :cargo]))

(defn- record-close
  [town visit]
  (let [town-entity (d/entity town [:town/id :town])
        visit-record {:day (:day visit),
                      :opening (:opening visit),
                      :closing (summary visit)}
        visits (conj (vec (:town/caravan-visits town-entity)) visit-record)]
    (d/db-with town
               [[:db/retract (:db/id town-entity) :town/caravan]
                {:db/id (:db/id town-entity), :town/caravan-visits visits}])))

(defn- cancel-caravan-actions
  [town]
  (let [actions (d/datoms town :aevt :citizen/action)
        tx (for [datom actions
                 :let [action (:v datom)]
                 :when (or (= :caravan (:buyer action))
                           (= :caravan (:seller action)))]
             [:db/retract (:e datom) :citizen/action])]
    (if (seq tx) (d/db-with town tx) town)))

(def ^:private opening {:coins 150, :cargo {:charcoal 6}})

(defn sync-visit
  [town time]
  (let [root (d/entity town [:town/id :town])
        visit (:town/caravan root)
        day (calendar/calendar-day time)]
    (if (or visit (visit-day? day))
      (let [[open close] (market/hours time)
            present? (and (visit-day? day) (<= open time) (< time close))
            town (if (and visit (or (not present?) (not= day (:day visit))))
                   (-> town
                       (record-close visit)
                       cancel-caravan-actions)
                   town)]
        (if (and present?
                 (not= day (:day visit))
                 (not= day (:day (peek (:town/caravan-visits root))))
                 (d/entity town [:place/id :market-square]))
          (d/db-with town
                     [(update-visit town
                                    (assoc opening
                                      :day day
                                      :asked #{}
                                      :opening opening))])
          town))
      town)))
