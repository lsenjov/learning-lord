(ns learning-lord.town.construction-test
  (:require [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.interface :as town]))

(defn- citizen [db name] (d/entity db [:citizen/id name]))
(defn- purse [db name] (d/entity db [:household/id name]))
(defn- order [db] (:household/bed-order (purse db :alice)))
(defn- planks [db] (get (:citizen/inventory (citizen db :thomas)) :planks 0))

(defn- needs-bed
  []
  (d/db-with (town/initial-town)
             [{:household/id :alice, :household/needs-bed? true}]))

(deftest the-order-reserves-money-for-food-and-is-shared
  (let [short (d/db-with (needs-bed)
                         [{:citizen/id :alice, :citizen/inventory {}}
                          {:citizen/id :hugh, :citizen/inventory {}}
                          {:household/id :alice, :household/coins 1379}])
        enough (d/db-with short [{:household/id :alice, :household/coins 1380}])
        commission (fn [db customer]
                     (construction/commission-bed db (citizen db customer) 0))
        ordered (commission enough :hugh)]
    (testing "The household has 9,600 kcal to buy at the baseline root price"
      (is (nil? (order (commission short :hugh))))
      (is (some? (order ordered)))
      (is (= 1280 (:household/coins (purse ordered :alice)))))
    (testing "The second resident sees the same order and spends nothing"
      (is (= (order ordered)
             (get-in (town/inspect-citizen ordered :alice)
                     [:household :bed-order])))
      (is (identical? ordered (commission ordered :alice))))))

(deftest a-bed-commission-installs-and-settles-once
  (let [ready (d/db-with
                (needs-bed)
                (concat [{:citizen/id :thomas, :citizen/position [228.0 124.0]}]
                        (for [name [:alice :hugh :thomas]]
                          {:citizen/id name, :citizen/hydration [900 0]})))
        working (town/advance ready 120000)
        {:keys [bed position coins]} (order working)
        finish (:complete-ms (:citizen/action (citizen working :thomas)))
        blocked (d/db-with working
                           [{:citizen/id :hugh,
                             :citizen/position position,
                             :citizen/wake-ms (+ finish 120000)}])
        waiting (town/advance blocked (- finish (town/time-ms blocked)))
        cleared (d/db-with waiting
                           [{:citizen/id :hugh,
                             :citizen/position [235.0 102.0]}])
        completed (town/advance cleared 60000)
        later (town/advance completed 60000)
        other-bed (town/add-bed working :alice :gift [220.0 106.0])
        cancelled (town/advance other-bed 1000)]
    (is (= :build-bed (:kind (:citizen/action (citizen working :thomas)))))
    (is (= 19900 (:household/coins (purse working :alice))))
    (is (= 10000 (:household/coins (purse working :thomas))))
    (is (= 100 coins))
    (is (= 2 (planks waiting)))
    (is (:household/needs-bed? (purse waiting :alice)))
    (is (= (order working) (order waiting)))
    (is (nil? (d/entity waiting [:place/id bed])))
    (doseq [db [completed later]]
      (is (= position (:place/position (d/entity db [:place/id bed]))))
      (is (= 19900 (:household/coins (purse db :alice))))
      (is (= 10100 (:household/coins (purse db :thomas))))
      (is (zero? (planks db)))
      (is (nil? (order db)))
      (is (not (:household/needs-bed? (purse db :alice)))))
    (is (nil? (order cancelled)))
    (is (= 20000 (:household/coins (purse cancelled :alice))))
    (is (= 10000 (:household/coins (purse cancelled :thomas))))
    (is (= 2 (planks cancelled)))))
