(ns learning-lord.town.company-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.needs :as needs]))

(defn- pair
  []
  (d/db-with (town/initial-town :exploration)
             (for [[id x debt] [[:joan 90.0 130000.0] [:will 91.0 0.0]]]
               {:citizen/id id,
                :citizen/position [x 144.0],
                :citizen/discovered-places {},
                :citizen/traits {:extraversion 0.5},
                :citizen/needs (assoc (needs/current {} 0) :social-ms debt),
                :citizen/inventory {:roots 4800},
                :citizen/hydration [900 0]})))

(defn- company [db id] (:company (town/inspect-citizen db id)))

(deftest spending-time-together-without-a-topic
  (let [before (town/advance (pair) 299999)
        joined (town/advance before 1)
        continuing (town/advance joined 5001)
        finished (town/advance continuing 129999)]
    (is (nil? (company before :will)))
    (is (= :joan (:partner (company joined :will))))
    (is (= :will (:partner (company continuing :joan))))
    (is (empty? (town/conversations finished :joan)))
    (doseq [[id partner] [[:joan :will] [:will :joan]]]
      (is (nil? (company finished id)))
      (is (= 135000
             (get-in (town/inspect-citizen finished id)
                     [:motivation :exposure-ms [:person partner]])))
      (is (zero? (get-in (town/inspect-citizen finished id)
                         [:motivation :social-ms]))))))

(deftest either-person-can-break-off
  (let [joined (town/advance (pair) 315000)]
    (doseq [id [:will :joan]]
      (let [apart (town/advance (town/make-thirsty joined id) 1)]
        (is (nil? (company apart :joan)))
        (is (nil? (company apart :will)))))))

(deftest a-citizen-can-decline-company-for-a-preferred-walk
  (let [ready (d/db-with (pair)
                         [{:citizen/id :will,
                           :citizen/traits {:openness 1.0, :extraversion 0.5},
                           :citizen/needs (assoc (needs/current {} 0)
                                            :boredom 100.0),
                           :citizen/discovered-places
                             {:south-tree {:id :south-tree,
                                           :kind :tree,
                                           :position [120.0 228.0]}}}])
        after (town/advance ready 300001)]
    (is (nil? (company after :joan)))
    (is (= :walk
           (get-in (town/inspect-citizen after :will) [:leisure :kind])))))

(deftest off-grid-choices-have-the-same-engagement
  (let [db (d/db-with (pair) [{:town/id :town, :town/time-ms 13}])
        fast (town/advance db 400000)
        normal (nth (iterate town/tick db) 4000)]
    (doseq [id [:will :joan]]
      (is (= (get-in (town/inspect-citizen fast id) [:motivation :exposure-ms])
             (get-in (town/inspect-citizen normal id)
                     [:motivation :exposure-ms])))
      (is (= (company fast id) (company normal id))))))
