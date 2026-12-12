(ns learning-lord.town.land-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.land :as land]
            [learning-lord.town.household :as household]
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
    (doseq [id [:joan :will]]
      (is (land/covers? town
                        id
                        (let [section (d/entity town
                                                [:place/id
                                                 (keyword (str (name id)
                                                               "-section-1"))])
                              [x y] (:place/position section)]
                          [(- x 4) (- y 4) (+ x 4) (+ y 4)]))))
    (is (land/covers? town :agnes [366 68 368 70]))
    (is (land/covers? town :alice [227 125 229 127]))
    (is (land/free? town [0 0 1 1]))
    (is (not (land/free? town [60 110 61 111])))
    (is (not (land/free? town [503 287 505 289])))))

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
                           :household/land [[222 98 234 106]]}])
        more (land/grant small :alice [222 92 234 98])]
    (is (nil? (household/expansion-site small :alice-home)))
    (is (some? (household/expansion-site more :alice-home)))
    (is (not (land/buildable? town :joan [73 106 75 110])))))
