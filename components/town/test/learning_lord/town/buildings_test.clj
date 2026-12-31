(ns learning-lord.town.buildings-test
  (:require [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.tax :as tax]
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

(defn- estate-coins [db] (:coins (town/treasury db)))

(defn- construct
  [db site]
  (let [quote (town/estate-quote db site)
        ordered (town/accept-estate-quote db quote)
        order (town/estate-status ordered)
        ;; Supply the accepted job in pack-sized loads and exercise actual
        ;; deliveries, walking, labour and handover without simulating a
        ;; week.
        [finished time]
          (loop [db ordered
                 time (town/time-ms ordered)
                 loads 0]
            (assert (< loads 25))
            (let [n (min 2 (construction/required-planks db order))
                  loaded (d/db-with db
                                    [{:citizen/id :thomas,
                                      :citizen/inventory {:planks n}}])
                  [after stop] (build loaded time)]
              (if (:carpenter (town/estate-status after))
                (recur after stop (inc loads))
                [after stop])))]
    (is (= :thomas (:carpenter quote)))
    (is (= (:position site) (:position order)))
    (is (= (- (estate-coins db) (:coins quote)) (estate-coins ordered)))
    (is (nil? (town/estate-status finished)))
    (is (> time (town/time-ms ordered)))
    (is (empty? (:town/construction-stockpiles (d/entity finished
                                                         [:town/id :town]))))
    (d/db-with finished [{:town/id :town, :town/time-ms time}])))

(deftest estate-builds-at-a-chosen-site-and-furnishes-the-new-room
  (let [db (tax/set-policy (town/expanded-town 4) :domain :revenue {:rate 20})
        sites (town/estate-sites db :building)
        built (construct db (last sites))
        extension (second (town/estate-sites built :extension))
        expanded (construct built extension)
        addition (peek (:rooms (town/room-layout expanded :lord-home)))
        site (some #(when (= (:id addition) (:room %)) %)
                   (town/estate-sites expanded :chest))
        furnished (construct expanded site)
        chest (first (:fixtures (peek (:rooms (town/room-layout furnished
                                                                :lord-home)))))
        point (household/collection-position furnished
                                             (citizen furnished :lord)
                                             (d/entity furnished
                                                       [:place/id (:id chest)]))
        carpenter #(d/entity % [:household/id :thomas])]
    (is (< 1 (count sites)))
    (is (= (:bounds (:shell extension)) (:bounds addition)))
    (is (= :chest (:kind chest)))
    (is (= (:position site) (:position chest)))
    (is (and point
             (seq (navigation/route (household/room-geometry furnished)
                                    (:citizen/position (citizen furnished
                                                                :lord))
                                    point))))
    (is (neg? (get-in (carpenter furnished)
                      [:household/receipts :revenue-tax])))
    (is (= (- (estate-coins db) (estate-coins furnished))
           (- (:household/coins (carpenter furnished))
              (:household/coins (carpenter db)))))))

(deftest estate-rechecks-the-quote-before-reserving-coins
  (let [db (town/expanded-town 4)
        site (first (town/estate-sites db :building))
        quote (town/estate-quote db site)
        accept #(town/accept-estate-quote % quote)
        obstruction {:place/id :rock,
                     :place/kind :rock,
                     :place/position (get-in site [:shell :door])}]
    (is (empty? (town/estate-sites (town/initial-town) :bed)))
    (is (thrown?
          clojure.lang.ExceptionInfo
          (town/estate-quote db (assoc-in site [:shell :bounds] [0 0 8 6]))))
    (is (thrown? clojure.lang.ExceptionInfo
                 (town/accept-estate-quote db (assoc quote :coins 1))))
    (doseq [change [obstruction
                    {:household/id :lord, :household/coins (dec (:coins quote))}
                    {:citizen/id :thomas, :citizen/carpentry-rate 100}
                    {:household/id :alice,
                     :household/bed-order {:carpenter :thomas}}]]
      (is (thrown? clojure.lang.ExceptionInfo
                   (accept (d/db-with db [change])))))
    (is (thrown? clojure.lang.ExceptionInfo (accept (accept db))))
    (is (= 10000 (estate-coins db)))))

(deftest cancelling-estate-work-keeps-deliveries-and-refunds-once
  (let [db (town/expanded-town 4)
        site (first (town/estate-sites db :bed))
        quote (town/estate-quote db site)
        ordered (town/accept-estate-quote db quote)
        loaded (d/db-with ordered
                          [{:citizen/id :thomas,
                            :citizen/inventory {:planks 2}}])
        [delivered _] (build loaded 0)
        cancelled (town/cancel-estate-order delivered)]
    (is (= {:planks 2} (:delivered (town/estate-status delivered))))
    (is (= 2
           (get-in (d/entity cancelled [:town/id :town])
                   [:town/construction-stockpiles (:position site) :planks])))
    (is (nil? (construction/assigned-order cancelled
                                           (citizen cancelled :thomas))))
    (is (nil? (town/estate-status cancelled)))
    (is (= (estate-coins db)
           (estate-coins cancelled)
           (estate-coins (town/cancel-estate-order cancelled))))))

(deftest a-blocked-estate-order-fails-without-moving-the-project
  (let [db (town/expanded-town 4)
        site (last (town/estate-sites db :building))
        ordered (town/accept-estate-quote db (town/estate-quote db site))
        blocked (d/db-with ordered
                           [{:place/id :rock,
                             :place/kind :rock,
                             :place/position (get-in site [:shell :door])}])
        [failed _] (build blocked 0)
        retry (first (town/estate-sites failed :building))
        next-order (town/accept-estate-quote failed
                                             (town/estate-quote failed retry))]
    (is (string? (:failure (town/estate-status failed))))
    (is (= (estate-coins db) (estate-coins failed)))
    (is (= (town/room-layout db :lord-home)
           (town/room-layout failed :lord-home)))
    (is (= (:position retry) (:position (town/estate-status next-order))))
    (is (nil? (:failure (town/estate-status next-order))))))

(deftest exhausted-search-releases-a-reservation-but-a-shortage-can-wait
  (let [db (town/expanded-town 0)
        site (first (town/estate-sites db :bed))
        quote (town/estate-quote db site)
        ordered (town/accept-estate-quote db quote)
        isolated {:citizen/id :thomas,
                  :citizen/position [20.0 20.0],
                  :citizen/discovered-places {},
                  :citizen/trade-memory {},
                  :citizen/explored-regions (set (map :center
                                                   (exploration/regions db)))}
        non-supplier (assoc isolated
                       :citizen/trade-memory {:asked-on {[:edith :planks] 1},
                                              :people {:edith {:goods #{:cloth},
                                                               :profession
                                                                 :weaver}}})
        [refunded _] (build (d/db-with ordered [non-supplier]) 0)
        supplier (assoc isolated
                   :citizen/trade-memory {:people {:agnes {:goods #{:planks}}}})
        id (:db/id (citizen ordered :thomas))
        remembered (d/db-with ordered
                              [supplier
                               {:memory/citizen id,
                                :memory/type :stock-answer,
                                :memory/good :planks,
                                :memory/originator :agnes,
                                :memory/occurred-ms 0,
                                :memory/learned-ms 0,
                                :memory/trade-at [id 0],
                                :memory/fact {:available 0,
                                              :restock-ms 80000}}])
        waiting (d/db-with ordered
                           [(assoc-in supplier
                              [:citizen/trade-memory :asked-on [:agnes :planks]]
                              1)])
        restock (fn [time]
                  (d/db-with ordered
                             [(assoc supplier
                                :citizen/availability
                                  {:planks {:agnes {:wait-until time}}})]))
        loaded (d/db-with ordered
                          [(assoc isolated :citizen/inventory {:planks 2})])
        [failed _] (build (d/db-with ordered [isolated]) 0)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (town/accept-estate-quote (d/db-with db [isolated]) quote)))
    (is (thrown? clojure.lang.ExceptionInfo
                 (town/estate-quote
                   (d/db-with db
                              [(assoc isolated :citizen/inventory {:planks 2})])
                   site)))
    (is (thrown? clojure.lang.ExceptionInfo
                 (town/estate-quote (d/db-with db [non-supplier]) site)))
    (is (:failure (town/estate-status refunded)))
    (is (= (estate-coins db) (estate-coins refunded)))
    (is (nil? (construction/decision waiting (citizen waiting :thomas))))
    (is (nil? (construction/decision remembered (citizen remembered :thomas))))
    (is (= :delivering-material
           (:activity (construction/decision loaded (citizen loaded :thomas)))))
    (is (nil? (construction/decision (restock 80000)
                                     (citizen (restock 80000) :thomas))))
    (is (:failure (town/estate-status (first (build (restock ##Inf) 0)))))
    (is (:failure (town/estate-status failed)))
    (is (= (estate-coins db) (estate-coins failed)))))
