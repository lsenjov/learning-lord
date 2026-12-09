(ns learning-lord.town.household-test
  (:require [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))
(defn- chest [db] (d/entity db [:place/id :alice-chest]))
(defn- outcome [db id] (:sleep-outcome (town/inspect-citizen db id)))
(defn- bed-needed?
  [db id]
  (get-in (town/inspect-citizen db id) [:household :needs-bed?]))
(def ^:private hour-ms 3600000)

(deftest one-home-and-one-purse
  (let [db (town/initial-town)
        room (town/room-layout db)
        alice (town/inspect-citizen db :alice)
        hugh (town/inspect-citizen db :hugh)]
    (is (= :alice-home
           (:home room)
           (:citizen/home (citizen db :alice))
           (:citizen/home (citizen db :hugh))))
    (is (= (:household alice) (:household hugh)))
    (is (= #{:alice :hugh} (set (get-in alice [:household :members]))))
    (is (= 20000 (get-in alice [:household :coins])))
    (is (= 60000 (reduce + (vals (town/household-balances db)))))
    (is (= #{:alice :hugh}
           (set (map :name
                  (filter #(= :alice (:household %)) (town/peasants db))))))
    (is (every? #(and (household/usable? (citizen db :hugh) %)
                      (not (household/usable? (citizen db :will) %))
                      (household/usable? (citizen db :will) (dissoc % :owner)))
                (:fixtures room)))))

(deftest walls-hide-indoor-fixtures
  (let [db (town/initial-town)
        seen (fn [position]
               (let [ready (d/db-with db
                                      [{:citizen/id :joan,
                                        :citizen/position position,
                                        :citizen/discovered-places {}}])]
                 (set (map :id
                        (town/discovered-places (town/advance ready 100)
                                                :joan)))))]
    (is (not (contains? (seen [215.0 73.0]) :alice-bed)))
    (is (contains? (seen [215.0 88.0]) :alice-bed))))

(deftest one-bed-causes-one-floor-sleep
  (let [bedtime (* 16 hour-ms)
        ready (d/db-with (town/initial-town)
                         [{:town/id :town, :town/time-ms bedtime}
                          {:citizen/id :alice, :citizen/hydration [900 bedtime]}
                          {:citizen/id :hugh,
                           :citizen/hydration [900 bedtime]}])
        asleep (town/advance ready 30000)
        outcomes (mapv #(outcome asleep %) [:alice :hugh])
        floor (first (filter #(= :floor (:surface (outcome asleep %)))
                       [:alice :hugh]))
        two-beds (d/db-with ready
                            [{:place/id :second-bed,
                              :place/kind :bed,
                              :place/position [220.0 106.0],
                              :place/owner :alice,
                              :fixture/home :alice-home}])
        both-in-bed (town/advance two-beds 30000)
        next-bedtime (+ bedtime (* 24 hour-ms))
        later (town/advance
                (d/db-with
                  asleep
                  [{:town/id :town, :town/time-ms next-bedtime}
                   {:citizen/id :alice, :citizen/hydration [900 next-bedtime]}
                   {:citizen/id :hugh, :citizen/hydration [900 next-bedtime]}
                   {:place/id :second-bed,
                    :place/kind :bed,
                    :place/position [220.0 106.0],
                    :place/owner :alice,
                    :fixture/home :alice-home}])
                30000)]
    (is (= #{:bed :floor} (set (map :surface outcomes))))
    (is (= {:night-ms bedtime, :surface :floor, :reason :no-free-bed}
           (outcome asleep floor)))
    (is (= outcomes
           (mapv #(outcome (town/advance asleep 1000) %) [:alice :hugh])))
    (is (= #{:alice-bed :second-bed}
           (set (map #(get (outcome both-in-bed %) :fixture) [:alice :hugh]))))
    (is (= :bed (:surface (outcome later floor))))
    (is (= 1 (:floor-sleep-nights (town/inspect-citizen later floor))))))

(defn- sleep-on-night
  [db night bed-winner]
  (let [time (* (+ 16 (* 24 (dec night))) hour-ms)
        ready (d/db-with db
                         (into [{:town/id :town, :town/time-ms time}]
                               (for [id [:alice :hugh]]
                                 {:citizen/id id,
                                  :citizen/position (if (= id bed-winner)
                                                      [215.0 89.0]
                                                      [224.0 102.0]),
                                  :citizen/hydration [900 time]})))]
    (town/advance ready 30000)))

(deftest completed-bed-clears-the-households-need
  (let [first-night (sleep-on-night (town/initial-town) 1 :alice)
        second-night (sleep-on-night first-night 2 :hugh)
        with-bed (town/add-bed second-night :alice :second-bed [220.0 106.0])
        third-night (sleep-on-night with-bed 3 :alice)
        back-to-one-bed
          (d/db-with third-night [[:db/retractEntity [:place/id :second-bed]]])
        fourth-night (sleep-on-night back-to-one-bed 4 :alice)
        fifth-night (sleep-on-night fourth-night 5 :alice)]
    (is (= :floor (:surface (outcome first-night :hugh))))
    (is (= :floor (:surface (outcome second-night :alice))))
    (is (false? (bed-needed? first-night :hugh)))
    (is (every? #(bed-needed? second-night %) [:alice :hugh]))
    (is (not-any? #(bed-needed? with-bed %) [:alice :hugh]))
    (is (= 1 (:floor-sleep-nights (town/inspect-citizen with-bed :alice))))
    (is (= :bed (:surface (outcome third-night :hugh))))
    (is (= :floor (:surface (outcome fourth-night :hugh))))
    (is (false? (bed-needed? fourth-night :hugh)))
    (is (every? #(bed-needed? fifth-night %) [:alice :hugh]))
    (is (bed-needed? (town/add-bed fifth-night :alice :alice-bed [215.0 89.0])
                     :alice))
    (is (thrown-with-msg?
          clojure.lang.ExceptionInfo
          #"already in use"
          (town/add-bed fifth-night :alice :alice-chest [220.0 106.0])))
    (is (= [1 2 4 5]
           (:household/bed-shortage-nights
             (d/entity fifth-night [:household/id :alice]))))))

(deftest shortage-evidence-uses-distinct-nights-in-a-three-night-window
  (let [db (town/initial-town)
        record (fn [db id night]
                 (household/record-bed-shortage db (citizen db id) night))
        same-night (-> db
                       (record :alice 1)
                       (record :hugh 1))
        outside-window (record same-night :hugh 4)
        recognized (record outside-window :alice 6)
        after-gap (d/db-with recognized
                             [{:town/id :town, :town/time-ms (* 240 hour-ms)}])]
    (is (false? (bed-needed? same-night :alice)))
    (is (false? (bed-needed? outside-window :alice)))
    (is (bed-needed? recognized :alice))
    (is (bed-needed? after-gap :hugh))))

(deftest the-first-citizen-to-reach-the-bed-gets-it
  (let [bedtime (* 16 hour-ms)
        ready (d/db-with (town/initial-town)
                         [{:town/id :town, :town/time-ms bedtime}
                          {:citizen/id :alice,
                           :citizen/hydration [900 bedtime],
                           :citizen/position [216.0 89.0]}
                          {:citizen/id :hugh,
                           :citizen/hydration [900 bedtime]}])]
    (doseq [[x arrival-ms] [[215.0 0] [215.3 215]]]
      (let [ready (d/db-with ready
                             [{:citizen/id :hugh, :citizen/position [x 89.0]}])
            coarse (town/advance ready 20000)
            fine (nth (iterate town/tick ready) 200)]
        (doseq [result [coarse fine]]
          (is (= :floor (:surface (outcome result :alice))))
          (is (= :alice-bed (:fixture (outcome result :hugh))))
          (is (= (+ bedtime arrival-ms (* 8 hour-ms))
                 (:citizen/wake-ms (citizen result :hugh)))))
        (is (= (:citizen/wake-ms (citizen coarse :alice))
               (:citizen/wake-ms (citizen fine :alice))))))))

(deftest food-and-costs-travel-through-the-chest
  (let [ready (d/db-with (town/initial-town)
                         [{:citizen/id :alice,
                           :citizen/hydration [900 0],
                           :citizen/inventory {:roots 3600},
                           :citizen/costs {:roots 1800}}
                          {:citizen/id :hugh,
                           :citizen/hydration [900 0],
                           :citizen/inventory {},
                           :citizen/costs {},
                           :citizen/wake-ms 30000}])
        walking (town/advance ready 1000)
        deposited (town/advance walking 19000)
        withdrew (town/advance deposited 30000)]
    (testing "Stock waits until the carrier reaches the chest"
      (is (= {} (:chest/inventory (chest walking))))
      (is (= {:roots 3600} (:citizen/inventory (citizen walking :alice))))
      (is (= {:roots 1200} (:chest/inventory (chest deposited))))
      (is (= {:roots 600} (:chest/costs (chest deposited))))
      (is (= {:roots 2400} (:citizen/inventory (citizen deposited :alice))))
      (is (= {:roots 1200} (:citizen/costs (citizen deposited :alice)))))
    (testing "The other member withdraws the same goods and cost basis"
      (is (= {:roots 1200} (:citizen/inventory (citizen withdrew :hugh))))
      (is (= {:roots 600} (:citizen/costs (citizen withdrew :hugh))))
      (is (= {}
             (:chest/inventory (chest withdrew))
             (:chest/costs (chest withdrew)))))))

(deftest fractional-food-surplus-does-not-create-an-empty-transfer
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/inventory {:onions 12001}}])]
    (is (nil? (household/stock-target db (citizen db :alice))))))

(deftest household-restocks-with-a-single-outstanding-food-purchase
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice, :citizen/inventory {:roots 300}}
                       {:citizen/id :hugh, :citizen/inventory {:roots 1000}}
                       {:place/id :alice-chest, :chest/inventory {:roots 400}}
                       {:citizen/id :alice,
                        :citizen/action {:kind :trade, :good :roots}}])
        db (household/update-restocking db (citizen db :hugh))
        busy-with-clothing (d/db-with db
                                      [{:citizen/id :alice,
                                        :citizen/action {:kind :trade,
                                                         :good :garment}}])]
    (is (= 7900 (household/food-needed db (citizen db :hugh))))
    (is (not (household/provisioner? db (citizen db :hugh))))
    (is (household/provisioner? busy-with-clothing
                                (citizen busy-with-clothing :hugh)))))

(deftest one-household-purchase-stocks-two-packs
  (let [ready (d/db-with (town/initial-town)
                         [{:citizen/id :alice,
                           :citizen/position [228.0 120.0],
                           :citizen/hydration [900 0],
                           :citizen/inventory {},
                           :citizen/costs {}}
                          {:citizen/id :hugh,
                           :citizen/position [230.0 122.0],
                           :citizen/hydration [900 0],
                           :citizen/inventory {},
                           :citizen/costs {}}
                          {:citizen/id :will,
                           :citizen/position [228.0 121.0],
                           :citizen/action {:kind :farm,
                                            :section :will-section-1,
                                            :complete-ms 120000},
                           :citizen/inventory {:onions 40000},
                           :citizen/costs {:onions 10}}])
        stocked (town/advance ready 110000)
        purchases (filter #(and (= :accepted (:outcome %))
                                (= :onions (:good %))
                                (#{:alice :hugh} (:buyer %)))
                    (town/ledger stocked))
        shared (:household (town/inspect-citizen stocked :hugh))
        coin-cost (:coins (first purchases))]
    (is (= 1 (count purchases)))
    (is (= 24000 (:quantity (first purchases))))
    (is (number? coin-cost))
    (when coin-cost
      (is (= (- 20000 coin-cost) (:coins shared)))
      (is (= coin-cost
             (+ (get-in shared [:costs :onions] 0)
                (get (:citizen/costs (citizen stocked :alice)) :onions 0)
                (get (:citizen/costs (citizen stocked :hugh)) :onions 0)))))
    (is (= {:onions 6000} (:inventory shared)))
    (is (= {:onions 6000} (:citizen/inventory (citizen stocked :alice))))
    (is (= {:onions 12000} (:citizen/inventory (citizen stocked :hugh))))))
