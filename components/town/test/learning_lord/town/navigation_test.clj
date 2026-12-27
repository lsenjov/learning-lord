(ns learning-lord.town.navigation-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.room :as rooms]))

(def ^:private room {:bounds [0 0 10 10], :door [5 10]})

(deftest direct-paths
  (is (navigation/direct? room [4 4] [6 6]))
  (is (navigation/direct? room [4 -1] [6 -1]))
  (is (navigation/direct? room [5 12] [5 5]))
  (is (not (navigation/direct? room [4 -1] [4 1])))
  (is (not (navigation/direct? room [-1 5] [11 5]))))

(deftest sight-keeps-the-circular-boundary-and-indoor-walls
  (doseq [point [[-84 0] [0 84] [84.00001 0] [0 -84.00001] [60 60] [50 60]]]
    (is (= (<= (navigation/distance [0 0] point) 84.0)
           (navigation/visible? [0 0] point))))
  (is (not (navigation/visible? room [4 -1] [4 1] true)))
  (is (navigation/visible? room [4 -1] [4 1] false)))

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

(def ^:private connected-buildings
  {:rooms [{:id :hall,
            :building :home,
            :bounds [0 0 10 10],
            :doors [{:at [10 5], :to :kitchen} {:at [5 10], :to :outside}]}
           {:id :kitchen,
            :building :home,
            :bounds [10 0 20 10],
            :doors [{:at [10 5], :to :hall}]}
           {:id :shed,
            :building :shed,
            :bounds [25 0 35 10],
            :doors [{:at [30 10], :to :outside}]}]})

(deftest co-located-visitors-need-no-wall-check
  (with-redefs [rooms/interior-interval
                  (fn [& _] (throw (ex-info "Unexpected wall scan" {})))]
    (is (navigation/direct? connected-buildings [40 10] [40 10]))))

(deftest routes-between-rooms-and-buildings
  (let [from [5 5]
        to [15 5]
        route (navigation/route connected-buildings from to)
        exterior-route (navigation/route connected-buildings from [30 5])]
    (is (seq route))
    (is (= to (peek route)))
    (is (= [30 5] (peek exterior-route)))
    (is (< (navigation/path-distance connected-buildings from to) 11.0))
    (is (navigation/direct? connected-buildings from to))
    (is (navigation/direct? connected-buildings from [5 12]))
    (is (not (navigation/direct? connected-buildings from [15 7])))
    (is (not (navigation/direct? connected-buildings [5 12] [5 -2])))))

(deftest closed-doors-and-furniture-block-routes
  (let [closed (assoc-in connected-buildings [:rooms 0 :doors] [])
        furnished (assoc-in connected-buildings
                    [:rooms 0 :fixtures]
                    [{:kind :bed, :bounds [3 3 7 7]}])]
    (is (not (navigation/direct? closed [5 5] [15 5])))
    (is (= ##Inf (navigation/path-distance closed [5 5] [15 5])))
    (is (= ##Inf (navigation/path-distance furnished [5 5] [15 5])))))

(deftest routes-are-reused-only-for-matching-geometry-and-endpoints
  (let [from [5 5]
        to [15 5]
        closed (assoc-in connected-buildings [:rooms 0 :doors] [])
        route (navigation/route connected-buildings from to)
        repeated-route (navigation/route connected-buildings from to)]
    (is (identical? route repeated-route))
    (is (= ##Inf (navigation/path-distance closed from to)))
    (is (seq (navigation/route connected-buildings from to)))
    (is (= ##Inf (navigation/path-distance closed from to)))
    (is (= from (peek (navigation/route connected-buildings to from))))))

(deftest route-can-resume-from-between-door-sides
  (let [from [5 5]
        to [15 5]
        waypoints (navigation/route connected-buildings from to)
        midpoint (navigation/walk from waypoints 5.0)
        resumed (navigation/route connected-buildings midpoint to)]
    (is (seq resumed))
    (is (= to (peek resumed)))
    (is (< (navigation/path-distance connected-buildings midpoint to) 5.01))))

(deftest direct-outdoor-routes-share-prepared-rooms-without-building-a-network
  (let [cache (atom nil)]
    (with-redefs [navigation/last-prepared cache
                  navigation/route-cache (atom {})]
      (is (= [[51 50]] (navigation/route connected-buildings [50 50] [51 50])))
      (let [prepared @cache]
        (is (= [[61 50]]
               (navigation/route connected-buildings [60 50] [61 50])))
        (is (identical? prepared @cache))
        (is (not (realized? (:network prepared))))))))

(deftest walking-clearance-follows-moved-walls-without-changing-sight
  (let [from [-1 -0.25]
        to [11 -0.25]
        layout {:rooms [{:id :hall, :bounds [0 0 10 10], :doors []}]}
        moved (assoc-in layout [:rooms 0 :bounds] [0 2 10 12])
        outset rooms/outset
        calls (atom 0)]
    (with-redefs [navigation/last-prepared (atom nil)
                  navigation/route-cache (atom {})
                  rooms/outset (fn [bounds] (swap! calls inc) (outset bounds))]
      (let [detour (navigation/route layout from to)]
        (is (navigation/direct? layout from to))
        (is (< 1 (count detour)))
        (is (= to (peek detour)))
        (is (= 1 @calls)))
      (is (= [to] (navigation/route moved from to)))
      (is (= 2 @calls)))))
