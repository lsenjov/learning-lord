(ns learning-lord.town.kitchen-test
  (:require [clojure.test :refer [deftest is testing]]
            [learning-lord.town.kitchen :as kitchen]))

(defn- free-price [_] 1)

(deftest recipe-definitions
  (is (= 12 (count kitchen/recipes)))
  (doseq [[method recipe] kitchen/recipes]
    (testing (name method)
      (is (= method (:good recipe)))
      (is (= (:hours recipe) (reduce + (map :hours (:stages recipe)))))
      (is (every? :technique (:stages recipe))))))

(deftest batch-resolution
  (let [batch (kitchen/resolve-batch (:vegetable-soup kitchen/recipes)
                                     {:roots 5000, :firewood 1}
                                     free-price)]
    (is (= {:roots 5000} (:ingredients batch)))
    (is (= 6250 (:quantity batch)))
    (is (= 7500 (:grams batch)))
    (is (= 2500 (:water-ml batch)))
    (is (= {:roots 5000, :firewood 1} (:inputs batch))))
  (is (nil? (kitchen/resolve-batch (:bread kitchen/recipes)
                                   {:flour 1400}
                                   free-price)))
  (let [charcoal (kitchen/charcoal (:bread kitchen/recipes))
        batch (kitchen/resolve-batch charcoal
                                     {:flour 1400, :charcoal 1}
                                     free-price)]
    (is (= {:flour 1400, :charcoal 1} (:inputs batch)))))

(deftest ingredient-selection
  (let [recipe (:vegetable-pie kitchen/recipes)
        stock {:flour 1200, :roots 1600, :potatoes 1600, :firewood 1}
        cheapest (kitchen/resolve-batch recipe
                                        stock
                                        #(case %
                                           :potatoes 1
                                           :roots 10
                                           1))
        alternatives (kitchen/batches recipe
                                      stock
                                      #(case %
                                         :potatoes 1
                                         :roots 10
                                         1))]
    (is (= {:potatoes 1600, :flour 1200} (:ingredients cheapest)))
    (is (= 2 (count alternatives)))
    (is (= #{:roots :potatoes}
           (set (map #(first (filter #{:roots :potatoes}
                               (keys (:ingredients %))))
                  alternatives))))))

(deftest salad-and-label
  (let [batch (kitchen/resolve-batch (:salad kitchen/recipes)
                                     {:roots 500, :onions 500}
                                     free-price)]
    (is (= 700 (:quantity batch)))
    (is (= 1/12 (:hours batch)))
    (is (= "Onion and root salad" (kitchen/label batch))))
  (let [partial (kitchen/resolve-batch (:salad kitchen/recipes)
                                       {:berries 250}
                                       free-price)]
    (is (= 125 (:quantity partial)))
    (is (= 250 (:grams partial)))
    (is (= 1/48 (:hours partial))))
  (is (= "Potato pie"
         (kitchen/label {:good :vegetable-pie,
                         :ingredients {:flour 1200, :potatoes 1600}}))))

(deftest labels-follow-preparation-and-filling-weight
  (is (= "Roasted fish"
         (kitchen/label {:good :roasted-meat, :ingredients {:fish 2000}})))
  (is (= "Meat and potato pie"
         (kitchen/label {:good :meat-pie,
                         :ingredients
                           {:flour 1200, :potatoes 600, :meat 1000}})))
  (is (= "Vegetable pie" (kitchen/label {:good :vegetable-pie})))
  (is (= "Root and onion soup"
         (kitchen/label {:good :vegetable-soup,
                         :ingredients {:roots 4000, :onions 1000}})))
  (is (= "Smoked fish"
         (kitchen/label {:good :smoked-meat, :ingredients {:fish 2400}}))))

(deftest cold-energy-and-groups
  (is (= 900 (kitchen/cold-kcal {:roots 500, :berries 800, :meat 900})))
  (is (= #{:vegetable :protein} (kitchen/groups {:roots 100, :meat 900})))
  (is (= #{:vegetable :protein} (kitchen/groups {:fish 89, :roots 11}))))
