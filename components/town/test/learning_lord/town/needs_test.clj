(ns learning-lord.town.needs-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.needs :as needs]))

(def hour 3600000)

(defn- start
  [citizen time activity partners]
  (assoc citizen
    :citizen/needs (needs/transition citizen time activity partners false)))

(deftest stimulation-is-bounded-and-concurrent
  (let [solo (needs/expected {} 0 :cloth #{} hour)
        concurrent (needs/expected {} 0 :cloth #{:a :b} hour)]
    (is (< 0.0 solo concurrent 1.0))
    (is (< (abs (- (* 4 (Math/log 1.25)) solo)) 1.0e-10))
    (is (< (abs (- concurrent 0.8 (* 2 (- solo 0.8)))) 1.0e-10))))

(deftest splitting-at-and-around-the-boredom-minimum
  (doseq [partners [#{} #{:a} #{:a :b}]]
    (let [worker {:citizen/activity-experience {:bowl (* 200 hour)}}
          active (start worker 0 :bowl partners)
          end (* (if (seq partners) 24 10) hour)
          whole (needs/current active end)
          split (reduce (fn [c t] (assoc c :citizen/needs (needs/current c t)))
                  active
                  (range 33031 end 319111))
          pieces (needs/current split end)]
      (is (pos? (:boredom whole)))
      (is (< (abs (- (:boredom whole) (:boredom pieces))) 1.0e-8))
      (is (= (:exposure-ms pieces) (:exposure-ms whole)))
      (is (= (:social-ms pieces) (:social-ms whole))))))

(deftest returning-to-a-recipe-retains-its-exposure
  (let [worker {:citizen/activity-experience {:bowl (* 200 hour),
                                              :water-jug (* 200 hour)}}
        bowls (start worker 0 :bowl #{})
        jugs (start bowls (* 2 hour) :water-jug #{})
        again (start jugs (* 4 hour) :bowl #{})]
    (is (= 0.5 (:stimulation (needs/current again (* 4 hour)))))
    (is (= 1.0 (:stimulation (needs/current jugs (* 2 hour)))))
    (is (= 240000.0 (:social-ms (needs/current again (* 4 hour)))))
    (is (nil? (needs/transition again (* 5 hour) :bowl #{} false)))))
