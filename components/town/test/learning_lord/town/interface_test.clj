(ns learning-lord.town.interface-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]))

(defn- remembered-water
  [db citizen]
  (town/remembered-sources db citizen :water))

(defn- observation-ids
  [db citizen]
  (into #{}
        (map :db/id)
        (:observation/_citizen (d/entity db [:citizen/id citizen]))))

(defn- move-citizen
  [db citizen position]
  (d/db-with db [[:db/add [:citizen/id citizen] :citizen/position position]]))

(deftest well-memory
  (let [initial (town/initial-town)
        both-observed (-> initial
                          (move-citizen :joan [6 2])
                          (move-citizen :will [6 2])
                          (town/observe-well :joan 1)
                          (town/observe-well :will 1))
        well-dry (town/set-well-water both-observed false)
        joan-observed (town/observe-well well-dry :joan 2)
        joan-slept (town/sleep joan-observed :joan)]
    (is (= #{} (remembered-water initial :joan)))
    (is (= #{:chapel-well} (remembered-water both-observed :joan)))
    (is (= #{:chapel-well} (remembered-water both-observed :will)))
    (is (= #{:chapel-well} (remembered-water well-dry :joan)))
    (is (= #{:chapel-well} (remembered-water well-dry :will)))
    (is (= #{} (remembered-water joan-observed :joan)))
    (is (= #{:chapel-well} (remembered-water joan-observed :will)))
    (is (= #{} (town/remembered-sources joan-observed :will :grain)))
    (is (= #{} (remembered-water joan-slept :joan)))
    (is (= #{:chapel-well} (remembered-water joan-slept :will)))
    (is (= 2 (count (observation-ids joan-observed :joan))))
    (is (= 1 (count (observation-ids joan-slept :joan))))
    (is (empty? (filter (observation-ids joan-slept :joan)
                  (observation-ids both-observed :joan))))
    (is (= (observation-ids both-observed :will)
           (observation-ids joan-slept :will)))))

(deftest latest-observation
  (let [wet (-> (town/initial-town)
                (move-citizen :joan [6 2])
                (town/observe-well :joan 2))
        dry (town/set-well-water wet false)
        older (town/observe-well dry :joan 1)
        same-tick (town/observe-well older :joan 2)
        refilled (town/set-well-water same-tick true)]
    (is (= #{:chapel-well} (remembered-water older :joan)))
    (is (= #{} (remembered-water same-tick :joan)))
    (is (= #{:chapel-well}
           (remembered-water (town/observe-well refilled :joan 2) :joan)))))

(deftest independent-memories
  (let [initial (-> (town/initial-town)
                    (move-citizen :joan [6 2])
                    (move-citizen :will [6 2])
                    (town/observe-well :joan 1)
                    (town/observe-well :will 1))
        other-observation {:observation/citizen [:citizen/id :joan],
                           :observation/activity :draw,
                           :observation/place [:place/id :chapel-well],
                           :observation/good :water,
                           :observation/available? true,
                           :observation/tick 2}
        observed (-> initial
                     (town/set-well-water false)
                     (town/observe-well :joan 2)
                     (town/observe-well :will 2)
                     (d/db-with
                       [{:db/id -1, :place/id :other-well}
                        (assoc other-observation :observation/place -1)
                        (assoc other-observation :observation/activity :trade)
                        (assoc other-observation :observation/good :grain)]))
        slept (town/sleep observed :joan)]
    (is (= #{:other-well} (remembered-water slept :joan)))
    (is (= #{:chapel-well} (town/remembered-sources slept :joan :grain)))
    (is (= (apply disj
             (observation-ids observed :joan)
             (observation-ids initial :joan))
           (observation-ids slept :joan)))
    (is (= 2 (count (observation-ids slept :will))))))

(defn- peasant [db name] (some #(when (= name (:name %)) %) (town/peasants db)))

(deftest water-exploration
  (let [initial (town/initial-town)
        [_ will-sees seen will-drinks inspected left-dry _ _ drank]
          (iterate town/tick initial)]
    (is (= {:home 2, :well 2, :tree 2, :rock 2}
           (frequencies (map :kind (town/places initial)))))
    (is (= #{:joan-home}
           (set (map :id (town/discovered-places initial :joan)))))
    (is (empty? (filter #(= :well (:kind %))
                  (town/discovered-places initial :will))))
    (is (some #(= :chapel-well (:id %))
              (town/discovered-places will-sees :will)))
    (is (empty? (remembered-water will-sees :will)))
    (is (not (:thirsty? (peasant will-drinks :will))))
    (is (= #{:chapel-well} (remembered-water will-drinks :will)))
    (is (= {:id :dry-well, :kind :well, :position [3 1]}
           (some #(when (= :dry-well (:id %)) %)
                 (town/discovered-places seen :joan))))
    (is (empty? (observation-ids seen :joan)))
    (is (= [3 1] (:position (peasant inspected :joan))))
    (is (:thirsty? (peasant inspected :joan)))
    (is (= 1 (count (observation-ids inspected :joan))))
    (is (= #{} (remembered-water inspected :joan)))
    (is (= [4 1] (:position (peasant left-dry :joan))))
    (is (= (observation-ids inspected :joan) (observation-ids left-dry :joan)))
    (is (= [6 2] (:position (peasant drank :joan))))
    (is (not (:thirsty? (peasant drank :joan))))
    (is (= #{:chapel-well} (remembered-water drank :joan)))
    (is (identical? drank (town/tick drank)))))

(deftest later-thirst
  (let [drank (nth (iterate town/tick (town/initial-town)) 8)
        relocated (d/db-with drank
                             [[:db/add [:citizen/id :joan] :citizen/position
                               [3 1]]])
        thirsty (town/make-thirsty relocated :joan)
        steps (take 5 (iterate town/tick thirsty))]
    (is (= [[3 1] [4 1] [5 1] [6 1] [6 2]]
           (map #(-> %
                     (peasant :joan)
                     :position)
             steps)))
    (is (every? #(-> %
                     (peasant :joan)
                     :thirsty?)
                (butlast steps)))
    (is (not (:thirsty? (peasant (last steps) :joan))))))

(deftest exploration-exhausted
  (let [initial (town/set-well-water (town/initial-town) false)
        explored (nth (iterate town/tick initial) 45)
        [width height] (town/dimensions explored)
        grid (set (for [x (range width) y (range height)] [x y]))]
    (doseq [citizen [:joan :will]]
      (is (= grid (town/seen-cells explored citizen)))
      (is (:thirsty? (peasant explored citizen)))
      (is (empty? (remembered-water explored citizen)))
      (is (= 2 (count (observation-ids explored citizen)))))
    (is (identical? explored (town/tick explored)))))

(deftest remembered-landmarks
  (let [exploring (nth (iterate town/tick (town/initial-town)) 4)
        changed (d/db-with exploring
                           [{:place/id :joan-home, :place/kind :rock}
                            {:place/id :new-tree,
                             :place/kind :tree,
                             :place/position [0 1]}])
        seen (into {}
                   (map (juxt :id :kind))
                   (town/discovered-places (town/tick changed) :joan))]
    (is (= :home (seen :joan-home)))
    (is (not (contains? seen :new-tree)))))

(deftest manual-well-inspection
  (let [initial (town/initial-town)
        well-in-sight (town/tick initial)]
    (is (identical? initial (town/observe-well initial :joan 100)))
    (is (identical? well-in-sight (town/observe-well well-in-sight :will 100))))
  (let [drank (nth (iterate town/tick (town/initial-town)) 3)
        wet (town/observe-well drank :will 100)
        approaching (-> wet
                        (town/set-well-water false)
                        (move-citizen :will [7 2])
                        (town/make-thirsty :will))
        arrived (town/tick approaching)]
    (is (= #{:chapel-well} (remembered-water approaching :will)))
    (is (= [6 2] (:position (peasant arrived :will))))
    (is (:thirsty? (peasant arrived :will)))
    (is (empty? (remembered-water arrived :will)))))
