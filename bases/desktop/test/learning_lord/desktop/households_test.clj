(ns learning-lord.desktop.households-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.desktop.cartography :as cart]
            [learning-lord.desktop.domain :as domain]
            [learning-lord.desktop.households :as households]
            [learning-lord.town.interface :as town])
  (:import (java.awt Container)
           (javax.swing AbstractButton JLabel JPanel JTabbedPane)))

(defn- buttons
  [^Container component]
  (concat (when (instance? AbstractButton component) [component])
          (mapcat buttons (.getComponents component))))

(defn- labels
  [^Container component]
  (concat (when (instance? JLabel component) [(.getText ^JLabel component)])
          (mapcat labels (.getComponents component))))

(deftest estate-ownership-and-treasury
  (let [initial (town/expanded-town 1)
        shell (:shell (first (town/estate-sites initial :building)))
        designated (-> initial
                       (d/db-with [{:town/id :town,
                                    :town/warehouse {:onions 500}}
                                   {:place/id :lord-home,
                                    :home/additions [(assoc shell
                                                       :id :annex
                                                       :building :annex)]}])
                       (town/designate-warehouse :annex))
        site (first (filter #(= :annex (:room %))
                      (town/estate-sites designated :chest)))
        db (town/add-object designated
                            :lord :warehouse-chest
                            :chest (:position site))
        state (atom {:db db})
        estate town/estate-id
        home (first (filter #(= estate (:owner %))
                      (:homes (cart/landscape db))))
        panel (:panel
                (households/record (atom db) {:household estate} identity))]
    (is (= :lord-home (:home home)))
    (is (some #{"10000 shared coins"} (labels panel)))
    (with-redefs-fn
      {#'domain/confirm
         (fn [_ _ form]
           (let [[recipient good] (filter #(instance? javax.swing.JComboBox %)
                                    (.getComponents form))
                 select! (fn [id]
                           (doseq [i (range (.getItemCount recipient))
                                   :when (= id (:id (.getItemAt recipient i)))]
                             (.setSelectedIndex recipient i)))
                 lord? #(some #{"Lord"}
                              (map (fn [i] (str (.getItemAt recipient i)))
                                (range (.getItemCount recipient))))]
             (is (some #{"10000"} (labels form)))
             (is (some #{"500"} (labels form)))
             (is (not (lord?)))
             (.setSelectedItem good "Onions")
             (is (lord?))
             (select! :lord)
             (.setSelectedItem good "Coins")
             (is (not (lord?)))
             (select! :thomas)
             (is (= (town/household-name db :thomas)
                    (str (.getSelectedItem recipient))))
             true))}
      #(domain/treasury! nil state))
    (let [after (:db @state)]
      (is (= 9999
             (:coins (town/treasury after))
             (estate (town/household-balances after))))
      (is (= (inc (:thomas (town/household-balances db)))
             (:thomas (town/household-balances after)))))))

(deftest live-register-navigates-to-households-and-residents
  (let [current-town (atom (town/initial-town))
        navigations (atom [])
        {:keys [panel refresh]}
          (households/record current-town {} #(swap! navigations conj %))]
    (is (instance? JPanel panel))
    (is (= 390 (.width (.getPreferredSize panel))))
    (refresh)
    (when-let [button (first (filter #(str/includes? (.getText %)
                                                     (town/citizen-name
                                                       @current-town
                                                       :alice))
                               (buttons panel)))]
      (.doClick ^AbstractButton button))
    (is (= {:household :alice} (last @navigations)))
    (let [{household-panel :panel} (households/record current-town
                                                      {:household :alice}
                                                      #(swap! navigations conj
                                                         %))]
      (when-let [button (first (filter #(str/starts-with? (.getText %)
                                                          (town/citizen-name
                                                            @current-town
                                                            :alice))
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

(deftest long-information-wraps-without-widening-the-citizen-tabs
  (let [current (atom (d/db-with (town/initial-town)
                                 [{:citizen/id :alice,
                                   :citizen/products #{:bread}}]))
        {:keys [panel refresh]}
          (households/record current {:household :alice, :name :alice} identity)
        tabs (first
               (filter #(instance? JTabbedPane %)
                 (tree-seq #(instance? Container %) #(.getComponents %) panel)))
        info (.getComponentAt tabs 0)
        width (.width (.getPreferredSize tabs))
        height (.height (.getPreferredSize info))]
    (swap! current d/db-with
      [{:citizen/id :alice,
        :citizen/products #{:bread :potatoes :porridge :roasted-vegetables
                            :meat-stew :fruit-pie :vegetable-soup :water-jug
                            :firewood :wheat}}])
    (refresh)
    (is (= width (.width (.getPreferredSize tabs))))
    (is (< height (.height (.getPreferredSize info))))))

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

(deftest information-omits-advance-agreements
  (let [order {:buyer :alice,
               :seller :edith,
               :good :cloth,
               :quantity 8,
               :fulfilled 5,
               :seen 5,
               :collected 5,
               :coins 800,
               :paid 500,
               :chest :edith-chest,
               :accepted-ms 0,
               :deadline-ms 86400000,
               :status :active}
        db (d/db-with (town/initial-town)
                      [{:advance/order order,
                        :advance/waiting :alice,
                        :advance/due 86400000}
                       {:advance/order (assoc order
                                         :status :expired
                                         :ended-ms 86400000
                                         :final? true)}])]
    (doseq [selection [{:household :alice, :name :alice} {:household :alice}
                       {:household :edith, :name :edith} {:household :edith}]
            :let [{:keys [panel]}
                    (households/record (atom db) selection identity)
                  text (set (labels panel))]]
      (is (not (contains? text "Advance agreements")))
      (is (not (contains? text
                          (str (town/citizen-name db :alice)
                               " ordered 8 cloth from "
                               (town/citizen-name db :edith)))))
      (is (contains? text "Order history")))))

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
