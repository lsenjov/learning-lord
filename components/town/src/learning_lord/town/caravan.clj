(ns learning-lord.town.caravan
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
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

(defn direction
  [{:keys [buyer seller]}]
  (cond (= buyer :caravan) :export
        (= seller :caravan) :import))

(defn- bans [town] (:town/caravan-bans (d/entity town [:town/id :town]) #{}))

(defn allowed?
  [town resident good direction]
  (or (= household/estate-id (:citizen/household resident))
      (not (contains? (bans town) [good direction]))))

(defn- cancel-caravan-actions
  [town banned-good]
  (let [tx (for [{:keys [e v]} (d/datoms town :aevt :citizen/action)
                 :let [dir (direction v)]
                 :when dir
                 :let [person (d/entity town e)
                       market (:citizen/market person)]
                 :when (or (nil? banned-good)
                           (and (= banned-good (:good v))
                                (not (allowed? town person banned-good dir))))]
             (cond-> [[:db/retract e :citizen/action]]
               ;; Otherwise leaving the square blames the original supplier
               ;; for a missed order.
               (and banned-good (= dir :import) (get-in market [:trip :order]))
                 (conj [:db/add e :citizen/market
                        (assoc-in market [:trip :attempted?] true)])))]
    (if (seq tx) (d/db-with town (apply concat tx)) town)))

(defn set-permissions
  [town good imports? exports?]
  (let [rules (-> (bans town)
                  ((if imports? disj conj) [good :import])
                  ((if exports? disj conj) [good :export]))
        town (d/db-with town [{:town/id :town, :town/caravan-bans rules}])]
    (cancel-caravan-actions town good)))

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
                       (cancel-caravan-actions nil))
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
