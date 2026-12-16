(ns learning-lord.town.knowledge-trade-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.trade :as trade]))

(defn- fixture
  [buyer-memory]
  (d/db-with (d/empty-db {:citizen/id {:db/unique :db.unique/identity},
                          :household/id {:db/unique :db.unique/identity},
                          :town/id {:db/unique :db.unique/identity}})
             [{:town/id :town} {:household/id :buyer, :household/coins 1000}
              {:household/id :seller, :household/coins 1000}
              {:citizen/id :buyer,
               :citizen/household :buyer,
               :citizen/profession :weaver,
               :citizen/position [0 0],
               :citizen/trade-memory buyer-memory}
              {:citizen/id :seller,
               :citizen/household :seller,
               :citizen/profession :woodcutter,
               :citizen/position [0 1],
               :citizen/inventory {:planks 10}}]))

(deftest legacy-profession-supplies-default-knowledge
  (is (knowledge/known? {:citizen/profession :farmer} :flax))
  (is (not (knowledge/known? {:citizen/profession :farmer} :planks))))

(deftest met-contact-can-be-known-for-a-good-outside-their-profession
  (let [db (fixture {:people {:seller {:profession :farmer,
                                       :goods #{:planks},
                                       :position [0 1]}}})
        buyer (d/entity db [:citizen/id :buyer])
        action (trade/decision db buyer 0 :planks 2)]
    (is (= :seller (:seller action)))
    (is (= :planks (:good action)))))

(deftest a-personal-introduction-supersedes-a-background-hint
  (let [db (fixture {:people {:seller {:profession :woodcutter,
                                       :goods #{:logs},
                                       :position [0 1]}}})]
    (is (nil?
          (trade/decision db (d/entity db [:citizen/id :buyer]) 0 :planks 1)))))
