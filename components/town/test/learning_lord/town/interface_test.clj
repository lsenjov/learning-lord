(ns learning-lord.town.interface-test
  (:require [clojure.test :refer [deftest is testing]]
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

(defn- place [db id] (some #(when (= id (:id %)) %) (town/places db)))

(defn- move-to-well
  [db citizen]
  (move-citizen db citizen (:position (place db :chapel-well))))

(deftest well-memory
  (let [initial (town/initial-town)
        both-observed (-> initial
                          (move-to-well :joan)
                          (move-to-well :will)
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
                (move-to-well :joan)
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
                    (move-to-well :joan)
                    (move-to-well :will)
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

(defn- discovered
  [db citizen id]
  (some #(when (= id (:id %)) %) (town/discovered-places db citizen)))

(defn- until
  [db reached?]
  (or (first (filter reached? (take 200 (iterate town/tick db))))
      (throw (ex-info "Simulation did not reach the expected state." {}))))

(defn- both-drank? [db] (not-any? :thirsty? (town/peasants db)))

(deftest water-exploration
  (let [initial (town/initial-town)
        will-sees (until initial #(discovered % :will :chapel-well))
        will-drinks (until will-sees #(not (:thirsty? (peasant % :will))))
        joan-sees-dry (until initial #(discovered % :joan :dry-well))
        joan-inspects (until joan-sees-dry #(seq (observation-ids % :joan)))
        dry-well (place initial :dry-well)
        full-well (place initial :chapel-well)
        exploring (town/tick joan-inspects)
        joan-sees-full (until exploring #(discovered % :joan :chapel-well))
        joan (d/entity joan-sees-full [:citizen/id :joan])
        continuing (-> joan-sees-full
                       (d/db-with [{:db/id (:db/id joan),
                                    :citizen/discovered-places
                                      (dissoc (:citizen/discovered-places joan)
                                        :chapel-well)}])
                       town/tick)
        diverted (town/tick joan-sees-full)
        drank (until diverted both-drank?)]
    (is (= {:home 2, :well 2, :tree 2, :rock 2}
           (frequencies (map :kind (town/places initial)))))
    (doseq [citizen [:joan :will]]
      (is (empty? (filter #(= :well (:kind %))
                    (town/discovered-places initial citizen)))))
    (is (nil? (discovered will-sees :joan :chapel-well)))
    (is (empty? (remembered-water will-sees :will)))
    (is (= #{:chapel-well} (remembered-water will-drinks :will)))
    (is (= (dissoc dry-well :has-water?)
           (discovered joan-sees-dry :joan :dry-well)))
    (is (empty? (observation-ids joan-sees-dry :joan)))
    (is (= (:position dry-well) (:position (peasant joan-inspects :joan))))
    (is (:thirsty? (peasant joan-inspects :joan)))
    (is (= 1 (count (observation-ids joan-inspects :joan))))
    (is (empty? (remembered-water joan-inspects :joan)))
    (is (not= (:position dry-well) (:position (peasant exploring :joan))))
    (is (nil? (discovered exploring :joan :chapel-well)))
    (is (= (observation-ids joan-inspects :joan)
           (observation-ids joan-sees-full :joan)))
    (is (not= (:position (peasant continuing :joan))
              (:position (peasant diverted :joan))))
    (let [[x y] (:position (peasant joan-sees-full :joan))
          [nx ny] (:position (peasant diverted :joan))
          [wx wy] (:position full-well)
          before (Math/hypot (- wx x) (- wy y))
          after (Math/hypot (- wx nx) (- wy ny))
          walked (Math/hypot (- nx x) (- ny y))]
      (is (< after before))
      (is (< (abs (- before (+ walked after))) 1e-9)))
    (is (= (:position full-well) (:position (peasant drank :joan))))
    (is (= #{:chapel-well} (remembered-water drank :joan)))
    (is (identical? drank (town/tick drank)))))

(deftest later-thirst
  (let [drank (until (town/initial-town) both-drank?)
        [x y :as well] (:position (place drank :chapel-well))
        thirsty (-> drank
                    (move-citizen :joan [(- x 3.0) (- y 4.0)])
                    (town/make-thirsty :joan))
        [first-step second-step arrived]
          (rest (take 4 (iterate town/tick thirsty)))]
    (is (= [(- x 1.8) (- y 2.4)] (:position (peasant first-step :joan))))
    (is (= [(- x 0.6) (- y 0.8)] (:position (peasant second-step :joan))))
    (is (every? #(:thirsty? (peasant % :joan)) [first-step second-step]))
    (is (= well (:position (peasant arrived :joan))))
    (is (not (:thirsty? (peasant arrived :joan))))))

(deftest exploration-exhausted
  (let [initial (town/set-well-water (town/initial-town) false)
        explored (until initial #(identical? % (town/tick %)))
        regions (set (map :center (#'town/regions explored)))]
    (is (not= (town/explored-regions initial :joan)
              (town/explored-regions initial :will)))
    (doseq [citizen [:joan :will]]
      (is (= regions (town/explored-regions explored citizen)))
      (is (:thirsty? (peasant explored citizen)))
      (is (empty? (remembered-water explored citizen)))
      (is (= 2 (count (observation-ids explored citizen)))))
    (is (identical? explored (town/tick explored)))))

(defn- look-from
  [db citizen position]
  (d/db-with db
             [(assoc
                (#'town/sight db position (d/entity db [:citizen/id citizen]))
                :db/id [:citizen/id citizen])]))

(deftest circular-sight
  (let [db (d/db-with (town/initial-town)
                      [{:place/id :inside,
                        :place/kind :tree,
                        :place/position [12.0 11.0]}
                       {:place/id :boundary,
                        :place/kind :tree,
                        :place/position [15.0 7.0]}
                       {:place/id :outside,
                        :place/kind :tree,
                        :place/position [13.0 13.0]}])
        seen (look-from db :joan [8.0 7.0])]
    (is (discovered seen :joan :inside))
    (is (discovered seen :joan :boundary))
    (is (nil? (discovered seen :joan :outside)))
    (is (nil? (discovered seen :will :boundary)))))

(deftest region-coverage
  (let [db (d/db-with (town/initial-town)
                      [{:town/id :town, :town/dimensions [10.0 9.0]}])
        region [4.0 4.0]
        seen-left (look-from db :joan [0.0 4.0])
        seen-both (look-from seen-left :joan [8.0 4.0])]
    (testing
      "The center and all four corners must be visible together to certify a region"
      (is (not (contains? (town/explored-regions seen-left :joan) region)))
      (is (not (contains? (town/explored-regions seen-both :joan) region))))
    (testing
      "Each center certifies its region, including the partial regions on the boundary"
      (is (= #{[4.0 4.0] [4.0 8.5] [9.0 4.0] [9.0 8.5]}
             (set (map :center (#'town/regions db)))))
      (doseq [{:keys [center]} (#'town/regions db)]
        (is (contains? (town/explored-regions (look-from db :joan center) :joan)
                       center))))))

(deftest remembered-landmarks
  (let [initial (town/initial-town)
        [x y :as home] (:position (place initial :joan-home))
        exploring (look-from initial :joan home)
        changed (d/db-with exploring
                           [{:place/id :joan-home, :place/kind :rock}
                            {:place/id :new-tree,
                             :place/kind :tree,
                             :place/position home}])
        distant (look-from changed :joan [(+ x 8.0) y])
        vanished (d/db-with distant
                            [[:db/retractEntity [:place/id :joan-home]]])
        returned (look-from vanished :joan home)]
    (is (= :home (:kind (discovered distant :joan :joan-home))))
    (is (nil? (discovered distant :joan :new-tree)))
    (is (nil? (discovered returned :joan :joan-home)))
    (is (= :tree (:kind (discovered returned :joan :new-tree))))))

(deftest manual-well-inspection
  (let [initial (town/initial-town)
        well-in-sight (until initial #(discovered % :will :chapel-well))]
    (is (identical? initial (town/observe-well initial :joan 100)))
    (is (identical? well-in-sight (town/observe-well well-in-sight :will 100))))
  (let [drank (until (town/initial-town) #(not (:thirsty? (peasant % :will))))
        [x y :as well] (:position (place drank :chapel-well))
        approaching (-> drank
                        (town/observe-well :will 100)
                        (town/set-well-water false)
                        (move-citizen :will [(inc x) y])
                        (town/make-thirsty :will))
        arrived (town/tick approaching)]
    (is (= #{:chapel-well} (remembered-water approaching :will)))
    (is (= well (:position (peasant arrived :will))))
    (is (:thirsty? (peasant arrived :will)))
    (is (empty? (remembered-water arrived :will)))))
