(ns learning-lord.town.construction-test
  (:require [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.instruction :as instruction]
            [clojure.edn :as edn]
            [learning-lord.town.equipment :as equipment]
            [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.construction-fixture :as fixture :refer
             [legacy-bed]]
            [learning-lord.town.household :as household]
            [learning-lord.town.tax :as tax]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.report :as report]
            [learning-lord.town.interface :as town]))

(defn- citizen [db name] (d/entity db [:citizen/id name]))
(defn- purse [db name] (d/entity db [:household/id name]))
(defn- order [db] (:household/bed-order (purse db :alice)))
(defn- planks [db] (get (:citizen/inventory (citizen db :thomas)) :planks 0))

(defn- needs-bed
  []
  (d/db-with (town/initial-town)
             [{:household/id :alice, :household/needs-bed? true}]))

(defn- stocked-carpenter
  [db]
  (let [thomas (citizen db :thomas)]
    (d/db-with db
               [{:citizen/id :thomas,
                 :citizen/inventory (assoc (:citizen/inventory thomas)
                                      :planks 2),
                 :citizen/costs (assoc (:citizen/costs thomas) :planks 20)}])))

(defn- stocked-for
  [db quantity]
  (let [thomas (citizen db :thomas)]
    (d/db-with db
               [{:citizen/id :thomas,
                 :citizen/inventory (assoc (:citizen/inventory thomas)
                                      :planks quantity)}])))

(deftest the-order-reserves-money-for-food-and-is-shared
  (let [short (d/db-with (stocked-carpenter (needs-bed))
                         [{:citizen/id :alice, :citizen/inventory {}}
                          {:citizen/id :hugh, :citizen/inventory {}}
                          {:household/id :alice, :household/coins 1739}])
        enough (d/db-with short [{:household/id :alice, :household/coins 1740}])
        commission (fn [db customer]
                     (fixture/commission db (citizen db customer) 0))
        ordered (commission enough :hugh)]
    (testing "The household has 9,600 kcal to buy at the baseline root price"
      (is (nil? (order (commission short :hugh))))
      (is (= 460 (:coins (order ordered))))
      (is (= 1280 (:household/coins (purse ordered :alice)))))
    (testing "The second resident sees the same order and spends nothing"
      (is (= (order ordered)
             (get-in (town/inspect-citizen ordered :alice)
                     [:household :bed-order])))
      (is (identical? ordered (commission ordered :alice))))))

(deftest a-multi-material-station-commission-quotes-and-delivers-each-input
  (let [ready (d/db-with (town/initial-town)
                         [{:household/id :alice,
                           :household/needs #{:oven},
                           :household/coins 100000}
                          {:citizen/id :thomas,
                           :citizen/inventory
                             {:salad 16000, :planks 15, :bricks 24}}])
        ordered (fixture/commission ready (citizen ready :alice) 0)
        project (:household/order (purse ordered :alice))
        position (:position project)
        ordered (d/db-with ordered
                           [{:citizen/id :thomas, :citizen/position position}])
        deliver (fn [db good]
                  (construction/step db
                                     (citizen db :thomas)
                                     {:kind :build-object,
                                      :activity :delivering-material,
                                      :good good,
                                      :customer :alice,
                                      :ordered-ms 0,
                                      :work-position position}
                                     1
                                     1000
                                     (fn [db _ _ time _] [db time])))
        planks-delivered (first (deliver ordered :planks))
        all-delivered (first (deliver planks-delivered nil))
        pile (get-in (d/entity all-delivered [:town/id :town])
                     [:town/construction-stockpiles position])]
    (is (= :oven (:kind project)))
    (is (= 60 (:hours project)))
    (is (= (construction/quote-project (citizen ready :thomas) :oven)
           (:asked-coins project)))
    (let [loaded (d/db-with ordered
                            [{:citizen/id :thomas,
                              :citizen/inventory {:bricks 8, :salad 10000}}])]
      (is (= :delivering-material
             (:activity (construction/decision loaded
                                               (citizen loaded :thomas))))))
    (is (= {:planks 15, :bricks 24}
           (construction/required-materials ordered project)))
    (is (= {:planks 0, :bricks 0}
           (construction/missing-materials ordered
                                           (citizen ordered :thomas)
                                           project)))
    (is (= {:planks 15, :bricks 24} (select-keys pile [:planks :bricks])))
    (is (not-any? pos?
                  (vals (construction/missing-materials all-delivered
                                                        (citizen all-delivered
                                                                 :thomas)
                                                        project))))))

(deftest invalid-site-at-completion-preserves-the-final-work-interval
  (let [ready (stocked-carpenter (needs-bed))
        ordered (legacy-bed ready 0)
        invalid (d/db-with ordered
                           [{:household/id :alice,
                             :household/bed-order (assoc (order ordered)
                                                    :position [0.0 0.0])}
                            {:citizen/id :thomas,
                             :citizen/action {:kind :build-bed,
                                              :customer :alice,
                                              :complete-ms 900}}])
        whole (town/advance invalid 900)
        split (-> invalid
                  (town/advance 899)
                  (town/advance 1))
        work (fn [db]
               (some #(when (= :woodworking (:skill %)) (:pending-ms %))
                     (town/skills db :thomas)))]
    (is (= 900 (work whole) (work split)))
    (is (nil? (d/entity whole [:place/id (:bed (order invalid))])))))

(deftest a-bed-commission-installs-and-settles-once
  (let [ready (d/db-with
                (tax/set-policy (stocked-carpenter (needs-bed))
                                :domain
                                :revenue
                                {:rate 25})
                (concat [{:household/id town/estate-id, :household/coins 10000}
                         {:citizen/id :thomas, :citizen/position [541.0 529.0]}]
                        (for [name [:alice :hugh :thomas]]
                          {:citizen/id name, :citizen/hydration [900 0]})))
        working (town/advance (legacy-bed ready 0) 120000)
        {:keys [bed position coins]} (order working)
        finish (:complete-ms (:citizen/action (citizen working :thomas)))
        blocked (d/db-with working
                           [{:citizen/id :hugh,
                             :citizen/position position,
                             :citizen/wake-ms (+ finish 120000)}])
        waiting (town/advance blocked (- finish (town/time-ms blocked)))
        cleared (d/db-with waiting
                           [{:citizen/id :hugh,
                             :citizen/position [545.5 509.5]}])
        completed (town/advance cleared 60000)
        later (town/advance completed 60000)
        other-bed (town/add-bed working :alice :gift [540.0 505.0])
        cancelled (town/advance other-bed 1000)
        woodworking (fn [db]
                      (some #(when (= :woodworking (:skill %)) (:pending-ms %))
                            (town/skills db :thomas)))]
    (is (= 7200000 (woodworking waiting) (woodworking later)))
    (is (< 0 (woodworking working) 120000))
    (is (= (woodworking working) (woodworking cancelled)))
    (is (= :build-bed (:kind (:citizen/action (citizen working :thomas)))))
    (is (= 19900 (:household/coins (purse working :alice))))
    (is (= -100
           (get-in (purse working :alice) [:household/receipts :construction])))
    (is (= 10000 (:household/coins (purse working :thomas))))
    (is (= 100 coins))
    (is (= 2 (planks waiting)))
    (is (= 10000
           (:coins (town/treasury waiting))
           (:coins (town/treasury cancelled))))
    (is (:household/needs-bed? (purse waiting :alice)))
    (is (= (order working) (order waiting)))
    (is (nil? (d/entity waiting [:place/id bed])))
    (doseq [db [completed later]]
      (is (= position (:place/position (d/entity db [:place/id bed]))))
      (is (= 19900 (:household/coins (purse db :alice))))
      (is (= 10075 (:household/coins (purse db :thomas))))
      (is (= 10025 (:coins (town/treasury db))))
      (is (= 100
             (get-in (purse db :thomas) [:household/receipts :commissions])))
      (is (= -25
             (get-in (purse db :thomas) [:household/receipts :revenue-tax])))
      (is (zero? (planks db)))
      (is (nil? (order db)))
      (is (not (:household/needs-bed? (purse db :alice)))))
    (let [closed (report/finish-day completed (town/time-ms completed))
          summary (:yesterday (town/household-economy closed :thomas))]
      (is (= 2 (:production summary)))
      (is (= 1/60 (:blocked summary))))
    (is (nil? (order cancelled)))
    (is (= 20000 (:household/coins (purse cancelled :alice))))
    (is (= 0
           (get-in (purse cancelled :alice)
                   [:household/receipts :construction]
                   0)))
    (is (= 10000 (:household/coins (purse cancelled :thomas))))
    (is (= 2 (planks cancelled)))))

(defn- ready-market
  []
  (let [town (needs-bed)
        meeting [576.0 550.0]
        town (d/db-with town
                        [{:place/id :thomas-chest,
                          :chest/inventory {:salad 11400},
                          :chest/costs {:salad (+ (/ 7400 15) (/ 8000 30))}}])]
    (d/db-with town
               (concat (for [id [:joan :will :edith :robert]]
                         {:citizen/id id, :citizen/wake-ms 10000000})
                       (for [id [:alice :hugh :thomas :agnes]]
                         {:citizen/id id, :citizen/hydration [900 0]})
                       [{:citizen/id :agnes,
                         :citizen/position meeting,
                         :citizen/idle-until-ms 10000000,
                         :citizen/inventory {:salad 600, :planks 2},
                         :citizen/costs {:salad 40, :planks 10}}
                        {:citizen/id :thomas,
                         :citizen/position [576.0 525.0],
                         :citizen/home-memory
                           (household/home-memory town (citizen town :thomas)),
                         :citizen/trade-memory
                           {:people {:agnes {:position meeting,
                                             :profession :woodcutter}}},
                         :citizen/inventory {:salad 600},
                         :citizen/costs {:salad 40}}]))))

(deftest an-affordable-bed-need-triggers-a-plank-purchase
  (let [stocked (d/db-with (ready-market)
                           [{:place/id :agnes-chest,
                             :chest/inventory {:planks 4, :salad 5000},
                             :chest/costs {:planks 20, :salad 333}}])
        ready (d/db-with stocked
                         [{:citizen/id :agnes,
                           :citizen/home-memory (household/home-memory
                                                  stocked
                                                  (citizen stocked :agnes))}])
        buy (fn [db]
              (construction/plank-purchase db
                                           (citizen db :thomas)
                                           (town/time-ms db)
                                           10000))
        book (fn [db]
               (fixture/commission db (citizen db :alice) (town/time-ms db)))
        poor-carpenter
          (let [poor (d/db-with ready
                                [{:household/id :thomas, :household/coins 59}])]
            (household/observe-payment poor (citizen poor :thomas)))
        unaffordable (d/db-with ready
                                [{:household/id :alice, :household/coins 459}])
        no-site (d/db-with ready
                           [{:place/id :alice-home,
                             :home/room (assoc (:home/room (d/entity
                                                             ready
                                                             [:place/id
                                                              :alice-home]))
                                          :door-width 0.5)}])
        ordered (town/advance ready 3600000)
        bed (:bed (order ordered))
        building (town/advance ordered 1200000)
        purchases (fn [db]
                    (filter #(and (= :planks (:good %))
                                  (= :accepted (:outcome %)))
                      (town/ledger db)))]
    (is (zero? (planks ready)))
    (is (= 6 (get (household/stock ready (citizen ready :agnes)) :planks)))
    (is (nil? (buy (town/initial-town))))
    (is (nil? (buy ready)))
    (is (nil? (order (book unaffordable))))
    (is (nil? (order (book poor-carpenter))))
    (is (nil? (order (book no-site))))
    (is (= 6 (:wanted (buy (book ready)))))
    (is (= 20000 (:household/coins (purse ready :alice))))
    (is (nil? (order ready)))
    (is (= (repeat 3 [:thomas :agnes 2 20])
           (mapv (juxt :buyer :seller :quantity :coins) (purchases ordered))))
    (is (= 2 (planks ordered)))
    (is (some? bed))
    (is (= 19140 (:household/coins (purse ordered :alice))))
    (is (= 9940 (:household/coins (purse building :thomas))))
    (is (= 10060 (:household/coins (purse building :agnes))))
    (is (= (purchases ordered) (purchases building)))
    (is (= 2 (construction/required-planks building (order building))))
    (is (= :build-bed (:kind (:citizen/action (citizen building :thomas)))))
    (is (= 20 (:hours (order building))))
    (is (= {:planks 6} (:materials (order building))))
    (is (nil? (d/entity building [:place/id bed])))))

(deftest an-in-flight-plank-purchase-stops-if-the-bed-need-is-filled
  (let [ready (ready-market)
        shopping
          (town/advance (fixture/commission ready (citizen ready :alice) 0) 1)
        helped (town/add-bed shopping :alice :gift [540.0 505.0])
        later (town/advance helped 600000)]
    (is (= :buying-planks
           (:activity (:citizen/action (citizen shopping :thomas)))))
    (is (= 19140 (:household/coins (purse shopping :alice))))
    (is (zero? (planks shopping)))
    (is (nil? (order later)))
    (is (= 20000 (:household/coins (purse later :alice))))
    (is (zero? (planks later)))
    (is (= 10000 (:household/coins (purse later :thomas))))
    (is (not-any? #(= :planks (:good %)) (town/ledger later)))))

(deftest cancelling-a-commission-preserves-the-interrupted-inquiry
  (let [ready (ready-market)
        ordered (fixture/commission ready (citizen ready :alice) 0)
        talking (first (filter #(seq (:turns (:citizen/action
                                               (citizen % :thomas))))
                         (take 61 (iterate #(town/advance % 5000) ordered))))
        action (:citizen/action (citizen talking :thomas))
        later (-> talking
                  (town/add-bed :alice :gift [540.0 505.0])
                  (town/advance 1000))
        entries (filter #(= :planks (:good %)) (town/ledger later))
        accounts (fn [id]
                   (filter #(= :planks (:memory/good %))
                     (:memory/_citizen (citizen later id))))]
    (is (seq (:turns action)))
    (is (= [:cancelled] (mapv :outcome entries)))
    (is (= (:turns action) (:turns (first entries))))
    (doseq [id [:agnes :thomas]]
      (is (= [:cancelled] (mapv :memory/outcome (accounts id))))
      (is (= (:coins (first (:turns action)))
             (:coins (:memory/last-ask (first (accounts id)))))))
    (is (nil? (trade/latest-asking-price (citizen later :thomas) :planks)))
    (is (nil? (order later)))
    (is (= 20000 (:household/coins (purse later :alice))))
    (is (zero? (planks later)))))

(deftest non-bed-projects-use-generic-orders
  (let [ready (d/db-with (stocked-for (town/initial-town) 15)
                         [{:household/id :alice, :household/needs #{:loom}}])
        ordered (fixture/commission ready (citizen ready :alice) 1234)
        order (:household/order (purse ordered :alice))
        duplicate (fixture/commission ordered (citizen ordered :hugh) 1235)]
    (is (= #{:kind :object :position :carpenter :coins :asked-coins :ordered-ms
             :hours :materials}
           (set (keys order))))
    (is (= :loom (:kind order)))
    (is (= 1750 (:coins order)))
    (is (= 1234 (:ordered-ms order)))
    (is (= :build-object
           (:kind (construction/decision ordered (citizen ordered :thomas)))))
    (is (= 18250 (:household/coins (purse ordered :alice))))
    (is (identical? ordered duplicate))))

(deftest outdoor-projects-also-use-generic-orders
  (let [ready (d/db-with (stocked-for (town/initial-town) 24)
                         [{:household/id :alice, :household/needs #{:well}}])
        ordered (fixture/commission ready (citizen ready :alice) 9)
        order (:household/order (purse ordered :alice))
        working (town/advance ordered 600000)
        practice (:citizen/practice (citizen working :thomas))]
    (is (= :construction (:skill practice)))
    (is (= (* 80 3600000) (- (:complete-ms practice) (:start-ms practice))))
    (is (= :well (:kind order)))
    (is (= 3440 (:coins order)))
    (is (= :build-object
           (:kind (construction/decision ordered (citizen ordered :thomas)))))))

(deftest chair-construction-clears-only-the-completed-shortage
  (let [ready (d/db-with (stocked-for (town/initial-town) 3)
                         [[:db/retractEntity [:place/id :hugh-chair]]
                          {:household/id :alice,
                           :household/needs #{:chair},
                           :household/shortages {:chair 2, :table 1}}])
        ordered (fixture/commission ready (citizen ready :alice) 0)
        request (:household/order (purse ordered :alice))
        result (town/advance ordered (* 11 3600000))
        customer (purse result :alice)]
    (is (= :chair (:kind request)))
    (is (= 430 (:coins request)))
    (is (= :chair
           (:place/kind (d/entity result [:place/id (:object request)]))))
    (is (empty? (:household/needs customer)))
    (is (= {:table 1} (:household/shortages customer)))
    (is (nil? (:household/order customer)))
    (let [sales (filter #(and (= :thomas (:seller %))
                              (= :accepted (:outcome %))
                              (= :salad (:good %)))
                  (town/ledger result))]
      (is (= (+ 10430 (reduce + 0 (map :coins sales)))
             (:household/coins (purse result :thomas)))))
    (is (zero? (planks result)))))

(deftest quotes-use-the-carpenters-own-rate-and-the-project-hours
  (let [db (d/db-with (stocked-carpenter (needs-bed))
                      [{:citizen/id :thomas, :citizen/carpentry-rate 45}])
        thomas (citizen db :thomas)
        ordered (fixture/commission db (citizen db :alice) 0)]
    (is (= 960 (:asked-coins (order ordered))))
    (is (= 860 (:coins (order ordered))))
    (is (= 19140 (:household/coins (purse ordered :alice))))
    (is (= 1950 (construction/quote-project thomas :loom)))
    (is (= 460 (construction/quote-project {:citizen/carpentry-rate 10} :bed)))
    (is (= 2180 (construction/quote-project {} :sawbench)))))

(deftest a-household-can-agree-with-the-carpenter-it-meets
  (let [db (d/db-with (stocked-carpenter (needs-bed))
                      [[:db/retractEntity [:place/id :hugh-chair]]
                       {:household/id :alice,
                        :household/coins 960,
                        :household/needs #{:chair}}
                       {:citizen/id :edith,
                        :citizen/profession :carpenter,
                        :citizen/knowledge (knowledge/initial :carpenter),
                        :citizen/carpentry-rate 60,
                        :citizen/inventory {:planks 2},
                        :citizen/costs {:planks 20}}])
        ordered (fixture/commission db (citizen db :alice) 0)]
    (is (= :thomas (:carpenter (order ordered))))
    (is (= 860 (:coins (order ordered))))))

(deftest estimates-use-only-the-carpenters-own-costs-and-price-memory
  (let [base {:citizen/carpentry-rate 45}
        heard (assoc base
                :observation/_citizen (for [[time coins] [[300 28] [100 30]]]
                                        {:observation/activity :trade-quote,
                                         :observation/speaker-role :buyer,
                                         :observation/time-ms time,
                                         :observation/good :planks,
                                         :observation/coins coins,
                                         :observation/quantity 2}))
        purchased (assoc heard
                    :citizen/trade-memory
                      {:prices {:buy {:planks {:coins 24, :quantity 2}}}})
        partial (assoc purchased
                  :citizen/inventory {:planks 1}
                  :citizen/costs {:planks 8})
        stocked (assoc partial
                  :citizen/inventory {:planks 3}
                  :citizen/costs {:planks 31})]
    (is (= [960 984 972 968 967]
           (mapv #(construction/quote-project % :bed)
             [base heard purchased partial stocked])))
    (is (= 972
           (construction/quote-project (dissoc partial :citizen/costs) :bed)))))

(deftest more-nights-without-a-bed-raise-the-households-counteroffer
  (let [base (d/db-with (stocked-carpenter (needs-bed))
                        [{:citizen/id :thomas, :citizen/carpentry-rate 80}])
        negotiate (fn [nights budget]
                    (let [db (d/db-with base
                                        [{:household/id :alice,
                                          :household/coins budget,
                                          :household/bed-shortage-nights
                                            (vec (range nights))}])]
                      (order (fixture/commission db (citizen db :alice) 0))))]
    (is (= [860 900 1580 1660]
           (mapv #(:coins (negotiate % 10000)) [2 3 20 30])))
    (is (= 850 (:coins (negotiate 20 850))))
    (is (nil? (negotiate 20 459)))))

(deftest recurring-object-shortages-count-once-a-day-until-installation
  (let [db (d/db-with (town/initial-town)
                      [[:db/retractEntity [:place/id :hugh-chair]]])
        ready (reduce #(household/record-shortage %1 :alice :chair %2)
                db
                [1 2 2 3 3])
        resolved (town/add-object ready :alice :new-chair :chair [543.5 508.0])]
    (is (= 3 (household/shortage-days (purse ready :alice) :chair)))
    (is (zero? (household/shortage-days (purse resolved :alice) :chair)))))

(deftest a-housemates-unreported-collection-does-not-change-the-carpenters-plan
  (let [db (ready-market)
        db (fixture/commission db (citizen db :alice) (town/time-ms db))
        buy #(construction/plank-purchase %
                                          (citizen % :thomas)
                                          (town/time-ms %)
                                          10000)
        action (buy db)
        paid (d/db-with db
                        [{:citizen/id :hugh,
                          :citizen/household :thomas,
                          :citizen/action
                            {:kind :collect, :good :planks, :quantity 2}}
                         {:citizen/id :thomas, :citizen/action action}])
        [after]
          (construction/step-purchase paid (citizen paid :thomas) action 0 1)]
    (is (= :buying-planks (:activity action)))
    (is (= action (buy paid)))
    (is (= :buying-planks
           (:activity (:citizen/action (citizen after :thomas)))))))

(deftest two-carpenters-do-not-share-the-same-load
  (let [initial (town/initial-town)
        db (d/db-with
             initial
             (concat
               (for [[customer id] [[:joan :alice] [:will :hugh]]]
                 {:household/id customer,
                  :household/needs-bed? true,
                  :household/bed-order
                    {:carpenter id,
                     :ordered-ms 0,
                     :bed (keyword (str (name customer) "-order")),
                     :position (household/object-site initial
                                                      (purse initial customer)
                                                      :bed),
                     :coins 60}})
               (for [id [:alice :hugh]]
                 {:citizen/id id,
                  :citizen/knowledge (knowledge/initial :carpenter),
                  :citizen/inventory {:planks 1, :salad 600},
                  :citizen/hydration [900 0]})
               [{:citizen/id :alice, :citizen/position [537.0 509.0]}
                {:place/id :alice-chest, :chest/inventory {:salad 12000}}]))
        needs (fn [db]
                (mapv (fn [id]
                        (let [c (citizen db id)]
                          (construction/planks-to-buy
                            db
                            c
                            (construction/assigned-order db c)
                            0)))
                  [:alice :hugh]))]
    (let [paid (d/db-with db
                          [{:citizen/id :hugh,
                            :citizen/action
                              {:kind :collect, :good :planks, :quantity 1}}])]
      (is (= [1 0] (needs paid))))
    (is (= [1 1] (needs db)))
    (let [shared (d/db-with db
                            [{:place/id :alice-chest,
                              :chest/inventory {:planks 1, :salad 12000}}])
          purchase
            #(construction/plank-purchase shared (citizen shared %) 0 10000)]
      (is (= [0 0] (needs shared)))
      (is (= :planks (:fetch (purchase :alice))))
      (is (= :planks (:fetch (purchase :hugh))))
      (let [collect (fn [db id]
                      (let [fetch (purchase id)
                            arrived (d/db-with db
                                               [{:citizen/id id,
                                                 :citizen/action fetch,
                                                 :citizen/position (:position
                                                                     fetch)}])]
                        (construction/fetch-planks arrived
                                                   (citizen arrived id)
                                                   fetch
                                                   0)))
            after (-> shared
                      (collect :alice)
                      (collect :hugh))]
        (is (= 2 (get (:citizen/inventory (citizen after :alice)) :planks)))
        (is (= 1 (get (:citizen/inventory (citizen after :hugh)) :planks)))
        (is (nil? (:citizen/action (citizen after :hugh))))
        (is (= [0 1] (needs after)))))
    (is (zero? (construction/spare-planks db (citizen db :alice))))
    (is (= 1000 (town/time-ms (town/advance db 1000))))))

(deftest a-mill-commission-keeps-its-original-materials-when-mining-arrives
  (let [db (d/db-with (town/expanded-town 1)
                      [{:household/id :alice, :household/needs #{:mill}}
                       {:citizen/id :thomas,
                        :citizen/inventory {:planks 4, :stone 4, :salad 8000}}])
        quarry [{:place/id :stone-quarry,
                 :place/kind :quarry,
                 :place/position [850 390]}]
        commission #(fixture/commission % (citizen % :alice) 0)
        needs #(construction/required-materials %
                                                (:household/order
                                                  (purse % :alice)))]
    (is (= {:planks 12} (needs (d/db-with (commission db) quarry))))
    (is (= {:planks 12, :stone 12}
           (needs (commission (d/db-with db quarry)))))))

(defn- interruptible-bed
  [time need]
  (let [db (d/db-with
             (stocked-carpenter (needs-bed))
             (concat [{:town/id :town, :town/time-ms time}
                      (merge {:citizen/id :thomas,
                              :citizen/position [541.0 529.0],
                              :citizen/hydration [900 time],
                              :citizen/energy-deadline-ms (+ time 21600000)}
                             need)]
                     (for [id [:alice :hugh :joan :will :edith :robert :agnes]]
                       {:citizen/id id, :citizen/wake-ms (+ time 86400000)})))]
    (legacy-bed db time)))

(defn- pending-work
  [db]
  (some #(when (= :woodworking (:skill %)) (:pending-ms %))
        (town/skills db :thomas)))

(deftest hunger-and-thirst-interrupt-only-the-work-performed
  (doseq [need [{:citizen/energy-deadline-ms 180000}
                {:citizen/hydration [305 0]}]]
    (let [db (interruptible-bed 0 need)
          working (town/advance db 120000)
          start (get-in (citizen working :thomas)
                        [:citizen/action :work-start-ms])
          paused (town/advance working 60000)
          left (:remaining-ms (order paused))
          resumed (town/advance paused 1200000)
          completed (town/advance resumed 7200000)]
      (is (pos? start))
      (is (= (- 180000 start) (pending-work paused)))
      (is (= 7200000 (+ left (pending-work paused))))
      (is (= 2 (planks paused)))
      (is (= (:object (order db)) (:object (order resumed))))
      (is (= :build-bed
             (get-in (citizen resumed :thomas) [:citizen/action :kind])))
      (is (if (:citizen/hydration need)
            (> (first (:citizen/hydration (citizen resumed :thomas))) 305)
            (> (:citizen/energy-deadline-ms (citizen resumed :thomas)) 180000)))
      (is (nil? (order completed)))
      (is (= 7200000 (pending-work completed)))
      (is (d/entity completed [:place/id (:bed (order db))])))))

(deftest sleeping-carpenter-resumes-saved-work-at-the-new-skill-level
  (let [hour 3600000
        db (interruptible-bed (* 15 hour) {})
        asleep (town/advance db (+ hour 600000))
        left (:remaining-ms (order asleep))
        saved (d/init-db (map #(apply d/datom %)
                           (edn/read-string (pr-str (mapv (juxt :e :a :v :tx)
                                                      (d/datoms asleep
                                                                :eavt)))))
                         (d/schema asleep))
        awake (town/advance saved (* 8 hour))
        worker (citizen awake :thomas)
        action (:citizen/action worker)
        duration (- (:complete-ms action) (:work-start-ms action))]
    (is (:citizen/wake-ms (citizen asleep :thomas)))
    (is (< hour left (* 2 hour)))
    (is (= (:object (order db)) (:object (order awake))))
    (is (< 0 duration left))
    (is (=
          0
          (get-in (purse asleep :thomas) [:household/receipts :commissions] 0)))
    (is (nil? (order (town/advance awake duration))))))

(deftest interrupted-and-cancelled-work-only-wears-the-tool-for-time-worked
  (let [db (interruptible-bed 0 {})
        db (d/db-with db
                      [{:citizen/id :thomas,
                        :citizen/inventory (assoc (:citizen/inventory
                                                    (citizen db :thomas))
                                             :axe 1)}])
        equipped (equipment/equip db (citizen db :thomas) :axe)
        working (town/advance equipped 120000)
        practice (pending-work working)
        thirsty (town/advance (town/make-thirsty working :thomas) 1)
        resumed (town/advance thirsty 1200000)
        cancelled
          (town/advance (town/add-bed resumed :alice :gift [540.0 505.0]) 1)
        wear (fn [db]
               (- 100
                  (:remaining
                    (equipment/active db (citizen db :thomas) :axe))))]
    (is (pos? practice))
    (is (= (/ practice 3600000) (wear thirsty)))
    (is (= (- 7200000 (Math/round (double (* practice 5/4))))
           (:remaining-ms (order thirsty))))
    (is (< practice (pending-work resumed)))
    (is (= (/ (pending-work resumed) 3600000) (wear cancelled)))
    (is (nil? (order cancelled)))
    (is (= 2 (planks cancelled)))
    (is (= 20000 (:household/coins (purse cancelled :alice))))))

(deftest old-in-flight-work-keeps-its-already-priced-duration-across-breaks
  (let [working (town/advance (interruptible-bed 0 {}) 120000)
        action (dissoc (:citizen/action (citizen working :thomas))
                 :work-start-ms)
        old (d/db-with working [{:citizen/id :thomas, :citizen/action action}])
        paused (town/advance (town/make-thirsty old :thomas) 1)
        left (- (:complete-ms action) 120000)
        resumed (town/advance paused 1200000)]
    (is (= left (:remaining-ms (order paused))))
    (is (= 7200000 (+ left (pending-work paused))))
    (is (nil? (order (town/advance resumed left))))))

(deftest thirst-before-a-future-order-does-not-stall-the-clock
  (let [ready (interruptible-bed 0 {:citizen/hydration [300 100]})
        ordered (d/db-with ready
                           [{:household/id :alice,
                             :household/bed-order (assoc (order ready)
                                                    :ordered-ms 500)}])
        later (town/advance ordered 1000)]
    (is (= 1000 (town/time-ms later)))
    (is (= (order ordered) (order later)))
    (is (zero? (pending-work later)))))

(deftest a-break-inside-a-tick-preserves-work-before-the-deadline
  (let [ready (interruptible-bed 0 {:citizen/hydration [300 500]})
        pos (#'construction/work-position ready :bed (:position (order ready)))
        on-site (d/db-with ready [{:citizen/id :thomas, :citizen/position pos}])
        whole (town/advance on-site 500)
        split (-> on-site
                  (town/advance 499)
                  (town/advance 1))]
    (is (= 500 (pending-work whole) (pending-work split)))
    (is
      (= 7199500 (:remaining-ms (order whole)) (:remaining-ms (order split))))))

(deftest thirst-at-the-instant-of-starting-work-is-not-ignored
  (let [ready (interruptible-bed 0 {})
        worker (citizen ready :thomas)
        known (:citizen/discovered-places worker)
        action (assoc (construction/decision ready worker) :started-ms 0)]
    (doseq [places [known (into {} (remove #(= :well (:kind (val %))) known))]]
      (let [chosen (d/db-with ready
                              [{:citizen/id :thomas,
                                :citizen/action action,
                                :citizen/discovered-places places}])
            later (town/advance (town/make-thirsty chosen :thomas) 1000)]
        (is (= :seeking-water (:citizen/activity (citizen later :thomas))))
        (is (zero? (pending-work later)))))))

(deftest resuming-work-precedes-household-chores
  (let [db (interruptible-bed 0 {})
        paused (d/db-with db
                          [{:household/id :alice,
                            :household/bed-order (assoc (order db)
                                                   :remaining-ms 600000)}
                           {:household/id :thomas,
                            :household/jug? true,
                            :household/water-ml 0}])
        resumed (town/advance paused 1)]
    (is (= :build-bed
           (get-in (citizen resumed :thomas) [:citizen/action :kind])))))

(deftest a-break-ends-the-apprentices-observation
  (let [working (town/advance (interruptible-bed 0 {:citizen/hydration [305 7]})
                              120000)
        awake (d/db-with working
                         [[:db/retract [:citizen/id :hugh] :citizen/wake-ms]])
        observing (#'instruction/reserve
                   awake
                   (citizen awake :hugh)
                   :carpentry
                   120000
                   {:mode :observation, :teacher :thomas, :duration 3600000})
        stopped (town/advance observing 61000)
        pupil (citizen stopped :hugh)]
    (is (nil? (:study/session pupil)))
    (is (= (/ 60007 4) (knowledge/pending pupil :carpentry)))))
