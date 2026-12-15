(ns learning-lord.town.question-needs-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.interface :as town]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(deftest unmet-food-need-with-no-suppliers-keeps-foraging-fallback
  (let [db (town/initial-town :economy)
        others (for [{:keys [e]} (d/datoms db :aevt :citizen/id)
                     :when (not= :alice (:citizen/id (d/entity db e)))]
                 e)
        db (d/db-with db
                      (concat (map (fn [id] [:db/retractEntity id]) others)
                              [{:citizen/id :alice,
                                :citizen/inventory {},
                                :citizen/discovered-places {},
                                :citizen/position [0 0]}]))
        buyer (citizen db :alice)
        action (economy/decision db buyer 0 true)]
    (is (= :explore-commerce (:activity action)))
    (is (= :forage (:fallback action)))
    (is (= :supplier (get-in action [:questions 0 :type])))
    (is (= :potatoes (get-in action [:questions 0 :good])))
    (is (= :food (get-in action [:questions 0 :cause :purpose])))
    (is (pos? (get-in action [:questions 0 :cause :wanted])))))

(deftest fully-explored-citizens-can-still-ask-for-missing-materials
  (let [base (town/initial-town :economy)
        db (d/db-with base
                      (concat
                        (for [{:keys [e v]} (d/datoms base :aevt :citizen/id)
                              :when (not= v :alice)]
                          [:db/retractEntity e])
                        [{:citizen/id :alice,
                          :citizen/position [228.0 102.0],
                          :citizen/discovered-places {},
                          :citizen/explored-regions
                            (set (for [x [48.0 144.0 240.0 336.0 432.0 492.0]
                                       y [48.0 144.0 240.0]]
                                   [x y])),
                          :citizen/inventory {:roots 5000}}]))
        full (d/db-with db
                        [{:citizen/id :alice,
                          :citizen/inventory {:roots 25000}}])
        working (town/advance (d/db-with db
                                         [{:citizen/id :alice,
                                           :citizen/clothing-until-ms 0,
                                           :citizen/hydration [900 0],
                                           :citizen/discovered-places
                                             (:citizen/discovered-places
                                               (citizen base :alice)),
                                           :citizen/inventory {:roots 5000,
                                                               :flax 1000}}])
                              1000)
        advanced (town/advance db 1000)]
    (is (= ["Who sells garments?"]
           (mapv :text (town/questions working :alice))))
    (is (= :craft (:kind (:citizen/action (citizen working :alice)))))
    (is (empty? (town/questions (town/advance full 1000) :alice)))
    (is (empty? (town/questions db :alice)))
    (is (= ["Who sells flax?"] (mapv :text (town/questions advanced :alice))))
    (is (= 1 (count (town/questions (town/advance advanced 60000) :alice))))))
