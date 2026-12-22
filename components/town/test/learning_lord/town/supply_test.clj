(ns learning-lord.town.supply-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.supply :as supply]
            [learning-lord.town.tax :as tax]))

(defn- irrigated
  []
  (let [db (town/initial-town :farming)
        well (first (filter #(= :chapel-well (:id %)) (town/places db)))]
    (d/db-with db
               [{:citizen/id :joan,
                 :citizen/discovered-places {:chapel-well well}}])))

(deftest forecast-pools-household-stock-once-and-includes-standing-crops
  (let [db (irrigated)
        citizen (d/entity db [:citizen/id :joan])
        members (household/members db (:citizen/household citizen))
        section [:place/id :joan-section-1]
        state {:crop :potatoes, :at 0, :growth 0, :water 0, :weeded? true}
        db (d/db-with db
                      [{:db/id (:db/id citizen),
                        :citizen/inventory {:roots 50},
                        :citizen/fields {:field {:state state}}}
                       {:db/id section, :field/state state}])
        citizen (d/entity db (:db/id citizen))
        members (household/members db (:citizen/household citizen))
        result (supply/forecast db citizen members 0)]
    (is (= (+ 50
              (get (household/storage-total db citizen :chest/inventory)
                   :roots
                   0))
           (get-in result [:expected :roots])))
    (is (= 3000 (get-in result [:expected :potatoes])))
    (is (nil? (get-in result [:tomorrow :potatoes])))))

(deftest forecast-includes-sowing-in-progress-in-the-farm-window
  (let [db (irrigated)
        citizen (d/entity db [:citizen/id :joan])
        member-id (:db/id citizen)
        db (d/db-with db
                      [{:db/id member-id,
                        :citizen/action {:kind :farm,
                                         :job :sow,
                                         :section :joan-section-1,
                                         :crop :onions,
                                         :complete-ms farming/hour-ms}}])
        citizen (d/entity db member-id)
        members (household/members db (:citizen/household citizen))
        result (supply/forecast db citizen members 0)]
    (is (= 6000 (get-in result [:expected :onions])))
    (is (nil? (get-in result [:tomorrow :onions])))))

(deftest forecast-carries-output-tax-between-household-batches
  (let [db (irrigated)
        citizen (d/entity db [:citizen/id :joan])
        member-id (:db/id citizen)
        db (tax/set-policy db
                           [:household :joan]
                           :socage
                           {:rate 50, :goods #{:potatoes}})
        db (d/db-with db
                      [{:db/id member-id,
                        :citizen/action {:kind :farm,
                                         :job :sow,
                                         :section :joan-section-1,
                                         :crop :potatoes,
                                         :complete-ms farming/hour-ms}}])
        citizen (d/entity db member-id)
        members (household/members db (:citizen/household citizen))
        result (supply/forecast db citizen members 0)]
    (is (= 1500 (get-in result [:expected :potatoes])))
    (is (= 0 (get-in result [:carry :potatoes])))))

(deftest dry-crops-need-a-known-water-source
  (let [state {:crop :flax,
               :at 0,
               :growth (* 48 farming/hour-ms),
               :water 0,
               :weeded? true}
        crop {:citizen/id :joan, :citizen/fields {:plot {:state state}}}
        forecast (fn [town]
                   (let [db (d/db-with town [crop])
                         c (d/entity db [:citizen/id :joan])]
                     (supply/forecast db c [c] (* 72 farming/hour-ms))))]
    (is (nil? (get-in (forecast (d/db-with (irrigated)
                                           [{:citizen/id :joan,
                                             :citizen/discovered-places {}}]))
                      [:expected :flax])))
    (let [dry (forecast (irrigated))]
      (is (nil? (get-in dry [:tomorrow :flax])))
      (is (= 1000 (get-in dry [:expected :flax]))))
    (let [db (d/db-with (irrigated)
                        [(assoc-in crop
                           [:citizen/fields :plot :state :growth]
                           (* 52 farming/hour-ms))])
          c (d/entity db [:citizen/id :joan])]
      (is (= 1000
             (get-in (supply/forecast db c [c] (* 72 farming/hour-ms))
                     [:tomorrow :flax]))))))

(deftest shared-supply-counts-paid-and-in-progress-goods-once
  (let [db (-> (town/initial-town)
               (tax/set-policy [:household :alice]
                               :socage
                               {:rate 50, :goods #{:thread}})
               (d/db-with
                 [{:citizen/id :alice,
                   :citizen/inventory {:thread 2},
                   :citizen/action
                     {:kind :craft, :good :thread, :complete-ms 100}}
                  {:citizen/id :hugh,
                   :citizen/inventory {:thread 3},
                   :citizen/action {:kind :collect, :good :thread, :quantity 5}}
                  {:place/id :alice-chest, :chest/inventory {:thread 7}}]))
        forecast (fn [db]
                   (supply/forecast db
                                    (d/entity db [:citizen/id :alice])
                                    (household/members db :alice)
                                    0))
        complete (d/db-with db
                            [[:db/retract [:citizen/id :hugh] :citizen/action]
                             {:citizen/id :hugh,
                              :citizen/inventory {:thread 8}}])]
    (is (= 20
           (get-in (forecast db) [:tomorrow :thread])
           (get-in (forecast complete) [:tomorrow :thread])))
    (is (= 1/2 (get-in (forecast db) [:carry :thread])))))
