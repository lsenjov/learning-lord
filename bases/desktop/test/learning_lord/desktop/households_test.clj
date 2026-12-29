(ns learning-lord.desktop.households-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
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

(deftest advance-agreements-show-live-order-and-payment-details
  (let [order {:buyer :alice,
               :seller :edith,
               :good :cloth,
               :quantity 8,
               :fulfilled 5,
               :collected 2,
               :coins 800,
               :paid 500,
               :accepted-ms 0,
               :deadline-ms 86400000,
               :status :active}
        db (d/db-with (town/initial-town) [{:advance/order order}])
        id (:e (first (d/datoms db :aevt :advance/order)))
        updated (d/db-with db
                           [{:db/id id,
                             :advance/order (assoc order
                                              :status :expired
                                              :collected 5)}])]
    (doseq [selection [{:household :alice, :name :alice} {:household :alice}
                       {:household :edith}]
            :let [current (atom db)
                  {:keys [panel refresh]}
                    (households/record current selection identity)
                  text (set (labels panel))]]
      (is (contains? text "Advance agreements"))
      (is (contains? text "Alice ordered 8 cloth from Edith"))
      (is (contains? text "5 fulfilled, 2 collected"))
      (is (contains? text "500 coins paid, 300 reserved"))
      (is (contains? text "Active · due Day 2 06:00:00"))
      (reset! current updated)
      (refresh)
      (let [text (set (labels panel))]
        (is (contains? text "Expired · due Day 2 06:00:00"))
        (is (contains? text "5 fulfilled, 5 collected"))
        (is (contains? text "500 coins paid, 0 reserved"))))
    (let [view (households/record (atom db)
                                  {:household :alice, :name :hugh}
                                  identity)]
      (is (not (some #{"Advance agreements"} (labels (:panel view))))))))

(deftest citizen-information-refreshes-live-motivation
  (let [db (town/initial-town)
        current (atom (d/db-with db
                                 [{:citizen/id :alice,
                                   :citizen/traits {:openness 0.75,
                                                    :extraversion 0.5,
                                                    :agreeableness 0.25,
                                                    :conscientiousness 0.1,
                                                    :neuroticism 0.9},
                                   :citizen/needs
                                     (assoc (:motivation
                                              (town/inspect-citizen db :alice))
                                       :social-ms 150000
                                       :boredom 25
                                       :activity [:place :market-square]
                                       :exposure-ms {[:place :market-square]
                                                       14400000})}]))
        {:keys [panel refresh]}
          (households/record current {:household :alice, :name :alice} identity)
        initial (set (labels panel))]
    (doseq [expected ["Social need: 2m 30s" "Boredom: 25.0%"
                      "Stimulation: 50.0%" "Personality" "Openness: 75.0%"
                      "Conscientiousness: 10.0%" "Extraversion: 50.0%"
                      "Agreeableness: 25.0%" "Neuroticism: 90.0%"]]
      (is (contains? initial expected)))
    (swap! current d/db-with [{:town/id :town, :town/time-ms 120000}])
    (refresh)
    (let [updated (set (labels panel))]
      (is (contains? updated "Social need: 2m 32s"))
      (is (contains? updated "Boredom: 24.0%"))
      (is (contains? updated "Stimulation: 49.8%"))
      (is (contains? updated "Openness: 75.0%")))))
