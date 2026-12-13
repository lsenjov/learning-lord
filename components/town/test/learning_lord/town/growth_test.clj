(ns learning-lord.town.growth-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.growth :as growth]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.land :as land]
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
        [id] (remove (set (keys (:citizen/fields (citizen db :joan))))
               (keys (:citizen/fields (citizen more :joan))))
        site (d/entity more [:place/id id])]
    (is (= 13 (fields more)))
    (is (land/covers? more :joan (land/field-bounds (:place/position site))))
    (is (= 12 (fields (week db :joan :field 20))))
    (is (= 12 (fields (week db :joan :idle 80))))
    (is (= 12
           (fields (week (d/db-with db
                                    [{:household/id :joan,
                                      :household/land [[81 138 91 145]]}])
                         :joan
                         :field
                         80))))))

(deftest household-and-workstation-contention
  (let [db (d/db-with (town/initial-town)
                      [{:citizen/id :alice,
                        :citizen/inventory {:thread 6, :roots 4800},
                        :citizen/costs {:thread 30}}
                       {:citizen/id :hugh,
                        :citizen/action {:kind :craft,
                                         :good :cloth,
                                         :workstation :alice-loom,
                                         :complete-ms 3600000}}])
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
        done (town/add-object db :alice :extra-loom :loom spot)]
    (is (= :studio (:id (household/room-at done spot))))
    (is (empty? (:household/workdays (d/entity done [:household/id :alice]))))
    (is (empty? (:household/needs (d/entity done [:household/id :alice]))))))

(deftest idle-farmers-only-need-more-land-when-another-crop-would-pay
  (let [field
          {:at 0, :growth 0, :crop :potatoes, :weeded? false, :water 172800000}
        well {:id :chapel-well, :kind :well, :position [274.0 138.0]}
        ready (d/db-with (town/initial-town)
                         [{:citizen/id :joan,
                           :citizen/inventory {:roots 4800},
                           :citizen/hydration [900 0],
                           :citizen/position (:position well),
                           :citizen/discovered-places {:chapel-well well},
                           :citizen/fields {:joan-section-1 {:position [78.0
                                                                        128.0],
                                                             :state field}}}
                          {:place/id :joan-section-1, :field/state field}])
        taxed (town/set-policy ready [:household :joan] :revenue {:rate 100})
        activity #(get-in (citizen (town/advance % 1000) :joan)
                          [:citizen/capacity :activity])]
    (is (= :field (activity ready)))
    (is (= :idle (activity taxed)))))
