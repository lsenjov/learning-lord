(ns learning-lord.town.comfort-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.comfort :as comfort]))

(defn- fixture
  [expansion item]
  (d/db-with
    (d/empty-db {:town/id {:db/unique :db.unique/identity},
                 :household/id {:db/unique :db.unique/identity},
                 :citizen/id {:db/unique :db.unique/identity}})
    (cond-> [{:town/id :town}
             {:household/id :h,
              :household/items (if item
                                 {[:h 1] (merge {:id [:h 1],
                                                 :owner :h,
                                                 :holder :c,
                                                 :user :c,
                                                 :remaining 1000}
                                                item)}
                                 {})}
             {:citizen/id :c, :citizen/household :h, :citizen/position [0 0]}]
      expansion (conj {:db/id [:town/id :town], :town/expansion 3}))))

(deftest footwear-reduces-travel-time-and-wears-distance
  (let [town (fixture true {:good :shoes})
        citizen (d/entity town [:citizen/id :c])
        [after duration] (comfort/travel town citizen 100.0)]
    (is (< duration (/ 100000.0 1.4)))
    (is (= 900.0
           (get-in (d/entity after [:household/id :h])
                   [:household/items [:h 1] :remaining])))
    (is (pos? (get-in (d/entity after [:citizen/id :c])
                      [:citizen/benefits :shoes :expected-hours-saved])))))

(deftest boots-take-priority-only-when-usable-by-the-walker
  (let [db (fixture true {:good :shoes})
        shoes (get-in (d/entity db [:household/id :h])
                      [:household/items [:h 1]])
        boots (assoc shoes
                :id [:h 2]
                :good :boots)
        equipped (fn [pair]
                   (d/db-with db
                              [{:household/id :h,
                                :household/items {[:h 1] shoes, [:h 2] pair}}]))
        speed (fn [pair]
                (let [town (equipped pair)]
                  (comfort/speed-factor town (d/entity town [:citizen/id :c]))))
        town (equipped boots)
        [after _] (comfort/travel town (d/entity town [:citizen/id :c]) 100.0)
        items (:household/items (d/entity after [:household/id :h]))]
    (is (= 1.18 (speed boots)))
    (is (= 900.0 (:remaining (items [:h 2]))))
    (is (= shoes (items [:h 1])))
    (is (= 1.10 (speed (assoc boots :remaining 0))))
    (is (= 1.10 (speed (assoc boots :holder :other))))
    (is (= 1.10
           (speed (assoc boots
                    :holder :other
                    :user :other))))))

(deftest footwear-only-affects-expansion-towns
  (let [db (fixture false {:good :boots})]
    (is (= 1.0 (comfort/speed-factor db (d/entity db [:citizen/id :c]))))))

(deftest legacy-household-stock-does-not-create-footwear
  (let [db (d/db-with
             (fixture true nil)
             [[:db/retract [:household/id :h] :household/items]
              {:household/id :h, :household/bowls 2, :household/jug? true}])]
    (is (= 1.0 (comfort/speed-factor db (d/entity db [:citizen/id :c]))))))

(deftest floor-sleep-uses-blanket-and-expansion-gates-change
  (let [town (fixture true {:good :blanket, :remaining 120})
        citizen (d/entity town [:citizen/id :c])
        [town duration] (comfort/sleep town citizen true)
        legacy (fixture false {:good :blanket, :remaining 120})
        [_ legacy-duration]
          (comfort/sleep legacy (d/entity legacy [:citizen/id :c]) true)]
    (is (= 29700000 duration))
    (is (= 119
           (get-in (d/entity town [:household/id :h])
                   [:household/items [:h 1] :remaining])))
    (is (= (* 8 3600000) legacy-duration))))

(deftest standing-still-does-not-use-shoes
  (let [db (fixture true {:good :shoes})
        [result ms] (comfort/travel db (d/entity db [:citizen/id :c]) 0)]
    (is (identical? db result))
    (is (zero? ms))))
