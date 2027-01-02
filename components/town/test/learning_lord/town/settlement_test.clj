(ns learning-lord.town.settlement-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.household :as household]
            [learning-lord.town.land :as land]
            [learning-lord.town.settlement :as settlement]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.navigation :as navigation]))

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
      (is (every? #(and (= {:roots 7200, :berries 7200, :salad 1200}
                           (:citizen/inventory %))
                        (= (* 15 24 60 60 1000) (:citizen/clothing-until-ms %)))
                  residents)))))

(deftest farmers-get-twelve-distinct-starter-fields-each
  (let [town (settlement/settle (sim/initial-town) (site) :farmer 2)
        residents (household/members town :settlement-1)
        fields (mapcat :citizen/fields residents)
        bounds (mapv #(land/field-bounds (:position (val %))) fields)]
    (is (= [12 12] (mapv (comp count :citizen/fields) residents)))
    (is (= 24 (count (set (map key fields)))))
    (is (every? (fn [[id {:keys [position]}]]
                  (let [field (d/entity town [:place/id id])]
                    (and (= :field (:place/kind field))
                         (= :settlement-1 (:field/owner field))
                         (= position (:place/position field)))))
                fields))
    (is (every? #(land/covers? town :settlement-1 %) bounds))
    (is (not-any? true?
                  (for [i (range (count bounds))
                        j (range i)]
                    (land/overlaps? (bounds i) (bounds j)))))))

(deftest settlement-needs-room-for-every-farmers-fields
  (let [db (sim/initial-town)
        plot [20 40 60 80]]
    (is (settlement/settle db plot :farmer 1))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo
                          #"12"
                          (settlement/settle db plot :farmer 2)))))

(deftest starter-fields-can-fit-below-the-west-rock
  (doseq [[right farmers] [[61 1] [109 2]]]
    (let [db (settlement/settle (sim/initial-town)
                                [5 21 right 41]
                                :farmer
                                farmers)
          fields (mapcat (comp vals :citizen/fields)
                   (household/members db :settlement-1))]
      (is (= (* 12 farmers) (count fields)))
      (is (not-any? #(land/overlaps? [47 23 49 25]
                                     (land/field-bounds (:position %)))
                    fields)))))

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

(deftest settlement-only-advances-to-the-incoming-trades-stage
  (let [db (settlement/expanded 1)
        stage #(-> (settlement/settle db (site) % 1)
                   (d/entity [:town/id :town])
                   :town/expansion)]
    (is (= 1 (stage :farmer)))
    (is (= 2 (stage :cook)))
    (is (= 4 (stage :blacksmith)))))

(deftest expanded-towns-have-one-ordinary-ruler
  (doseq [stage (range 5)]
    (let [db (settlement/expanded stage)
          ruler (person db household/estate-id)]
      (is (= 1 (count (household/members db household/estate-id))))
      (is (= :lord (:citizen/profession ruler)))
      (is (= household/estate-id (:citizen/id ruler)))
      (is (= #{:forage :water :gather-firewood :salad :roasted-vegetables}
             (knowledge/known ruler)))))
  (let [db (settlement/expanded 4)
        ruler (person db household/estate-id)
        home (d/entity db [:place/id :lord-home])]
    (is (= 10000
           (:household/coins (d/entity db
                                       [:household/id household/estate-id]))))
    (is (= [620 460 658 520]
           (first (get (land/grants db) household/estate-id))))
    (is (= [8.0 6.0]
           (let [[left top right bottom] (:bounds (:home/room home))]
             [(- right left) (- bottom top)])))
    (is (= {:roots 7200, :berries 7200, :salad 1200}
           (:citizen/inventory ruler)))
    (is (= #{:bed :chest :table :chair}
           (set (map :kind (:fixtures (household/room-layout db :lord-home))))))
    (is (navigation/route (household/room-geometry db)
                          (:citizen/position ruler)
                          (:door (:home/room home))))
    (is (every? #(navigation/route (household/room-geometry db)
                                   (:citizen/position ruler)
                                   (:place/position (d/entity db
                                                              [:place/id %])))
                [:north-well :east-well]))
    (is (thrown? clojure.lang.ExceptionInfo
                 (settlement/settle db [620 460 658 520] :tailor 1)))
    (let [needs-bed (d/db-with db
                               [{:household/id household/estate-id,
                                 :household/needs-bed? true}])
          ruler (person needs-bed household/estate-id)]
      (is (= [:bed] (household/needs (household/purse needs-bed ruler))))
      (is (some? (#'construction/available-offer
                  needs-bed
                  (household/known-purse needs-bed ruler)
                  ruler)))
      (is (identical? needs-bed (construction/commission needs-bed ruler 0))))))

(deftest ordinary-settlements-do-not-create-a-ruler
  (let [db (settlement/settle (sim/initial-town) (site) :tailor 1)]
    (is (nil? (d/entity db [:citizen/id household/estate-id])))
    (is (thrown? clojure.lang.ExceptionInfo
                 (settlement/settle (sim/initial-town) (site) :lord 1)))))
