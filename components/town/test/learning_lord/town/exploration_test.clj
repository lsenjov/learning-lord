(ns learning-lord.town.exploration-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]))

(defn- target
  [centers routes]
  (with-redefs [exploration/regions (constantly (mapv #(hash-map :center %)
                                                  centers))
                household/room-geometry (constantly nil)
                navigation/path-distance (fn [_ _ center] (routes center))]
    (exploration/target :town {} [0 0])))

(deftest target-ties-are-broken-by-center
  (let [calls (atom {})
        distance navigation/distance]
    (with-redefs [navigation/distance (fn [position center]
                                        (swap! calls update center (fnil inc 0))
                                        (distance position center))]
      (is (= {:position [0 10]} (target [[10 0] [0 10]] (constantly 10))))
      (is (= {[10 0] 1, [0 10] 1} @calls)))))

(deftest target-keeps-shortest-walkable-route
  (is (= {:position [2 0]}
         (target [[0 1] [1 0] [2 0] [50 0]] {[0 1] ##Inf, [1 0] 10, [2 0] 3}))))

(deftest target-returns-nil-when-all-centers-are-unreachable
  (is (nil? (target [[1 0] [2 0]] (constantly ##Inf)))))
