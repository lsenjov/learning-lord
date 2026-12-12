(ns learning-lord.desktop.inspection-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.town.interface :as town]))

(defn- sale
  [t n coins]
  {:trade/entry {:good :flax,
                 :time-ms t,
                 :outcome :accepted,
                 :quantity n,
                 :coins coins,
                 :seller :joan,
                 :buyer :alice}})

(deftest market-periods
  (let [day 86400000
        db (d/db-with (town/initial-town)
                      [{:town/id :town, :town/time-ms (* 100 day)}
                       (sale (* 93 day) 100 20) (sale (* 92 day) 500 100)
                       (sale (* 100 day) 200 10)
                       {:trade/entry {:time-ms (* 97 day),
                                      :outcome :out-of-stock,
                                      :good :flax}}])
        summary (town/refresh-market db nil)
        {:keys [days failed average units]}
          (#'inspection/history summary :flax 7)]
    (is (= 300 units))
    (is (= 1/10 average))
    (is (= 1 (:out-of-stock failed)))
    (is (= [1/5 nil nil nil nil nil nil 1/20] (mapv :average days)))
    (is (= [8 31 91]
           (mapv #(count (:days (#'inspection/history summary :flax %)))
             [7 30 90])))
    (is (= [200 100 500] (mapv :quantity (get-in summary [:recent :flax]))))
    (is (nil? (:average (#'inspection/history summary :planks 7))))))

(deftest live-market-preserves-selection
  (let [db (volatile! (town/initial-town))
        {:keys [panel refresh]} (inspection/market db)
        widgets
          (tree-seq #(instance? java.awt.Container %) #(.getComponents %) panel)
        table (first (filter #(and (instance? javax.swing.JTable %)
                                   (= 5 (.getColumnCount %)))
                       widgets))
        index (.indexOf town/market-goods :flax)]
    (.setRowSelectionInterval table index index)
    (vswap! db d/db-with [(sale 0 1000 8)])
    (refresh)
    (is (= index (.getSelectedRow table)))
    (is (= 1000 (.getValueAt table index 3)))
    (is (= "0.008" (.getValueAt table index 2)))))

(deftest narrow-spark-shows-missing-sales
  (let [image (java.awt.image.BufferedImage.
                115
                30
                java.awt.image.BufferedImage/TYPE_INT_ARGB)
        g (.createGraphics image)
        sale {:average 1}
        days (assoc (vec (repeat 91 {}))
               0 sale
               2 sale
               3 sale)]
    (try (#'inspection/spark g days 115 30)
         (is (not (zero? (.getRGB image 0 15))))
         (is (zero? (.getRGB image 1 15)))
         (is (not (zero? (.getRGB image 3 15))))
         (finally (.dispose g)))))
