(ns learning-lord.town.inventory-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.household :as home]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.interface :as town]
            [learning-lord.town.simulation :as sim]))

(defn- alice [db] (d/entity db [:citizen/id :alice]))

(defn- at-home
  [pack]
  (d/db-with (town/initial-town)
             [{:citizen/id :alice,
               :citizen/position [541.0 507.0],
               :citizen/inventory pack,
               :citizen/hydration [900 0]}
              {:place/id :alice-chest, :chest/inventory {}}]))

(defn- finish
  [db action]
  (let [there (d/db-with db
                         [{:citizen/id :alice,
                           :citizen/action action,
                           :citizen/position (:position action)}])]
    (home/transfer there (alice there) action)))

(deftest stowing-spares-respects-the-next-batch
  (let [db (at-home {:roots 600, :firewood 11, :flour 1400})
        job [:crafting {:kind :craft, :good :bread}]]
    (with-redefs [sim/decision (constantly job)]
      (let [[_ action] (#'sim/work-choice db (alice db) 0)
            done (finish db action)]
        (is (= :firewood (:store action)))
        (is (= {:roots 600, :flour 1400, :firewood 1}
               (:citizen/inventory (alice done))))
        (is (= job (#'sim/work-choice done (alice done) 1)))))))

(deftest make-room-for-foraging-without-an-extra-meal
  (let [base (at-home {:firewood 11,
                       :charcoal 1,
                       :flour 350,
                       :meat 1500,
                       :roots 300,
                       :berries 300})
        db (d/db-with base
                      [{:citizen/id :alice,
                        :citizen/home-memory (home/home-memory base
                                                               (alice base)),
                        :citizen/position [576.0 1005.0]}])
        p (alice db)
        [_ action] (#'sim/forage-decision db p (:citizen/position p))]
    (is (= :alice-chest (:chest action)))
    (is (:store action))
    (is (nil? (home/unload-food db p)))
    (with-redefs [sim/decision (constantly [:idle nil])]
      (is (= [:idle nil] (#'sim/work-choice db p 0)))
      (let [done (nth (iterate
                        (fn [b]
                          (finish b (second (#'sim/work-choice b (alice b) 0))))
                        (finish db action))
                      3)]
        (is (= {:roots 300, :berries 300} (:citizen/inventory (alice done))))
        (is (= [:idle nil] (#'sim/work-choice done (alice done) 0)))))))

(deftest a-repeated-shortage-is-evidence-for-a-chest
  (let [db (d/db-with (at-home {:firewood 1, :roots 600})
                      [{:place/id :alice-chest,
                        :chest/inventory {:flax 100000}}])
        needs #(home/needs (d/entity % [:household/id :alice]))
        check (fn [b time]
                (let [fed (d/db-with b
                                     [{:citizen/id :alice,
                                       :citizen/hydration [900 time]}])]
                  (#'sim/record-object-shortage fed (alice fed) time)))]
    (with-redefs [sim/decision (constantly [:idle nil])]
      (is (= [:idle nil] (#'sim/work-choice db (alice db) 0)))
      (let [once (-> db
                     (check 0)
                     (check 10))]
        (is (not (some #{:chest} (needs once))))
        (is (some #{:chest} (needs (check once calendar/day-ms))))))
    (with-redefs [sim/decision (constantly [:crafting
                                            {:kind :craft, :good :bread}])]
      (is (not (some #{:chest}
                     (needs (-> db
                                (check 0)
                                (check calendar/day-ms)))))))))

(deftest a-chest-is-needed-only-for-transferable-surplus
  (let [db (d/db-with (at-home {:firewood 1, :planks 1, :roots 600})
                      [{:place/id :alice-chest,
                        :chest/inventory {:roots 97000}}])
        food (at-home {:bread 1, :potatoes 100})]
    (with-redefs [sim/decision (constantly [:crafting
                                            {:kind :craft, :good :bread}])]
      (is (not (home/missing-storage? db (alice db))))
      (is (= 1
             (get-in (d/entity (#'sim/record-object-shortage db (alice db) 0)
                               [:household/id :alice])
                     [:household/shortages :chest]))))
    (is (not (home/missing-storage? food (alice food) {:potatoes 3000})))))

(deftest edible-ingredients-stay-in-the-pack-before-cooking
  (let [db (at-home {:salad 600, :potatoes 3000, :onions 2000, :firewood 1})
        job {:kind :craft,
             :good :vegetable-soup,
             :activity :cooking,
             :keep-inputs {:potatoes 3000, :onions 2000, :firewood 1}}]
    (with-redefs [economy/decision (constantly job)]
      (is (= job (second (#'sim/work-choice db (alice db) 0)))))))

(deftest making-room-to-buy-fuel-preserves-the-clay
  (let [db (at-home {:clay 2000, :flax 22000, :roots 600})
        c (alice db)
        action (home/unload db c)]
    (is (= :clay (:store action)))
    (is (= :flax (:store (#'economy/input-action db c :bowl action))))
    (is (= :bowl
           (:recipe (#'economy/input-action
                     db
                     c
                     :bowl
                     {:kind :trade, :good :firewood}))))))

(deftest deliver-before-filling-the-last-space-in-a-chest
  (let [db (d/db-with (at-home {:firewood 1, :clay 2000, :roots 600})
                      [{:place/id :alice-chest,
                        :chest/inventory {:roots 98000}}])
        job [:stocking-home
             {:kind :fulfil, :good :firewood, :chest :alice-chest}]]
    (with-redefs [sim/decision (constantly job)]
      (is (= job (#'sim/work-choice db (alice db) 0))))))
