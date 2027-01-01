(ns learning-lord.desktop.production-chain-test
  (:require [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.desktop.chain-paint :as paint]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.production-chain :as chain]
            [learning-lord.town.interface :as town])
  (:import (java.awt Container Point)
           (java.awt.image BufferedImage)
           (javax.swing JScrollPane JTabbedPane JTable JToggleButton)))

(deftest consumed-goods-and-alternatives
  (let [axe (chain/graph :axe)]
    (is (= [:handle :tool-head] (:axe axe)))
    (is (= [:charcoal :iron] (:tool-head axe)))
    (is (= [:charcoal :ore] (:iron axe)))
    (is (= [:firewood] (:charcoal axe)))
    (is (= [[:or :firewood]] (:firewood axe)))
    (is (= [:logs [:method :gather-firewood :firewood]] (axe [:or :firewood])))
    (is (= [:logs] (:planks axe)))
    (is (not (contains? axe :crucible))))
  (let [bread (chain/graph :bread)]
    (is (= [:flour [:or :bread]] (:bread bread)))
    (is (= [:firewood :charcoal] (bread [:or :bread]))))
  (is (= [:sheep] (:hide (chain/graph :leather))))
  (is (= {:fish []} (chain/graph :fish)))
  (is (= {:berries []} (chain/graph :berries))))

(deftest joint-output-alternatives
  (let [joint {:method :joint, :inputs [:a :b :c]}]
    (with-redefs [town/production-inputs
                    {:root [{:method :root, :inputs [:x :y]}],
                     :x [joint {:method :x-alt, :inputs [:d]}],
                     :y [joint {:method :y-alt, :inputs [:a :e]}]}]
      (let [graph (chain/graph :root)]
        (is (= [:a :b :c] (graph [:method :joint :x])))
        (is (= [:b :c] (graph [:method :joint :y])))))))

(deftest all-market-graphs
  (doseq [good town/market-goods]
    (testing (name good)
      (let [graph (chain/graph good)
            {:keys [width height nodes edges], :as layout} (chain/layout good)
            image (BufferedImage. width height BufferedImage/TYPE_INT_RGB)
            g (.createGraphics image)]
        (is (= layout (chain/layout good)))
        (is (= (set (keys graph)) (set (keys nodes))))
        (is (= (count nodes) (count (set (vals nodes)))))
        (is (= (frequencies (for [[item inputs] graph
                                  input inputs]
                              [(nodes item) (nodes input)]))
               (frequencies (map (juxt first last) edges))))
        (is (every? #(apply < (map second %)) edges))
        (try (paint/draw g layout {:available {good 1000000}})
             (finally (.dispose g)))))))

(defn- widgets
  [root]
  (tree-seq #(instance? Container %) #(.getComponents %) root))

(deftest live-chain-selection-and-scroll
  (let [db (volatile! (town/initial-town))
        {:keys [panel refresh]} (inspection/market db)
        tabs (first (filter #(instance? JTabbedPane %) (widgets panel)))
        table (first (filter #(instance? JTable %) (widgets panel)))
        period (last (filter #(instance? JToggleButton %) (widgets panel)))
        scroll (first (filter #(instance? JScrollPane %)
                        (widgets (.getComponentAt tabs 1))))
        viewport (.getViewport scroll)
        canvas (.getView viewport)
        choose (fn [good]
                 (let [i (.indexOf town/market-goods good)]
                   (.setRowSelectionInterval table i i)))
        image (BufferedImage. 800 600 BufferedImage/TYPE_INT_RGB)
        draw (fn []
               (let [result (volatile! nil)
                     g (.createGraphics image)]
                 (try (with-redefs [paint/draw (fn [_ layout current]
                                                 (vreset! result
                                                          [layout current]))]
                        (.paint canvas g))
                      @result
                      (finally (.dispose g)))))]
    (is (= "Market history" (.getTitleAt tabs (.getSelectedIndex tabs))))
    (.setSelectedIndex tabs 1)
    (choose :boots)
    (.setSize scroll 380 300)
    (.doLayout scroll)
    (.doLayout viewport)
    (is (.isVisible (.getHorizontalScrollBar scroll)))
    (is (.isVisible (.getVerticalScrollBar scroll)))
    (.setViewPosition viewport (Point. 60 40))
    (let [[layout _] (draw)]
      (is (= :boots (:root layout)))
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
      (.doClick period)
      (let [[after current] (draw)]
        (is (identical? layout after))
        (is (= 170 (get-in current [:available :flax])))
        (is (= 30 (get-in current [:unfulfilled :flax])))
        (is (= (Point. 60 40) (.getViewPosition viewport)))))
    (choose :iron)
    (is (= 1 (.getSelectedIndex tabs)))
    (is (= :iron (:root (first (draw)))))
    (is (= 0 (.y (.getViewPosition viewport))))
    (.setSelectedIndex tabs 0)
    (is (some #(and (instance? javax.swing.JLabel %) (= "Iron" (.getText %)))
              (widgets (.getSelectedComponent tabs))))))
