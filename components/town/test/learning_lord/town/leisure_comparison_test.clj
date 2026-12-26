(ns learning-lord.town.leisure-comparison-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.files :as files]
            [learning-lord.town.interface :as town]
            [learning-lord.town.leisure :as leisure]
            [learning-lord.town.needs :as needs])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def hour 3600000)

(defn- work
  [citizen t activity partners]
  (assoc citizen
    :citizen/needs (needs/transition citizen t activity partners false)))

(deftest same-work-different-histories
  (let [expert {:citizen/activity-experience {:bowl (* 200 hour),
                                              :water-jug (* 200 hour)}}
        repeated (work expert 0 :bowl #{})
        novice (work {} 0 :bowl #{})
        varied (work repeated (* 4 hour) :water-jug #{})
        company (work expert 0 :bowl #{:will})
        at-end #(needs/current % (* 8 hour))]
    (is (> (:boredom (at-end repeated)) (:boredom (at-end varied))))
    (is (> (:stimulation (at-end novice)) (:stimulation (at-end repeated))))
    (is (zero? (:boredom (at-end novice))))
    (is (= needs/max-social-ms (:social-ms (at-end novice))))
    (is (zero? (:social-ms (at-end company))))
    (is (< (:stimulation (at-end company)) 0.5))
    (is (zero? (:social-ms (needs/current company (* 24 hour)))))
    (is (pos? (:boredom (needs/current company (* 24 hour)))))))

(deftest matched-traits-across-repeated-opportunities
  (let [choices [{:kind :stay} {:kind :visit, :place :square, :travel-ms 60000}]
        results (fn [extra open passive]
                  (let [traits {:openness open,
                                :extraversion extra,
                                :agreeableness passive,
                                :neuroticism passive,
                                :conscientiousness passive}
                        subject (work {:citizen/traits traits} 0 :bowl #{})]
                    (mapv #(leisure/choose subject (* % hour) choices)
                      [1 2 3 4])))]
    (doseq [extra [0.0 0.5 1.0]
            open [0.0 0.5 1.0]]
      (is (= (results extra open 0.0) (results extra open 1.0))))
    (let [visits (fn [e o]
                   (count (filter #(= :visit (:kind %)) (results e o 0.5))))]
      (is (< (visits 0.0 1.0) (visits 1.0 1.0)))
      (is (< (visits 1.0 0.0) (visits 1.0 1.0))))))

(deftest export-keeps-new-arrivals-and-open-intervals
  (let [path (Files/createTempFile "motivation"
                                   ".edn"
                                   (make-array FileAttribute 0))
        db (-> (town/initial-town :households 777)
               (town/settle [20.0 20.0 100.0 100.0] :weaver 2)
               (town/advance 1000))
        inspect (fn [db]
                  (into {}
                        (for [{:keys [name]} (town/peasants db)]
                          [name
                           (select-keys (town/inspect-citizen db name)
                                        [:traits :activity-experience
                                         :motivation])])))]
    (try (with-redefs [files/workspace-path (constantly path)]
           (town/dump-town! db))
         (let [{:keys [schema datoms]} (edn/read-string (slurp (.toFile path)))
               restored (d/init-db (map #(apply d/datom %) datoms) schema)]
           (is (= 10 (count (inspect restored))))
           (is (= (inspect db) (inspect restored)))
           (is (= (inspect (town/advance db 2000))
                  (inspect (town/advance restored 2000)))))
         (finally (Files/deleteIfExists path)))))
