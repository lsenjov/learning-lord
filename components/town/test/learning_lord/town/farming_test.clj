(ns learning-lord.town.farming-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.farming :as farm]
            [learning-lord.town.interface :as town]))

(deftest growth-pauses-for-water-and-weeding
  (let [load farm/load-ms
        planted {:crop :potatoes, :at 0, :growth 0, :water load, :weeded? false}
        dry (farm/project planted (* 2 load))
        watered (assoc dry :water (* 2 load))
        stalled (farm/project watered (* 4 load))
        weeded (assoc stalled :weeded? true)]
    (is (= [load 0] ((juxt :growth :water) dry)))
    (is (= [(* 2 load) load] ((juxt :growth :water) stalled)))
    (is (= [(* 3 load) 0]
           ((juxt :growth :water) (farm/project weeded (* 5 load)))))))

(deftest field-work-becomes-eligible-at-the-maintenance-and-harvest-boundaries
  (let [load farm/load-ms]
    (doseq [state [{:growth (dec load), :water (* 2 load), :weeded? false}
                   {:growth 0, :water (inc load), :weeded? true}
                   {:growth (dec farm/maturity-ms), :water 1, :weeded? true}]]
      (let [fields {:known {:state (assoc state
                                     :at 0
                                     :crop :potatoes)}}]
        (is (false? (farm/could-produce-job? fields 0)))
        (is (farm/could-produce-job? fields 1))))
    (is (farm/could-produce-job? {:unseen {:position [0 0]}} 0))))

(deftest farmers-know-only-their-sections-by-default
  (let [db (town/initial-town :farming)
        farmer #(d/entity db [:citizen/id %])
        joans-fields (:citizen/fields (farmer :joan))
        wills-fields (:citizen/fields (farmer :will))]
    (is (= {:farmer 2, :weaver 2, :tailor 2}
           (frequencies (map :profession (town/peasants db)))))
    (is (= 12 (count joans-fields) (count wills-fields)))
    (is (every? #(nil? (:state %)) (vals joans-fields)))
    (is (not-any? (set (keys joans-fields)) (keys wills-fields)))
    (is (= 60000 (reduce + (vals (town/household-balances db)))))))

(deftest grower-replans-after-inspecting-a-section
  (let [db (town/initial-town :farming)
        id [:citizen/id :joan]
        section [:place/id :joan-section-1]
        field (d/entity db section)
        spot (:place/position field)
        ready (d/db-with db
                         [{:db/id id,
                           :citizen/position spot,
                           :citizen/hydration [900 0],
                           :citizen/fields {:joan-section-1 {:position spot}}}
                          {:db/id section,
                           :field/state {:at 0,
                                         :crop :onions,
                                         :growth farm/maturity-ms,
                                         :water 0,
                                         :weeded? true}}])
        working (town/advance ready 1)
        farmer (d/entity working id)]
    (is (= :harvest (get-in farmer [:citizen/action :job])))
    (is (= :onions
           (get-in farmer [:citizen/fields :joan-section-1 :state :crop])))
    (is (= 0 (get-in farmer [:citizen/inventory :onions] 0)))
    (let [harvested (town/advance working (dec farm/hour-ms))
          owner (d/entity harvested id)]
      (is (= 6000 (get-in owner [:citizen/inventory :onions])))
      (is (nil? (get-in owner [:citizen/fields :joan-section-1 :state :crop])))
      (let [inspections (filter #(= :field (:observation/activity %))
                          (:observation/_citizen owner))]
        (is (= #{[0 :onions] [farm/hour-ms nil]}
               (into #{}
                     (map (juxt :observation/time-ms
                                #(get-in % [:observation/state :crop])))
                     inspections)))))))

(deftest maintenance-priority-includes-time-for-an-intervening-job
  (let [load farm/load-ms
        hour farm/hour-ms
        citizen {:citizen/position [0 0],
                 :citizen/fields
                   {:planting {:position [0 0],
                               :state {:at 0,
                                       :crop :flax,
                                       :growth (- (* 2 load) (/ (* 5 hour) 2)),
                                       :water load,
                                       :weeded? false}},
                    :vacant {:position [1 0],
                             :state
                               {:at 0, :growth 0, :water 0, :weeded? false}}}}
        travel (fn [[x _] [y _]] (* hour (abs (- x y))))
        no-travel (fn [_ _] 0)]
    (is (= :sow (:job (farm/choose citizen 0 nil no-travel false :flax))))
    (is (= :weed (:job (farm/choose citizen 0 nil travel false :flax))))))

(deftest a-grower-unloads-food-only-when-the-next-harvest-needs-space
  (let [db (town/initial-town)
        section [:place/id :joan-section-1]
        spot (:place/position (d/entity db section))
        state {:at 0,
               :crop :onions,
               :growth farm/maturity-ms,
               :water 0,
               :weeded? true}
        start (fn [roots]
                (town/advance (d/db-with db
                                         [{:citizen/id :joan,
                                           :citizen/position spot,
                                           :citizen/hydration [900 0],
                                           :citizen/inventory {:roots roots},
                                           :citizen/fields {:joan-section-1
                                                              {:position spot,
                                                               :state state}}}
                                          {:db/id section, :field/state state}])
                              1))
        action #(:citizen/action (d/entity % [:citizen/id :joan]))
        full (start 19001)]
    (is (= :harvest (:job (action (start 19000)))))
    (is (= :joan-chest (:chest (action full))))
    (is (= :harvest (:job (action (town/advance full 60000)))))))
