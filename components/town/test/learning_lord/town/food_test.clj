(ns learning-lord.town.food-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.exploration :as exploration]))

(def ^:private minute-ms 60000)
(def ^:private hour-ms (* 60 minute-ms))
(def ^:private batch-ms (* 15 minute-ms))
(def ^:private citizen-id [:citizen/id :joan])

(defn- place [db id] (some #(when (= id (:id %)) %) (town/places db)))

(defn- joan [db] (some #(when (= :joan (:name %)) %) (town/peasants db)))

(defn- at-forest
  [start hydration energy-deadline]
  (let [initial (town/initial-town :exploration)
        forest (place initial :forest)
        well (dissoc (place initial :chapel-well) :has-water?)
        known (into {}
                    (map (juxt :id identity))
                    (conj (vec (town/discovered-places initial :joan))
                          forest
                          well))]
    (d/db-with initial
               [[:db/retractEntity [:citizen/id :will]]
                {:town/id :town, :town/time-ms start}
                {:db/id citizen-id,
                 :citizen/position (:position forest),
                 :citizen/discovered-places known,
                 :citizen/hydration hydration,
                 :citizen/energy-deadline-ms energy-deadline}])))

(deftest discovery-and-first-harvest
  (let [initial (town/initial-town :exploration)
        forest (place initial :forest)
        discovered? (fn [db]
                      (some #(= forest %) (town/discovered-places db :joan)))
        states (iterate #(town/advance % 1000) initial)
        seeking (first (filter #(and (discovered? %)
                                     (= :seeking-food (:activity (joan %))))
                         (take 1000 states)))
        started (first (filter #(= :foraging (:activity (joan %)))
                         (take 1000 states)))
        will-harvested (first
                         (filter #(seq (town/remembered-sources % :will :roots))
                           (take 1600 states)))]
    (is (some? forest))
    (is (not (discovered? initial)))
    (is (= 600 (:energy-kcal (joan initial))))
    (is (some? seeking))
    (is (= {} (:inventory (joan seeking))))
    (is (= {} (:inventory (joan started))))
    (doseq [good [:roots :berries]]
      (is (empty? (town/remembered-sources seeking :joan good)))
      (is (empty? (town/remembered-sources started :joan good)))
      (is (= #{:forest} (town/remembered-sources will-harvested :will good)))
      (is (empty? (town/remembered-sources will-harvested :joan good)))))
  (let [started (at-forest 0 [900 0] (* 6 hour-ms))
        before (town/advance started (dec batch-ms))
        first-batch (town/advance before 1)]
    (is (= {} (:inventory (joan before))))
    (is (= {:roots 50, :berries 50} (:inventory (joan first-batch))))
    (is (= 75 (:carried-kcal (joan first-batch))))
    (doseq [good [:roots :berries]]
      (is (empty? (town/remembered-sources before :joan good)))
      (is (= #{:forest} (town/remembered-sources first-batch :joan good))))))

(deftest provisions-and-playback
  (let [start (at-forest 0 [1101 0] (* 9 hour-ms))
        before (town/advance start (dec (* 8 hour-ms)))
        direct (town/advance start (* 8 hour-ms))
        split (town/advance before 1)]
    (is (= :foraging (:activity (joan before))))
    (is (= {:roots 1550, :berries 1550} (:inventory (joan before))))
    (is (= (joan direct) (joan split)))
    (is (= :idle (:activity (joan split))))
    (is (= {:roots 1600, :berries 1600} (:inventory (joan split))))
    (is (= 2400 (:carried-kcal (joan split))))
    (is (= 100 (:energy-kcal (joan split)))))
  (let [start (-> (at-forest 0 [900 0] (* 6 hour-ms))
                  (d/db-with [{:db/id citizen-id,
                               :citizen/inventory {:roots 2399}}]))
        result (town/advance start hour-ms)]
    (is (= :idle (:activity (joan result))))
    (is (= {:roots 2599, :berries 200} (:inventory (joan result))))
    (is (= 2699 (:carried-kcal (joan result))))))

(deftest forage-through-bedtime
  (let [start (+ (* 15 hour-ms) (* 40 minute-ms))
        need-time (+ start (* 20 minute-ms))]
    (doseq [[hydration expect] [[[900 (- need-time (* 6 hour-ms))]
                                 :seeking-water] [[900 start] :going-home]]]
      (let [ready (at-forest start hydration need-time)
            bedtime (town/advance ready (* 20 minute-ms))
            before-end (town/advance bedtime (dec (* 40 minute-ms)))
            end (town/advance before-end 1)
            paced-end (nth (iterate #(town/advance % 100) ready)
                           (quot hour-ms 100))
            asleep (town/advance end (* 10 minute-ms))]
        (is (= (+ (* 21 60) 40) (town/clock-minute ready)))
        (is (= (* 22 60) (town/clock-minute bedtime)))
        (is (= 0 (:energy-kcal (joan bedtime))))
        (is (= :foraging (:activity (joan bedtime))))
        (is (= :foraging (:activity (joan before-end))))
        (is (= {:roots 150, :berries 150} (:inventory (joan before-end))))
        (is (= (joan paced-end) (joan end)))
        (is (= expect (:activity (joan end))))
        (if (= expect :seeking-water)
          (do (is (= {:roots 200, :berries 200} (:inventory (joan end))))
              (is (= -200/3 (:energy-kcal (joan end))))
              (is (:thirsty? (joan end))))
          (do (is (= {} (:inventory (joan end))))
              (is (= 700/3 (:energy-kcal (joan end))))))
        (is (= :sleeping (:activity (joan asleep))))))))

(deftest conservation-from-an-empty-pack
  (let [initial (town/initial-town :exploration)
        elapsed (* 18 hour-ms)
        midnight (town/advance initial elapsed)]
    (doseq [citizen (town/peasants midnight)]
      (let [harvested
              (- (+ (:energy-kcal citizen) (:carried-kcal citizen) (* 18 100))
                 600)]
        (is (= :sleeping (:activity citizen)))
        (is (pos? (:carried-kcal citizen)))
        (is (pos? harvested))
        (is (zero? (mod harvested 75)))))))

(deftest eating-does-not-erase-an-uncovered-deficit
  (let [start (+ (* 15 hour-ms) (* 40 minute-ms))
        ready (at-forest start [900 start] (- start (* 12 hour-ms)))
        working (town/advance ready 1)
        stocked (d/db-with working
                           [{:db/id citizen-id,
                             :citizen/inventory {:roots 800, :berries 1}}])
        done (joan (town/advance stocked (dec hour-ms)))]
    (is (= :going-home (:activity done)))
    (is (= -399/2 (:energy-kcal done)))
    (is (= {} (:inventory done)))
    (is (= 0 (:carried-kcal done)))))

(deftest deep-hunger-is-independent-of-playback-chunks
  (let [start (-> (at-forest 0 [900 0] (- (* 1801 36000)))
                  (d/db-with [{:db/id citizen-id,
                               :citizen/inventory {:roots 5000}}]))
        direct (town/advance start 1000)
        split (reduce town/advance start (repeat 10 100))]
    (is (= (joan direct) (joan split)))
    (is (= :idle (:activity (joan direct))))
    (is (= {:roots 2600} (:inventory (joan direct))))
    (is (= (- 599 1/36) (:energy-kcal (joan direct))))))

(deftest exhaustive-legacy-snapshot
  (let [start hour-ms
        initial (town/initial-town :exploration)
        forest (place initial :forest)
        regions (into #{} (map :center) (exploration/regions initial))
        legacy (d/db-with initial
                          [[:db/retract [:town/id :town] :town/food-start-ms]
                           [:db/retractEntity [:place/id :forest]]
                           {:town/id :town, :town/time-ms start}
                           {:db/id citizen-id,
                            :citizen/explored-regions regions,
                            :citizen/hydration [900 start]}
                           {:citizen/id :will,
                            :citizen/position (:position forest),
                            :citizen/explored-regions regions,
                            :citizen/hydration [900 start]}])
        migrated (town/advance legacy 1)
        reached (town/advance migrated (* 6 minute-ms))]
    (is (= 600 (:energy-kcal (joan legacy))))
    (is (= (- 600 1/36000) (:energy-kcal (joan migrated))))
    (is (not-any? #(= :forest (:id %)) (town/discovered-places migrated :joan)))
    (is (some #(= :forest (:id %)) (town/discovered-places migrated :will)))
    (is (= (disj regions [240.0 240.0]) (town/explored-regions migrated :joan)))
    (is (= :foraging (:activity (joan reached))))
    (is (empty? (town/remembered-sources reached :joan :roots)))))
