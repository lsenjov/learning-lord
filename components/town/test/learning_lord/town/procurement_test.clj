(ns learning-lord.town.procurement-test
  (:require [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.interface :as town]
            [learning-lord.town.construction-fixture :as fixture :refer
             [legacy-bed]]
            [learning-lord.town.trade :as trade]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))
(defn- household [db id] (d/entity db [:household/id id]))

(defn- legacy-bed-order
  [owned-planks order-time]
  ;; Thomas can sell his provisions at the morning market after delivery.
  ;; Keep those proceeds separate from the commission under test.
  (let [initial (-> (town/initial-town)
                    (town/set-caravan-permissions :berries true false)
                    (town/set-caravan-permissions :roots true false))
        thomas (citizen initial :thomas)
        agnes (citizen initial :agnes)
        asleep (for [name [:alice :hugh :edith :robert :joan :will :agnes]]
                 {:citizen/id name, :citizen/wake-ms 100000000})
        prepared
          (d/db-with
            initial
            (concat
              asleep
              [{:citizen/id :thomas,
                :citizen/hydration [900 0],
                :citizen/inventory (cond-> (-> (:citizen/inventory thomas)
                                               (dissoc :roots :berries)
                                               (assoc :salad 8000))
                                     (pos? owned-planks) (assoc :planks
                                                           owned-planks)),
                :citizen/costs (cond-> (:citizen/costs thomas)
                                 (pos? owned-planks) (assoc :planks
                                                       (* owned-planks 14))),
                :citizen/trade-memory
                  {:people {:agnes {:profession :woodcutter,
                                    :position (:citizen/position agnes)}}}}
               {:citizen/id :agnes,
                :citizen/inventory (assoc (:citizen/inventory agnes) :planks 2),
                :citizen/costs (assoc (:citizen/costs agnes) :planks 28),
                :citizen/hydration [900 0]}
               {:household/id :alice, :household/needs-bed? true}]))]
    (legacy-bed prepared order-time)))

(defn- plank-deals
  [db]
  (filter #(and (= :planks (:good %)) (= :accepted (:outcome %)))
    (town/ledger db)))

(deftest saved-bed-order-keeps-the-locked-quote-and-requirements
  (let [ordered (legacy-bed-order 0 0)
        quote (:household/bed-order (household ordered :alice))
        started (:started-ms (:citizen/action
                               (citizen (town/advance ordered 10000) :thomas)))
        completed (town/advance ordered 10800000)
        deal (first (plank-deals completed))
        bed (d/entity completed [:place/id (:bed quote)])]
    (testing "The resident places a 100 coin order before Thomas owns planks"
      (is (= 0 (:ordered-ms quote)))
      (is (= 100 (:coins quote)))
      (is (zero?
            (get (:citizen/inventory (citizen ordered :thomas)) :planks 0))))
    (testing
      "A higher supplier price reduces earnings without repricing the order"
      (is (= [:agnes 2 28] ((juxt :seller :quantity :coins) deal)))
      (let [purchase (first (filter #(= :planks (:memory/good %))
                              (:memory/_citizen (citizen completed :thomas))))]
        (is (= :commission (:memory/purpose purchase)))
        (is (= (:object quote) (:memory/commission purchase)))
        (is (pos? (:memory/travel-ms purchase)))
        (is (= (:time-ms deal)
               (+ started
                  (:memory/travel-ms purchase)
                  (:memory/negotiation-ms purchase)))))
      (is (= 19900 (:household/coins (household completed :alice))))
      (is (= :bed (:place/kind bed)))
      (is (= 10072 (:household/coins (household completed :thomas))))
      (is (= 10028 (:household/coins (household completed :agnes))))
      (is (zero?
            (get (:citizen/inventory (citizen completed :thomas)) :planks 0)))
      (is (nil? (:household/bed-order (household completed :alice)))))))

(deftest procures-only-the-plank-missing-from-a-bed-order
  (let [ordered (legacy-bed-order 1 0)
        quote (:household/bed-order (household ordered :alice))
        completed (town/advance ordered 10800000)
        deal (first (plank-deals completed))]
    (is (= 100 (:coins quote)))
    (is (= [:agnes 1 14] ((juxt :seller :quantity :coins) deal)))
    (is (= :bed (:place/kind (d/entity completed [:place/id (:bed quote)]))))
    (is (= 10086 (:household/coins (household completed :thomas))))
    (is (zero?
          (get (:citizen/inventory (citizen completed :thomas)) :planks 0)))))

(deftest rejection-refunds-the-customer-and-stops-rebooking
  (let [ordered (legacy-bed-order 0 0)
        expensive (d/db-with ordered
                             [{:citizen/id :agnes,
                               :citizen/costs {:planks 102}}])
        after (town/advance expensive 1800000)]
    (is (= 19900 (:household/coins (household ordered :alice))))
    (is (= [:rejected]
           (mapv :outcome (filter #(= :planks (:good %)) (town/ledger after)))))
    (is (nil? (:household/bed-order (household after :alice))))
    (is (= 20000 (:household/coins (household after :alice))))
    (is (= 10000 (:household/coins (household after :thomas))))
    (is (:household/needs-bed? (household after :alice)))
    (is (identical? after
                    (fixture/commission after
                                        (citizen after :alice)
                                        (town/time-ms after))))))

(deftest searching-for-suppliers-waits-until-the-order-is-placed
  (let [pending (legacy-bed-order 0 500)
        purchase #(construction/plank-purchase pending
                                               (citizen pending :thomas)
                                               %
                                               10000)]
    (is (nil? (purchase 499)))
    (is (= :buying-planks (:activity (purchase 500))))
    (with-redefs [trade/decision (constantly nil)]
      (is (nil? (purchase 499)))
      (is (= :buying-planks (:purpose (purchase 500)))))))

(deftest a-new-commission-waits-for-the-next-idle-check
  (let [ready (d/db-with (legacy-bed-order 0 5000)
                         [{:citizen/id :thomas, :citizen/inventory {:salad 600}}
                          {:place/id :thomas-chest,
                           :chest/inventory {:salad 4200}}])
        before (nth (iterate #(town/advance % 1000) ready) 299)
        ordered (town/advance before 1000)]
    (is (= :idle (:citizen/activity (citizen before :thomas))))
    (is (= :buying-planks (:citizen/activity (citizen ordered :thomas))))
    (is (= (town/advance ready 300000) ordered))))

(deftest a-lounging-seller-can-still-trade
  (let [ready (d/db-with (legacy-bed-order 0 0)
                         [{:citizen/id :thomas, :citizen/position [576.0 880.0]}
                          [:db/retract [:citizen/id :agnes] :citizen/wake-ms]
                          {:citizen/id :agnes,
                           :citizen/inventory {:salad 4800, :planks 2}}
                          {:place/id :agnes-chest,
                           :chest/inventory {:planks 16},
                           :chest/costs {:planks 224}}])
        waiting (town/advance ready 1000)
        sold (town/advance waiting 199000)]
    (is (= 300000
           (:citizen/idle-until-ms (citizen waiting :agnes))
           (:citizen/idle-until-ms (citizen sold :agnes))))
    (is (= [:agnes] (mapv :seller (plank-deals sold))))))

(deftest rejection-after-bedtime-refunds-before-sleep
  (let [bedtime (* 16 3600000)
        start (- bedtime 30000)
        ready (d/db-with (legacy-bed-order 0 start)
                         [{:town/id :town, :town/time-ms start}
                          {:citizen/id :thomas,
                           :citizen/position [576.0 880.0],
                           :citizen/hydration [900 start],
                           :citizen/energy-deadline-ms (+ bedtime 3600000)}
                          {:citizen/id :agnes, :citizen/costs {:planks 102}}])
        after (town/advance ready 180000)]
    (is (= [:rejected] (mapv :outcome (town/ledger after))))
    (is (> (:time-ms (first (town/ledger after))) bedtime))
    (is (nil? (:household/bed-order (household after :alice))))
    (is (= 20000 (:household/coins (household after :alice))))))

(deftest commissioned-work-is-taxed-at-completion
  (let [ordered (town/set-policy (legacy-bed-order 0 0)
                                 [:profession :carpenter]
                                 :revenue
                                 {:rate 10})
        purchase (construction/plank-purchase ordered
                                              (citizen ordered :thomas)
                                              0
                                              10000)
        completed (town/advance ordered 10800000)]
    (is (= 50 (:unit-price-limit purchase)))
    (is (= 0 (:coins (town/treasury ordered))))
    (is (= 10 (:coins (town/treasury completed))))
    (is (= 10062 (:thomas (town/household-balances completed))))
    (is (= 19900 (:alice (town/household-balances completed))))))

(deftest quotes-reserve-the-materials-budget-at-acceptance
  (let [db (-> (town/initial-town)
               (d/db-with [{:household/id :alice, :household/needs-bed? true}])
               (town/set-policy [:profession :carpenter] :revenue {:rate 20}))
        ordered (fixture/commission db (citizen db :alice) 0)
        quote (:household/bed-order (household ordered :alice))]
    (is (= 1075 (:asked-coins quote)))
    (is (= 860 (:coins quote)))
    (is (= 688 (:quoted-net quote)))
    (is (= 20 (:hours quote)))
    (is (= {:planks 6} (:materials quote)))))
