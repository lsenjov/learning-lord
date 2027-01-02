(ns learning-lord.town.report-time-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.report :as report]
            [learning-lord.town.household :as household]
            [learning-lord.town.simulation :as simulation]))

(deftest household-time-categories
  (let [db (town/initial-town)
        hour 3600000
        actions [[:craft {:kind :craft, :complete-ms hour}]
                 [:craft {:kind :craft, :good :garment}]
                 [:shopping {:kind :trade, :good :flax}]
                 [:collect {:kind :collect, :good :garment}]
                 [:shopping {:kind :trade, :good :roots}]
                 [:household-stock {:kind :household-stock, :fetch :garment}]
                 [:household-stock {:kind :household-stock, :fetch :thread}]
                 [:idle {}]]
        worked (reduce-kv (fn [db n [activity action]]
                            (let [db (d/db-with db
                                                [{:citizen/id :alice,
                                                  :citizen/action action}])]
                              (#'simulation/track-time
                               db
                               (d/entity db [:citizen/id :alice])
                               (* n hour)
                               (* (inc n) hour)
                               activity)))
                          db
                          actions)
        closed (report/finish-day worked (* (count actions) hour))
        summary (:yesterday (town/household-economy closed :alice))]
    (is (= 1 (:production summary)))
    (is (= 3 (:travel summary)))
    (is (= 1 (:idle summary)))
    (is (= 0 (:blocked summary)))
    (is (= 5 (:available summary)))))

(deftest provisioning-after-a-harvest-is-personal
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :joan,
                        :citizen/deposit :potatoes,
                        :citizen/inventory {}}
                       {:place/id :joan-chest,
                        :chest/inventory {:potatoes 3000, :salad 600}}])
        action (household/stock-target db (d/entity db [:citizen/id :joan]))
        ready (d/db-with db [{:citizen/id :joan, :citizen/action action}])
        tracked (#'simulation/track-time
                 ready
                 (d/entity ready [:citizen/id :joan])
                 0
                 1000
                 :household-stock)
        closed (report/finish-day tracked 1000)]
    (is (= :household-stock (:kind action)))
    (is (zero? (get-in (town/household-economy closed :joan)
                       [:yesterday :available])))))

(deftest looking-for-irrigation-water-is-work
  (let [db (town/initial-town :farming)
        field {:position [80 120],
               :state {:at 0, :growth 0, :water 0, :weeded? false, :crop :flax}}
        ready (d/db-with db
                         [{:citizen/id :joan,
                           :citizen/discovered-places {},
                           :citizen/fields {:joan-section-1 field}}])
        travel (fn [ml]
                 (-> ready
                     (d/db-with [{:citizen/id :joan,
                                  :citizen/hydration [ml 0]}])
                     (town/advance 1000)
                     (report/finish-day 1000)
                     (town/household-economy :joan)
                     (get-in [:yesterday :travel])))]
    (is (= (/ 1000 3600000) (travel 900)))
    (is (zero? (travel 300)))))

(deftest reporting-a-busy-loom-does-not-enable-household-growth
  (let [base (town/initial-town :economy)
        db (d/db-with
             base
             [{:citizen/id :alice, :citizen/inventory {:thread 6, :roots 4800}}
              [:db/retract [:place/id :alice-loom] :place/owner]
              {:citizen/id :hugh,
               :citizen/position (:citizen/position
                                   (d/entity base [:citizen/id :alice])),
               :citizen/action {:kind :craft,
                                :good :cloth,
                                :workstation :alice-loom,
                                :complete-ms 3600000}}])
        tracked (#'simulation/track-time
                 db
                 (d/entity db [:citizen/id :alice])
                 0
                 1000
                 :idle)
        closed (report/finish-day tracked 1000)]
    (is (= (/ 1000 3600000)
           (get-in (town/household-economy closed :alice)
                   [:yesterday :blocked])))
    (is (nil? (:citizen/capacity (d/entity tracked [:citizen/id :alice]))))))
