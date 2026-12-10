(ns learning-lord.town.room-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.room :as room]))

(defn- fixture
  [kind position]
  {:kind kind, :bounds (room/furniture-bounds kind position)})

(deftest a-bed-against-a-wall-needs-only-one-long-side
  (let [bed (fixture :bed [0.5 1.0])
        layout (room/with-furniture {:bounds [0.0 0.0 3.0 5.0],
                                     :door [1.5 5.0],
                                     :door-width 1.0,
                                     :fixtures [bed]})]
    (is (every? #(= 1.5 (first %)) (room/access-points layout bed)))
    (is (some (partial room/route layout (room/inner-door layout))
              (room/access-points layout bed)))))

(deftest walking-through-a-one-meter-door-and-passage
  (let [room (room/with-furniture {:bounds [0.0 0.0 3.0 5.0],
                                   :door [1.5 5.0],
                                   :door-width 1.0,
                                   :fixtures [(fixture :bed [0.5 2.0])
                                              (fixture :bed [2.5 2.0])]})
        from [1.5 6.0]
        to [1.5 1.0]]
    (is (seq (navigation/route room from to)))
    (is (= 1.0
           (navigation/approach-distance
             [1.5 8.0]
             (navigation/route room [1.5 8.0] [1.5 5.5])
             1.5)))
    (is (nil? (navigation/route (assoc room :door-width 0.5) from to)))
    (is (nil? (navigation/route room from [1.0 2.0])))))

(deftest walking-around-furniture-and-using-the-chest-front
  (let [chest (fixture :chest [3.0 2.0])
        layout (room/with-furniture {:bounds [0.0 0.0 6.0 6.0],
                                     :door [3.0 6.0],
                                     :door-width 1.0,
                                     :fixtures [chest
                                                (fixture :bed [3.0 4.0])]})
        from [3.0 5.5]
        to [3.0 2.5]
        path (room/route layout from to)]
    (is (= [to] (room/access-points layout chest)))
    (is (= to (peek path)))
    (is (> (navigation/route-length from path) (navigation/distance from to)))
    (is (every? (partial room/walkable? layout)
                (map #(navigation/walk from path %) (range 0.0 7.0 0.125))))))
