(ns learning-lord.town.woodland-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [clojure.edn :as edn]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.files :as files]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.woodland :as woodland])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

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

(defn- round-trip
  [db]
  (let [path
          (Files/createTempFile "woodland" ".edn" (make-array FileAttribute 0))]
    (try (with-redefs [files/workspace-path (constantly path)]
           (town/dump-town! db))
         (let [{:keys [schema datoms]} (edn/read-string (slurp (.toFile path)))]
           (d/init-db (map #(apply d/datom %) datoms) schema))
         (finally (Files/deleteIfExists path)))))

(defn- cutters
  []
  (let [db (town/initial-town)
        spot (first woodland/spots)
        landmark (first (filter #(= :forest (:id %)) (town/places db)))]
    (d/db-with db
               (for [id [:agnes :will]]
                 {:citizen/id id,
                  :citizen/position [(first spot) (- (second spot) 1.0)],
                  :citizen/inventory {},
                  :citizen/costs {},
                  :citizen/discovered-places {:forest landmark},
                  :citizen/knowledge (knowledge/initial :woodcutter),
                  :citizen/action {:kind :craft,
                                   :good :logs,
                                   :workstation :forest,
                                   :activity :cutting-logs,
                                   :position spot}}))))

(defn- work
  [db id time end]
  (let [p (person db id)]
    (first (economy/step db p (:citizen/action p) time end sim/move-towards))))

(deftest last-tree-goes-to-one-local-worker-and-regrows
  (let [spot (first woodland/spots)
        arrived (-> (cutters)
                    (work :agnes 0 1000)
                    (work :will 0 1000))
        started (work arrived :agnes 1000 1000)
        missed (work started :will 1000 1000)
        finish (get-in (person missed :agnes) [:citizen/action :complete-ms])
        done (work missed :agnes 1000 finish)
        restored (round-trip done)
        due (+ 1000 woodland/regrowth-ms)
        back (d/db-with restored
                        [{:citizen/id :will,
                          :citizen/action (:citizen/action (person arrived
                                                                   :will))}])
        again (work back :will due due)
        second-log (work again
                         :will
                         due
                         (get-in (person again :will)
                                 [:citizen/action :complete-ms]))]
    (is (woodland/timber? (forest arrived) spot 1000))
    (is (not (woodland/timber? (forest started) spot 1000)))
    (is (nil? (:citizen/action (person missed :will))))
    (is (not= spot
              (:position
                (economy/craft-location missed (person missed :will) :logs))))
    (is (= 1 (get-in (person done :agnes) [:citizen/inventory :logs])))
    (is (empty? (:citizen/inventory (person done :will))))
    (is (not (woodland/timber? (forest restored) spot (dec due))))
    (is (woodland/timber? (forest restored) spot due))
    (is (woodland/timber? (forest restored) (second woodland/spots) 1000))
    (is (= 1 (get-in (person second-log :will) [:citizen/inventory :logs])))
    (is (not (woodland/timber? (forest second-log) spot due)))))

(deftest first-to-arrive-gets-the-tree-in-either-step-size
  (let [initial (cutters)
        [later earlier] (sort-by #(:db/id (person initial %)) [:agnes :will])
        [x y] (first woodland/spots)
        db (d/db-with initial
                      [{:citizen/id later, :citizen/position [x (- y 1.12)]}
                       {:citizen/id earlier,
                        :citizen/position [x (- y 0.28)]}])]
    (doseq [result [(town/advance db 1000)
                    (-> db
                        (town/advance 400)
                        (town/advance 600))]]
      (is (get-in (person result earlier) [:citizen/action :complete-ms]))
      (is (= 200
             (get-in (person result earlier) [:citizen/woodland :checked-ms])))
      (is (= 800
             (get-in (person result later) [:citizen/woodland :checked-ms]))))))

(defn- choose-log
  [db id time]
  (woodland/work-spot db (person db id) (forest db) :logs time))

(deftest firsthand-recovery-and-travel-guide-return-visits
  (let [day 86400000
        a (first woodland/spots)
        b (nth woodland/spots 5)
        db (d/db-with (cutters)
                      [{:citizen/id :agnes, :citizen/position a}
                       {:citizen/id :will, :citizen/position b}])
        first-cut (work db :agnes 0 0)
        both (work (d/db-with first-cut
                              [{:citizen/id :will,
                                :citizen/action (assoc (:citizen/action
                                                         (person db :will))
                                                  :position b)}])
                   :will
                   0
                   0)
        together (d/db-with both [{:citizen/id :will, :citizen/position a}])
        memory #(get-in (person %1 %2) [:citizen/woodland :timber])
        stale (d/db-with together
                         [[:db/retract [:citizen/id :agnes] :citizen/project]
                          {:citizen/id :agnes,
                           :citizen/action (:citizen/action (person db
                                                                    :agnes))}])
        miss (work stale :agnes day day)
        returned (d/db-with miss
                            [{:citizen/id :agnes,
                              :citizen/action (:citizen/action
                                                (person db :agnes))}])
        recovered (work returned :agnes (* 2 day) (* 2 day))
        restored (round-trip recovered)]
    (is (nil? (memory first-cut :will)))
    (is (= (memory first-cut :agnes) (memory both :agnes)))
    (is (= b (choose-log together :agnes 1)))
    (is (= a (choose-log together :will 1)))
    (is (= a (choose-log together :agnes day)))
    (is (not (woodland/timber? (forest together) a day)))
    (is (zero? (get-in (memory miss :agnes) [a :yield])))
    (is (= b (choose-log miss :agnes day)))
    (is (= 1 (get-in (memory restored :agnes) [a :yield])))
    (is (= (* 36 3600000) (get-in (memory restored :agnes) [a :recovery-ms])))
    (is (= (memory together :will) (memory restored :will)))
    (is (= (memory recovered :agnes)
           (get-in (town/inspect-citizen restored :agnes) [:woodland :timber])))
    (is (= b (choose-log together :will day)))
    (is (= (peek woodland/spots)
           (choose-log (d/db-with together
                                  [{:citizen/id :will,
                                    :citizen/position (peek woodland/spots)}])
                       :will
                       day)))))

(deftest remembered-depletion-is-specific-to-timber
  (let [db (cutters)
        spot (first woodland/spots)
        state {:last-spot spot,
               :visits 1,
               :timber (zipmap woodland/spots
                               (repeat
                                 {:seen-ms 0, :yield 0, :retry-ms 86400000}))}
        db (d/db-with db
                      [{:citizen/id :agnes,
                        :citizen/woodland state,
                        :citizen/position spot}])
        p (person db :agnes)]
    (is (nil? (choose-log db :agnes 1000)))
    (is (= spot (choose-log db :agnes 86400000)))
    (is (= spot (:position (economy/craft-location db p :gather-firewood))))
    (is (= spot (destination db :agnes)))))
