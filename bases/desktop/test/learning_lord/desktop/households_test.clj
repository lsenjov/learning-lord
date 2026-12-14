(ns learning-lord.desktop.households-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [learning-lord.desktop.households :as households]
            [learning-lord.town.interface :as town])
  (:import (java.awt Container)
           (javax.swing AbstractButton JLabel JPanel)))

(defn- buttons
  [^Container component]
  (concat (when (instance? AbstractButton component) [component])
          (mapcat buttons (.getComponents component))))

(defn- labels
  [^Container component]
  (concat (when (instance? JLabel component) [(.getText ^JLabel component)])
          (mapcat labels (.getComponents component))))

(deftest live-register-navigates-to-households-and-residents
  (let [current-town (atom (town/initial-town))
        navigations (atom [])
        {:keys [panel refresh]}
          (households/record current-town {} #(swap! navigations conj %))]
    (is (instance? JPanel panel))
    (is (= 390 (.width (.getPreferredSize panel))))
    (refresh)
    (when-let [button (first (filter #(re-find #"Alice" (.getText %))
                               (buttons panel)))]
      (.doClick ^AbstractButton button))
    (is (= {:household :alice} (last @navigations)))
    (let [{household-panel :panel} (households/record current-town
                                                      {:household :alice}
                                                      #(swap! navigations conj
                                                         %))]
      (when-let [button (first (filter #(str/starts-with? (.getText %) "Alice")
                                 (buttons household-panel)))]
        (.doClick ^AbstractButton button))
      (is (= {:household :alice, :name :alice} (last @navigations))))))

(deftest navigation-survives-live-updates
  (let [db (town/initial-town)
        {:keys [panel refresh]} (households/record (atom db)
                                                   {:household :alice,
                                                    :name :hugh}
                                                   identity)
        back #(first (filter (fn [button] (= "Household" (.getText button)))
                       (buttons panel)))
        original (back)
        people (town/peasants db)]
    (is (some? original))
    (with-redefs [town/peasants (constantly (mapv #(assoc % :activity :farming)
                                              people))]
      (refresh))
    (is (identical? original (back)))
    (is (some #(and (instance? javax.swing.JLabel %)
                    (= "Activity: Farming" (.getText %)))
              (tree-seq #(instance? Container %) #(.getComponents %) panel)))))

(deftest household-economy-displays-period-values-and-units
  (let [db (town/initial-town)
        summary {:sales 12,
                 :commissions 3,
                 :revenue-tax -1,
                 :materials -4,
                 :production-income 8,
                 :food -2,
                 :clothing -3,
                 :construction -5,
                 :wealth-tax -1,
                 :cash-flow 7,
                 :production 2.5,
                 :travel 1.25,
                 :blocked 0.5,
                 :idle 0.25,
                 :available 4.5,
                 :utilisation 0.625,
                 :productive-rate 3.456,
                 :effective-rate 1.234}
        {:keys [panel]}
          (with-redefs [town/household-economy
                          (fn [_ _]
                            {:days 3, :yesterday summary, :rolling summary})]
            (households/record (atom db) {:household :alice} identity))
        text (set (labels panel))]
    (is (contains? text "Yesterday"))
    (is (contains? text "3 days"))
    (is (contains? text "Coins"))
    (is (contains? text "Hours"))
    (is (contains? text "Hourly return (coins)"))
    (is (contains? text "-1"))
    (is (contains? text "2.50"))
    (is (contains? text "62.5%"))
    (is (contains? text "3.46"))
    (is (contains? text "1.23"))))

(deftest household-economy-shows-unavailable-periods
  (let [db (town/initial-town)
        {:keys [panel]}
          (with-redefs [town/household-economy
                          (fn [_ _] {:days 0, :yesterday nil, :rolling nil})]
            (households/record (atom db) {:household :alice} identity))
        text (labels panel)]
    (is (some #{"0 days"} text))
    (is (some #{"Goods sold"} text))
    (is (>= (count (filter #{"-"} text)) 34))))
