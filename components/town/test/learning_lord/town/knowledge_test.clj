(ns learning-lord.town.knowledge-test
  (:require [learning-lord.town.economy :as economy]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.production :as production]))

(deftest knowledge-is-personal-and-independent-of-background
  (let [db (town/initial-town)
        citizen #(d/entity %1 [:citizen/id %2])
        alice (citizen db :alice)
        records (assoc (:citizen/knowledge alice)
                  :garment {:state :known, :source :instruction}
                  :clothing-block {:state :learning, :source :observation})
        db (d/db-with db [{:citizen/id :alice, :citizen/knowledge records}])
        worker (citizen db :alice)]
    (is (= #{:water :forage :gather-firewood :salad :roasted-vegetables :thread
             :cloth :garment}
           (knowledge/known worker)))
    (is (not (knowledge/known? (citizen db :hugh) :garment)))
    (is (some #(= :learning (:state %)) (town/knowledge db :alice)))
    (is (= :garment (:good (production/next-job worker :garment {:thread 1}))))
    (is (= :thread (:good (production/next-job worker :cloth {}))))
    (is (= #{:thread :garment}
           (set
             (production/ranked-jobs worker {} {:thread 20, :garment 2000}))))))

(deftest a-second-craft-can-be-executed-without-changing-profession
  (let [db (town/initial-town :economy)
        tailor (d/entity db [:citizen/id :edith])
        db (d/db-with db
                      [{:citizen/id :edith,
                        :citizen/hydration [900 0],
                        :citizen/knowledge (assoc (:citizen/knowledge tailor)
                                             :thread {:state :known,
                                                      :source :instruction}),
                        :citizen/trade-memory
                          {:expected {:sell {:thread {:quantity 1,
                                                      :coins 100}}}},
                        :citizen/inventory {:salad 8000, :flax 200}}])
        after (town/advance db 1000)
        working (d/entity after [:citizen/id :edith])]
    (is (= :tailor (:citizen/profession working)))
    (is (= :thread (get-in working [:citizen/action :good])))
    (is (= 10800000 (get-in working [:citizen/action :complete-ms])))))

(deftest settled-and-existing-adults-have-stable-knowledge
  (let [db (town/settle (town/initial-town) [20.0 20.0 100.0 100.0] :tailor 1)
        newcomer (:name (first (filter #(= :settlement-1 (:household %))
                                 (town/peasants db))))
        old (d/db-with db
                       [[:db/retract [:citizen/id :alice] :citizen/knowledge]])
        migrated (town/advance old 1)]
    (is (= (knowledge/trained 4 :tailor)
           (:citizen/knowledge (d/entity db [:citizen/id newcomer]))))
    (is (= (knowledge/initial :weaver)
           (:citizen/knowledge (d/entity migrated [:citizen/id :alice]))))))

(deftest knowing-how-to-weave-without-a-loom-does-not-prevent-buying-cloth
  (let [db (town/initial-town)
        db (d/db-with db
                      [{:citizen/id :edith,
                        :citizen/inventory {:thread 12},
                        :citizen/knowledge (assoc (knowledge/initial :tailor)
                                             :cloth {:state :known}),
                        :citizen/trade-memory
                          {:people {:alice {:profession :weaver,
                                            :position [226.0 101.5]}}}}])
        action (economy/decision db (d/entity db [:citizen/id :edith]) 0 false)]
    (is (= :cloth (:good action)))
    (is (= :trade (:kind action)))
    (is (pos? (get-in action [:plan 0 :missing :cloth] 0)))))

(deftest searching-for-another-trades-inputs-does-not-preempt-available-work
  (let [db (town/initial-town)
        agnes (d/entity db [:citizen/id :agnes])
        db (d/db-with
             db
             [{:citizen/id :agnes,
               :citizen/knowledge (assoc (knowledge/initial :woodcutter)
                                    :thread {:state :known}),
               :citizen/trade-memory
                 {:expected {:sell {:thread {:coins 200, :quantity 1}}}},
               :citizen/inventory {:logs 1},
               :citizen/discovered-places (select-keys
                                            (:citizen/discovered-places agnes)
                                            [:agnes-home :agnes-sawbench])}])]
    (with-redefs [learning-lord.town.trade/decision (constantly nil)]
      (is (= :sawing-planks
             (:activity (economy/decision db
                                          (d/entity db [:citizen/id :agnes])
                                          0
                                          false)))))))

(deftest a-missing-upstream-supplier-does-not-prevent-a-direct-purchase
  (let [db (town/initial-town)
        db (d/db-with db
                      [{:citizen/id :edith,
                        :citizen/inventory {:thread 4},
                        :citizen/trade-memory
                          {:expected {:sell {:clothing-block {:coins 10,
                                                              :quantity 1},
                                             :garment {:coins 900,
                                                       :quantity 1,
                                                       :materials 368/5}}}},
                        :citizen/knowledge (assoc (knowledge/initial :tailor)
                                             :cloth {:state :known})}])]
    (with-redefs [learning-lord.town.trade/decision (fn [_ _ _ good n]
                                                      (when (= :cloth good)
                                                        {:kind :trade,
                                                         :good good,
                                                         :wanted n,
                                                         :workshop
                                                           :alice-home}))
                  learning-lord.town.economy/workstation-job (constantly
                                                               {:kind :craft})]
      (let [action
              (economy/decision db (d/entity db [:citizen/id :edith]) 0 false)]
        (is (= :cloth (:good action)))
        (is (pos? (get-in action [:plan 0 :missing :cloth] 0)))))))
