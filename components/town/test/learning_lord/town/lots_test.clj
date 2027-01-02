(ns learning-lord.town.lots-test
  (:require [clojure.test :refer [deftest is testing]]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.lots :as lots]))

(deftest physical-stock-moves-with-quantities
  (let [batch {:good :meal,
               :ingredients {:potatoes 300},
               :kcal 600,
               :grams 300,
               :prepared-ms 10}
        [stock costs] (goods/add-stock {} {} :meal 600 12 [batch])
        [left left-costs cost removed]
          (goods/remove-stock stock costs :meal 250)]
    (is (= 300 (goods/weight stock)))
    (is (= 350 (:meal left)))
    (is (= 5 cost))
    (is (= 250 (:kcal (first removed))))
    (is (= 350 (:kcal (first (lots/stock-lots left :meal)))))
    (is (= 7 (:meal left-costs)))))

(deftest explicit-lot-selection-is-preserved
  (let [first-batch {:good :meal,
                     :ingredients {:roots 100},
                     :kcal 100,
                     :grams 100,
                     :prepared-ms 1}
        second-batch {:good :meal,
                      :ingredients {:berries 200},
                      :kcal 200,
                      :grams 200,
                      :prepared-ms 2}
        [stock costs]
          (goods/add-stock {} {} :meal 300 0 [first-batch second-batch])
        [remaining _ _ removed]
          (goods/remove-stock stock costs :meal 100 [second-batch])]
    (is (= 100 (reduce + (map :kcal removed))))
    (is (= 200 (:meal remaining)))
    (is (= 200 (reduce + (map :kcal (lots/stock-lots remaining :meal)))))
    (is (= {:berries 100} (:ingredients (first removed))))
    (is (= [{:roots 100} {:berries 100}]
           (mapv :ingredients (lots/stock-lots remaining :meal))))))

(deftest split-conserves-each-physical-attribute
  (let [batches [{:good :meal,
                  :ingredients {:roots 40, :herbs 10},
                  :kcal 100,
                  :grams 50,
                  :prepared-ms 1}
                 {:good :meal,
                  :ingredients {:berries 60},
                  :kcal 120,
                  :grams 60,
                  :prepared-ms 2}]
        [picked remaining] (lots/split batches 70)]
    (is (= 70 (reduce + (map :kcal picked))))
    (is (= 150 (reduce + (map :kcal remaining))))
    (is (= 110 (reduce + (map :grams (concat picked remaining)))))
    (is (= {:roots 40, :herbs 10, :berries 60}
           (apply merge-with + (map :ingredients (concat picked remaining)))))))

(deftest split-keeps-pending-receipt-fifo-order
  (let [received-first {:good :meal,
                        :ingredients {:roots 20},
                        :kcal 20,
                        :grams 20,
                        :prepared-ms 20}
        received-second {:good :meal,
                         :ingredients {:berries 10},
                         :kcal 10,
                         :grams 10,
                         :prepared-ms 10}
        [picked remaining] (lots/split [received-first received-second] 20)]
    (is (= [{:roots 20}] (mapv :ingredients picked)))
    (is (= [{:berries 10}] (mapv :ingredients remaining)))))

(deftest preferred-lots-cannot-overdraw
  (let [batch {:good :meal,
               :ingredients {:roots 100},
               :kcal 100,
               :grams 100,
               :prepared-ms 1}
        [stock costs] (goods/add-stock {} {} :meal 100 0 [batch])
        [remaining _ _ removed] (goods/remove-stock stock
                                                    costs
                                                    :meal
                                                    100
                                                    [(assoc batch
                                                       :kcal 150
                                                       :grams 150
                                                       :ingredients {:roots
                                                                       150})])]
    (is (= 100 (reduce + (map :kcal removed))))
    (is (zero? (:meal remaining 0)))
    (is (empty? (lots/stock-lots remaining :meal)))))

(deftest missing-lots-use-nominal-weight
  (is (= 9000 (goods/weight {:planks 1})))
  (is (= 9000
         (goods/weight (with-meta {:planks 1}
                         {:lots {:planks
                                   [{:good :planks, :kcal 1, :grams 9000}]}}))))
  (is (= 18000
         (goods/weight
           (with-meta {:planks 2}
             {:lots {:planks [{:good :planks, :kcal 1, :grams 9000}]}})))))
