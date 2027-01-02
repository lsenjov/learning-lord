(ns learning-lord.town.interface
  (:require [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.caravan :as caravan]
            [learning-lord.town.commitments :as commitments]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.room :as room]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.conversation :as conversation]
            [learning-lord.town.land :as land]
            [learning-lord.town.treasury :as treasury]
            [learning-lord.town.warehouse :as warehouse]
            [learning-lord.town.settlement :as settlement]
            [learning-lord.town.household :as household]
            [learning-lord.town.hiring :as hiring]
            [learning-lord.town.industry :as industry]
            [learning-lord.town.kitchen :as kitchen]
            [learning-lord.town.inspection :as inspection]
            [learning-lord.town.learning :as learning]
            [learning-lord.town.memory :as memory]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.report :as report]
            [learning-lord.town.simulation :as simulation]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.names :as names]))

(def staff hiring/staff)
(def request-hire hiring/request)
(def set-duties hiring/set-duties)
(def plans commitments/plans)
(def citizen-plans commitments/citizen-plans)
(def knowledge knowledge/inspect)
(def skills skills/inspect)
(def dimensions simulation/dimensions)
(def places simulation/places)
(def stations industry/stations)
(def meal? (set (keys industry/meals)))
(def meal-label kitchen/label)
(def label industry/label)
(def room-layout household/room-layout)
(def room-layouts household/room-layouts)
(def add-bed household/add-bed)
(def add-object household/add-object)
(def initial-town simulation/initial-town)
(def expanded-town settlement/expanded)
(def citizen-name names/citizen-name)
(def household-name names/household-name)
(def place-name names/place-name)
(def time-ms simulation/time-ms)
(def clock-minute simulation/clock-minute)
(def civil-time-ms simulation/civil-time-ms)
(def calendar-day simulation/calendar-day)
(def peasants simulation/peasants)
(def household-balances simulation/household-balances)
(def estate-id household/estate-id)
(def estate-kinds household/estate-kinds)
(def estate-sites household/estate-sites)
(def furniture-bounds room/furniture-bounds)
(def estate-quote construction/estate-quote)
(def accept-estate-quote construction/accept-estate-quote)
(def cancel-estate-order construction/cancel-estate-order)
(def estate-status construction/estate-status)
(def household-economy report/household-economy)
(def inspect-citizen simulation/inspect-citizen)
(def questions questions/questions)
(def question questions/question)
(def conversations conversation/conversations)
(def conversation conversation/conversation)
(def explored-regions simulation/explored-regions)
(def discovered-places simulation/discovered-places)
(def set-well-water simulation/set-well-water)
(def observe-well simulation/observe-well)
(def make-thirsty simulation/make-thirsty)
(def advance simulation/advance)
(def tick simulation/tick)
(def remembered-sources memory/remembered-sources)
(def finish-learning learning/finish-all)
(def ledger trade/ledger)

(defn advance-orders
  [town ids]
  (let [people (set ids)]
    (for [o (advance/orders town)
          :when (or (people (:buyer o)) (people (:seller o)))]
      (assoc o :reserved (advance/reserved o)))))

(defn planned-orders
  [town household-id citizen-id]
  (let [people
          (if citizen-id
            #{citizen-id}
            (into #{} (map :citizen/id) (household/members town household-id)))
        orders (fn [index role by]
                 (->> (d/datoms town :aevt index)
                      (map #(advance/order town (:e %)))
                      (filter #(people (role %)))
                      (sort-by (juxt by :id))
                      (mapv #(assoc % :reserved (advance/reserved %)))))
        placed (orders :advance/waiting :buyer :deadline-ms)
        waiting (into #{} (map :id) placed)
        history (->> (advance-orders town people)
                     (filter #(and (:ended-ms %)
                                   (or (people (:seller %))
                                       (not (waiting (:id %))))))
                     (sort-by (juxt (comp - :ended-ms) :id))
                     vec)]
    {:fulfil (orders :advance/due :seller :accepted-ms),
     :placed placed,
     :history history}))

(def market-goods inspection/market-goods)
(def caravan-goods (filterv caravan/trade-goods market-goods))
(defn caravan-position
  [town]
  (when (caravan/active town)
    (:place/position (d/entity town [:place/id :market-square]))))
(def caravan-allowed? caravan/allowed?)
(def set-caravan-permissions caravan/set-permissions)
(def refresh-market inspection/refresh-market)
(def market-days inspection/market-days)
(def completed-days inspection/completed-days)
(def dump-town! inspection/dump-town!)
(def production-inputs inspection/production-inputs)

(def plots land/grants)
(def grant land/grant)

(def settle settlement/settle)
(def professions settlement/professions)

(def max-members settlement/max-members)

(def treasury treasury/balances)
(defn warehouse
  [town]
  (when (d/entity town [:household/id estate-id]) (warehouse/inspect town)))

(def designate-warehouse household/designate-warehouse)
(def tariff-receipts treasury/tariff-receipts)
(def give treasury/give)

(def taxable-goods tax/taxable-goods)
(def tax-register tax/register)
(def tax-policy-keys tax/policy-keys)
(def policy tax/policy)
(def set-policy tax/set-policy)
