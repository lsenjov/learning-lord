(ns learning-lord.town.household-test
  (:require [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.room :as room]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.woodland :as woodland]
            [learning-lord.town.exploration :as exploration]))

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
    (is (= 80000 (reduce + (vals (town/household-balances db)))))
    (is (= #{:alice :hugh}
           (set (map :name
                  (filter #(= :alice (:household %)) (town/peasants db))))))
    (is (every? #(and (household/usable? (citizen db :hugh) %)
                      (not (household/usable? (citizen db :will) %))
                      (household/usable? (citizen db :will) (dissoc % :owner)))
                (:fixtures room)))))

(deftest neighbouring-homes-keep-their-own-rooms-and-meals
  (let [base (town/initial-town)
        db (d/db-with
             base
             [{:place/id :mia-home,
               :place/position [270.0 98.0],
               :place/owner :mia,
               :home/room {:bounds [256.0 77.0 284.0 118.0],
                           :door [270.0 118.0]}}
              {:household/id :mia,
               :household/home :mia-home,
               :household/coins 10000}
              {:citizen/id :mia,
               :citizen/position [270.0 102.0],
               :citizen/home :mia-home,
               :citizen/household :mia,
               :citizen/inventory {}}
              {:place/id :mia-bed,
               :place/kind :bed,
               :place/position [263.0 89.0],
               :place/owner :mia,
               :fixture/home :mia-home}
              {:place/id :mia-table,
               :place/kind :table,
               :place/position [271.0 95.0],
               :place/owner :mia,
               :fixture/home :mia-home}
              {:place/id :mia-chair,
               :place/kind :chair,
               :place/position [269.5 95.0],
               :place/owner :mia,
               :fixture/home :mia-home}
              {:place/id :mia-chest,
               :place/kind :chest,
               :place/position [277.0 89.0],
               :place/owner :mia,
               :fixture/home :mia-home,
               :chest/inventory {:salad 9000},
               :chest/costs {}}])
        layouts (town/room-layouts db)
        mia (citizen db :mia)
        bed (d/entity db [:place/id :mia-bed])
        target (household/sleep-target db
                                       mia
                                       0
                                       {:id :mia-home, :position [270.0 98.0]})
        alice-ready (d/db-with db
                               [{:citizen/id :alice, :citizen/inventory {}}
                                {:citizen/id :hugh, :citizen/inventory {}}])
        alice-breakfast (household/breakfast-target
                          alice-ready
                          (citizen alice-ready :alice)
                          [(citizen alice-ready :alice)
                           (citizen alice-ready :hugh)])
        mia-breakfast (household/breakfast-target db mia [mia])]
    (is (= (conj (set (map :home (town/room-layouts base))) :mia-home)
           (set (map :home layouts))))
    (is (= :alice-home (:home (town/room-layout db))))
    (is (= :mia-home (:home (town/room-layout db :mia-home))))
    (let [world (household/room-geometry db)
          from (:citizen/position (citizen db :alice))
          to (:citizen/position mia)
          route (navigation/route world from to)]
      (is (not (navigation/direct? world from to)))
      (is (some #{[270.0 117.5]} route))
      (is (= to (last route)))
      (is (not (buildings/clear-site? db
                                      world
                                      {:bounds [258.0 102.0 262.0 108.0]})))
      (is (not= [263.0 89.0]
                (household/workshop-position world
                                             {:id :mia-home,
                                              :position [263.0 89.0]})))
      (is (not (household/site-valid? db
                                      (d/entity db [:household/id :alice])
                                      :bed
                                      [275.0 105.0]))))
    (is (= :mia-bed (get-in target [:outcome :fixture])))
    (is (some? (household/workstation-position db mia bed)))
    (is (nil? alice-breakfast))
    (is (= :mia-chest (:chest mia-breakfast)))))

(deftest room-geometry-reuses-layouts-and-invalidates-on-layout-changes
  (let [db (town/initial-town)
        geometry (household/room-geometry db)
        clock-update (d/db-with db [{:town/id :town, :town/time-ms 1000}])
        unchanged (household/room-geometry clock-update)
        moved
          (d/db-with db [{:place/id :alice-bed, :place/position [536.0 505.0]}])
        moved-geometry (household/room-geometry moved)
        extended (d/db-with moved
                            [{:place/id :alice-home,
                              :home/additions [{:id :alice-extension,
                                                :building :alice-home,
                                                :parent :alice-home,
                                                :bounds [543.0 485.0 553.0
                                                         505.0],
                                                :door [548.0 505.0]}]}])
        extended-geometry (household/room-geometry extended)]
    (is (identical? geometry unchanged))
    (is (not (identical? geometry moved-geometry)))
    (is (= [536.0 505.0]
           (:position (first (filter #(= :alice-bed (:id %))
                               (mapcat :fixtures
                                 (buildings/rooms moved-geometry)))))))
    (is (= (inc (count (buildings/rooms geometry)))
           (count (buildings/rooms extended-geometry))))))

(deftest movement-room-geometry-reuses-until-invalidated
  (let [db (town/initial-town)
        geometry (household/room-geometry db)
        home-geometry (household/room-geometry db :alice-home)
        clock-update (d/db-with db [{:town/id :town, :town/time-ms 1000}])
        moved (d/db-with db
                         [{:place/id :alice-bed,
                           :place/position [536.0 505.0]}])]
    (household/with-movement-room-geometry
      db
      (fn []
        (with-redefs [d/datoms (fn [& _]
                                 (throw (ex-info "Unexpected layout scan" {})))]
          (is (identical? geometry (household/room-geometry clock-update))))
        (is (= home-geometry (household/room-geometry db :alice-home)))
        (household/invalidate-movement-room-geometry!)
        (is (not (identical? geometry (household/room-geometry moved))))
        (is (= geometry (household/room-geometry db)))))))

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
    (is (not (contains? (seen [537.0 500.0]) :alice-bed)))
    (is (contains? (seen [538.0 505.0]) :alice-bed))))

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
                              :place/position [540.0 505.0],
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
                    :place/position [540.0 505.0],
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
                                  :citizen/inventory {:salad 600},
                                  :citizen/position (if (= id bed-winner)
                                                      [538.0 505.0]
                                                      [539.0 506.5]),
                                  :citizen/hydration [900 time]})))]
    (town/advance ready 30000)))

(deftest floor-sleep-leaves-time-for-shared-breakfast
  (let [base (d/db-with (town/expanded-town 1)
                        [{:place/id :alice-chest,
                          :chest/inventory {:salad 2400}}])
        blanket {:id [:alice 1],
                 :good :blanket,
                 :holder :hugh,
                 :user :hugh,
                 :remaining 120}]
    (doseq [items [{} {[:alice 1] blanket}]]
      (let [db (d/db-with base [{:household/id :alice, :household/items items}])
            asleep (sleep-on-night db 1 :alice)
            dawn (d/db-with asleep
                            [{:town/id :town,
                              :town/time-ms (dec (* 24 hour-ms))}])
            morning (town/advance dawn 60000)]
        (is (= :bed (:surface (outcome asleep :alice))))
        (is (= :floor (:surface (outcome asleep :hugh))))
        (is (= items
               (:household/items (d/entity asleep [:household/id :alice]))))
        (is (nil? (get-in (citizen asleep :hugh) [:citizen/benefits :blanket])))
        (doseq [id [:alice :hugh]]
          (let [c (citizen asleep id)]
            (is (= (* 8 hour-ms)
                   (- (:citizen/wake-ms c)
                      (get-in c [:citizen/needs :at-ms])))))
          (is (= :eating-breakfast
                 (:citizen/activity (citizen morning id)))))))))

(deftest completed-bed-clears-the-households-need
  (let [first-night (sleep-on-night (town/initial-town) 1 :alice)
        second-night (sleep-on-night first-night 2 :hugh)
        with-bed (town/add-bed second-night :alice :second-bed [540.0 505.0])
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
    (is (bed-needed? (town/add-bed fifth-night :alice :alice-bed [537.0 505.0])
                     :alice))
    (is (thrown-with-msg?
          clojure.lang.ExceptionInfo
          #"already in use"
          (town/add-bed fifth-night :alice :alice-chest [540.0 505.0])))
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

(deftest bed-need-reports-a-site-only-when-furniture-stays-accessible
  (let [db (d/db-with (town/initial-town)
                      [{:household/id :alice, :household/needs-bed? true}])
        inspect #(-> (town/inspect-citizen % :alice)
                     :household)
        site (:bed-site (inspect db))
        small-room (d/db-with
                     db
                     [[:db/retractEntity [:place/id :alice-loom]]
                      [:db/retractEntity [:place/id :alice-table]]
                      [:db/retractEntity [:place/id :alice-chair]]
                      [:db/retractEntity [:place/id :hugh-chair]]
                      {:place/id :alice-home,
                       :home/room {:bounds [0.0 0.0 2.0 4.0], :door [1.0 4.0]}}
                      {:place/id :alice-bed, :place/position [0.5 1.0]}
                      {:place/id :alice-chest, :place/position [1.5 0.5]}])
        small-layout (household/room-geometry small-room :alice-home)]
    (is (some? site))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo
                          #"would block a citizen"
                          (town/add-bed db :alice :second-bed [539.0 506.5])))
    (is (room/bed-fits? (household/room-geometry db :alice-home) site))
    (is (false? (bed-needed? (town/add-bed db :alice :second-bed site) :alice)))
    (is (every? #(some (partial room/route
                                small-layout
                                (room/inner-door small-layout))
                       (room/access-points small-layout %))
                (:fixtures small-layout)))
    (is (nil? (:bed-site (inspect small-room))))
    (is (:needs-bed? (inspect small-room)))
    (is (thrown-with-msg?
          clojure.lang.ExceptionInfo
          #"needs a usable site"
          (town/add-bed small-room :alice :second-bed [0.5 3.0])))))

(deftest bed-installation-preserves-an-in-flight-breakfast-route
  (let [db (d/db-with (town/initial-town)
                      [{:household/id :alice,
                        :household/breakfast {:position [542.0 505.0],
                                              :serve-ms 1000}}
                       {:citizen/id :alice,
                        :citizen/action {:kind :breakfast,
                                         :from [538.0 505.0],
                                         :route [[542.0 505.0]],
                                         :position [542.0 505.0]}}])]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo
                          #"would block a citizen"
                          (town/add-bed db :alice :second-bed [540.0 505.0])))))

(deftest floor-sleep-remains-indoors-when-a-bed-covers-the-home-marker
  (let [db (town/add-bed (town/initial-town) :alice :second-bed [540.0 505.0])
        outside [541.0 629.0]
        db (d/db-with
             db
             [{:citizen/id :alice, :citizen/position outside}
              {:citizen/id :hugh,
               :citizen/wake-ms 1000,
               :citizen/sleep-outcome {:surface :bed, :fixture :alice-bed}}
              {:citizen/id :joan,
               :citizen/wake-ms 1000,
               :citizen/sleep-outcome {:surface :bed, :fixture :second-bed}}])
        alice (citizen db :alice)
        home (assoc (get (:citizen/discovered-places alice) :alice-home)
               :position [540.0 505.0])
        intended (household/sleep-target db alice 0 home)
        arrived (d/db-with db
                           [{:citizen/id :alice,
                             :citizen/position (:position intended)}])
        target (household/sleep-target arrived (citizen arrived :alice) 0 home)]
    (is (= :bed (get-in intended [:outcome :surface])))
    (is (= :floor (get-in target [:outcome :surface])))
    (is (room/walkable? (household/room-geometry db :alice-home)
                        (:position target)))))

(deftest old-positions-and-chest-actions-migrate-to-the-furnished-room
  (let [old (d/db-with (town/initial-town)
                       [[:db/retract [:town/id :town] :town/furniture-grid?]
                        {:citizen/id :alice,
                         :citizen/position [537.0 508.5],
                         :citizen/action {:kind :household-stock,
                                          :position [537.0 508.5]},
                         :citizen/wake-ms 1000}
                        {:citizen/id :joan,
                         :citizen/position [537.0 502.9],
                         :citizen/wake-ms 1000}])
        migrated (town/advance old 100)
        room (household/room-geometry migrated :alice-home)]
    (is (room/walkable? room (:citizen/position (citizen migrated :alice))))
    (is (nil? (:citizen/action (citizen migrated :alice))))
    (is (= [537.0 502.5] (:citizen/position (citizen migrated :joan))))))

(deftest the-first-citizen-to-reach-the-bed-gets-it
  (let [bedtime (* 16 hour-ms)
        ready (d/db-with (town/initial-town)
                         [{:town/id :town, :town/time-ms bedtime}
                          {:citizen/id :alice,
                           :citizen/inventory {:roots 600},
                           :citizen/hydration [900 bedtime],
                           :citizen/position [539.0 505.0]}
                          {:citizen/id :hugh,
                           :citizen/inventory {:roots 600},
                           :citizen/hydration [900 bedtime]}])]
    (doseq [[x arrival-ms] [[538.0 0] [538.3 215]]]
      (let [ready (d/db-with ready
                             [{:citizen/id :hugh, :citizen/position [x 505.0]}])
            coarse (town/advance ready 20000)
            fine (nth (iterate town/tick ready) 200)]
        (doseq [result [coarse fine]]
          (is (= :floor (:surface (outcome result :alice))))
          (is (= :alice-bed (:fixture (outcome result :hugh))))
          (is (= (+ bedtime arrival-ms (* 8 hour-ms))
                 (:citizen/wake-ms (citizen result :hugh)))))
        (is (= (:citizen/wake-ms (citizen coarse :alice))
               (:citizen/wake-ms (citizen fine :alice))))))))

(deftest home-stocking-leaves-one-meal-and-preserves-cost-basis
  (let [ready (d/db-with (town/initial-town)
                         [{:citizen/id :alice,
                           :citizen/hydration [900 0],
                           :citizen/inventory {:salad 3600},
                           :citizen/costs {:salad 1800}}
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
      (is (= {:salad 3600} (:citizen/inventory (citizen walking :alice))))
      (is (= {:salad 3000} (:chest/inventory (chest deposited))))
      (is (= {:salad 1500} (:chest/costs (chest deposited))))
      (is (= {:salad 600} (:citizen/inventory (citizen deposited :alice))))
      (is (= {:salad 300} (:citizen/costs (citizen deposited :alice)))))
    (testing "The other member withdraws the same goods and cost basis"
      (is (= {:salad 600} (:citizen/inventory (citizen withdrew :hugh))))
      (is (= {:salad 300} (:citizen/costs (citizen withdrew :hugh))))
      (is (= {:salad 2400} (:chest/inventory (chest withdrew))))
      (is (= {:salad 1200} (:chest/costs (chest withdrew)))))))

(deftest fractional-food-surplus-does-not-create-an-empty-transfer
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/inventory {:onions 1501}}])]
    (is (nil? (household/stock-target db (citizen db :alice))))))

(deftest food-plans-ignore-unreported-housemate-purchases-and-packs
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
    (is (= 8200 (household/food-needed db (citizen db :hugh))))
    (is (:citizen/restocking? (citizen db :hugh)))
    (is (= 8200
           (household/food-needed busy-with-clothing
                                  (citizen busy-with-clothing :hugh))))))

(deftest away-residents-return-for-food-only-when-still-hungry
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/position [260.0 180.0],
                        :citizen/hydration [900 0],
                        :citizen/energy-deadline-ms 0}
                       {:place/id :alice-chest, :chest/inventory {:roots 600}}])
        db (d/db-with db
                      [{:citizen/id :alice,
                        :citizen/home-memory
                          (household/home-memory db (citizen db :alice))}])
        advance (fn [inventory]
                  (let [ready (d/db-with db
                                         [{:citizen/id :alice,
                                           :citizen/inventory inventory}])]
                    (citizen (town/advance ready 1000) :alice)))
        fed (advance {:salad 600})
        hungry (advance {})]
    (is (empty? (:citizen/inventory fed)))
    (is (= (* 6 hour-ms) (:citizen/energy-deadline-ms fed)))
    (is (not= :household-stock (:kind (:citizen/action fed))))
    (is (= :alice-chest (:chest (:citizen/action hungry))))))

(deftest away-resident-shares-surplus-with-a-short-household-member
  (let [db (d/db-with
             (town/initial-town)
             [{:citizen/id :alice,
               :citizen/position [260.0 180.0],
               :citizen/inventory {:roots 1800},
               :citizen/costs {:roots 900}}
              {:citizen/id :hugh, :citizen/inventory {}, :citizen/costs {}}
              {:place/id :alice-chest, :chest/inventory {}, :chest/costs {}}])
        target (household/stock-target db (citizen db :alice))
        arrived (d/db-with db
                           [{:citizen/id :alice,
                             :citizen/position (:position target)}])
        transferred
          (household/transfer arrived (citizen arrived :alice) target)]
    (is (= :alice-chest (:chest target)))
    (is (= {:roots 600} (:citizen/inventory (citizen transferred :alice))))
    (is (= {:roots 300} (:citizen/costs (citizen transferred :alice))))
    (is (= {:roots 1200} (:chest/inventory (chest transferred))))
    (is (= {:roots 600} (:chest/costs (chest transferred))))))

(deftest a-forager-stops-after-the-current-hour-when-food-is-plentiful
  (let [town (town/initial-town)
        spot (first woodland/spots)
        ;; A nearby stranger can interrupt foraging with a trade inquiry.
        initial (d/db-with town
                           (for [{:keys [e v]} (d/datoms town :aevt :citizen/id)
                                 :when (not (#{:alice :hugh} v))]
                             [:db/retractEntity e]))
        db (d/db-with
             initial
             [{:citizen/id :alice,
               :citizen/position spot,
               :citizen/woodland {:last-spot spot, :visits 1},
               :citizen/hydration [900 0],
               :citizen/energy-deadline-ms (* 10 hour-ms),
               :citizen/foraging [:forest 0],
               :citizen/explored-regions (set (map :center
                                                (exploration/regions initial))),
               :citizen/inventory {:roots 600},
               :citizen/costs {},
               :citizen/discovered-places {:forest {:id :forest,
                                                    :kind :forest,
                                                    :position [576.0 1005.0]}}}
              {:citizen/id :hugh, :citizen/wake-ms (* 3 hour-ms)}
              {:place/id :alice-chest, :chest/inventory {:roots 12000}}])
        db (d/db-with db
                      [{:citizen/id :alice,
                        :citizen/home-memory
                          (household/home-memory db (citizen db :alice))}])
        result (town/advance db (* 2 hour-ms))
        alice (citizen result :alice)]
    (is (nil? (:citizen/foraging alice)))
    (is (= {:salad 600} (:citizen/inventory alice)))
    (is (not= :household-stock (:kind (:citizen/action alice))))))

(deftest one-household-purchase-keeps-household-target-and-one-carried-meal
  (let [ready (d/db-with (town/initial-town)
                         [{:citizen/id :alice,
                           :citizen/position [541.0 525.0],
                           :citizen/hydration [900 0],
                           :citizen/inventory {},
                           :citizen/costs {}}
                          {:citizen/id :hugh,
                           :citizen/position [543.0 527.0],
                           :citizen/hydration [900 0],
                           :citizen/inventory {},
                           :citizen/costs {}}
                          {:citizen/id :will,
                           :citizen/position [541.0 526.0],
                           :citizen/action {:kind :farm,
                                            :section :will-section-1,
                                            :complete-ms 120000},
                           :citizen/inventory {:onions 40000},
                           :citizen/costs {:onions 10}}])
        stocked (town/advance ready 100000)
        purchases (filter #(and (= :accepted (:outcome %))
                                (= :onions (:good %))
                                (#{:alice :hugh} (:buyer %)))
                    (town/ledger stocked))
        shared (:household (town/inspect-citizen stocked :hugh))
        alice (citizen stocked :alice)
        in-progress-cost (get-in alice [:citizen/cold-project :input-cost] 0)
        coin-cost (:coins (first purchases))]
    (is (= 1 (count purchases)))
    (is (= 24000 (:quantity (first purchases))))
    (is (number? coin-cost))
    (when coin-cost
      (is (= (- 20000 coin-cost) (:coins shared)))
      (is (= coin-cost
             (+ (get-in shared [:costs :onions] 0)
                (get (:citizen/costs (citizen stocked :alice)) :onions 0)
                (get (:citizen/costs (citizen stocked :hugh)) :onions 0)
                in-progress-cost))))
    (is (= {:onions 22500} (:inventory shared)))
    (is (= {:onions 500} (:citizen/inventory alice)))
    (is (= {} (:citizen/inventory (citizen stocked :hugh))))))

(deftest visitors-can-use-known-public-beds-and-storage
  (let [db (d/db-with (town/initial-town)
                      [[:db/retractEntity [:place/id :will-bed]]])
        known (into {} (map (juxt :id identity)) (town/places db))
        db (d/db-with db
                      [{:citizen/id :will,
                        :citizen/inventory {},
                        :citizen/costs {},
                        :citizen/position [537.0 509.0],
                        :citizen/discovered-places known}
                       {:place/id :alice-chest,
                        :chest/inventory {:salad 400},
                        :chest/costs {:salad 100}}])
        public (d/db-with db
                          [[:db/retract [:place/id :alice-chest] :place/owner]
                           [:db/retract [:place/id :alice-bed] :place/owner]])
        sleep #(household/sleep-target % (citizen % :will) 0 (known :will-home))
        use-store #(household/transfer %
                                       (citizen % :will)
                                       {:chest :alice-chest,
                                        :position [537.0 509.0]})
        result (use-store public)]
    (let [visitor (d/db-with public
                             [[:db/retract [:citizen/id :will]
                               :citizen/household]
                              {:citizen/id :will, :citizen/hydration [900 0]}])
          after (town/advance visitor 1)]
      (is (= {:salad 400} (:citizen/inventory (citizen after :will)))))
    (is (nil? (household/stock-target db (citizen db :will))))
    (is (= :floor (get-in (sleep db) [:outcome :surface])))
    (is (= :alice-bed (get-in (sleep public) [:outcome :fixture])))
    (is (= :alice-chest
           (:chest (household/stock-target public (citizen public :will)))))
    (is (= {} (:citizen/inventory (citizen (use-store db) :will))))
    (is (= {:salad 400} (:citizen/inventory (citizen result :will))))
    (is (= {:salad 100} (:citizen/costs (citizen result :will))))
    (is (empty? (:chest/inventory (chest result))))))

(deftest starting-homes-have-accessible-furniture
  (let [db (town/initial-town)
        layouts (town/room-layouts db)]
    (is (= (set (keys (town/household-balances db)))
           (set (map :owner layouts))))
    (is (= 7 (count layouts)))
    (doseq [{:keys [owner fixtures], :as home} layouts]
      (let [room (room/with-furniture home)
            reachable? #(room/route room (room/inner-door room) %)]
        (is (= (if (= :alice owner)
                 {:bed 1, :loom 1, :chest 1, :chair 2, :table 1}
                 {:bed 1, :chest 1, :chair 1, :table 1})
               (frequencies (map :kind fixtures))))
        (is (every? #(and (= owner (:owner %))
                          (some reachable? (room/access-points room %)))
                    fixtures))
        (is (every? #(reachable? (:citizen/position %))
                    (household/members db owner)))))
    (is (= :joan-chest
           (:chest (household/stock-target db (citizen db :joan)))))))

(deftest single-residents-store-saleable-food
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :joan, :citizen/inventory {:roots 9000}}])
        no-store (d/db-with db [[:db/retractEntity [:place/id :joan-chest]]])]
    (is (= :joan-chest (:chest (household/stock-target db (citizen db :joan)))))
    (is (household/missing-storage? no-store (citizen no-store :joan)))))

(deftest leaving-home-retains-observations-until-a-return
  (let [db (d/db-with (town/initial-town)
                      [{:household/id :alice,
                        :household/coins 300,
                        :household/jug? true,
                        :household/water-ml 1600}
                       {:place/id :alice-chest,
                        :chest/inventory {:cloth 3},
                        :chest/costs {:cloth 40}}])
        c (citizen db :alice)
        [away _] (sim/move-towards db c [550.0 530.0] 0 60000)
        changed
          (d/db-with
            away
            [{:household/id :alice, :household/coins 25, :household/water-ml 0}
             {:place/id :alice-chest, :chest/inventory {}, :chest/costs {}}])
        a (citizen changed :alice)
        h (citizen changed :hugh)
        order (household/fetch changed a :cloth 3)
        [back _] (sim/move-towards changed a (:position order) 60000 120000)
        returned (citizen back :alice)
        after (household/transfer back returned order)]
    (is (not (household/at-home? changed a)))
    (is (= 300 (household/known-balance changed a)))
    (is (= 1600 (:household/water-ml (household/known-purse changed a))))
    (is (= 40 (:cloth (household/stock-costs changed a))))
    (is (= 25 (household/known-balance changed h)))
    (is (= :alice-chest (:chest order)))
    (is (household/at-home? back returned))
    (is (= 25 (household/known-balance back returned)))
    (is (nil? (:cloth (household/stock back returned))))
    (is (nil? (:cloth (:citizen/inventory (citizen after :alice)))))))

(deftest changes-to-personal-knowledge-do-not-update-an-absent-housemate
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice, :citizen/position [550.0 560.0]}
                       {:citizen/id :hugh, :citizen/position [560.0 560.0]}
                       {:household/id :alice, :household/coins 300}
                       {:place/id :alice-chest, :chest/inventory {:cloth 4}}])
        a (citizen db :alice)
        paid (household/observe-payment db a)
        stocked (d/db-with paid
                           [{:citizen/id :alice,
                             :citizen/home-memory (household/home-memory paid
                                                                         a)}])]
    (is (= 300 (household/known-balance paid (citizen paid :alice))))
    (is (nil? (:cloth (household/stock paid (citizen paid :alice)))))
    (is (= 4 (:cloth (household/stock stocked (citizen stocked :alice)))))
    (is (= 20000 (household/known-balance stocked (citizen stocked :hugh))))
    (is (nil? (:cloth (household/stock stocked (citizen stocked :hugh)))))))

(deftest a-sale-away-from-home-only-changes-the-sellers-own-estimate
  (let [base (d/db-with (town/initial-town)
                        [{:place/id :alice-chest,
                          :chest/inventory {:cloth 4},
                          :chest/costs {:cloth 80}}])
        away (d/db-with base
                        (for [id [:alice :hugh]]
                          {:citizen/id id,
                           :citizen/position [576.0 550.0],
                           :citizen/home-memory
                             (household/home-memory base (citizen base id))}))
        sold (d/db-with away
                        [{:household/id :alice, :household/coins 19025}
                         {:place/id :alice-chest,
                          :chest/inventory {:cloth 1, :thread 2}}])
        alice (citizen sold :alice)
        db (-> sold
               (household/record-payment alice 25)
               (household/record-withdrawal alice :alice-chest :cloth 1 false))
        a (citizen db :alice)
        h (citizen db :hugh)]
    (is (= 20025 (household/known-balance db a)))
    (is (= 20000 (household/known-balance db h)))
    (is (= {:cloth 3} (household/known-storage-total db a :chest/inventory)))
    (is (= {:cloth 60} (household/known-storage-total db a :chest/costs)))
    (is (= {:cloth 4} (household/known-storage-total db h :chest/inventory)))))

(deftest duplicate-water-trips-cannot-overfill-the-workshop
  (let [db (town/initial-town)
        deliver (fn [db id]
                  (let [person (citizen db id)
                        action {:kind :work-water,
                                :stage :full,
                                :load 3000,
                                :position (:citizen/position person)}]
                    (first (#'sim/jug-step db person action 0 1))))
        after (-> db
                  (deliver :alice)
                  (deliver :hugh))]
    (is (= 3000
           (:household/production-water (d/entity after
                                                  [:household/id :alice]))))))

(deftest a-walker-learns-that-a-bed-is-taken-only-within-sight
  (let [db (d/db-with (town/initial-town)
                      [{:place/id :alice-home,
                        :home/additions [{:id :alice-extension,
                                          :building :alice-home,
                                          :parent :alice-home,
                                          :bounds [535.0 495.0 547.0 503.0],
                                          :door [541.0 503.0]}]}
                       {:citizen/id :hugh,
                        :citizen/wake-ms 5000,
                        :citizen/sleep-outcome {:surface :bed,
                                                :fixture :alice-bed}}])
        seen (fn [position time]
               (let [town (d/db-with db
                                     [{:citizen/id :alice,
                                       :citizen/position position}])]
                 (household/occupied-beds town (citizen town :alice) time)))]
    (is (household/at-home? db
                            (assoc (into {} (citizen db :alice))
                              :citizen/position [537.0 500.0])))
    (is (empty? (seen [537.0 500.0] 0)))
    (is (= #{:alice-bed} (seen [538.0 505.0] 0)))
    (is (empty? (seen [538.0 505.0] 5000)))))
