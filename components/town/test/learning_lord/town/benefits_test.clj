(ns learning-lord.town.benefits-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.benefits :as benefits]))

(defn- fixture
  []
  (d/db-with
    (d/empty-db {:citizen/id {:db/unique :db.unique/identity},
                 :household/id {:db/unique :db.unique/identity},
                 :citizen/conversation {:db/valueType :db.type/ref}})
    [{:citizen/id :ada,
      :citizen/profession :woodcutter,
      :citizen/position [0 0],
      :citizen/traits {:openness 0.8}}
     {:citizen/id :ben, :citizen/profession :fisher, :citizen/position [20 0]}
     {:household/id :ada,
      :household/items {"axe-1" {:good :axe, :remaining 80, :holder :ada}}}
     {:household/id :ben,
      :household/items {"shoes-1"
                          {:good :shoes, :remaining 30000, :holder :ben}}}]))

(deftest observation-learns-existence-but-not-unseen-purpose
  (let [db (benefits/observe (fixture) 100)
        ada (d/entity db [:citizen/id :ada])
        ben (d/entity db [:citizen/id :ben])]
    (is (= :chop-wood (get-in ada [:citizen/benefits :axe :purpose])))
    (is (true? (get-in ada [:citizen/benefits :shoes :exists?])))
    (is (nil? (get-in ada [:citizen/benefits :shoes :purpose])))
    (is (nil? (get-in ben [:citizen/benefits :hoe])))))

(deftest actual-conversation-can-teach-purpose-and-trial-choice
  (let [db (d/db-with (fixture)
                      [{:db/id "talk",
                        :conversation/subject {:good :shoes},
                        :conversation/participants [:ada :ben]}
                       [:db/add [:citizen/id :ada] :citizen/conversation
                        "talk"]])
        learned (benefits/observe db 100)
        ada (d/entity learned [:citizen/id :ada])]
    (is (= :protect-feet (get-in ada [:citizen/benefits :shoes :purpose])))
    (is (true? (get-in ada [:citizen/benefits :shoes :trial?])))))

(deftest use-projects-savings-across-life-and-repeated-failure-abandons
  (let [db (fixture)
        ada (d/entity db [:citizen/id :ada])
        used (benefits/record-use db ada :axe 6 2)
        ada2 (d/entity used [:citizen/id :ada])
        failed1 (benefits/record-use used ada2 :axe 0 1)
        failed2 (benefits/record-use failed1
                                     (d/entity failed1 [:citizen/id :ada])
                                     :axe
                                     0
                                     1)
        ada3 (d/entity failed2 [:citizen/id :ada])]
    (is (= 300.0 (get-in ada2 [:citizen/benefits :axe :expected-hours-saved])))
    (is (false? (benefits/worthwhile? ada3 :axe 1 10)))
    (is (true? (get-in ada3 [:citizen/benefits :axe :abandoned?])))))

(deftest only-known-benefits-can-be-ranked
  (is (nil? (benefits/worthwhile? {:citizen/benefits {}} :axe 1 10)))
  (is (true? (benefits/worthwhile? {:citizen/benefits
                                      {:axe {:expected-hours-saved 3, :uses 2}}}
                                   :axe
                                   10
                                   4))))

(deftest daylight-avoids-darkness-penalty
  (let [[_ adjusted] (benefits/illuminate (fixture)
                                          (d/entity (fixture)
                                                    [:citizen/id :ada])
                                          (* 2 3600000)
                                          2)]
    (is (= 2.0 adjusted))))
