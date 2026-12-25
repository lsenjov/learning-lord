(ns learning-lord.town.personality-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.personality :as personality]))

(deftest seeded-traits-are-stable-and-personal
  (let [first-traits (personality/traits 42 :alice)
        other (personality/traits 42 :bob)]
    (is (= first-traits (personality/traits 42 :alice)))
    (is (not= first-traits other))
    (is (not= first-traits (personality/traits 43 :alice)))
    (is (= (set personality/trait-names) (set (keys first-traits))))
    (is (every? #(<= 0 % 1) (vals first-traits)))
    (is (= (zipmap personality/trait-names (repeat 0.5))
           (personality/traits {})))))

(deftest residents-and-arrivals-share-the-town-seed
  (let [db (town/initial-town :households 42)
        settled (town/settle db [20.0 20.0 100.0 100.0] :weaver 2)
        legacy (d/db-with settled
                          [[:db/retract [:citizen/id :alice] :citizen/traits]])]
    (doseq [{:keys [name]} (town/peasants settled)]
      (is (= (personality/traits 42 name)
             (:traits (town/inspect-citizen settled name)))))
    (is (= (personality/traits {})
           (:traits (town/inspect-citizen legacy :alice))))))
