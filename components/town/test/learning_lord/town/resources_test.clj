(ns learning-lord.town.resources-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.resources :as resources]))

(defn- town
  []
  (d/db-with (d/empty-db {:place/id {:db/unique :db.unique/identity},
                          :citizen/id {:db/unique :db.unique/identity}})
             [{:citizen/id :ada, :citizen/profession :fisher}
              {:citizen/id :ben, :citizen/profession :miner}]))

(deftest seed-adds-profession-sites-idempotently
  (let [db (-> (town)
               (resources/seed :fisher)
               (resources/seed :fisher)
               (resources/seed :miner))]
    (is (= 3
           (count (d/q '[:find ?p :where [?p :place/kind :fishing-spot]] db))))
    (is (= 2 (count (d/q '[:find ?p :where [?p :place/kind :mine]] db))))
    (is (= 1 (count (d/q '[:find ?p :where [?p :place/kind :quarry]] db))))))

(deftest discovery-and-memory-rank-independent-of-live-place-state
  (let [db (resources/seed (town) :fisher)
        ada (d/entity db [:citizen/id :ada])
        known (resources/teach db ada)
        spot (get known :deep-pool)
        ada (assoc (into {} ada)
              :citizen/discovered-places known
              :citizen/resource-memory {:deep-pool {:stock 12000,
                                                    :capacity 24000,
                                                    :regen-per-hour 2400,
                                                    :time-ms 0,
                                                    :yield 3600}})]
    (is (= #{:id :kind :position} (set (keys spot))))
    (is (= 3.333333333333333 (resources/rank ada spot 0 12000 0)))
    (is (nil? (resources/rank ada spot 0 12001 0)))
    (is (resources/enough? {:place/stock 0,
                            :place/stock-time-ms 0,
                            :place/capacity 12000,
                            :place/regen 1200}
                           3600000
                           1200))))

(deftest visits-debit-stock-and-remember-shortage
  (let [db (resources/seed (town) :fisher)
        ada (d/entity db [:citizen/id :ada])
        spot {:id :river-bank, :kind :fishing-spot, :position [385.0 600.0]}
        db (resources/visit db ada spot 3600000 15000)
        ada (d/entity db [:citizen/id :ada])
        memory (get (:citizen/resource-memory ada) :river-bank)
        depleted (d/db-with db
                            [{:db/id [:place/id :river-bank], :place/stock 0}])
        ada (d/entity depleted [:citizen/id :ada])
        depleted (resources/visit depleted ada spot 7200000 1)
        ada (d/entity depleted [:citizen/id :ada])
        memory (get (:citizen/resource-memory ada) :river-bank)]
    (is (= 2399.0 (:stock memory)))
    (is (some? (resources/rank ada spot 7200000 1 0)))
    (is (some? (resources/rank ada spot 10800000 1200 0)))))
