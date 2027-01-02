(ns learning-lord.town.availability
  (:require [learning-lord.town.advance :as advance]
            [learning-lord.town.flock :as flock]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.commitments :as commitments]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as homes]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.market :as market]
            [learning-lord.town.memory :as memory]
            [learning-lord.town.production :as production]))

(def stock-floor-kcal 4800)

(defn supplier-profession
  [good]
  (let [recipe (production/recipes good)]
    (when (:tradable? recipe true)
      (or (:profession recipe)
          (:profession (production/recipes (first (production/methods-by-good
                                                    good))))
          (when (pos? (food/kcal-per-unit good)) :farmer)))))

(defn seller-knows-good?
  [seller good]
  (or (some #(knowledge/known? seller %) (production/methods-by-good good))
      (knowledge/known? seller good)
      (and (= :farmer (:citizen/profession seller))
           (food/harvest good)
           (knowledge/known? seller :forage))))

(defn committed?
  [town seller good time]
  (or (commitments/expecting seller good time)
      (and (pos? (food/kcal-per-unit good))
           (commitments/expecting seller :food time))
      (and (some #{good} goods/garments)
           (or (commitments/expecting seller :garment time)
               (goods/clothing-due? (:citizen/clothing-until-ms seller) time)))
      (and (#{:bowl :water-jug} good)
           (some #{good} (homes/ware-needs town seller)))
      (and (= good :planks)
           (some #(= (:citizen/id seller) (:carpenter (:v %)))
                 (concat (d/datoms town :aevt :household/order)
                         (d/datoms town :aevt :household/bed-order))))))

(defn food-limit
  [inventory stored-kcal member-count kcal]
  (let [held (+ (food/carried-kcal inventory) stored-kcal)
        reserve (* stock-floor-kcal member-count)]
    (max 0 (quot (- held reserve) kcal))))

(defn active-inputs
  [seller]
  (let [action (:citizen/action seller)
        {:keys [kind good recipe complete-ms collecting keep production-target]}
          (if (= :market (:kind action)) (:order action) action)
        batch (or recipe (when (= kind :craft) good))
        started? (and (= :craft kind) (or complete-ms collecting))
        next-inputs (when (and production-target (not= batch production-target))
                      (:inputs (production/recipes production-target)))]
    ;; The next step may need more of the same input as the current one.
    (if-let [project (:citizen/project seller)]
      (apply merge-with
        +
        {}
        (map :inputs (drop (:index project) (:stages project))))
      (merge-with +
                  (or (:keep-inputs action)
                      (when-not started? (:inputs (production/recipes batch)))
                      keep)
                  next-inputs))))

(defn- stored-stock
  [town seller stores good source time market-time]
  (let [store (if (= source :choose)
                (first (sort-by #(- (get (:chest/inventory %) good 0)) stores))
                (some #(when (= source (:place/id %)) %) stores))
        stock (:chest/inventory store)
        kcal (food/kcal-per-unit good)
        reserved? (and market-time (committed? town seller good market-time))
        limit (when (pos? kcal)
                (food-limit (:citizen/inventory seller {})
                            (transduce (map (comp food/carried-kcal
                                                  :chest/inventory))
                                       +
                                       stores)
                            (homes/member-count town seller)
                            kcal))
        n (if reserved? 0 (min (get stock good 0) (or limit Long/MAX_VALUE)))
        total
          (min (or limit Long/MAX_VALUE)
               (+ (if market-time 0 (get (:citizen/inventory seller {}) good 0))
                  (reduce + (map #(get (:chest/inventory %) good 0) stores))))
        ingredients (when (:citizen/production-plans seller)
                      (commitments/announced-inputs seller time))
        working (get (active-inputs seller) good 0)
        outstanding (+ (advance/promised town seller good)
                       (get-in ingredients [good 3/2] 0)
                       working)
        promised
          (if (pos? outstanding)
            (let [stock (reduce #(merge-with + %1 (:chest/inventory %2))
                          (:citizen/inventory seller {})
                          stores)
                  own (advance/essential-reserve stock
                                                 seller
                                                 time
                                                 {:ingredients ingredients}
                                                 good)]
              (if (or (committed? town seller good time)
                      (some #(and (= (:citizen/id seller) (:carpenter (:v %)))
                                  (get-in % [:v :materials good]))
                            (d/datoms town :aevt :household/order)))
                total
                (max 0
                     (- (+ outstanding own)
                        (if market-time
                          (get (:citizen/inventory seller) good 0)
                          0)))))
            0)
        total (max 0 (- total promised))
        n (min n total)]
    (if (pos? n)
      {:chest (:place/id store),
       :stock stock,
       :costs (:chest/costs store),
       :total total,
       :available n}
      (when-not market-time
        {:stock (:citizen/inventory seller {}),
         :costs (:citizen/costs seller {}),
         :total total,
         ;; Settlement can still be tied to the pack after chest stock
         ;; changes.
         :available (min total
                         (max 0
                              (- (get (:citizen/inventory seller {}) good 0)
                                 working)))}))))

(defn- sale-stock*
  [town seller good source time market-time actual?]
  (if (= good :sheep)
    (when-not market-time
      (let [pen (if actual?
                  (flock/pen-for town (:citizen/household seller))
                  (homes/known-pen town seller))
            available (if (and (:flock/state pen)
                               (> (flock/surplus (:flock/state
                                                   (flock/project pen time)))
                                  (advance/promised town seller good)))
                        1
                        0)]
        {:chest (:place/id pen),
         :stock {:sheep available},
         :costs {},
         :total available,
         :available available}))
    (stored-stock town
                  seller
                  ((if actual? homes/stores homes/known-stores) town seller)
                  good
                  source
                  time
                  market-time)))

(defn sale-stock
  ([town seller good source market-time]
   (sale-stock town
               seller
               good
               source
               (or market-time
                   (:town/time-ms (d/entity town [:town/id :town]) 0))
               market-time))
  ([town seller good source time market?]
   (sale-stock* town seller good source time (when market? time) false)))

(defn actual-sale-stock
  ([town seller good source market-time]
   (actual-sale-stock town
                      seller
                      good
                      source
                      (or market-time
                          (:town/time-ms (d/entity town [:town/id :town]) 0))
                      market-time))
  ([town seller good source time market?]
   (sale-stock* town seller good source time (when market? time) true)))

(defn on-sale?
  ([town seller good]
   (on-sale? town
             seller
             good
             (:town/time-ms (d/entity town [:town/id :town]) 0)))
  ([town seller good time]
   (and (supplier-profession good)
        (seller-knows-good? seller good)
        (pos? (:available (sale-stock town seller good :choose time false))))))

(defn current-restocks
  [citizen time]
  (let [db (d/entity-db citizen)]
    (when (:memory/restock-for (d/schema db))
      (filter #(and (<= (:memory/occurred-ms %) time)
                    (on-sale? db citizen (:memory/good %) time))
        (:memory/_restock-for citizen)))))

(defn- restock-tx
  [before after seller time]
  (let [id (:db/id seller)
        prior (d/entity before id)
        current (into {}
                      (map (juxt :memory/good :db/id))
                      (:memory/_restock-for seller))]
    (mapcat (fn [[good n]]
              (when (and (pos? n)
                         (on-sale? after seller good time)
                         (not (and prior (on-sale? before prior good time))))
                (let [event (str "restock-" id "-" good)]
                  (cond-> [{:db/id event,
                            :memory/type :restock,
                            :memory/interaction event,
                            :memory/citizen id,
                            :memory/restock-for id,
                            :memory/originator (:citizen/id seller),
                            :memory/good good,
                            :memory/trade-at [id time],
                            :memory/occurred-ms time,
                            :memory/learned-ms time}]
                    (current good) (conj [:db/retract (current good)
                                          :memory/restock-for id])))))
      (homes/stock after seller))))

(defn restocks
  "Only committed simulation slices can create news."
  [before after time]
  (if (or (identical? before after)
          (every? #(= (d/datoms before :aevt %) (d/datoms after :aevt %))
                  [:citizen/inventory :chest/inventory :citizen/knowledge]))
    after
    (let [db (memory/with-schema after)
          tx (into []
                   (mapcat #(restock-tx before db (d/entity db (:e %)) time))
                   (d/datoms db :aevt :citizen/id))]
      (if (seq tx) (d/db-with db tx) after))))

(def week-ms (* 7 calendar/day-ms))

(defn recent
  [citizen time]
  (let [db (d/entity-db citizen)
        id (:db/id citizen)]
    (when (:memory/trade-at (d/schema db))
      (for [datom (d/index-range db
                                 :memory/trade-at
                                 [id (- time week-ms)]
                                 [id time])
            :let [m (d/entity db (:e datom))]
            :when (and (not= :restock (:memory/type m))
                       (<= (:memory/learned-ms m 0) time))]
        m))))

(defn- observe
  [beliefs
   {:memory/keys [type role outcome partner originator good occurred-ms
                  interaction conversation fact negotiated offered learned-ms
                  last-ask]}]
  (let [direct? (and (= type :trade) (= role :buyer))
        answer? (= type :stock-answer)
        entry (:trade/entry interaction)
        sold-out? (if direct? (:sold-out? entry) (:sold-out? fact))
        kind (cond sold-out? :out-of-stock
                   direct? (cond (= outcome :out-of-stock) :out-of-stock
                                 (= outcome :accepted) :deal
                                 (or (pos? (or offered 0))
                                     (pos? (or negotiated 0)))
                                   :quote)
                   answer? (if (pos? (:available fact)) :restock :out-of-stock)
                   (= type :report) (:kind fact))
        seller (cond direct? partner
                     (or answer? (= :seller (:role fact))) originator
                     :else (:partner fact))
        observed (if (= :quote kind)
                   (or (:time-ms last-ask) (:quoted-ms fact) occurred-ms)
                   occurred-ms)
        order [observed direct? (:db/id (or interaction conversation))]
        old (get-in beliefs [good seller])]
    (if (and seller
             (#{:deal :quote :out-of-stock :restock} kind)
             (or (not (:order old)) (pos? (compare order (:order old)))))
      (let [positive? (not= :out-of-stock kind)
            latest (assoc old
                     :order order
                     :kind kind
                     :learned-ms learned-ms)]
        (assoc-in beliefs
          [good seller]
          (cond-> latest
            (:market? entry) (assoc :market? true)
            (not (:market? entry)) (dissoc :market?)
            positive? (dissoc :wait-until)
            (and answer? (not positive?)) (assoc :wait-until
                                            (or (:restock-ms fact)
                                                (max (:wait-until old 0)
                                                     (+ observed week-ms))))
            (and direct? (not positive?)) (assoc :wait-until
                                            (or (:restock-ms entry) ##Inf)))))
      beliefs)))

(defn- rebuild
  [citizen time]
  (reduce observe
    (:citizen/availability citizen {})
    (sort-by :memory/occurred-ms (recent citizen time))))

(defn- beliefs
  [citizen time]
  (or (:citizen/availability citizen) (rebuild citizen time)))

(defn- reports-from
  [evidence time]
  (into {}
        (for [[seller {:keys [order kind learned-ms]}] evidence
              :let [[observed direct?] order]
              :when (and (not direct?)
                         (<= learned-ms time)
                         (<= (- time week-ms) observed))]
          [seller kind])))

(defn reports
  [citizen time good]
  (reports-from (get (beliefs citizen time) good) time))

(defn ask
  [town buyer seller good time]
  ;; Even an interrupted inquiry counts, regardless of what the buyer
  ;; learned.
  (d/db-with town
             [[:db/add (:db/id buyer) :citizen/trade-memory
               (assoc-in (:citizen/trade-memory buyer {})
                 [:asked-on [(:citizen/id seller) good]]
                 (calendar/calendar-day time))]]))

(defn- can-ask?
  [citizen seller good time wait-until]
  (let [asked-on (:asked-on (:citizen/trade-memory citizen))]
    (and (not= (get asked-on [seller good]) (calendar/calendar-day time))
         (or (not wait-until) (<= wait-until time)))))

(defn sourcing-delay
  [citizen seller good time]
  (let [wait (get-in (beliefs citizen time) [good seller :wait-until] time)
        asked (get-in citizen [:citizen/trade-memory :asked-on [seller good]])
        tomorrow (if (= asked (calendar/calendar-day time))
                   (- calendar/day-ms
                      (mod (calendar/civil-time-ms time) calendar/day-ms))
                   0)]
    (max tomorrow (- wait time))))

(defn eligible?
  [citizen seller good time visible?]
  (let [wait-until (when-not visible?
                     (get-in (beliefs citizen time) [good seller :wait-until]))]
    (can-ask? citizen seller good time wait-until)))

(defn supplier-search
  [citizen good time]
  (let [evidence (delay (get (beliefs citizen time) good))]
    {:evidence evidence,
     :reports (delay (reports-from @evidence time)),
     :eligible?
       #(can-ask? citizen % good time (:wait-until (get @evidence %)))}))

(defn record
  [town m]
  (let [buyer (:memory/citizen m)
        state (if-let [prior (:citizen/availability buyer)]
                (observe prior m)
                (rebuild buyer (:memory/learned-ms m)))]
    (if (= state (:citizen/availability buyer))
      town
      (d/db-with town [[:db/add (:db/id buyer) :citizen/availability state]]))))

(defn hear
  [town reports]
  (reduce
    (fn [db {:memory/keys [citizen interaction conversation type], :as report}]
      (if (or interaction (= :stock-answer type))
        (record db
                (cond-> (assoc report :memory/citizen (d/entity db citizen))
                  interaction (assoc :memory/interaction
                                (d/entity db interaction))
                  conversation (assoc :memory/conversation
                                 (d/entity db conversation))))
        db))
    town
    reports))

(defn- merge-learning
  [db id summary]
  (let [live (:citizen/availability (d/entity db id) {})
        merged (merge-with #(merge-with
                              (fn [a b]
                                (if (pos? (compare (:order a) (:order b))) a b))
                              %1
                              %2)
                           summary
                           live)]
    (when (not= (:citizen/availability (d/entity db id)) merged)
      [[:db/add id :citizen/availability merged]])))

(defn learn
  [town id]
  (let [citizen (d/entity town [:citizen/id id])
        time (:town/time-ms (d/entity town [:town/id :town]) 0)
        summary (rebuild citizen time)]
    (when (not= (:citizen/availability citizen) summary)
      [[:db.fn/call merge-learning (:db/id citizen) summary]])))

(defn see-stalls
  "A displayed lot can contradict a previous refusal, even before buying."
  [town buyer time]
  (let [known (:citizen/availability buyer)
        visible (for [[good sellers] known
                      [seller belief] sellers
                      :when (= :out-of-stock (:kind belief))
                      :let [other (d/entity town [:citizen/id seller])]
                      :when (and other
                                 (market/representative? town other time)
                                 (sale-stock town other good :choose time))]
                  [good seller])]
    (if (and (market/present? town buyer time) (seq visible))
      (d/db-with town
                 [[:db/add (:db/id buyer) :citizen/availability
                   (reduce (fn [state path]
                             (update-in state
                                        path
                                        #(-> %
                                             (dissoc :wait-until)
                                             (assoc :order [time true 0]
                                                    :learned-ms time
                                                    :kind :display))))
                     known
                     visible)]])
      town)))
