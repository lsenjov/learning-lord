(ns learning-lord.town.delivery-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.interface :as town]))

(defn- citizen [db name] (d/entity db [:citizen/id name]))
(defn- purse [db name] (d/entity db [:household/id name]))

(defn- assigned-well
  [db]
  (let [position [228.0 124.0]
        thomas (citizen db :thomas)]
    (d/db-with db
               [{:citizen/id :thomas,
                 :citizen/position position,
                 :citizen/inventory {:planks 2}}
                {:household/id :alice,
                 :household/needs #{:well},
                 :household/order {:kind :well,
                                   :object :well-a,
                                   :position position,
                                   :carpenter :thomas,
                                   :customer :alice,
                                   :coins 400,
                                   :asked-coins 400,
                                   :ordered-ms 0}}])))

(deftest delivered-planks-stay-at-the-site-when-an-order-is-cancelled
  (let [ready (assigned-well (town/initial-town))
        thomas (citizen ready :thomas)
        action {:kind :build-object,
                :activity :delivering-planks,
                :customer :alice,
                :ordered-ms 0}
        [delivered] (construction/step ready
                                       thomas
                                       action
                                       1
                                       1000
                                       (fn [db _ _ time _] [db time]))
        cancelled (d/db-with delivered
                             [{:household/id :alice, :household/needs #{}}])
        thomas (citizen cancelled :thomas)
        [after-cancel] (construction/step cancelled
                                          thomas
                                          action
                                          2
                                          1000
                                          (fn [db _ _ time _] [db time]))]
    (is (= 2
           (get-in (d/entity delivered [:town/id :town])
                   [:town/construction-stockpiles [228.0 124.0] :planks])))
    (is (empty? (:citizen/inventory (citizen delivered :thomas))))
    (is (nil? (:household/order (purse after-cancel :alice))))
    (is (= 2
           (get-in (d/entity after-cancel [:town/id :town])
                   [:town/construction-stockpiles [228.0 124.0] :planks])))))
