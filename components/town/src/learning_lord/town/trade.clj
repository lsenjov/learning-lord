(ns learning-lord.town.trade
  (:require [learning-lord.town.advance :as advance]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.caravan :as caravan]
            [learning-lord.town.comfort :as comfort]
            [learning-lord.town.decision :as decision]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.trade-experience :as experience]
            [datascript.core :as d]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as homes]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.memory :as memory]
            [learning-lord.town.market :as market]
            [learning-lord.town.market-learning :as market-learning]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.production :as production]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.report :as report]))

(def turn-ms 10000)
(def talking-distance 2.0)
(def ^:private arrival-tolerance 1e-8)
(def ^:private speed-per-ms 0.0014)

(defn remembered-price
  [citizen side good]
  (when-let [{:keys [coins quantity]} (get-in (:citizen/trade-memory citizen)
                                              [:prices side good])]
    (/ coins quantity)))

(declare expected-price)

(defn- price-recipe
  [good]
  (if (production/recipes good) good (first (production/methods-by-good good))))

(defn- materials
  [citizen good]
  (let [method (price-recipe good)
        {:keys [inputs]} (production/recipes method)]
    (if (seq inputs)
      (* (reduce-kv (fn [sum input n]
                      (let [internal? (knowledge/known? citizen input)]
                        (+ sum
                           (* n
                              (expected-price citizen
                                              (if internal? :sell :buy)
                                              input)))))
                    0
                    inputs)
         (get production/unit-shares [method good] 0))
      0)))

(defn- price-estimate
  [citizen side good]
  (let [memory (:citizen/trade-memory citizen)
        estimate (or (get-in memory [:expected side good])
                     (get-in memory [:prices side good]))
        cost (if (= side :sell) (materials citizen good) 0)]
    (if estimate
      (max 0
           (+ (/ (:coins estimate) (:quantity estimate))
              (- cost
                 (or (:materials estimate)
                     (when (= side :sell)
                       (materials (select-keys citizen
                                               [:citizen/profession
                                                :citizen/knowledge])
                                  good))
                     0))))
      (if (and (= side :sell)
               (seq (:inputs (production/recipes (price-recipe good)))))
        (let [method (price-recipe good)
              hours (:hours (production/recipes method))]
          (+ cost
             (* pricing/baseline-hourly-return
                hours
                (get production/unit-shares [method good] 0))))
        (pricing/baseline good)))))

(defn expected-price
  [citizen side good]
  (let [price (price-estimate citizen side good)
        memory (:citizen/trade-memory citizen)
        old (get-in memory [:failed-finals good])]
    (if (and (= side :buy)
             (number? old)
             (> old price)
             (not (get-in memory [:expected :buy good])))
      (/ (+ price old) 2)
      price)))

(defn remembered-quote
  [citizen seller good]
  (let [quote (get-in (:citizen/trade-memory citizen) [:quotes [seller good]])]
    (if (map? quote) (/ (:coins quote) (:quantity quote)) quote)))

(defn- market-estimate
  [citizen seller good quantity fallback]
  (let [quote (get-in (:citizen/trade-memory citizen) [:quotes [seller good]])]
    (if (and (:unit-price quote) (not= quantity (:quantity quote)))
      (let [price (caravan/import-price (:unit-price quote) quantity)
            duty (quot (* price (rationalize (:tariff-rate quote))) 100)]
        (/ (+ price duty) quantity))
      (or (remembered-quote citizen seller good) @fallback))))

(def latest-asking-price experience/latest-asking-price)

(defn failed-final-price
  [citizen good]
  (get-in (:citizen/trade-memory citizen) [:failed-finals good]))

(defn- revise
  [memory citizen side quotes]
  (reduce-kv (fn [memory good quote]
               (let [{:keys [price quantity]}
                       (if (number? quote) {:price quote, :quantity 1} quote)
                     current (expected-price citizen side good)
                     buying? (= side :buy)]
                 (if (and price ((if buying? > <) price current))
                   (let [middle (* quantity (/ (+ current price) 2))
                         coins (if (number? quote)
                                 middle
                                 (if buying?
                                   (Math/ceil (double middle))
                                   (Math/floor (double middle))))]
                     (assoc-in memory
                       [:expected side good]
                       (cond-> {:coins (if (number? quote) coins (long coins)),
                                :quantity quantity}
                         (not buying?) (assoc :materials
                                         (materials citizen good)))))
                   memory)))
             memory
             quotes))

(defn- apply-learned-prices
  [db entity-id old-expected proposed-expected]
  (let [live-memory (:citizen/trade-memory (d/entity db entity-id))]
    (when live-memory
      (let [memory (reduce (fn [memory side]
                             (reduce-kv
                               (fn [memory good value]
                                 (if (= (get-in old-expected [side good])
                                        (get-in memory [:expected side good]))
                                   (assoc-in memory [:expected side good] value)
                                   memory))
                               memory
                               (get proposed-expected side {})))
                     live-memory
                     [:buy :sell])]
        (when (not= live-memory memory)
          [{:db/id entity-id, :citizen/trade-memory memory}])))))

(defn learn-prices
  [town citizen-id]
  (when-let [citizen (d/entity town [:citizen/id citizen-id])]
    (when-let [memory (:citizen/trade-memory citizen)]
      (let [revised (-> {}
                        (revise citizen :sell (:pending-buyer-counters memory))
                        (revise citizen :buy (:pending-finals memory)))
            proposed (:expected revised)]
        (when proposed
          [[:db.fn/call apply-learned-prices (:db/id citizen) (:expected memory)
            proposed]])))))

(defn begin-night
  [town citizen]
  (if-let [memory (:citizen/trade-memory citizen)]
    (if (or (seq (:pending-finals memory))
            (seq (:pending-buyer-counters memory)))
      (d/db-with town
                 [{:db/id (:db/id citizen),
                   :citizen/trade-memory
                     (dissoc memory :pending-finals :pending-buyer-counters)}])
      town)
    town))

(defn wake
  [town citizen]
  (if-let [memory (:citizen/trade-memory citizen)]
    (d/db-with town
               [{:db/id (:db/id citizen),
                 :citizen/trade-memory
                   (dissoc memory :missed :plank-order-failed?)}])
    town))

(defn ledger [town] (mapv :v (d/datoms town :aevt :trade/entry)))

(defn- same-household?
  [buyer seller]
  (when-let [household (:citizen/household buyer)]
    (= household (:citizen/household seller))))

(defn- citizens
  [town]
  (map #(d/entity town (:e %)) (d/datoms town :aevt :citizen/id)))

(defn- household
  [town citizen]
  (when-let [id (:citizen/household citizen)]
    (d/entity town [:household/id id])))

(defn- supplier-lead?
  [contact profession good]
  (if-let [goods (:goods contact)]
    (contains? goods good)
    (= profession (:profession contact))))

(defn pending-supplier?
  [buyer good time]
  (let [{:keys [people asked-on]} (:citizen/trade-memory buyer)
        profession (availability/supplier-profession good)
        {:keys [evidence reports]}
          (availability/supplier-search buyer good time)
        sellers (concat (keys @evidence)
                        (for [[seller item] (keys asked-on)
                              :when (= item good)]
                          seller))]
    (some (fn [seller]
            (let [contact (get people seller)]
              (and
                (< 0 (availability/sourcing-delay buyer seller good time) ##Inf)
                (or (nil? contact)
                    (supplier-lead? contact profession good)
                    (and (not (:goods contact)) (contains? @reports seller))))))
          sellers)))

(defn known-supplier?
  [buyer seller good time]
  (let [id (:citizen/id seller)
        contact (get-in buyer [:citizen/trade-memory :people id])
        profession (availability/supplier-profession good)]
    (and profession
         (not (same-household? buyer seller))
         (or (supplier-lead? contact profession good)
             (contains? (experience/supplier-reports buyer time good) id)))))

(defn- supplier-rank
  [reports seller quote]
  (let [evidence (get @reports seller)]
    (cond (= evidence :out-of-stock) 4
          quote 0
          (#{:deal :restock} evidence) 1
          (= evidence :quote) 2
          :else 3)))

(defn- trading-partner?
  [citizen other]
  (and (not= (:citizen/id citizen) (:citizen/id other))
       (not (same-household? citizen other))
       (not (#{:study :experiment-trip} (:kind (:citizen/action other))))))

(defn visible-contacts
  [town citizen]
  (let [here (:citizen/position citizen)
        room (homes/room-geometry town)]
    (into #{}
          (keep (fn [{:keys [e v]}]
                  (when (and (not= e (:db/id citizen))
                             (navigation/visible? room here v true)
                             (trading-partner? citizen (d/entity town e)))
                    e)))
          (d/datoms town :aevt :citizen/position))))

(defn- shopping-scan
  [town citizen _time]
  (let [position (:citizen/position citizen)
        room (homes/room-geometry town)
        eligible (filter #(trading-partner? citizen %) (citizens town))
        eligible-ids (into #{} (map :citizen/id) eligible)
        nearby (into {}
                     (keep (fn [other]
                             (let [point (:citizen/position other)]
                               (when
                                 (navigation/visible? room position point true)
                                 [(:citizen/id other) point]))))
                     eligible)]
    {:room room, :eligible-ids eligible-ids, :nearby nearby}))

(defn shopping-target
  "Find a reachable supplier before deciding whether to unload."
  [town citizen time good quantity explore?]
  (when (and (pos? quantity) (availability/supplier-profession good))
    (let [{:keys [people missed]} (:citizen/trade-memory citizen)
          position (:citizen/position citizen)
          profession (availability/supplier-profession good)
          {:keys [room eligible-ids nearby]}
            (decision/reuse town citizen time shopping-scan)
          {:keys [reports eligible?]}
            (availability/supplier-search citizen good time)
          contacts (for [[id contact] people
                         :when (and (eligible-ids id)
                                    (or (supplier-lead? contact profession good)
                                        (and (not (:goods contact))
                                             (contains? @reports id)))
                                    (eligible? id)
                                    (or (nearby id)
                                        (not (contains? (or missed #{})
                                                        [id good]))))
                         :let [point (or (nearby id) (:position contact))]
                         :when point]
                     {:seller id,
                      :position point,
                      :quote (remembered-quote citizen id good)})
          ;; Visiting a known supplier's workshop must respect the same
          ;; wait.
          residents (group-by (comp :home val)
                              (filter #(supplier-lead? (val %) profession good)
                                people))
          locations (for [[id place] (:citizen/discovered-places citizen)
                          :when (and (= profession (:profession place))
                                     (not (contains? (or missed #{}) [id good]))
                                     (not= id (:citizen/home citizen)))
                          :let [known (keys (residents id))
                                candidates (filter eligible? known)]
                          :when (or (empty? known) (seq candidates))
                          :let [position (homes/workshop-position room place)]
                          :when position]
                      (cond-> {:workshop id, :position position}
                        (and (seq candidates)
                             (every? #(= :out-of-stock (get @reports %))
                                     candidates))
                          (assoc :warned? true)))
          strangers (for [[id point] nearby
                          :when (and (not (contains? people id))
                                     (eligible? id)
                                     (not (contains? (or missed #{})
                                                     [id good])))]
                      {:seller id, :position point})
          sources (if explore?
                    (concat contacts locations strangers)
                    (concat contacts locations))
          target (first
                   (filter #(navigation/route room position (:position %))
                     (sort-by
                       (juxt
                         #(if (:warned? %)
                            4
                            (supplier-rank reports (:seller %) (:quote %)))
                         #(or (:quote %) ##Inf)
                         #(navigation/path-distance room position (:position %))
                         #(str (or (:seller %) (:workshop %))))
                       sources)))]
      (when target
        (cond-> target
          (= :out-of-stock (get @reports (:seller target))) (assoc :warned?
                                                              true))))))

(defn- shopping-action
  [town citizen time good quantity explore?]
  (when-let [target (shopping-target town citizen time good quantity explore?)]
    (if (zero? (goods/pack-space citizen good))
      (homes/unload town citizen)
      (merge target
             {:kind :trade,
              :activity :shopping,
              :good good,
              :wanted quantity,
              :started-ms time}))))

(defn can-source?
  [town citizen time good quantity]
  ;; A known source may require unloading provisions before the trip.
  (boolean (shopping-action town citizen time good quantity false)))

(defn- remember
  [citizen other]
  (assoc-in (:citizen/trade-memory citizen {})
    [:people (:citizen/id other)]
    {:profession (:citizen/profession other),
     :home (:citizen/home other),
     :goods (cond-> (into (knowledge/known other)
                          (mapcat #(keys (production/outputs %)))
                          (filter production/recipes (knowledge/known other)))
              (availability/seller-knows-good? other :roots)
                (into #{:roots :berries})),
     :position (:citizen/position other)}))

(defn- inventory [citizen] (:citizen/inventory citizen {}))

(defn available
  [seller good]
  (let [stock (inventory seller)
        quantity (get stock good 0)
        calories (food/carried-kcal {good 1})]
    (if (and (= :farmer (:citizen/profession seller)) (pos? calories))
      (min quantity
           (max 0
                (long (Math/floor (/ (- (food/carried-kcal stock)
                                        availability/stock-floor-kcal)
                                     calories)))))
      quantity)))

(defn caravan-trade? [action] (some? (caravan/direction action)))

(defn negotiating
  [town]
  (into #{}
        (mapcat (fn [{:keys [e v]}]
                  (when (:next-turn v)
                    [(or (:buyer v) (:citizen/id (d/entity town e)))
                     (:seller v)])))
        (d/datoms town :aevt :citizen/action)))

(defn market-decision
  [town citizen time good quantity]
  (when (and (pos? quantity)
             (availability/supplier-profession good)
             (pos? (goods/pack-space citizen good))
             (market/present? town citizen time))
    (let [busy (negotiating town)
          sellers
            (for [other (citizens town)
                  :let [id (:citizen/id other)]
                  :when (and (not (same-household? citizen other))
                             (not (busy id))
                             (availability/eligible? citizen id good time true)
                             (market/representative? town other time)
                             (availability/sale-stock town
                                                      other
                                                      good
                                                      :choose
                                                      time))]
              other)
          visitor? (and
                     (caravan/trade-goods good)
                     (< (+ time (* 2 turn-ms)) (market/closing-time time))
                     (not (busy :caravan))
                     (caravan/active town)
                     (caravan/allowed? town citizen good :import)
                     (availability/eligible? citizen :caravan good time true))
          options (cond-> (vec sellers)
                    visitor? (conj {:citizen/id :caravan,
                                    :citizen/position (:citizen/position
                                                        citizen)}))
          lot (min quantity (goods/pack-space citizen good))
          estimate (delay (expected-price citizen :buy good))
          rank (fn [{id :citizen/id}]
                 [(market-estimate citizen id good lot estimate) (= id :caravan)
                  id])]
      (when-let [seller (when-not (busy (:citizen/id citizen))
                          (first (sort-by rank options)))]
        {:kind :trade,
         :market? true,
         :seller (:citizen/id seller),
         :position (:citizen/position seller),
         :good good,
         :wanted quantity,
         :activity :shopping,
         :started-ms time}))))

(defn decision
  [town citizen time good quantity]
  (or (when (= :market (:kind (:citizen/action citizen)))
        (market-decision town citizen time good quantity))
      (shopping-action town citizen time good quantity true)))

(defn- set-action
  [town citizen action]
  (d/db-with town
             [(if action
                {:db/id (:db/id citizen), :citizen/action action}
                [:db/retract (:db/id citizen) :citizen/action])]))

(defn- stock-hours
  [good quantity]
  (if-let [yield (food/harvest good)]
    (/ quantity (* 4 yield))
    (production/stock-hours good quantity)))

(defn- discount
  [town seller source good time]
  (if (and (contains? (:costs source) good)
           (> (stock-hours good (:available source)) 4)
           (not (availability/committed? town seller good time)))
    (experience/clearance-discount seller good time)
    0))

(defn- gross-floor
  [{:keys [stock costs available]} good n share rate]
  (let [discount (if (>= (stock-hours good (- available n)) 4) rate 0)]
    (tax/gross-price (pricing/seller-floor stock costs good n discount) share)))

(defn- clearance-valid?
  [town seller source good quantity amount share time]
  (let [rate (discount town (d/entity town (:db/id seller)) source good time)]
    (and (pos? share)
         (pos? rate)
         (>= (stock-hours good (- (:available source) quantity)) 4)
         (>= amount (gross-floor source good quantity share rate)))))

(defn- ledger-entry
  [buyer seller-id {:keys [good quantity turns], :as action} time outcome]
  (cond-> {:buyer (or (:buyer action) (:citizen/id buyer)),
           :seller seller-id,
           :good good,
           :quantity quantity,
           :time-ms time,
           :turns turns,
           :outcome outcome}
    (:market? action) (assoc :market? true)))

(defn- tariff-kind
  [action]
  (case (caravan/direction action)
    :import :import-tariff
    :export :export-tariff
    nil))

(defn- duty
  [town resident action amount]
  (if-let [kind (tariff-kind action)]
    (tax/quote town resident kind amount (:tariff-rate action 0))
    0))

(defn- export-tax
  [town seller amount]
  (tax/quote town
             seller
             :revenue
             amount
             (:rate (tax/effective town seller :revenue))))

(defn- end-dialogue
  [town action time outcome]
  (if-let [end (caravan/end-dialogue town action time outcome)]
    (d/db-with town [end])
    town))

(defn cancel-inquiry
  "Retain a conversation cut short by cancellation without revising either price."
  [town buyer {:keys [seller next-turn inquiry], :as action} time]
  (let [town (end-dialogue town action time :cancelled)]
    (cond (= :caravan (:buyer action))
            (d/db-with (memory/with-schema town)
                       (experience/transaction
                         nil
                         buyer
                         action
                         (ledger-entry nil seller action time :cancelled)))
          (and next-turn (not= :introduction inquiry))
            (let [{:keys [db-after tempids]}
                    (d/with
                      (memory/with-schema town)
                      (experience/transaction
                        buyer
                        (d/entity town [:citizen/id seller])
                        action
                        (ledger-entry buyer seller action time :cancelled)))
                  purchase (d/entity db-after (tempids "purchase"))
                  db-after (if (:market? action)
                             (market/record-buyer-outcome
                               db-after
                               (d/entity db-after (:db/id buyer))
                               (:good action)
                               seller
                               :cancelled
                               time)
                             db-after)]
              (availability/record db-after purchase))
          :else town)))

(defn- settle-trade
  [town buyer seller action time outcome]
  (let [town (memory/with-schema town)
        {:keys [good quantity turns workshop]} action
        amount (:coins (last (filter :coins turns)))
        exporting? (= :caravan (:buyer action))
        importing? (= :caravan (:seller action))
        visit (when (caravan-trade? action) (caravan/active town))
        resident (or buyer seller)
        tariff (if amount (duty town resident action amount) 0)
        cost (when amount (if importing? (+ amount tariff) amount))
        revenue-tax (when (and exporting? amount)
                      (export-tax town seller amount))
        buyer-purse (household town buyer)
        seller-purse (household town seller)
        source (when (= :accepted outcome)
                 (if importing?
                   {:available quantity}
                   (availability/actual-sale-stock town
                                                   seller
                                                   good
                                                   (:chest action)
                                                   time
                                                   (:market? action))))
        chest (:chest action)
        fixture (when chest (d/entity town [:place/id chest]))
        pickup (when (and fixture (= :accepted outcome) (not (:market? action)))
                 (homes/collection-position town buyer fixture))
        seller-price (if (and (:minimum-net action) amount)
                       (- amount tariff revenue-tax)
                       amount)
        clearance? (and (= :accepted outcome)
                        (:ordinary-minimum action)
                        (< seller-price (:ordinary-minimum action)))
        sale?
          (and
            (= :accepted outcome)
            source
            (or (not (caravan-trade? action))
                (let [pending (:citizen/action (d/entity town
                                                         (:db/id resident)))]
                  (and (caravan/allowed? town
                                         resident
                                         good
                                         (caravan/direction action))
                       (:next-turn pending)
                       (= pending (update action :turns pop)))))
            (or (not (:market? action))
                (and (or exporting? (market/present? town buyer time))
                     (or importing? (market/representative? town seller time))))
            (= chest (:chest source))
            (or (:market? action) (nil? chest) pickup)
            (if exporting?
              (and visit
                   (caravan/trade-goods good)
                   (pos? amount)
                   (= amount (caravan/price :export good quantity))
                   (>= amount (:minimum action))
                   (>= seller-price (:minimum-net action)))
              (and buyer-purse
                   (<= quantity
                       (goods/pack-space buyer
                                         good
                                         (goods/meal-lots (:stock source)
                                                          good)))
                   (<= cost (:household/coins buyer-purse))))
            (or importing? seller-purse)
            (not (same-household? buyer seller))
            (<= quantity (:available source))
            (cond importing? (and visit
                                  (caravan/trade-goods good)
                                  (<= cost (:budget action))
                                  (= amount
                                     (caravan/price :import good quantity)))
                  (or clearance? (:market? action))
                    (let [share (if (:minimum-net action)
                                  1
                                  (tax/revenue-share town seller))]
                      (if clearance?
                        (clearance-valid? town
                                          seller
                                          source
                                          good
                                          quantity
                                          seller-price
                                          share
                                          time)
                        (and (pos? share)
                             (>= seller-price
                                 (gross-floor source good quantity share 0)))))
                  :else true))
        final-quote (last (filter #(and (= :seller (:side %)) (:coins %))
                            turns))
        quote (when final-quote
                (/ (+ (:coins final-quote)
                      (if importing? (:tariff final-quote 0) 0))
                   quantity))
        seller-id (or (:citizen/id seller) (:seller action))
        deal {:good good, :quantity quantity, :coins cost, :time-ms time}
        sold-out? (and sale? (= quantity (:total source)))
        contact? (and buyer seller (not= :lost-contact outcome))
        result (if (and (= :accepted outcome) (not sale?))
                 :unavailable-at-settlement
                 outcome)
        town (end-dialogue town action time result)
        buyer-memory
          (cond-> (if contact?
                    (remember buyer seller)
                    (:citizen/trade-memory buyer {}))
            (:market? action)
              (market-learning/record-buyer-outcome good seller-id result time)
            quote (assoc-in [:quotes [seller-id good]]
                    (if importing?
                      {:quantity quantity,
                       :coins (* quote quantity),
                       :unit-price (:unit-price final-quote),
                       :tariff-rate (:tariff-rate action)}
                      quote))
            (and (:commission action) (#{:unaffordable :rejected} outcome))
              (assoc :plank-order-failed? true)
            sale? (update :asked-on dissoc [seller-id good])
            (and quote (= :rejected outcome) (:final? final-quote))
              (-> (assoc-in [:expected :buy good]
                            {:coins (expected-price buyer :buy good),
                             :quantity 1})
                  (assoc-in [:failed-finals good] quote)
                  (assoc-in [:pending-finals good]
                            {:price quote, :quantity quantity}))
            (and workshop (or (not sale?) sold-out?))
              (update :missed (fnil conj #{}) [workshop good])
            sale? (assoc-in [:prices :buy good] (assoc deal :partner seller-id))
            sale? (assoc-in [:expected :buy good] deal)
            sale? (update :failed-finals dissoc good)
            sale? (update :pending-finals dissoc good))
        seller-memory
          (cond-> (if contact?
                    (remember seller buyer)
                    (:citizen/trade-memory seller {}))
            (and (= :rejected outcome)
                 (some #(and (= :buyer (:side %)) (:coins %)) turns))
              (assoc-in [:pending-buyer-counters good]
                (let [counter (last (filter #(and (= :buyer (:side %))
                                                  (:coins %))
                                      turns))]
                  {:price (/ (:coins counter) quantity), :quantity quantity}))
            sale? (assoc-in [:prices :sell good]
                    (cond-> (assoc deal
                              :partner (or (:buyer action) (:citizen/id buyer)))
                      clearance? (assoc :clearance? true)))
            sale? (update :pending-buyer-counters dissoc good)
            sale? (assoc-in [:expected :sell good]
                    (assoc (if clearance?
                             {:coins (expected-price seller :sell good),
                              :quantity 1}
                             deal)
                      :materials (materials seller good))))
        entry (cond-> (ledger-entry buyer seller-id action time result)
                sale? (assoc :coins
                        amount :sold-out?
                        sold-out?)
                (and sale? (caravan-trade? action)) (assoc :tariff
                                                      tariff :tariff-rate
                                                      (:tariff-rate action 0))
                (and sale? exporting?) (assoc :revenue-tax revenue-tax)
                (and sale? clearance?) (assoc :clearance? true))
        transaction
          (into (cond-> [[:db/retract (:db/id (or buyer seller))
                          :citizen/action]]
                  buyer (conj {:db/id (:db/id buyer),
                               :citizen/trade-memory buyer-memory})
                  (and (:market? action) (get-in buyer [:citizen/market :trip]))
                    (conj {:db/id (:db/id buyer),
                           :citizen/market (assoc-in (:citizen/market buyer)
                                             [:trip :attempted?]
                                             true)})
                  (or exporting? contact?) (conj {:db/id (:db/id seller),
                                                  :citizen/trade-memory
                                                    seller-memory}))
                ;; Losing contact during an introduction is logged,
                ;; but neither party has discussed a trade yet.
                (if (= :introduction (:inquiry action))
                  [{:trade/entry entry}]
                  (experience/transaction buyer seller action entry)))]
    (if sale?
      (let [town (if (= good :sheep)
                   (first (flock/work town fixture time :sheep))
                   town)
            [town net] (if importing?
                         [town amount]
                         (tax/collect-revenue town seller amount))
            town (if-let [kind (tariff-kind action)]
                   (first (tax/collect-tariff town
                                              resident
                                              kind
                                              amount
                                              (:tariff-rate action 0)))
                   town)
            held (get (inventory buyer) good 0)
            costs (:citizen/costs buyer {})
            costs (if (and (pos? held) (not (contains? costs good)))
                    (assoc costs
                      good (* held
                              (or (remembered-price buyer :buy good)
                                  (pricing/baseline good))))
                    costs)
            [seller-stock seller-costs _ physical-lots] (when seller
                                                          (goods/remove-stock
                                                            (:stock source)
                                                            (:costs source)
                                                            good
                                                            quantity))
            physical-lots (if (and importing? (some #{good} food/prepared))
                            [{:good good,
                              :kcal quantity,
                              :grams (* quantity (goods/grams good)),
                              :ingredients {},
                              :prepared-ms time}]
                            physical-lots)
            [buyer-stock buyer-costs] (goods/add-stock (inventory buyer)
                                                       costs
                                                       good
                                                       quantity
                                                       cost
                                                       physical-lots)
            buyer-update (when buyer
                           {:db/id (:db/id buyer),
                            :citizen/inventory buyer-stock,
                            :citizen/costs buyer-costs})
            visit-update (when visit
                           (caravan/update-visit
                             town
                             (update-in visit
                                        [(if exporting? :exports :imports) good]
                                        (fnil + 0)
                                        quantity)))
            transfers (cond importing? [buyer-update visit-update]
                            (and chest (not (:market? action)))
                              [{:db/id (:db/id fixture),
                                :chest/inventory seller-stock,
                                :chest/costs seller-costs,
                                :chest/reserved-grams
                                  (+ (:chest/reserved-grams fixture 0)
                                     (if (seq physical-lots)
                                       (reduce + (map :grams physical-lots))
                                       (* quantity (goods/grams good))))}
                               {:db/id (:db/id buyer),
                                :citizen/costs costs,
                                :citizen/action
                                  (merge (select-keys action
                                                      [:domestic :recipe
                                                       :production-target])
                                         {:kind :collect,
                                          :chest chest,
                                          :position pickup,
                                          :good good,
                                          :quantity quantity,
                                          :coins amount,
                                          :physical-lots physical-lots}),
                                :citizen/activity :collecting}]
                            (and chest (:market? action))
                              [{:db/id (:db/id fixture),
                                :chest/inventory seller-stock,
                                :chest/costs seller-costs}
                               (or buyer-update visit-update)]
                            :else [buyer-update
                                   {:db/id (:db/id seller),
                                    :citizen/inventory seller-stock,
                                    :citizen/costs seller-costs}])]
        (let [payments (when (not= (:db/id buyer-purse) (:db/id seller-purse))
                         (cond-> []
                           buyer (conj (report/payment (homes/purse town buyer)
                                                       {(report/purchase-kind
                                                          (or (:domestic action)
                                                              good))
                                                          (- cost)}))
                           seller (conj (report/payment
                                          (homes/purse town seller)
                                          (cond-> {:sales amount,
                                                   :revenue-tax (- net amount)}
                                            exporting? (assoc :export-tariff
                                                         (- tariff)))))))
              sale-update (when (:market? action)
                            (market/sale-update seller good quantity amount))]
          (-> (d/with town
                      (into transaction
                            (concat transfers
                                    payments
                                    (when sale-update [sale-update]))))
              (cond->
                buyer (update :db-after homes/record-payment buyer (- cost))
                seller
                  (update :db-after homes/record-payment seller (- net tariff)))
              (cond-> chest (update :db-after
                                    homes/record-withdrawal
                                    seller
                                    chest
                                    good
                                    quantity
                                    (not (:market? action)))))))
      (cond-> (d/with town transaction)
        (and (= outcome :accepted)
             buyer-purse
             (> cost (:household/coins buyer-purse)))
          (update :db-after homes/observe-payment buyer)
        (and (= outcome :accepted)
             chest
             seller
             (< (:available source 0) quantity))
          (update :db-after homes/unavailable-stock seller chest good)))))

(defn- close-trade
  [town buyer seller action time outcome estimate]
  (let [{:keys [db-after tempids]}
          (settle-trade town buyer seller action time outcome)
        purchase (get tempids "purchase")
        interaction (get tempids "interaction")
        entry (when interaction (:trade/entry (d/entity db-after interaction)))
        ;; The inquiry or sale can itself justify the next batch.
        expected (when (and (not (caravan-trade? action))
                            (or (:sold-out? entry)
                                (= :out-of-stock (:outcome entry))))
                   (let [vendor (d/entity db-after (:db/id seller))
                         good (:good action)]
                     ;; A stall can sell out while the seller still has
                     ;; stock for direct sales.
                     (if (and (:market? entry)
                              (availability/on-sale? db-after vendor good time))
                       (market/closing-time time)
                       (when estimate (estimate db-after vendor good time)))))
        db (if expected
             (d/db-with db-after
                        [[:db/add interaction :trade/entry
                          (assoc entry :restock-ms expected)]])
             db-after)
        account (when purchase (d/entity db purchase))
        db (if account (availability/record db account) db)
        remaining (- (:wanted action 0)
                     (if (= :accepted (:outcome entry)) (:quantity action) 0))
        tx (cond-> (vec (when account (questions/purchase account)))
             (and (not (:market? action))
                  (pos? remaining)
                  (advance/eligible? (:good action))
                  (or (:sold-out? entry) (= :out-of-stock (:outcome entry))))
               (conj [:db/add (:db/id buyer) :citizen/advance-request
                      {:seller (:citizen/id seller),
                       :good (:good action),
                       :quantity remaining,
                       :maximum (:advance-limit action)}]))]
    (if (seq tx) (d/db-with db tx) db)))

(defn- introduce
  [town buyer other]
  (d/db-with
    town
    [[:db/retract (:db/id buyer) :citizen/action]
     {:db/id (:db/id buyer), :citizen/trade-memory (remember buyer other)}
     {:db/id (:db/id other), :citizen/trade-memory (remember other buyer)}]))

(defn- affordable-quantity
  [minimum-price maximum-quantity coins]
  (if (<= (minimum-price maximum-quantity) coins)
    maximum-quantity
    (loop [low 0
           high maximum-quantity]
      (if (< (inc low) high)
        (let [middle (quot (+ low high) 2)]
          (if (<= (minimum-price middle) coins)
            (recur middle high)
            (recur low middle)))
        low))))

(defn- fixed-quote
  [{:keys [good quantity seller], :as action}]
  (if (= :caravan seller)
    (let [ask (caravan/price :import good quantity)]
      (assoc action
        :ask ask
        :minimum ask
        :sell-baseline ask))
    action))

(defn- offer
  [town buyer seller action time ceiling-fn]
  (let [{:keys [good wanted]} action
        importing? (= :caravan (:seller action))
        balance (homes/known-balance town buyer)
        ceiling-fn (or ceiling-fn (constantly balance))
        source (if importing?
                 {:available wanted}
                 (availability/sale-stock town
                                          seller
                                          good
                                          :choose
                                          time
                                          (:market? action)))
        stock (:available source 0)
        offered (min wanted
                     stock
                     (goods/pack-space buyer
                                       good
                                       (goods/meal-lots (:stock source) good)))
        sell-unit (when seller (expected-price seller :sell good))
        buy-unit (when buyer (expected-price buyer :buy good))
        action
          (cond-> (assoc action
                    :seller (or (:citizen/id seller) :caravan)
                    :observed-position (:citizen/position (or seller buyer))
                    :chest (:chest source)
                    :offered offered
                    :contact-ms time
                    :turns [])
            (caravan-trade? action)
              (assoc :tariff-rate
                (:rate
                  (tax/effective town (or buyer seller) (tariff-kind action))))
            sell-unit (assoc :sell-unit sell-unit)
            buy-unit (assoc :buy-unit buy-unit)
            (and (not (:market? action))
                 (< stock wanted)
                 (advance/eligible? good))
              (assoc :advance-limit (ceiling-fn (- wanted stock))))
        scarce? (< (stock-hours good stock) 4)
        share (if importing? 1 (tax/revenue-share town seller))
        rate (if (and seller (pos? offered))
               (discount town seller source good time)
               0)
        import-cost (fn [amount] (+ amount (duty town buyer action amount)))
        ;; Remembered prices already include tax. Only costs need grossing
        ;; up.
        minimum-price (fn [quantity]
                        (if importing?
                          (import-cost (caravan/price :import good quantity))
                          (max (gross-floor source good quantity share rate)
                               (if scarce?
                                 (long (Math/ceil (double (* sell-unit
                                                             quantity))))
                                 0))))
        quantity (if (and (pos? share) (pos? offered))
                   (affordable-quantity minimum-price offered balance)
                   0)
        inquiry (cond (and (not (:market? action))
                           (not (availability/seller-knows-good? seller good)))
                        :introduction
                      (zero? stock) :out-of-stock
                      (zero? offered) :cancelled
                      (zero? quantity) :unaffordable)
        [town action] (if (caravan-trade? action)
                        (caravan/start-dialogue town (or buyer seller) action)
                        [town action])]
    (set-action
      town
      (or buyer seller)
      (if inquiry
        (assoc action
          :quantity 0
          :inquiry inquiry
          :next-turn (+ time (* 6 turn-ms)))
        (let [minimum (minimum-price quantity)
              budget (long (Math/floor (double (min balance
                                                    (or (ceiling-fn quantity)
                                                        0)))))
              before-duty
                (fn [limit]
                  (if (and importing? (pos? (:tariff-rate action)) (pos? limit))
                    (affordable-quantity import-cost (long limit) (long limit))
                    limit))
              maximum (before-duty budget)
              sell-baseline (when seller (* sell-unit quantity))
              buy-baseline (when buyer (before-duty (* buy-unit quantity)))]
          (fixed-quote
            (cond-> (assoc action
                      :quantity quantity
                      :next-turn (+ time turn-ms))
              importing? (assoc :budget budget)
              (pos? rate) (assoc :ordinary-minimum
                            (gross-floor source good quantity share 0))
              seller (assoc :minimum
                       minimum :sell-baseline
                       sell-baseline :ask
                       (pricing/starting-ask sell-baseline
                                             minimum
                                             (stock-hours good stock)
                                             (:hours (production/recipes good)
                                                     1)))
              buyer (assoc :maximum
                      maximum :buy-baseline
                      buy-baseline :bid
                      (pricing/starting-bid buy-baseline maximum)))))))))

(defn- largest-export
  [unit-price stock minimum net-floor proceeds]
  ;; Rounded levies can make a smaller bid pay more. Within one whole-coin
  ;; bid the seller's minimum only rises, so we can skip entire price
  ;; bands.
  (let [price #(quot (* unit-price %) 1)]
    (loop [n stock]
      (let [bid (price n)]
        (when (pos? bid)
          (let [net (proceeds bid)
                fits? #(and (>= net (net-floor %)) (>= bid (minimum %)))]
            (cond (fits? n) n
                  ;; Two independently rounded levies can improve a smaller
                  ;; bid's net by at most one coin. Above 100% combined,
                  ;; even the best possible net is at most one coin.
                  (> (net-floor n) (max 1 (inc net)))
                    (recur (affordable-quantity net-floor n (max 1 (inc net))))
                  :else (let [lower (affordable-quantity price n (dec bid))]
                          (if (fits? (inc lower))
                            (min (affordable-quantity net-floor n net)
                                 (affordable-quantity minimum n bid))
                            (recur lower))))))))))

(defn- export-lot
  [town seller good source time unit-price tariff]
  (let [stock (:available source)
        unit (expected-price seller :sell good)
        scarce? (< (stock-hours good stock) 4)
        rate (discount town seller source good time)
        revenue (:rate (tax/effective town seller :revenue))
        proceeds (fn [amount]
                   (- amount
                      (tax/quote town seller :export-tariff amount tariff)
                      (tax/quote town seller :revenue amount revenue)))
        net-floor #(max 1 (gross-floor source good % 1 rate))
        minimum #(if scarce? (long (Math/ceil (double (* unit %)))) 0)
        quantity (when (and (< tariff 100)
                            (< revenue 100)
                            (or (not scarce?) (<= unit unit-price)))
                   (largest-export unit-price stock minimum net-floor proceeds))
        n (or quantity stock)]
    (cond-> {:quantity n,
             :acceptable? (some? quantity),
             :offered stock,
             :wanted stock,
             :chest (:chest source),
             :sell-unit unit,
             :minimum-net (net-floor n),
             :minimum (minimum n),
             :tariff-rate tariff}
      (pos? rate) (assoc :ordinary-minimum (gross-floor source good n 1 0)))))

(defn- export-sources
  [town seller good time]
  (for [store (homes/known-stores town seller)
        :when (pos? (get (:chest/inventory store) good 0))
        :let [source (availability/sale-stock town
                                              seller
                                              good
                                              (:place/id store)
                                              time
                                              true)]
        :when source]
    source))

(defn- export-candidate
  [town seller time asked]
  (let [goods (keys (homes/known-storage-total town seller :chest/inventory))]
    (first (for [good (sort goods)
                 :when (and (caravan/trade-goods good)
                            (not (contains? asked [(:citizen/id seller) good]))
                            (caravan/allowed? town seller good :export)
                            (seq (export-sources town seller good time)))]
             good))))

(defn- quote-export
  [town seller {:keys [good tariff-rate], :as action} time]
  (let [unit-price (caravan/export-rate good)
        turn
          {:side :buyer, :action :quote, :unit-price unit-price, :time-ms time}
        action (update action :turns conj turn)
        town (caravan/record-turn town action)
        lots (for [source (export-sources town seller good time)]
               (export-lot town seller good source time unit-price tariff-rate))
        lot (last (sort-by (juxt :acceptable? :quantity) lots))]
    (if lot
      (set-action town
                  seller
                  (merge (assoc action :next-turn (+ time turn-ms))
                         (dissoc lot :acceptable?)))
      (set-action (cancel-inquiry town seller action time) seller nil))))

(defn request-export
  "A representative can ask about each available good once per visit."
  [town seller time]
  (when-let [visit (caravan/active town)]
    (let [id (:citizen/id seller)
          busy (negotiating town)]
      (when (and (market/representative? town seller time)
                 (< (+ time (* 3 turn-ms)) (market/closing-time time))
                 (not (or (busy id) (busy :caravan))))
        (when-let [good (export-candidate town seller time (:asked visit))]
          (let [action {:kind :trade,
                        :market? true,
                        :buyer :caravan,
                        :seller id,
                        :quantity 0,
                        :tariff-rate
                          (:rate (tax/effective town seller :export-tariff)),
                        :activity :at-market,
                        :position (:citizen/position seller),
                        :good good,
                        :started-ms time,
                        :contact-ms time,
                        :next-turn (+ time turn-ms),
                        :turns []}
                [town action] (caravan/start-dialogue town seller action)]
            (d/db-with
              town
              [(caravan/update-visit town (update visit :asked conj [id good]))
               {:db/id (:db/id seller),
                :citizen/activity :at-market,
                :citizen/action action}])))))))

(defn- begin
  [town buyer seller action time end ceiling-fn]
  (let [market? (and (market/present? town buyer time)
                     (market/representative? town seller time))
        busy (when (or market? (:citizen/market seller) (:citizen/market buyer))
               (negotiating town))]
    (if (or (= :hiring-talk (:kind (:citizen/action seller)))
            (and busy
                 (or (busy (:citizen/id buyer)) (busy (:citizen/id seller)))))
      [town end]
      [(offer (availability/ask town buyer seller (:good action) time)
              buyer
              seller
              (cond-> action market? (assoc :market? true))
              time
              ceiling-fn) time])))

(defn- respond
  [index planned acceptable? reject?]
  (cond acceptable? {:action :accept, :answers index}
        reject? {:action :reject, :answers index}
        :else {:action (if (zero? index) :offer :counteroffer),
               :coins planned,
               :final? (= index 4)}))

(defn- legacy-turn
  [{:keys [turns minimum maximum ask bid]} index seller?]
  (let [previous (peek turns)
        planned (if seller?
                  (pricing/offer ask minimum (quot index 2) 3)
                  (pricing/offer bid maximum (quot index 2) 3))
        final? (:final? previous)
        limit (if seller? minimum maximum)
        acceptable? (when-let [quoted (:coins previous)]
                      (if seller?
                        (>= quoted (if final? limit planned))
                        (<= quoted (if final? limit planned))))
        negative? (and (not seller?) (neg? maximum))]
    (respond index
             planned
             (and acceptable? (not negative?))
             (or final? negative?))))

(defn negotiation-turn
  [action index]
  (let [{:keys [turns minimum maximum sell-baseline buy-baseline ask bid]}
          (fixed-quote action)
        quote (:coins (peek turns))
        seller-counter
          (min ask (max minimum (long (Math/ceil (double sell-baseline)))))
        buyer-counter
          (max bid (min maximum (long (Math/floor (double buy-baseline)))))]
    (case index
      0 (respond index ask false false)
      1 (respond index bid (<= quote buyer-counter) (neg? maximum))
      2 (respond index seller-counter (>= quote seller-counter) false)
      3 (respond index buyer-counter (<= quote buyer-counter) (neg? maximum))
      4 (respond index minimum (>= quote minimum) false)
      5 (respond index nil (<= quote maximum) true))))

(defn- export-turn
  [town seller {:keys [good quantity minimum minimum-net turns], :as action}]
  (if-let [bid (:coins (peek turns))]
    (let [net
            (- bid (duty town seller action bid) (export-tax town seller bid))]
      {:action
         (if (and (>= bid minimum) (>= net minimum-net)) :accept :reject)})
    {:action :offer,
     :coins (caravan/price :export good quantity),
     :final? true}))

(defn- take-turn
  [town buyer seller action time estimate]
  (let [index (count (:turns action))
        exporting? (= :caravan (:buyer action))
        seller? (if exporting? (= 2 index) (even? index))
        side (if seller? :seller :buyer)
        turn (cond exporting? (export-turn town seller action)
                   (contains? action :sell-baseline) (negotiation-turn action
                                                                       index)
                   :else (legacy-turn action index seller?))
        action (update
                 action
                 :turns
                 conj
                 (cond-> (assoc turn
                           :side side
                           :time-ms time)
                   (and (caravan-trade? action) (:coins turn))
                     (assoc :tariff
                       (duty town (or buyer seller) action (:coins turn)))
                   (and (= :caravan (:seller action)) seller? (:coins turn))
                     (assoc :unit-price (caravan/import-rate (:good action)))
                   (and (= :caravan (:buyer action)) (:coins turn))
                     (assoc :revenue-tax
                       (export-tax town seller (:coins turn)))))
        town (if (:dialogue action) (caravan/record-turn town action) town)]
    (case (:action turn)
      :accept (close-trade town buyer seller action time :accepted estimate)
      :reject (close-trade town buyer seller action time :rejected estimate)
      (set-action town
                  (or buyer seller)
                  (update action :next-turn + turn-ms)))))

(defn caravan-step
  [town resident {:keys [next-turn inquiry good], :as action} time end
   ceiling-fn]
  (let [exporting? (= :caravan (:buyer action))
        buyer (when-not exporting? resident)
        seller (when exporting? resident)
        stop (if next-turn (max time (min next-turn end)) time)
        pending (:citizen/action (d/entity town (:db/id resident)))]
    (cond
      (and next-turn (not= action pending)) [town stop]
      (not (and
             (caravan/trade-goods good)
             (caravan/allowed? town resident good (caravan/direction action))))
        [(if (= pending action)
           (-> town
               (end-dialogue action time :prohibited)
               (set-action resident nil))
           town) stop]
      (or (not (caravan/active town))
          ;; A live reload can leave an older seller-first negotiation
          ;; or a quote without the resident's limits.
          (and next-turn
               (not inquiry)
               (if exporting?
                 (and (pos? (:quantity action))
                      (or (nil? (:minimum-net action))
                          (not= :quote (:action (first (:turns action))))))
                 (nil? (:budget action))))
          (not ((if exporting? market/representative? market/present?)
                 town
                 resident
                 time))
          (>= stop (market/closing-time time)))
        [(set-action (cancel-inquiry town resident action stop) resident nil)
         stop]
      (not next-turn)
        (let [busy (negotiating town)]
          (if (or (busy :caravan) (busy (:citizen/id resident)))
            [town end]
            [(offer
               (availability/ask town buyer {:citizen/id :caravan} good time)
               buyer
               nil
               action
               time
               ceiling-fn) time]))
      (< stop next-turn) [town stop]
      (and exporting? (empty? (:turns action)) (not inquiry))
        [(quote-export town seller action stop) stop]
      inquiry [(close-trade town buyer seller action stop inquiry nil) stop]
      :else [(take-turn town buyer seller action stop nil) stop])))

(defn- move-towards
  [town citizen route remaining elapsed]
  (let [travel (min (comfort/travel-distance town citizen elapsed) remaining)
        [town _] (comfort/travel town citizen travel)]
    (if (pos? travel)
      (d/db-with
        town
        [{:db/id (:db/id citizen),
          :citizen/position
            (navigation/walk (:citizen/position citizen) route travel)}])
      town)))

(defn- miss
  [town citizen action]
  (let [{:keys [workshop seller good]} action]
    (d/db-with town
               [[:db/retract (:db/id citizen) :citizen/action]
                {:db/id (:db/id citizen),
                 :citizen/trade-memory (update (:citizen/trade-memory citizen
                                                                      {})
                                               :missed
                                               (fnil conj #{})
                                               [(or workshop seller) good])}])))

(defn in-talking-range?
  [room first-position second-position]
  (and (<= (navigation/distance first-position second-position)
           (+ talking-distance arrival-tolerance))
       (navigation/direct? room first-position second-position)))

(defn- within-position-bound?
  [[x y] [px py] radius]
  (and (<= (Math/abs (double (- px x))) radius)
       (<= (Math/abs (double (- py y))) radius)))

(defn- potential-contacts
  [town buyer good eligible? max-distance]
  (let [people (:people (:citizen/trade-memory buyer))
        profession (availability/supplier-profession good)
        position (:citizen/position buyer)]
    (for [{:keys [e v]} (d/datoms town :aevt :citizen/position)
          :when (and (not= e (:db/id buyer))
                     (within-position-bound? position v max-distance))
          :let [other (d/entity town e)
                id (:citizen/id other)
                contact (get people id)]
          :when (and id
                     (trading-partner? buyer other)
                     (or (not contact) (supplier-lead? contact profession good))
                     (eligible? id))]
      other)))

(defn nearby-contact
  [town room buyer {:keys [good]} time]
  (let [{:keys [reports eligible?]}
          (availability/supplier-search buyer good time)
        position (:citizen/position buyer)
        {:keys [people]} (:citizen/trade-memory buyer)]
    (->> (potential-contacts town
                             buyer
                             good
                             eligible?
                             (+ talking-distance arrival-tolerance))
         (filter #(in-talking-range? room position (:citizen/position %)))
         (sort-by (juxt #(supplier-rank reports (:citizen/id %) nil)
                        #(if (contains? people (:citizen/id %)) 0 1)
                        #(navigation/distance position (:citizen/position %))
                        :citizen/id))
         first)))

(defn- position-at
  [room before after time stop end]
  (if (and before (< stop end))
    (let [route (navigation/route room before after)
          fraction (/ (- stop time) (- end time))]
      (navigation/walk before
                       route
                       (* fraction (navigation/route-length before route))))
    after))

(defn- walking-position
  [origin moved room citizen]
  (let [from (:citizen/position citizen)
        to (:citizen/position (d/entity moved (:db/id citizen)))]
    (if (= from to)
      (constantly from)
      (let [action (:citizen/action citizen)
            ;; A workshop route may turn just inside the door. The shortcut
            ;; between the two snapshots can cut across that turn.
            destination (if (and (= :trade (:kind action))
                                 (:workshop action)
                                 (not (:seller action)))
                          (:position action)
                          to)
            route (navigation/route room from destination)]
        #(navigation/walk from
                          route
                          (comfort/travel-distance origin citizen %))))))

(defn- follow-route
  [room from destination]
  (when-let [route (navigation/route room from destination)]
    [route (navigation/approach-distance from route talking-distance)]))

(defn follow
  [town buyer room destination elapsed]
  (if-let [[route distance]
             (follow-route room (:citizen/position buyer) destination)]
    (move-towards town buyer route distance elapsed)
    town))

(defn- lost-contact
  [origin moved room buyer seller duration]
  (let [a (:citizen/position buyer)
        b (:citizen/position seller)
        to #(:citizen/position (d/entity moved (:db/id %)))
        c (to buyer)
        d (to seller)]
    ;; Footwear can wear out on either side. The seller's initial speed
    ;; bounds their average from above, the buyer's full walk from below.
    (when (and (not= b d)
               (or (not (in-talking-range? room c d))
                   (> (* duration (comfort/travel-distance origin seller 1))
                      (+ arrival-tolerance
                         (comfort/travel-distance origin buyer duration)))
                   (navigation/wall-near-paths? room [a b c d])))
      (let [buyer-at (walking-position origin moved room buyer)
            seller-at (walking-position origin moved room seller)]
        ;; Only plan another route when the sampled walk suggests a loss.
        ;; A follower can take a shorter path to an earlier destination.
        (some (fn [elapsed]
                (let [target (seller-at elapsed)]
                  (when-not (in-talking-range? room (buyer-at elapsed) target)
                    (let [[route distance] (follow-route room a target)
                          travel (comfort/travel-distance origin buyer elapsed)
                          position
                            (if route
                              (navigation/walk a route (min distance travel))
                              a)]
                      (when-not (in-talking-range? room position target)
                        elapsed)))))
              (range 1 duration))))))

(defn- first-contact
  [origin moved room buyer seller duration]
  ;; They may enter and leave earshot within one walk. Skip only time
  ;; they cannot cover even walking directly towards one another.
  (let [a (:citizen/position buyer)
        b (:citizen/position seller)
        gap #(- (navigation/distance %1 %2) talking-distance arrival-tolerance)
        speed (+ (comfort/travel-distance origin buyer 1)
                 (comfort/travel-distance origin seller 1))]
    (when (and (< (gap a b) (* speed duration))
               (not (in-talking-range? room a b)))
      (let [buyer-at (walking-position origin moved room buyer)
            seller-at (walking-position origin moved room seller)]
        (loop [elapsed 1]
          (when (< elapsed duration)
            (let [a (buyer-at elapsed)
                  b (seller-at elapsed)
                  remaining (gap a b)]
              (if (in-talking-range? room a b)
                elapsed
                (let [clearance (if (pos? remaining)
                                  remaining
                                  (navigation/visibility-clearance room a b))]
                  (when (< clearance (* speed (- duration elapsed)))
                    (recur (+ elapsed
                              (max 1 (long (/ clearance speed)))))))))))))))

(defn contact-change
  [origin moved room id start end & [changes]]
  (let [buyer (d/entity origin id)
        {:keys [seller good next-turn started-ms]} (:citizen/action
                                                     (d/entity moved id))
        duration (- end start)]
    (when (and (> duration 1) (<= (or started-ms start) start))
      ;; Both people can move towards one another. Only rule out pairs
      ;; that cannot meet even at their fastest speed.
      (let [reach (+ talking-distance
                     arrival-tolerance
                     (* 2 (comfort/max-travel-distance duration)))
            others
              (if seller
                (when-let [named (d/entity origin [:citizen/id seller])]
                  (when (or next-turn
                            (within-position-bound? (:citizen/position buyer)
                                                    (:citizen/position named)
                                                    reach))
                    [named]))
                (potential-contacts
                  origin
                  buyer
                  good
                  (:eligible? (availability/supplier-search buyer good start))
                  reach))
            transition (if next-turn lost-contact first-contact)
            check
              (fn [other]
                (let [at (get changes (:db/id other))]
                  ;; Replaying to the first change gives both people a
                  ;; single uninterrupted path for the contact search.
                  (if (and at
                           (<= (navigation/distance (:citizen/position buyer)
                                                    (:citizen/position other))
                               (+
                                 talking-distance
                                 arrival-tolerance
                                 (comfort/travel-distance origin buyer duration)
                                 (comfort/travel-distance origin
                                                          other
                                                          duration))))
                    (- at start)
                    (transition origin moved room buyer other duration))))]
        (some->> others
                 (keep check)
                 seq
                 (apply min)
                 (+ start))))))

(defn step
  ([town buyer action time end ceiling-fn]
   (step town buyer action time end ceiling-fn nil))
  ([town buyer action time end ceiling-fn estimate]
   (step town buyer action time end ceiling-fn estimate nil))
  ([town buyer action time end ceiling-fn estimate origin]
   (step town buyer action time end ceiling-fn estimate origin nil))
  ([town buyer action time end ceiling-fn estimate origin contact]
   (let [{seller-id :seller, :keys [position next-turn inquiry]} action
         seller (when seller-id
                  (d/entity (or origin town) [:citizen/id seller-id]))
         buyer-position (:citizen/position buyer)
         room (homes/room-geometry town)
         stop (when next-turn (max time (min end next-turn)))
         seller-position (when-let [current (:citizen/position seller)]
                           (if (and next-turn (not origin))
                             (position-at room
                                          (:observed-position action)
                                          current
                                          time
                                          stop
                                          end)
                             current))
         seen? (and seller-position
                    (<= (navigation/distance buyer-position seller-position) 84)
                    (navigation/direct? room buyer-position seller-position))]
     (cond
       (caravan-trade? action)
         (caravan-step town buyer action time end ceiling-fn)
       (and (:market? action)
            (or (not (market/present? town buyer time))
                (not (market/representative? town seller time))))
         [(set-action (cancel-inquiry town buyer action time) buyer nil) time]
       (and (:market? action) next-turn (>= stop (market/closing-time time)))
         (let [at (market/closing-time time)]
           [(set-action (cancel-inquiry town buyer action at) buyer nil) at])
       (#{:study :experiment-trip} (:kind (:citizen/action seller)))
         [(miss town buyer action) time]
       (same-household? buyer seller) [(miss town buyer action) time]
       (and seller-id
            (not next-turn)
            (not (availability/eligible? buyer
                                         seller-id
                                         (:good action)
                                         time
                                         (:market? action))))
         [(miss town buyer action) time]
       (and next-turn
            (or (not seen?)
                (and origin
                     (not (in-talking-range? room
                                             buyer-position
                                             seller-position)))))
         [(close-trade town buyer seller action time :lost-contact nil) time]
       ;; Follow only once the seller has finished walking.
       (and origin next-turn (< time next-turn)) [town stop]
       next-turn
         (let [action (assoc action :observed-position seller-position)
               moved (follow town buyer room seller-position (- stop time))
               buyer (d/entity moved (:db/id buyer))]
           [(cond
              (not (in-talking-range? room
                                      (:citizen/position buyer)
                                      seller-position))
                (close-trade moved buyer seller action stop :lost-contact nil)
              (< stop next-turn) (if (= action (:citizen/action buyer))
                                   moved
                                   (set-action moved buyer action))
              :else (let [seller (assoc (into {:db/id (:db/id seller)} seller)
                                   :citizen/position seller-position)]
                      (case inquiry
                        :introduction (introduce moved buyer seller)
                        nil (take-turn moved buyer seller action stop estimate)
                        (close-trade moved
                                     buyer
                                     seller
                                     action
                                     stop
                                     inquiry
                                     estimate)))) stop])
       (and seen? (in-talking-range? room buyer-position seller-position))
         (begin town buyer seller action time end ceiling-fn)
       :else
         (if-let [other (when-not (:seller action)
                          (if contact
                            @contact
                            (nearby-contact (or origin town)
                                            room
                                            buyer
                                            action
                                            time)))]
           (begin town buyer other action time end ceiling-fn)
           (let [destination (if seen? seller-position position)
                 stop-distance (if (and seen? (not origin)) talking-distance 0)
                 route (navigation/route room buyer-position destination)
                 remaining (when route
                             (navigation/approach-distance buyer-position
                                                           route
                                                           stop-distance))]
             (if (or (nil? remaining) (< remaining arrival-tolerance))
               [(miss town buyer action) time]
               (let [arrival (+ time
                                (long
                                  (Math/ceil
                                    (comfort/travel-ms town buyer remaining))))
                     stop (if (and origin seen?) end (min end arrival))]
                 [(move-towards town buyer route remaining (- stop time))
                  stop]))))))))

(defn collect
  [town buyer
   {:keys [good quantity coins chest position physical-lots], :as action} time
   end move-towards]
  (let [store (d/entity town [:place/id chest])
        approach (homes/collection-position town buyer store)]
    (cond (:leading? action)
            (if (= position (:citizen/position buyer))
              (let [[stock costs] (goods/add-stock (inventory buyer)
                                                   (:citizen/costs buyer {})
                                                   good
                                                   quantity
                                                   coins
                                                   physical-lots)]
                [(d/db-with town
                            [[:db/retract (:db/id buyer) :citizen/action]
                             {:db/id (:db/id buyer),
                              :citizen/inventory stock,
                              :citizen/costs costs}]) time])
              (move-towards town buyer position time end))
          (and (= good :sheep) (= approach (:citizen/position buyer)))
            [(d/db-with town
                        (into [{:db/id (:db/id buyer),
                                :citizen/activity :leading-sheep,
                                :citizen/action
                                  (assoc action
                                    :leading? true
                                    :position (homes/home-point town buyer))}]
                              (experience/collection buyer time))) time]
          (or (nil? approach)
              (> quantity (goods/pack-space buyer good physical-lots)))
            [town end]
          (= approach (:citizen/position buyer))
            (let [[stock costs] (goods/add-stock (inventory buyer)
                                                 (:citizen/costs buyer {})
                                                 good
                                                 quantity
                                                 coins
                                                 physical-lots)]
              (let [town (d/db-with
                           town
                           (into [[:db/retract (:db/id buyer) :citizen/action]
                                  {:db/id (:db/id buyer),
                                   :citizen/inventory stock,
                                   :citizen/costs costs}
                                  {:db/id (:db/id store),
                                   :chest/reserved-grams
                                     (- (:chest/reserved-grams store)
                                        (if (seq physical-lots)
                                          (reduce + (map :grams physical-lots))
                                          (* quantity (goods/grams good))))}]
                                 (experience/collection buyer time)))]
                [town time]))
          :else (move-towards town buyer approach time end))))
