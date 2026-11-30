(ns learning-lord.town.navigation-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.navigation :as navigation]))

(def ^:private room {:bounds [0 0 10 10], :door [5 10]})

(deftest direct-paths
  (is (navigation/direct? room [4 4] [6 6]))
  (is (navigation/direct? room [4 -1] [6 -1]))
  (is (navigation/direct? room [5 12] [5 5]))
  (is (not (navigation/direct? room [4 -1] [4 1])))
  (is (not (navigation/direct? room [-1 5] [11 5]))))

(deftest walking-through-the-door
  (let [from [5 -1]
        to [5 5]
        route (navigation/route room from to)
        distance (navigation/path-distance room from to)
        partway (navigation/walk from route 3)]
    (is (= [5 10] (peek (pop route))))
    (is (< (abs (- distance (+ (Math/sqrt 26) 20))) 1e-8))
    (is (every? (fn [[a b]] (navigation/direct? room a b))
                (partition 2 1 (cons from route))))
    (is (neg? (second partway)))
    (is (= to (navigation/walk from route distance)))
    (is (= from
           (navigation/walk to
                            (navigation/route room to from)
                            (navigation/path-distance room to from))))))

(deftest walking-around-the-outside
  (let [from [-1 5]
        to [11 5]
        route (navigation/route room from to)]
    (is (= 3 (count route)))
    (is (every? (fn [[a b]] (navigation/direct? room a b))
                (partition 2 1 (cons from route))))
    (is (< (abs (- (+ (* 2 (Math/sqrt 26)) 10)
                   (navigation/route-length from route)))
           1e-8))))
