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
                                   (= 7 (.getColumnCount %)))
                       widgets))
        index (.indexOf town/market-goods :flax)]
    (.setRowSelectionInterval table index index)
    (vswap! db d/db-with [(sale 0 1000 8)])
    (refresh)
    (is (= index (.getSelectedRow table)))
    (is (= 1000 (.getValueAt table index 3)))
    (is (= "0.008" (.getValueAt table index 2)))
    (vswap! db
            d/db-with
            [{:citizen/id :joan, :citizen/inventory {:flax 200}}
             {:advance/due 86400000,
              :advance/order {:good :flax,
                              :seller :joan,
                              :quantity 50,
                              :fulfilled 20,
                              :status :active}}])
    (refresh)
    (is (= index (.getSelectedRow table)))
    (is (= [1000 170 30] (mapv #(.getValueAt table index %) [3 4 5])))))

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

(deftest market-chart-reports-measured-zeros-and-unknown-history
  (let [days (volatile! [{:day 4, :units 0, :available 0, :unfulfilled 0}])
        chart (#'inspection/market-chart days)
        _ (.setSize chart 392 300)
        hover (fn []
                (.getToolTipText chart
                                 (java.awt.event.MouseEvent.
                                   chart
                                   java.awt.event.MouseEvent/MOUSE_MOVED
                                   0 0
                                   230 120
                                   0 false)))]
    (is (= "Day 4 (today) | Available: 0 | Sold: 0 | Unfulfilled: 0 | No sales"
           (hover)))
    (vreset! days [{:day 4, :units 2, :low 1, :high 1, :average 1}])
    (is (.startsWith (hover) "Day 4 (today) | Sold: 2 | Min: 1"))))

(deftest volume-bars-share-a-baseline-and-scale
  (let [image (java.awt.image.BufferedImage.
                502
                400
                java.awt.image.BufferedImage/TYPE_INT_ARGB)
        g (.createGraphics image)
        days [{:day 1, :units 10}
              {:day 2, :units 4, :unfulfilled 6, :available 20}]
        color (fn [x y] (.getRGB image x y))]
    (try (#'inspection/draw-market g days 502 400)
         (is (= (.getRGB @#'inspection/available-color) (color 350 266)))
         (is (= (color 150 340)
                (color 350 340)
                (.getRGB @#'inspection/sold-color)))
         (is (= (.getRGB @#'inspection/unfulfilled-color) (color 350 359)))
         (finally (.dispose g)))))

(deftest meal-history-shows-one-portion-per-six-hundred-calories
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :joan, :citizen/inventory {:salad 1800}}
                       (assoc-in (sale 0 1200 30) [:trade/entry :good] :salad)])
        {:keys [units average available days]}
          (#'inspection/history (town/refresh-market db nil) :salad 7)]
    (is (== 2 units))
    (is (== 15 average))
    (is (pos? available))
    (is (== (:available (peek days)) available))))
