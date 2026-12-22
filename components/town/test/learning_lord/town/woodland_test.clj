(ns learning-lord.town.woodland-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.woodland :as woodland]))

(defn- person [db id] (d/entity db [:citizen/id id]))
(defn- forest [db] (d/entity db [:place/id :forest]))

(defn- foragers
  []
  (let [expanded (town/initial-town)
        landmark (first (filter #(= :forest (:id %)) (town/places expanded)))]
    (d/db-with (town/initial-town :exploration)
               (into [{:town/id :town, :town/dimensions [1152.0 1056.0]}
                      {:place/id :forest,
                       :place/position (:position landmark),
                       :woodland/bounds (:bounds landmark)}]
                     (for [id [:joan :will]]
                       {:citizen/id id,
                        :citizen/position [575.0 985.0],
                        :citizen/hydration [900 0],
                        :citizen/discovered-places {:forest landmark}})))))

(defn- destination
  [db id]
  (let [p (person db id)]
    (:position (exploration/forage-target db p (:citizen/position p)))))

(deftest one-landmark-with-reachable-work-spots
  (let [db (town/initial-town)
        [l t r b] (:woodland/bounds (forest db))
        room (household/room-geometry db)]
    (is (= 15 (count (set woodland/spots))))
    (doseq [[x y :as spot] woodland/spots]
      (is (and (< l x r) (< t y b)))
      (is (navigation/route room [576.0 985.0] spot))
      (is (nil? (household/room-at db spot))))
    (is (= 1 (count (filter #(= :forest (:kind %)) (town/places db)))))))

(deftest workers-reach-their-own-spot-at-either-speed
  (let [initial (foragers)
        walking (town/advance initial 5000)
        normal (nth (iterate town/tick initial) 500)
        fast (town/advance initial 50000)
        harvested (town/advance fast 3600000)
        next-trip (d/db-with harvested
                             [{:citizen/id :joan,
                               :citizen/position [575.0 985.0]}])]
    (is (not= (destination initial :joan) (destination initial :will)))
    (doseq [id [:joan :will]]
      (is (= (destination initial id)
             (destination walking id)
             (:citizen/position (person normal id))
             (:citizen/position (person fast id))))
      (is (= :forest (first (:citizen/foraging (person fast id)))))
      (is (= #{:forest} (town/remembered-sources harvested id :roots)))
      (is (= {:roots 200, :berries 200}
             (:citizen/inventory (person harvested id))))
      (is (= 1 (get-in (person harvested id) [:citizen/woodland :visits]))))
    (is (not= (destination initial :joan) (destination next-trip :joan)))))
