(ns learning-lord.town.caravan
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.market :as market]
            [learning-lord.town.pricing :as pricing]))

(def trade-goods (disj (set (keys pricing/starting-prices)) :sheep))

(defn active [town] (:town/caravan (d/entity town [:town/id :town])))

(defn update-visit
  [town visit]
  {:db/id (:db/id (d/entity town [:town/id :town])), :town/caravan visit})

(defn export-rate [good] (/ (pricing/baseline good) 2))

(defn import-rate [good] (* 3 (export-rate good)))

(defn import-price
  [unit-price quantity]
  (let [total (* unit-price quantity)]
    (if (integer? total) total (inc (quot total 1)))))

(defn price
  [direction good quantity]
  (case direction
    :export (quot (* (export-rate good) quantity) 1)
    :import (import-price (import-rate good) quantity)))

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

(defn- record-close
  [town visit]
  (let [town-entity (d/entity town [:town/id :town])
        visit-record (select-keys visit [:day :imports :exports])
        visits (conj (vec (:town/caravan-visits town-entity)) visit-record)]
    (d/db-with town
               [[:db/retract (:db/id town-entity) :town/caravan]
                {:db/id (:db/id town-entity), :town/caravan-visits visits}])))

(defn direction
  [{:keys [buyer seller]}]
  (cond (= buyer :caravan) :export
        (= seller :caravan) :import))

;; Social follow-ups use entity IDs as random seeds. Keep the transcript
;; on the resident so logging a trade cannot change later conversations.
(defn read-dialogue
  [town [_ resident index]]
  (get (:citizen/caravan-conversations (d/entity town resident)) index))

(defn- save-dialogue
  [town record]
  (let [[_ resident index] (:db/id record)
        history (:citizen/caravan-conversations (d/entity town resident) [])]
    [:db/add resident :citizen/caravan-conversations
     (assoc history index record)]))

(defn start-dialogue
  [town resident {:keys [buyer seller good contact-ms], :as action}]
  (let [buyer (or buyer (:citizen/id resident))
        speaker (:citizen/id resident)
        item (str/replace (name good) "-" " ")
        id [:caravan (:db/id resident)
            (count (:citizen/caravan-conversations resident))]
        record {:db/id id,
                :conversation/kind :caravan,
                :conversation/start-ms contact-ms,
                :conversation/location {:landmark :market-square},
                :conversation/subject {:kind :caravan, :good good},
                :conversation/participants [buyer seller],
                :conversation/turns
                  [{:speaker speaker,
                    :time-ms contact-ms,
                    :text (if (= buyer :caravan)
                            (str "What would you pay for " item "?")
                            (str "Do you have any " item " to sell?"))}]}]
    [(d/db-with town [(save-dialogue town record)])
     (assoc action :dialogue id)]))

(defn- rate-text
  [good unit-price]
  (str unit-price
       (if (= 1 unit-price) " coin" " coins")
       (if (= 1 (goods/grams good)) " per gram" " per unit")))

(defn- offer-text
  [good quantity {:keys [action side coins final? unit-price]}]
  (case action
    :quote (str "I pay "
                (rate-text good unit-price)
                ", rounded down for the whole lot.")
    :accept "Agreed."
    :reject "No deal."
    (let [lot (str quantity
                   (if (= 1 (goods/grams good))
                     " g"
                     (if (= 1 quantity) " unit" " units"))
                   " of "
                   (str/replace (name good) "-" " "))]
      (str (if (= side :buyer) "I'll pay " "I'm asking ")
           coins
           (if (= 1 coins) " coin" " coins")
           " for "
           lot
           "."
           (when (and unit-price (= action :offer))
             (str " That's "
                  (rate-text good unit-price)
                  ", rounded up for the whole lot."))
           (when final? " That's my final offer.")))))

(defn record-turn
  [town {:keys [dialogue turns quantity good]}]
  (let [record (read-dialogue town dialogue)
        [buyer seller] (:conversation/participants record)
        turn (peek turns)
        line {:speaker (if (= :buyer (:side turn)) buyer seller),
              :time-ms (:time-ms turn),
              :text (offer-text good quantity turn)}]
    (d/db-with
      town
      [(save-dialogue town (update record :conversation/turns conj line))])))

(defn end-dialogue
  [town {:keys [dialogue]} time outcome]
  (when dialogue
    (let [record (read-dialogue town dialogue)
          [buyer seller] (:conversation/participants record)
          turns (:conversation/turns record)
          line (fn [speaker text] {:speaker speaker, :text text, :time-ms time})
          replies (case outcome
                    :out-of-stock [(line seller "I have none to sell.")]
                    :unaffordable [(line seller "I do.")
                                   (line buyer "I can't buy any today.")]
                    nil)]
      (when-not (:conversation/end-ms record)
        (save-dialogue town
                       (assoc record
                         :conversation/end-ms (max time (:time-ms (peek turns)))
                         :conversation/end-reason outcome
                         :conversation/turns (into turns replies)))))))

(defn- bans [town] (:town/caravan-bans (d/entity town [:town/id :town]) #{}))

(defn allowed?
  [town resident good direction]
  (or (= household/estate-id (:citizen/household resident))
      (not (contains? (bans town) [good direction]))))

(defn- cancel-caravan-actions
  [town banned-good time]
  (let [tx (for [{:keys [e v]} (d/datoms town :aevt :citizen/action)
                 :let [dir (direction v)]
                 :when dir
                 :let [person (d/entity town e)
                       market (:citizen/market person)
                       end (end-dialogue
                             town
                             v
                             time
                             (if banned-good :prohibited :departed))]
                 :when (or (nil? banned-good)
                           (and (= banned-good (:good v))
                                (not (allowed? town person banned-good dir))))]
             (cond-> [[:db/retract e :citizen/action]]
               end (conj end)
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
    (cancel-caravan-actions town
                            good
                            (:town/time-ms (d/entity town [:town/id :town])
                                           0))))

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
                       (cancel-caravan-actions nil time))
                   town)]
        (if (and present?
                 (not= day (:day visit))
                 (not= day (:day (peek (:town/caravan-visits root))))
                 (d/entity town [:place/id :market-square]))
          (d/db-with town
                     [(update-visit
                        town
                        {:day day, :asked #{}, :imports {}, :exports {}})])
          town))
      town)))
