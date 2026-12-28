(ns learning-lord.town.buildings-test
  (:require [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.simulation :as simulation]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))
(defn- customer [db] (d/entity db [:household/id :alice]))
(defn- commission
  [db time]
  (construction/commission db (citizen db :alice) time))

(defn- tiny-home
  []
  (let [town (town/initial-town)]
    (d/db-with town
               (concat (map (fn [{:keys [e]}] [:db/retractEntity e])
                         (d/datoms town :aevt :fixture/home))
                       [{:place/id :alice-home,
                         :home/room {:bounds [540.5 505.5 542.0 509.0],
                                     :door [541.0 509.0]}}
                        {:household/id :alice, :household/needs-bed? true}
                        {:citizen/id :alice, :citizen/position [541.0 507.0]}
                        {:citizen/id :hugh, :citizen/position [541.0 507.5]}
                        {:citizen/id :thomas,
                         :citizen/position [541.0 513.0],
                         :citizen/inventory {:planks 42, :roots 4800},
                         :citizen/costs {:planks 420}}]))))

(defn- build
  [db time]
  (let [action (construction/decision db (citizen db :thomas))]
    (loop [db db
           time time
           action action
           remaining 15]
      (assert (pos? remaining))
      (let [[next-db next-time] (construction/step db
                                                   (citizen db :thomas)
                                                   action
                                                   time
                                                   (+ time 40000000)
                                                   simulation/move-towards)]
        (if-let [next-action (:citizen/action (citizen next-db :thomas))]
          (recur next-db next-time next-action (dec remaining))
          [next-db next-time])))))

(deftest finishing-an-extension-changes-the-layout-during-movement
  (let [ordered (commission (tiny-home) 0)
        original (household/room-geometry ordered)]
    (household/with-movement-room-geometry
      ordered
      (fn []
        (let [[expanded _] (build ordered 0)]
          (is (= (inc (count (buildings/rooms original)))
                 (count (buildings/rooms (household/room-geometry expanded)))))
          (is (= original (household/room-geometry ordered))))))))

(deftest space-first-then-the-original-bed
  (doseq [[kind db] [[:extension (tiny-home)]
                     [:building
                      (d/db-with (tiny-home)
                                 [{:place/id :obstruction,
                                   :place/kind :rock,
                                   :place/position [541.0 504.0]}])]]]
    (testing (name kind)
      (let [ordered (commission db 0)
            order (:household/order (customer ordered))
            [expanded later] (build ordered 0)
            layout (town/room-layout expanded)
            bed-order (commission expanded later)
            bed (:household/bed-order (customer bed-order))
            [finished _] (build bed-order later)
            rooms (:rooms (town/room-layout finished))
            bed-room (second rooms)
            target (household/sleep-target finished
                                           (citizen finished :alice)
                                           later
                                           {:id :alice-home,
                                            :position [541.0 507.0]})]
        (is (= kind (:kind order)))
        (is (= 2 (count (:rooms layout))))
        (is (= (if (= kind :extension) 1 2)
               (count (set (map :building rooms)))))
        (is (:household/needs-bed? (customer expanded)))
        (is (= (:position bed) (:position (first (:fixtures bed-room)))))
        (is (= (:bed bed) (:fixture (:outcome target))))
        (is (seq (navigation/route (household/room-geometry finished)
                                   [541.0 507.0]
                                   (:position target))))
        (is (not (:household/needs-bed? (customer finished))))
        (is (= (- 20000 (:coins order) 860)
               (:household/coins (customer finished))))
        (is (= (+ 10000 (:coins order) 860)
               (:household/coins (d/entity finished [:household/id :thomas]))))
        (is (= (if (= kind :extension) 12 0)
               (get (:citizen/inventory (citizen finished :thomas))
                    :planks
                    0)))))))

(deftest no-space-or-money-keeps-the-original-need
  (doseq [db [(d/db-with (tiny-home)
                         [{:household/id :alice, :household/coins 199}])
              (d/db-with (tiny-home)
                         [{:town/id :town, :town/dimensions [10.0 10.0]}])]]
    (is (identical? db (commission db 0)))
    (is (:household/needs-bed? (customer db)))))

(deftest a-loom-in-an-extension-is-discovered-when-it-comes-into-view
  (let [db (d/db-with (tiny-home)
                      [[:db/retract [:household/id :alice]
                        :household/needs-bed?]
                       {:household/id :alice, :household/needs #{:loom}}])
        [expanded later] (build (commission db 0) 0)
        commissioned (commission expanded later)
        order (:household/order (customer commissioned))
        [finished _] (build commissioned later)
        fixture (d/entity finished [:place/id (:object order)])]
    (is (= :loom (:place/kind fixture)))
    (is (empty? (household/needs (customer finished))))
    (doseq [id [:alice :hugh]]
      (let [resident (citizen finished id)
            point (household/workstation-position finished resident fixture)
            [inside _] (simulation/move-towards finished resident point 0 60000)
            path [:citizen/discovered-places (:object order) :position]]
        (is (nil? (get-in resident path)))
        (is (= (:position order) (get-in (citizen inside id) path)))))))

(deftest a-chair-request-survives-both-prerequisite-orders
  (let [db (d/db-with (tiny-home)
                      [[:db/retract [:household/id :alice]
                        :household/needs-bed?]
                       {:household/id :alice, :household/needs #{:chair}}])
        [expanded t1] (build (commission db 0) 0)
        [furnished t2] (build (commission expanded t1) t1)
        [seated _] (build (commission furnished t2) t2)
        furniture #(mapv :kind
                     (mapcat :fixtures (:rooms (town/room-layout %))))]
    (is (= [:chair]
           (household/needs (customer expanded))
           (household/needs (customer furnished))))
    (is (empty? (furniture expanded)))
    (is (= [:table] (furniture furnished)))
    (is (= [:table :chair] (furniture seated)))
    (is (empty? (household/needs (customer seated))))
    (is (= (- 20000 2640 1290 430) (:household/coins (customer seated))))))
