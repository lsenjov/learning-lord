(ns learning-lord.desktop.atlas-test
  (:require [datascript.core :as d]
            [clojure.test :refer [deftest is]]
            [learning-lord.desktop.atlas :as atlas]
            [learning-lord.desktop.cartography :as cart]
            [learning-lord.town.interface :as town]))

(deftest crowded-settlement
  (let [residents (for [i (range 60)]
                    {:name i, :household i, :position [400 400]})
        view {:project identity, :scale 1, :local? false, :size [800 800]}
        zones (atlas/layout view [] residents)]
    (is (= 60 (count zones)))
    (is (every? (fn [zone] (= zone (atlas/hit zones (:center zone)))) zones))))

(deftest selection-follows-projection
  (let [db (town/initial-town)
        homes (town/room-layouts db)
        alice-home (:position (first (filter #(= :alice-home (:id %))
                                       (town/places db))))]
    (doseq [zoom [1 5]
            :let [view (cart/view {:zoom zoom, :pan [0 0]}
                                  (town/dimensions db)
                                  [1400 900])
                  zones (atlas/layout view homes (town/peasants db))]]
      (is (= :alice
             (:household (atlas/hit zones ((:project view) alice-home)))))
      (doseq [{:keys [center name]} zones
              :when name]
        (is (= name (:name (atlas/hit zones center))))))))

(deftest crowd-near-edge
  (let [zones (atlas/layout {:size [800 800], :project identity, :scale 1}
                            []
                            (map #(hash-map :name % :position [790 400])
                              (range 3)))]
    (is (= 3 (count (set (map :center zones)))))
    (is (every? #(<= 0 (first (:center %)) 800) zones))))

(deftest wagon-at-a-crowded-market
  (let [db (town/initial-town)
        visit (d/db-with db [{:town/id :town, :town/caravan {:day 1}}])
        square (:position (first (filter #(= :market-square (:kind %))
                                   (town/places db))))
        citizens (mapv #(hash-map :name % :position square) (range 24))]
    (is (nil? (town/caravan-position db)))
    (is (= square (town/caravan-position visit)))
    (doseq [[scale size project] [[1 [1200 900] identity]
                                  [15 [1200 900] identity]
                                  [100 [580 480] (constantly [578 478])]]]
      (let [view {:project project,
                  :size size,
                  :local? (>= scale 10),
                  :scale scale}
            zones (atlas/layout
                    (assoc view :caravan-position (town/caravan-position visit))
                    []
                    citizens)
            [wagon & crowd] zones]
        (is (:wagon? wagon))
        (is (nil? (atlas/hit zones (:center wagon))))
        (is (= (count citizens) (count crowd)))
        (is (not-any? #(.intersects (:box wagon) (:box %)) crowd))
        (is (not-any? :wagon? (atlas/layout view [] citizens)))))))
