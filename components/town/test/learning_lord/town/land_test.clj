(ns learning-lord.town.land-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.land :as land]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.simulation :as sim]
            [learning-lord.town.world :as world]))

(defn- town-with-household
  []
  (d/db-with (world/initial-town :exploration (fn [& _] {}) 300 86400000)
             [{:household/id :test, :household/coins 100}]))

(deftest grants-validate-and-cover-land
  (let [town (land/grant (town-with-household) :test [10 10 20 20])]
    (is (= {:test [[10 10 20 20]]} (land/grants town)))
    (is (land/covers? town :test [11 11 19 19]))
    (is (land/free? town [20 10 30 20]))
    (is (not (land/free? town [19 19 21 21])))
    (is (not (land/covers? town :test [19 19 21 21])))
    (is (thrown? clojure.lang.ExceptionInfo
                 (land/grant town :unknown [30 30 40 40])))
    (is (thrown? clojure.lang.ExceptionInfo
                 (land/grant town :test [19 19 25 25])))
    (is (thrown? clojure.lang.ExceptionInfo
                 (land/grant town :test [-1 10 2 20])))))

(deftest managed-households-receive-property-containing-existing-assets
  (let [town (world/initial-town :households (fn [& _] {}) 300 86400000)
        grants (land/grants town)]
    (is (= #{:joan :will :alice :edith :robert :thomas :agnes}
           (set (keys grants))))
    (doseq [{:keys [owner bounds]} (household/room-layouts town)]
      (is (land/covers? town owner bounds)))
    (doseq [{:keys [e v]} (d/datoms town :aevt :field/owner)]
      (is (land/covers? town
                        v
                        (land/field-bounds (:place/position (d/entity town
                                                                      e))))))
    (is (land/covers? town :agnes [607 959 609 961]))
    (is (land/covers? town :alice [540 530 542 532]))
    (is (land/free? town [0 0 1 1]))
    (is (not (land/free? town [130 516 131 517])))
    (is (not (land/free? town [1151 1055 1153 1057])))))

(deftest outlying-homes-are-five-minutes-from-the-centre
  (let [town (sim/initial-town)
        rooms (household/room-geometry town)
        centre [576.0 550.0]
        places (sim/places town)
        wells (filter #(= :well (:kind %)) places)
        forest (first (filter #(= :forest (:kind %)) places))
        route #(navigation/path-distance rooms %1 %2)]
    (is (= [1152.0 1056.0] (sim/dimensions town)))
    (is (land/free? town [575 549 577 551]))
    (is (= 2 (count wells)))
    (is (every? :has-water? wells))
    (is (= [576.0 1005.0] (:position forest)))
    (is (= 24 (count (d/datoms town :aevt :field/owner))))
    (doseq [{:keys [name position]} (sim/peasants town)]
      (when (#{:joan :will :agnes} name)
        (is (<= 298.0 (/ (route position centre) 1.4) 302.0) name))
      (doseq [place (conj wells forest)]
        (is (Double/isFinite (route position (:position place)))
            [name (:id place)])))))

(deftest adjoining-grants-cover-the-whole-footprint
  (let [town (-> (town-with-household)
                 (land/grant :test [10 10 20 20])
                 (land/grant :test [20 11 30 20]))]
    (is (land/covers? town :test [15 12 25 19]))
    (is (not (land/covers? town :test [15 10 25 19])))))

(deftest a-home-can-expand-only-on-its-own-land
  (let [town (world/initial-town :households (fn [& _] {}) 300 86400000)
        small (d/db-with town
                         [{:household/id :alice,
                           :household/land [[535 503 547 511]]}])
        more (land/grant small :alice [535 497 547 503])]
    (is (nil? (household/expansion-site small :alice-home)))
    (is (some? (household/expansion-site more :alice-home)))
    (is (not (land/buildable? town :joan [143 512 145 516])))))
