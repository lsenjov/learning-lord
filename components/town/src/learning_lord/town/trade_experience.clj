(ns learning-lord.town.trade-experience
  "Firsthand trade accounts and reports share the original interaction.
  Citizens choose suppliers from their own recent memories."
  (:require [learning-lord.town.goods :as goods]
            [learning-lord.town.availability :as availability]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.food :as food]
            [learning-lord.town.memory :as memory]))

(def ^:private week-ms (* 7 calendar/day-ms))

(def recent availability/recent)
(def supplier-reports availability/reports)

(defn- purpose
  [{:keys [good plan commission domestic responsibility]}]
  (cond commission :commission
        (or plan (and responsibility (not domestic))) :production
        (goods/garment? (or domestic good)) :clothing
        (pos? (food/kcal-per-unit good)) :food
        :else :purchase))

(defn- quote-details
  [{:keys [coins tariff revenue-tax], :as turn}]
  (cond-> (select-keys turn [:coins :time-ms :final?])
    revenue-tax (assoc :net (- coins tariff revenue-tax))))

(defn- common-details
  [{:keys [wanted offered contact-ms]}
   {:keys [time-ms good turns quantity outcome coins seller tariff]}]
  (let [importing? (= :caravan seller)
        quotes (for [turn turns
                     :when (:coins turn)]
                 (if importing? (update turn :coins + (:tariff turn 0)) turn))
        asks (filter #(= :seller (:side %)) quotes)
        bid (last (filter #(= :buyer (:side %)) quotes))
        ;; An interrupted inquiry may end before any offer was made.
        answered? (or (seq quotes) (not (#{:lost-contact :cancelled} outcome)))]
    (cond-> {:memory/type :trade,
             :memory/interaction "interaction",
             :memory/good good,
             :memory/occurred-ms time-ms,
             :memory/learned-ms time-ms,
             :memory/outcome outcome,
             :memory/purchased (if (= :accepted outcome) quantity 0)}
      wanted (assoc :memory/wanted wanted)
      (and answered? offered) (assoc :memory/offered offered)
      answered? (assoc :memory/negotiated quantity)
      coins (assoc :memory/coins (if importing? (+ coins (or tariff 0)) coins))
      contact-ms (assoc :memory/negotiation-ms (- time-ms contact-ms))
      (seq asks) (assoc :memory/first-ask
                   (quote-details (first asks)) :memory/last-ask
                   (quote-details (last asks)))
      bid (assoc :memory/last-bid (quote-details bid)))))

(defn- account
  [details citizen role partner]
  (assoc details
    :memory/citizen (:db/id citizen)
    :memory/trade-at [(:db/id citizen) (:memory/occurred-ms details)]
    :memory/originator (:citizen/id citizen)
    :memory/role role
    :memory/partner partner))

(defn transaction
  [buyer seller
   {:keys [started-ms contact-ms maximum minimum buy-unit sell-unit plan
           commission chest],
    :as action} entry]
  (let [details (common-details action entry)
        products (into #{}
                       (keep (fn [{:keys [good missing]}]
                               (when (pos? (get missing (:good entry) 0))
                                 good)))
                       plan)
        paid? (= :accepted (:outcome entry))
        purchase (cond-> (assoc (account details buyer :buyer (:seller entry))
                           :db/id "purchase"
                           :memory/purpose (purpose action))
                   (and started-ms contact-ms) (assoc :memory/travel-ms
                                                 (- contact-ms started-ms))
                   buy-unit (assoc :memory/expected-unit-price buy-unit)
                   maximum (assoc :memory/maximum (:budget action maximum))
                   commission (assoc :memory/commission commission)
                   (seq products) (assoc :memory/planned-products products)
                   (and paid? (not chest)) (assoc :memory/collection-ms 0))]
    (cond-> [{:db/id "interaction", :trade/entry entry}]
      buyer (conj purchase)
      seller (conj (cond-> (account details seller :seller (:buyer entry))
                     sell-unit (assoc :memory/expected-unit-price sell-unit)
                     minimum (assoc :memory/minimum minimum)
                     (:minimum-net action) (assoc :memory/minimum-net
                                             (:minimum-net action))
                     (:clearance? entry) (assoc :memory/clearance? true)
                     ;; The seller cannot see the buyer's purse.
                     (= :unaffordable (:outcome entry)) (assoc :memory/outcome
                                                          :no-deal)))
      (and buyer paid? chest) (conj [:db/add (:db/id buyer)
                                     :citizen/collection-memory "purchase"]))))

(defn- refusal-days
  [[_ days :as history]
   {:memory/keys [outcome occurred-ms interaction clearance? minimum minimum-net
                  last-bid]}]
  ;; Newest first. Without a normal sale, the first refusal dates the
  ;; surplus.
  (cond
    (or (= :out-of-stock outcome)
        (and (= :accepted outcome) (:sold-out? (:trade/entry interaction))))
      (reduced history)
    (and (= :accepted outcome) (not clearance?)) (reduced [occurred-ms days])
    (and (= :rejected outcome)
         (:coins last-bid)
         minimum
         (or (< (:coins last-bid) minimum)
             (and minimum-net (:net last-bid) (< (:net last-bid) minimum-net))))
      [occurred-ms (conj days (calendar/calendar-day occurred-ms))]
    :else history))

(defn clearance-discount
  "Discount supported by this seller's unsold stock history."
  [seller good time]
  (let [db (d/entity-db seller)
        id (:db/id seller)
        records (when (:memory/trade-at (d/schema db))
                  (d/rseek-datoms db :avet :memory/trade-at [id time]))
        sales (for [{:keys [a v e]} records
                    :while (and (= a :memory/trade-at) (= id (first v)))
                    :let [m (d/entity db e)]
                    :when (and (= :trade (:memory/type m))
                               (= :seller (:memory/role m))
                               (= good (:memory/good m)))]
                m)
        [since days] (reduce refusal-days [nil #{}] sales)]
    (if (and since (>= (- time since) week-ms) (>= (count days) 2))
      (min 1/4 (/ (count days) 10))
      0)))

(defn collection
  [buyer time]
  (when-let [purchase (:citizen/collection-memory buyer)]
    [[:db/add (:db/id purchase) :memory/collection-ms
      (- time (:memory/occurred-ms purchase))]
     [:db/retract (:db/id buyer) :citizen/collection-memory]]))

(defn latest-asking-price
  [citizen good]
  ;; A town running across a reload can still have individual quotes.
  (let [legacy (filter #(and (= :trade-quote (:observation/activity %))
                             (= :buyer (:observation/speaker-role %))
                             (= good (:observation/good %)))
                 (:observation/_citizen citizen))
        asks (for [experience (:memory/_citizen citizen)
                   ;; Cancelled orders never informed the carpenter's
                   ;; estimates.
                   :when (and (= :buyer (:memory/role experience))
                              (not= :cancelled (:memory/outcome experience))
                              (= good (:memory/good experience)))
                   :let [ask (:memory/last-ask experience)]
                   :when ask]
               {:db/id (:db/id experience),
                :observation/time-ms (:time-ms ask),
                :observation/quantity (:memory/negotiated experience),
                :observation/coins (:coins ask)})]
    (when-let [quote (reduce memory/newer nil (concat legacy asks))]
      (/ (:observation/coins quote) (:observation/quantity quote)))))
