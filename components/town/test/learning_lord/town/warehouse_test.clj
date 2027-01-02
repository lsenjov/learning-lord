(ns learning-lord.town.warehouse-test
  (:require [learning-lord.town.goods :as goods]
            [learning-lord.town.treasury :as treasury]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.tax :as tax]))

(defn- person [db id] (d/entity db [:citizen/id id]))

(defn- empty-estate-room
  [db]
  (let [site (first (town/estate-sites db :building))]
    (buildings/install db :lord-home :warehouse-room (:shell site))))

(defn- chest-in-room
  [db room-id chest-id]
  (let [site (first (filter #(= room-id (:room %))
                      (town/estate-sites db :chest)))]
    (household/add-object db :lord chest-id :chest (:position site))))

(deftest warehouse-designation-requires-a-clear-estate-room
  (let [db (empty-estate-room (town/expanded-town 0))
        room-id :warehouse-room
        chest-site (first (filter #(= room-id (:room %))
                            (town/estate-sites db :chest)))
        furnished (household/add-object db
                                        :lord :warehouse-chest
                                        :chest (:position chest-site))
        designated (town/designate-warehouse furnished room-id)
        other-room (town/designate-warehouse db room-id)]
    (is (= {:room room-id,
            :capacity-grams 100000,
            :used-grams 0,
            :reserved-grams 0,
            :pending {},
            :stock {}}
           (town/warehouse designated)))
    (is (= room-id (:room (town/warehouse other-room))))
    (is (thrown? clojure.lang.ExceptionInfo
                 (town/designate-warehouse db :missing-room)))
    (is (thrown? clojure.lang.ExceptionInfo
                 (town/designate-warehouse
                   (household/add-object
                     db
                     :lord :warehouse-table
                     :table (:position (first (filter #(= room-id (:room %))
                                                (town/estate-sites db
                                                                   :table)))))
                   room-id)))))

(deftest socage-stock-waits-for-designation-and-retries-at-capacity
  (let [db (tax/set-policy (town/expanded-town 0)
                           :domain
                           :socage
                           {:rate 100, :goods #{:logs}})
        alice (person db :alice)
        [taxed] (tax/collect-output db alice :logs 6)
        pending (town/warehouse taxed)
        room-town (empty-estate-room taxed)
        designated (town/designate-warehouse room-town :warehouse-room)
        first-chest (chest-in-room designated :warehouse-room :warehouse-chest)
        stored (town/warehouse first-chest)
        second-chest
          (chest-in-room first-chest :warehouse-room :warehouse-chest-2)
        filled (town/warehouse second-chest)]
    (is (= {:alice {:logs 6}} (:pending pending)))
    (is (= {:alice {:logs 1}} (:pending stored)))
    (is (= {:logs 5} (:stock stored)))
    (is (= 100000 (:capacity-grams stored)))
    (is (= 100000 (:used-grams stored)))
    (is (= {:logs 6} (:stock filled)))
    (is (empty? (:pending filled)))
    (is (= {:logs 6} (dissoc (town/treasury second-chest) :coins)))
    (is (= 120000 (:used-grams filled)))))

(deftest grants-withdraw-from-warehouse-and-failed-grants-are-atomic
  (let [db (town/expanded-town 0)
        room-town (empty-estate-room db)
        designated (town/designate-warehouse room-town :warehouse-room)
        chest (chest-in-room designated :warehouse-room :warehouse-chest)
        taxed (first (tax/collect-output (tax/set-policy chest
                                                         :domain
                                                         :socage
                                                         {:rate 100,
                                                          :goods #{:logs}})
                                         (person chest :alice)
                                         :logs
                                         2))
        before (town/warehouse taxed)
        granted (town/give taxed :lord :logs 2)
        after (town/warehouse granted)
        lord-before (reduce +
                      (map #(get (:chest/inventory %) :logs 0)
                        (household/stores taxed (person taxed :lord))))
        lord-after (reduce +
                     (map #(get (:chest/inventory %) :logs 0)
                       (household/stores granted (person granted :lord))))]
    (is (= {:logs 2} (:stock before)))
    (is (empty? (:stock after)))
    (is (= (+ lord-before 2) lord-after))
    (is (thrown? clojure.lang.ExceptionInfo (town/give taxed :lord :logs 3)))
    (is (= before (town/warehouse taxed)))
    (is (thrown? clojure.lang.ExceptionInfo (town/give taxed :lord :logs 0)))))

(deftest warehouse-reservations-reduce-space-for-tax-receipts
  (let [db (empty-estate-room (town/expanded-town 0))
        designated (town/designate-warehouse db :warehouse-room)
        stocked (chest-in-room designated :warehouse-room :warehouse-chest)
        reserved (d/db-with stocked
                            [{:place/id :warehouse-chest,
                              :chest/reserved-grams 20000}])
        taxed (-> reserved
                  (tax/set-policy :domain :socage {:rate 100, :goods #{:logs}})
                  (tax/collect-output (person reserved :alice) :logs 5)
                  first)
        info (town/warehouse taxed)]
    (is (= 20000 (:reserved-grams info)))
    (is (= 100000 (:capacity-grams info)))
    (is (= {:alice {:logs 1}} (:pending info)))
    (is (= {:logs 4} (:stock info)))))

(deftest change-of-use-rechecks-both-rooms-and-the-order
  (let [db (-> (town/expanded-town 0)
               empty-estate-room
               (chest-in-room :warehouse-room :first-store))
        shell (:shell (first (town/estate-sites db :building)))
        two (buildings/install db :lord-home :second-room shell)
        designated (town/designate-warehouse two :warehouse-room)
        moved (town/designate-warehouse designated :second-room)
        beside (chest-in-room moved :warehouse-room :domestic)]
    (is (zero? (:capacity-grams (town/warehouse beside))))
    (is (= :lord (:place/owner (d/entity moved [:place/id :first-store]))))
    (is (not-any? #(= :second-room (:room %)) (town/estate-sites moved :bed)))
    (doseq [tx [[{:place/id :first-store, :chest/inventory {:logs 1}}]
                [{:place/id :first-store, :chest/reserved-grams 1}]
                [{:advance/due 500, :advance/order {:chest :first-store}}]
                [{:household/id :lord, :household/order {:kind :chest}}]]]
      (is (thrown? clojure.lang.ExceptionInfo
                   (town/designate-warehouse (d/db-with designated tx)
                                             :second-room)))
      (is (thrown? clojure.lang.ExceptionInfo
                   (town/designate-warehouse (d/db-with moved tx)
                                             :warehouse-room))))))

(deftest a-grant-retries-the-original-levy-and-never-exposes-the-private-chest
  (let [db (-> (town/expanded-town 0)
               empty-estate-room
               (town/designate-warehouse :warehouse-room)
               (chest-in-room :warehouse-room :store)
               (tax/set-policy :domain :socage {:rate 100, :goods :all}))
        [taxed kept] (tax/collect-output db (person db :alice) :logs 6)
        [taxed _] (tax/collect-output taxed (person taxed :alice) :sheep 1)
        untaxed (tax/set-policy taxed :domain :socage nil)
        granted (town/give untaxed :lord :logs 2)
        store (d/entity granted [:place/id :store])
        access
          (household/collection-position granted (person granted :lord) store)]
    (is (zero? kept))
    (is (= {:logs 4} (:stock (town/warehouse granted))))
    (is (= {:alice {:sheep 1}} (:pending (town/warehouse granted))))
    (is (some? access))
    (doseq [visitor [:lord :alice]]
      (let [inside (d/db-with granted
                              [{:citizen/id visitor, :citizen/position access}])
            after (household/transfer
                    inside
                    (person inside visitor)
                    {:position access, :chest :store, :fetch :logs})]
        (is (= (town/warehouse granted) (town/warehouse after)))
        (is (= (:citizen/inventory (person inside visitor))
               (:citizen/inventory (person after visitor))))))))

(deftest towns-without-an-estate-have-no-pending-receipts
  (let [db (d/db-with (town/initial-town)
                      [{:town/id :town, :town/warehouse {:logs 1}}])]
    (is (= 1 (:logs (town/treasury db))))
    (is (nil? (town/warehouse db)))))

(deftest old-estate-balances-wait-for-physical-space
  (let [db (d/db-with (town/expanded-town 0)
                      [{:town/id :town, :town/warehouse {:logs 1}}])
        stored (-> db
                   empty-estate-room
                   (town/designate-warehouse :warehouse-room)
                   (chest-in-room :warehouse-room :new-store))]
    (is (nil? (:logs (town/treasury db))))
    (is (= {:previous-balance {:logs 1}} (:pending (town/warehouse db))))
    (is (= 1 (:logs (town/treasury stored))))
    (is (empty? (:pending (town/warehouse stored))))))

(deftest granting-part-of-a-warehouse-batch-preserves-composition
  (let [db (-> (town/expanded-town 0)
               empty-estate-room
               (town/designate-warehouse :warehouse-room)
               (chest-in-room :warehouse-room :warehouse-chest))
        lot {:good :salad,
             :kcal 600,
             :grams 750,
             :ingredients {:potatoes 750},
             :prepared-ms 17}
        taxed (treasury/receive db :alice :salad 600 [lot])
        granted (town/give taxed :lord :salad 400)
        delivered (first
                    (filter #(= 17 (:prepared-ms %))
                      (mapcat #(goods/meal-lots (:chest/inventory %) :salad)
                        (household/stores granted (person granted :lord)))))
        store (d/entity granted [:place/id :warehouse-chest])
        remaining (first (goods/meal-lots (:chest/inventory store) :salad))]
    (is (= (assoc lot
             :kcal 400
             :grams 500
             :ingredients {:potatoes 500})
           delivered))
    (is (= (assoc lot
             :kcal 200
             :grams 250
             :ingredients {:potatoes 250})
           remaining))))

(deftest mixed-receipts-fill-an-empty-warehouse-in-one-delivery
  (let [lot {:good :salad,
             :kcal 20,
             :grams 25,
             :ingredients {:potatoes 25},
             :prepared-ms 12}
        db (-> (town/expanded-town 0)
               (treasury/receive :alice :salad 10)
               (treasury/receive :alice :salad 20 [lot])
               empty-estate-room
               (town/designate-warehouse :warehouse-room)
               (chest-in-room :warehouse-room :warehouse-chest))
        stock (:chest/inventory (d/entity db [:place/id :warehouse-chest]))]
    (is (= 30 (:salad stock)))
    (is (empty? (:pending (town/warehouse db))))
    (is (some #{lot} (goods/meal-lots stock :salad)))))
