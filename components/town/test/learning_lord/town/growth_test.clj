(ns learning-lord.town.growth-test
  (:require [learning-lord.town.demand-fixture :as demand]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.growth :as growth]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.land :as land]
            [learning-lord.town.room :as room]
            [learning-lord.town.economy :as economy]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(defn- week
  [db id reason percent]
  (reduce (fn [db start]
            (let [busy (growth/record-time db
                                           (citizen db id)
                                           start
                                           (+ start (- 100 percent))
                                           :busy)
                  lost (growth/record-time busy
                                           (citizen busy id)
                                           (+ start (- 100 percent))
                                           (+ start 100)
                                           reason)]
              (growth/finish-day lost (+ start 100))))
    db
    (range 0 700 100)))

(deftest capacity-responds-to-cause-and-available-land
  (let [db (town/initial-town)
        fields #(count (:citizen/fields (citizen % :joan)))
        more (week db :joan :field 21)
        added (remove (set (keys (:citizen/fields (citizen db :joan))))
                (keys (:citizen/fields (citizen more :joan))))]
    (is (= 16 (fields more)))
    (is (= 4 (count added)))
    (doseq [id added]
      (let [site (d/entity more [:place/id id])]
        (is (land/covers? more
                          :joan
                          (land/field-bounds (:place/position site))))))
    (is (= 12 (fields (week db :joan :field 20))))
    (is (= 12 (fields (week db :joan :idle 80))))))

(deftest field-expansion-waits-for-room-for-all-four
  (let [db (d/db-with (town/initial-town)
                      [{:household/id :joan, :household/land [[10 50 34 58]]}])
        waiting (week db :joan :field 80)
        granted (town/grant waiting :joan [34 50 42 58])
        working
          (growth/record-time granted (citizen granted :joan) 700 800 :busy)
        expanded (growth/finish-day working 800)
        history #(:household/workdays (d/entity % [:household/id :joan]))]
    (is (= 12 (count (:citizen/fields (citizen waiting :joan)))))
    (is (= 7 (count (history waiting))))
    (is (= 16 (count (:citizen/fields (citizen expanded :joan)))))
    (is (empty? (history expanded)))))

(deftest only-the-most-blocked-farmer-receives-the-four-new-fields
  (let [db (town/settle (town/initial-town) [20 20 100 100] :farmer 2)
        expanded (week db :settlement-1-2 :field 80)]
    (is (= [12 16]
           (mapv #(count (:citizen/fields (citizen expanded %)))
             [:settlement-1-1 :settlement-1-2])))))

(deftest field-expansion-can-fit-a-row-below-the-west-rock
  (let [db (d/db-with (town/initial-town)
                      [{:household/id :joan, :household/land [[29 21 61 33]]}])
        expanded (week db :joan :field 80)]
    (is (= 16 (count (:citizen/fields (citizen expanded :joan)))))))

(deftest household-and-workstation-contention
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/inventory {:thread 6, :salad 4800},
                        :citizen/costs {:thread 30}}
                       {:citizen/id :hugh,
                        :citizen/action {:kind :craft,
                                         :good :cloth,
                                         :workstation :alice-loom,
                                         :complete-ms 3600000}}])
        away (d/db-with db
                        [{:citizen/id :alice, :citizen/position [100.0 100.0]}])
        _ (is (nil? (economy/blocked-station away (citizen away :alice))))
        db (demand/sale db :alice :cloth 4)
        larger (week db :alice :loom 25)]
    (is (= :loom (economy/blocked-station db (citizen db :alice))))
    (is (nil? (economy/missing-workstation db (citizen db :alice))))
    (is (= #{:loom}
           (:household/needs (d/entity larger [:household/id :alice]))))))

(deftest expanding-workspace-resets-demand
  (let [db (week (town/initial-town) :alice :loom 30)
        shell (household/expansion-site db :alice-home)
        db (buildings/install db :alice-home :studio shell)
        spot
          (household/object-site db (d/entity db [:household/id :alice]) :loom)
        db (d/db-with db
                      [{:citizen/id :hugh, :citizen/position [100.0 100.0]}
                       {:citizen/id :alice,
                        :citizen/position (room/inner-door
                                            (household/room-at db spot))}])
        done (town/add-object db :alice :extra-loom :loom spot)]
    (is (get-in (citizen done :alice) [:citizen/discovered-places :extra-loom]))
    (is (nil? (get-in (citizen done :hugh)
                      [:citizen/discovered-places :extra-loom])))
    (is (= :studio (:id (household/room-at done spot))))
    (is (empty? (:household/workdays (d/entity done [:household/id :alice]))))
    (is (empty? (:household/needs (d/entity done [:household/id :alice]))))))

(deftest a-field-shortage-can-be-for-home-use
  (let [field
          {:at 0, :growth 0, :crop :potatoes, :weeded? false, :water 172800000}
        db (town/initial-town)
        well (first (filter #(= :chapel-well (:id %)) (town/places db)))
        section (get-in (citizen db :joan) [:citizen/fields :joan-section-1])
        ready (d/db-with db
                         [{:citizen/id :joan,
                           :citizen/inventory {:salad 4800},
                           :citizen/hydration [900 0],
                           :citizen/position (:position well),
                           :citizen/discovered-places {:chapel-well well},
                           :citizen/fields {:joan-section-1 (assoc section
                                                              :state field)}}
                          {:place/id :joan-section-1, :field/state field}])
        taxed (town/set-policy ready [:household :joan] :revenue {:rate 100})
        activity #(get-in (citizen (town/advance % 1000) :joan)
                          [:citizen/capacity :activity])]
    (is (= :field (activity ready)))
    (is (= :field (activity taxed)))
    (is (= :idle
           (activity (d/db-with taxed
                                [{:citizen/id :joan,
                                  :citizen/inventory {:salad 12000}}]))))))

(deftest an-expanded-workshop-upgrades-once-before-adding-ordinary-capacity
  (let [db (week (town/expanded-town 4) :alice :loom 25)
        h #(d/entity % [:household/id :alice])
        site (household/object-site db (h db) :improved-loom)
        installed (town/add-object db :alice :fast-loom :improved-loom site)
        ready (d/db-with installed
                         [{:citizen/id :alice, :citizen/inventory {:thread 6}}])
        job (economy/craft-location ready (citizen ready :alice) :cloth)
        ready (d/db-with ready
                         [{:citizen/id :alice,
                           :citizen/position (:position job)}])
        [started _] (economy/step ready (citizen ready :alice) job 0 100 nil)]
    (is (= #{:improved-loom} (:household/needs (h db))))
    (is (= :fast-loom (:workstation job)))
    (is (= 2700000
           (get-in (citizen started :alice) [:citizen/action :complete-ms])))
    (is (= #{:loom} (:household/needs (h (week installed :alice :loom 25)))))))
