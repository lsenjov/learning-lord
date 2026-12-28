(ns learning-lord.town.resources
  (:require [datascript.core :as d]))
(def kinds #{:fishing-spot :mine :quarry})

(def ^:private sites
  {:fisher [{:place/id :river-bank,
             :place/kind :fishing-spot,
             :place/resource :fish,
             :place/position [385.0 600.0],
             :place/stock 12000,
             :place/capacity 12000,
             :place/regen 1200,
             :place/yield 1200}
            {:place/id :reed-bend,
             :place/kind :fishing-spot,
             :place/resource :fish,
             :place/position [415.0 645.0],
             :place/stock 18000,
             :place/capacity 18000,
             :place/regen 1800,
             :place/yield 1200}
            {:place/id :deep-pool,
             :place/kind :fishing-spot,
             :place/resource :fish,
             :place/position [390.0 690.0],
             :place/stock 24000,
             :place/capacity 24000,
             :place/regen 2400,
             :place/yield 3600}],
   :miner [{:place/id :north-mine,
            :place/kind :mine,
            :place/resource :ore,
            :place/position [780.0 400.0],
            :place/stock 4000000,
            :place/capacity 4000000,
            :place/regen 0,
            :place/yield 4000}
           {:place/id :east-mine,
            :place/kind :mine,
            :place/resource :ore,
            :place/position [820.0 425.0],
            :place/stock 3200000,
            :place/capacity 3200000,
            :place/regen 0,
            :place/yield 6000}
           {:place/id :stone-quarry,
            :place/kind :quarry,
            :place/resource :stone,
            :place/position [850.0 390.0],
            :place/stock 4000,
            :place/capacity 4000,
            :place/regen 0,
            :place/yield 4}]})

(defn seed
  "Adds profession-appropriate resource places once."
  [town profession]
  (let [existing (set (map first
                        (d/q '[:find ?id :where [?e :place/id ?id]] town)))
        places (remove #(contains? existing (:place/id %))
                 (get sites profession))]
    (if (seq places) (d/db-with town (vec places)) town)))

(defn teach
  "Returns the citizen's known resource places without changing the database."
  [_town citizen]
  (let [allowed (case (:citizen/profession citizen)
                  :fisher #{:fishing-spot}
                  :miner #{:mine :quarry}
                  #{})]
    (into (or (:citizen/discovered-places citizen) {})
          (for [place (d/q '[:find [?p ...] :where [?p :place/id]] _town)
                :let [p (d/entity _town place)]
                :when (contains? allowed (:place/kind p))]
            [(:place/id p)
             {:id (:place/id p),
              :kind (:place/kind p),
              :position (:place/position p)}]))))

(defn- stock-at
  [memory time]
  (let [elapsed-hours (/ (max 0 (- time (:time-ms memory 0))) 3600000.0)]
    (min (:capacity memory (:stock memory 0))
         (+ (:stock memory 0) (* elapsed-hours (:regen-per-hour memory 0))))))

(defn enough?
  [fixture time quantity]
  (let [memory {:stock (:place/stock fixture 0),
                :capacity (:place/capacity fixture (:place/stock fixture 0)),
                :regen-per-hour (:place/regen fixture 0),
                :time-ms (:place/stock-time-ms fixture 0)}]
    (>= (stock-at memory time) quantity)))

(defn work-rate
  [fixture]
  (if (= :mine (:place/kind fixture)) (/ 4000 (:place/yield fixture 4000)) 1))

(defn- known-stock
  [citizen id quantity]
  (get (:citizen/resource-memory citizen)
       id
       {:stock quantity, :yield quantity}))

(defn rank
  "Ranks a reachable resource place using only the citizen's remembered estimate."
  [citizen fixture time quantity distance]
  (let [memory (known-stock citizen (:id fixture) quantity)]
    (let [available (stock-at memory time)]
      (when (>= available quantity)
        (+ (/ quantity (max 1 (:yield memory 1)))
           (/ (max 0 distance) 100.0))))))

(defn forecast-use
  "Reserve a planned batch against the worker's last observation."
  [town citizen id time quantity]
  (let [known (known-stock citizen id quantity)
        left (- (stock-at known time) quantity)]
    (d/db-with town
               [[:db/add (:db/id citizen) :citizen/resource-memory
                 (assoc (:citizen/resource-memory citizen)
                   id (assoc known
                        :stock left
                        :time-ms time))]])))

(defn visit
  "Debits actual stock, recording the observation time in the fixture."
  [town citizen fixture time quantity]
  (let [place (d/entity town [:place/id (:id fixture)])
        actual {:stock (:place/stock place 0),
                :capacity (:place/capacity place (:place/stock place 0)),
                :regen-per-hour (:place/regen place 0),
                :time-ms (:place/stock-time-ms place 0)}
        available (stock-at actual time)
        id (:id fixture)]
    (if place
      (let [stock (if (>= available quantity) (- available quantity) available)
            memory (assoc actual
                     :stock stock
                     :time-ms time
                     :yield (:place/yield place 1))
            txn (cond-> [{:db/id (:db/id citizen),
                          :citizen/resource-memory
                            (assoc (:citizen/resource-memory citizen {})
                              id memory)}]
                  (>= available quantity) (conj {:db/id (:db/id place),
                                                 :place/stock stock,
                                                 :place/stock-time-ms time}))]
        (d/db-with town txn))
      town)))
