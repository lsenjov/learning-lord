(ns learning-lord.town.settlement-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.household :as household]
            [learning-lord.town.land :as land]
            [learning-lord.town.settlement :as settlement]
            [learning-lord.town.simulation :as sim]))

(defn- person [town id] (d/entity town [:citizen/id id]))
(defn- site [] [20.0 20.0 100.0 100.0])

(deftest settle-creates-a-furnished-household-and-workstations
  (doseq [[profession expected-workplace]
            [[:weaver :loom] [:woodcutter :sawbench] [:tailor nil]]]
    (let [town (settlement/settle (sim/initial-town) (site) profession 2)
          residents (household/members town :settlement-1)
          fixtures (map #(d/entity town (:e %))
                     (d/datoms town :aevt :fixture/home))
          places (map #(d/entity town (:e %))
                   (d/datoms town :aevt :place/owner))]
      (is (= 2 (count residents)))
      (is (every? #(= profession (:citizen/profession %)) residents))
      (is (every? #(= :settlement-1 (:citizen/household %)) residents))
      (is (= (site) (first (get (land/grants town) :settlement-1))))
      (is (= 3000
             (:household/coins (d/entity town [:household/id :settlement-1]))))
      (is (= #{:bed :chest :table :chair}
             (set (filter #{:bed :chest :table :chair}
                    (map :place/kind
                      (filter #(= :settlement-1-home (:fixture/home %))
                        fixtures))))))
      (is (= expected-workplace
             (some #(when (and (= :settlement-1 (:place/owner %))
                               (#{:loom :sawbench} (:place/kind %)))
                      (:place/kind %))
                   places)))
      (is (every? #(and (= {:roots 8000, :berries 8000} (:citizen/inventory %))
                        (= (* 15 24 60 60 1000) (:citizen/clothing-until-ms %)))
                  residents)))))

(deftest farmers-get-one-distinct-starter-field-each
  (let [town (settlement/settle (sim/initial-town)
                                [20.0 20.0 100.0 100.0]
                                :farmer
                                2)
        residents (household/members town :settlement-1)
        fields (mapcat (comp keys :citizen/fields) residents)]
    (is (= 2 (count fields)))
    (is (= 2 (count (set fields))))
    (is (every? #(= :field (:place/kind (d/entity town [:place/id %])))
                fields))))

(deftest invalid-professions-sites-and-member-counts-fail
  (let [town (sim/initial-town)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (settlement/settle town [0 0 10 10] :smith 1)))
    (is (thrown? clojure.lang.ExceptionInfo
                 (settlement/settle town [0 0 10 10] :farmer 1)))
    (is (thrown? clojure.lang.ExceptionInfo
                 (settlement/settle town [20 20 100 100] :tailor 0)))
    (let [first (settlement/settle town [20 20 100 100] :tailor 1)]
      (is (thrown? clojure.lang.ExceptionInfo
                   (settlement/settle first [20 20 100 100] :tailor 1))))))

(deftest new-resident-dates-use-current-time
  (let [time (* 10 24 60 60 1000)
        town (d/db-with (sim/initial-town)
                        [[:db/add [:town/id :town] :town/time-ms time]])
        settled (settlement/settle town [20 20 100 100] :farmer 1)
        citizen (person settled :settlement-1-1)
        field-id (first (keys (:citizen/fields citizen)))
        field (d/entity settled [:place/id field-id])]
    (is (= [300 time] (:citizen/hydration citizen)))
    (is (= (+ time (* 15 24 60 60 1000)) (:citizen/clothing-until-ms citizen)))
    (is (= time (:at (:field/state field))))))

(deftest a-new-household-can-start-work-without-overwriting-an-existing-one
  (let [db (sim/initial-town)
        db (settlement/settle db [20 20 100 100] :weaver 2)
        db (settlement/settle db [115 20 190 100] :tailor 1)
        later (sim/advance db 1000)]
    (is (= 2 (count (household/members later :settlement-1))))
    (is (= :tailor
           (:household/profession (d/entity later
                                            [:household/id :settlement-2]))))
    (is (thrown? clojure.lang.ExceptionInfo
                 (settlement/settle db [380 100 440 140] :farmer 100000000)))))

(deftest site-respects-existing-field-edges
  (is (thrown? clojure.lang.ExceptionInfo
               (settlement/settle (sim/initial-town :economy)
                                  [69 108 78 115]
                                  :tailor
                                  1))))
