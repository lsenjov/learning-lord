(ns learning-lord.desktop.households-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [learning-lord.desktop.households :as households]
            [learning-lord.town.interface :as town])
  (:import (java.awt Container)
           (javax.swing AbstractButton JPanel)))

(defn- buttons
  [^Container component]
  (concat (when (instance? AbstractButton component) [component])
          (mapcat buttons (.getComponents component))))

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
