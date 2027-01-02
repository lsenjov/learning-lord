(ns learning-lord.town.meal-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.food :as food]))

(defn- lot
  [good ingredients kcal prepared-ms]
  {:good good,
   :ingredients ingredients,
   :kcal kcal,
   :grams kcal,
   :prepared-ms prepared-ms})

(deftest prepared-and-cold-calories
  (is (= 600 (food/prepared-kcal {:salad 600})))
  (is (= 1000 (food/carried-kcal {:roots 1000})))
  (is (= 1600 (food/carried-kcal {:roots 1000, :salad 600}))))

(deftest only-prepared-food-is-eaten
  (let [[[remaining _] unfilled] (food/portion [{:roots 1000, :salad 500} {}]
                                               300)]
    (is (= 200 (:salad remaining)))
    (is (= 1000 (:roots remaining)))
    (is (= 0 unfilled))))

(deftest satisfaction-uses-groups-and-recipe-novelty
  (let [citizen {}
        varied (lot :stew {:roots 300, :fish 300} 600 0)
        same (lot :stew {:roots 300, :fish 300} 600 1)
        history {:citizen/meal-history [varied]}]
    (is (= 7.5 (food/satisfaction citizen varied)))
    (is (= 2.5 (food/satisfaction history same)))
    (is (= 7.5
           (food/satisfaction history
                              (lot :pie {:roots 300, :fish 300} 600 2))))))

(deftest meal-history-trims-oldest-kcal-exactly
  (let [history [(lot :stew {:roots 900} 900 1) (lot :pie {:berries 900} 900 2)]
        recorded (food/record-meal history (lot :soup {:roots 600} 600 3))]
    (is (= 1800 (reduce + (map :kcal recorded))))
    (is (= 300 (:kcal (first recorded))))
    (is (= 300 (:grams (first recorded))))))

(deftest best-meal-is-eaten-first
  (let [history [(lot :salad {} 600 1)]
        citizen {:citizen/meal-history history}
        source [{:salad 600, :porridge 600} {}]
        [[remaining _] unfilled eaten] (food/consume-meal source citizen 600)]
    (is (= 0 unfilled))
    (is (= :porridge (:good (first eaten))))
    (is (= 600 (:salad remaining)))
    (is (zero? (get remaining :porridge 0)))))

(deftest each-small-lot-updates-novelty-selection
  (let [a (lot :salad {:roots 100} 100 0)
        b (lot :salad {:roots 79, :onions 21} 100 1)
        c (lot :salad {:roots 61, :onions 39} 100 2)
        source [(with-meta {:salad 300} {:lots {:salad [a b c]}}) {}]
        citizen {:citizen/meal-history [a]}
        [_ unfilled eaten] (food/consume-meal source citizen 200)]
    (is (zero? unfilled))
    (is (= [1 0] (mapv :prepared-ms eaten)))))
