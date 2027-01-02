(ns learning-lord.town.names-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.names :as names]))

(defn- citizen-values
  [db attr]
  (into {}
        (for [{:keys [e v]} (d/datoms db :aevt :citizen/id)]
          [v (attr (d/entity db e))])))

(deftest title-and-legacy-labels
  (let [db (town/expanded-town 0 27 811)
        legacy (d/db-with db
                          [[:db/retract [:citizen/id :joan] :citizen/name]
                           [:db/retract [:household/id :joan]
                            :household/name]])]
    (is (= "Lord" (town/citizen-name db :lord)))
    (is (= "Lord" (town/household-name db :lord)))
    (is (= "Joan" (town/citizen-name legacy :joan)))
    (is (= "Joan" (town/household-name legacy :joan)))
    (is (nil? (town/citizen-name db nil)))
    (is (nil? (town/household-name db nil)))))

(deftest starting-households-share-surnames
  (let [db (town/expanded-town 1 9 52)]
    (doseq [[owner partner] [[:alice :hugh] [:margaret :walter]]]
      (let [surname (:household/name (d/entity db [:household/id owner]))
            full-names (mapv #(town/citizen-name db %) [owner partner])]
        (is (seq surname))
        (is (= surname (town/household-name db owner)))
        (is (apply distinct? full-names))
        (is (every? #(str/ends-with? % (str " " surname)) full-names))))))

(deftest naming-seed-is-independent-of-traits
  (let [a (town/initial-town :households 9 52)
        b (town/initial-town :households 9 811)
        same (town/initial-town :households 9 52)]
    (is (= (citizen-values a :citizen/name)
           (citizen-values same :citizen/name)))
    (is (not= (citizen-values a :citizen/name)
              (citizen-values b :citizen/name)))
    (is (= (citizen-values a :citizen/traits)
           (citizen-values b :citizen/traits)))))

(deftest exploration-does-not-create-households
  (let [db (town/initial-town :exploration 5 99)]
    (is (every? seq (vals (citizen-values db :citizen/name))))
    (is (empty? (d/datoms db :aevt :household/id)))))

(deftest later-settlements-store-names
  (let [db (town/settle (town/initial-town :households 3 18)
                        [20.0 20.0 100.0 100.0]
                        :tailor
                        town/max-members)
        surname (town/household-name db :settlement-1)
        residents (for [{:keys [e v]} (d/datoms db :aevt :citizen/household)
                        :when (= :settlement-1 v)]
                    (:citizen/name (d/entity db e)))]
    (is (= town/max-members (count (set residents))))
    (is (every? #(str/ends-with? % (str " " surname)) residents))))

(deftest exhausted-lists-allow-repeats
  (with-redefs-fn {#'names/male ["Adam"],
                   #'names/female ["Eve"],
                   #'names/surnames ["Smith"]}
    #(let [db (town/initial-town :households)]
       (is (= #{"Adam Smith" "Eve Smith"}
              (set (vals (citizen-values db :citizen/name))))))))

(deftest landmarks-use-current-names
  (let [db (town/initial-town :economy)
        surname (town/household-name db :joan)
        explorer (town/initial-town :exploration)
        legacy (d/db-with explorer
                          [[:db/retract [:citizen/id :joan] :citizen/name]])]
    (is (= (str surname "'s home") (town/place-name db :joan-home)))
    (is (= (str surname " field") (town/place-name db :joan-section-1)))
    (is (= (str (town/citizen-name explorer :joan) "'s home")
           (town/place-name explorer :joan-home)))
    (is (= "Joan's home" (town/place-name legacy :joan-home)))
    (is (= "Chapel well" (town/place-name db :chapel-well)))))

(deftest reuse-surnames-before-repeating-full-names
  (with-redefs-fn {#'names/male ["Adam" "John"],
                   #'names/female ["Ann" "Eve"],
                   #'names/surnames ["Smith" "Hill"]}
    #(let [db (town/initial-town :households)
           residents (vals (citizen-values db :citizen/name))]
       (is (= 8 (count (set residents)))))))

(deftest collection-points-identify-the-household-and-fixture
  (let [db (d/db-with
             (town/initial-town)
             [{:place/id :extra-chest, :place/owner :alice, :place/kind :chest}
              {:place/id :alice-sheep-pen,
               :place/owner :alice,
               :place/kind :sheep-pen}])
        surname (town/household-name db :alice)]
    (is (= (str surname " chest") (town/place-name db :alice-chest)))
    (is (= (str surname " chest 2") (town/place-name db :extra-chest)))
    (is (= (str surname " sheep pen") (town/place-name db :alice-sheep-pen)))))
