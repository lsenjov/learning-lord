(ns learning-lord.town.repairs-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.benefits :as benefits]
            [learning-lord.town.equipment :as equipment]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.repairs :as repairs]))

(defn- customer [db] (d/entity db [:citizen/id :walter]))
(defn- maker [db] (d/entity db [:citizen/id :giles]))
(defn- purse [db] (household/purse db (customer db)))

(def worn-tool
  (delay (let [db (town/expanded-town 4)
               point (household/home-point db (maker db))
               db (d/db-with db
                             [{:citizen/id :walter,
                               :citizen/inventory {:hoe 1},
                               :citizen/position point,
                               :citizen/costs {:hoe 110},
                               :citizen/trade-memory
                                 {:people {:giles {:profession :blacksmith}}}}
                              {:citizen/id :giles,
                               :citizen/position point,
                               :citizen/inventory {:tool-head 1}}])]
           (-> (equipment/equip db (customer db) :hoe)
               (equipment/wear (customer db) :hoe 100)
               (benefits/observe 0)
               (town/set-policy :domain :revenue {:rate 10})))))

(deftest repair-hands-over-the-original-tool-and-accounts-for-the-full-fee
  (let [db @worn-tool
        action (repairs/decision db (customer db) 0)
        id (:item action)
        item #(get-in (purse %) [:household/items id])
        [service _] (repairs/step db (customer db) action 0 100 nil)
        pickup (:citizen/action (customer service))
        [done _]
          (repairs/step service (customer service) pickup 3600000 3601000 nil)
        fee (:price action)
        treasury-before (:coins (town/treasury db))
        treasury-after (:coins (town/treasury done))
        income #(:household/coins (household/purse % (maker %)))]
    (is (= :repair (:kind action)))
    (is (= :margaret (:owner (item service))))
    (is (= :giles (:holder (item service))))
    (is (nil? (equipment/active service (customer service) :hoe)))
    (is (empty? (:citizen/inventory (maker service))))
    (is (= :work (get-in (maker service) [:citizen/action :phase])))
    (is (= 3600000
           (second
             (repairs/step service (customer service) pickup 1 3700000 nil))))
    (is (= (assoc (item db) :remaining 100) (item done)))
    (is (> treasury-after treasury-before))
    (is (= fee
           (- (:household/coins (purse db)) (:household/coins (purse done)))
           (+ (- treasury-after treasury-before)
              (- (income done) (income db)))))))

(deftest estate-repair-retains-the-smiths-tax
  (let [quote (repairs/decision @worn-tool (customer @worn-tool) 0)
        db (d/db-with @worn-tool
                      [{:citizen/id :lord,
                        :citizen/position (:position quote),
                        :citizen/inventory {:hoe 1}}])
        lord (d/entity db [:citizen/id :lord])
        db (-> (equipment/equip db lord :hoe)
               (equipment/wear lord :hoe 90))
        item (equipment/active db lord :hoe)
        action (assoc quote :item (:id item))
        [paid _] (repairs/step db lord action 0 100 nil)
        fee (:price quote)]
    (is (= (- fee (quot fee 10))
           (- (:coins (town/treasury db)) (:coins (town/treasury paid)))))))

(deftest repair-checks-availability-on-arrival
  (let [db @worn-tool
        action (repairs/decision db (customer db) 0)
        busy (d/db-with db
                        [{:citizen/id :giles, :citizen/action {:kind :trade}}])
        [after _] (repairs/step busy (customer busy) action 0 100 nil)]
    (is (= (:household/items (purse db)) (:household/items (purse after))))
    (is (= (:household/coins (purse db)) (:household/coins (purse after))))
    (is (nil? (repairs/decision after (customer after) 1)))))

(deftest a-rejected-commission-can-go-to-another-known-smith
  (let [db (d/db-with @worn-tool
                      [{:citizen/id :walter,
                        :citizen/trade-memory
                          {:people {:giles {:profession :blacksmith},
                                    :grace {:profession :blacksmith}}}}
                       {:citizen/id :giles, :citizen/action {:kind :trade}}])
        action (repairs/decision db (customer db) 0)
        [after _] (repairs/step db (customer db) action 0 100 nil)]
    (is (= :giles (:repairer action)))
    (is (= :grace (:repairer (repairs/decision after (customer after) 1))))))
