(ns learning-lord.town.instruction-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.instruction :as instruction]
            [learning-lord.town.interface :as town]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.learning :as learning]))

(defn- person [db id] (d/entity db [:citizen/id id]))
(defn- coins [db id] (:household/coins (d/entity db [:household/id id])))
(defn- together
  []
  (let [db (town/initial-town)]
    (d/db-with db
               (concat (for [{:keys [e v]} (d/datoms db :aevt :citizen/id)
                             :when (not (#{:alice :edith} v))]
                         [:db/retractEntity e])
                       [{:town/id :town, :town/time-ms 300000}
                        {:household/id :alice, :household/coins 500}
                        {:citizen/id :alice, :citizen/clothing-until-ms 0}]
                       (for [id [:alice :edith]]
                         {:citizen/id id,
                          :citizen/position [541.0 507.0],
                          :citizen/hydration [900 0],
                          :citizen/energy-deadline-ms 40000000,
                          :citizen/idle-until-ms 10000000})))))
(defn- sleep
  [db id]
  (learning/finish-all (learning/start db (person db id) 5000000 5000000)))

(deftest paid-teaching-reserves-time-and-rewards-both-after-sleep
  (let [db (together)
        talking (town/advance db 29999)
        studying (town/advance talking 1)
        done (town/advance studying 3600000)
        learned (-> done
                    (sleep :alice)
                    (sleep :edith))
        dialogue (town/conversation done
                                    (:id (first (town/conversations done
                                                                    :alice))))]
    (doseq [[id other] [[:alice :edith] [:edith :alice]]]
      (is (= 3630000
             (get-in (town/inspect-citizen done id)
                     [:motivation :exposure-ms [:person other]]))))
    (is (= 500 (coins talking :alice)))
    (is (= 460 (coins studying :alice)))
    (is (= (+ 40 (coins db :edith)) (coins done :edith)))
    (is (= :teaching (:citizen/activity (person studying :edith))))
    (is (= [310000 320000 330000] (map :time-ms (:turns dialogue))))
    (is (= "I charge 40 coins for an hour." (get-in dialogue [:turns 1 :text])))
    (is (nil? (:citizen/action (person done :alice))))
    (is (= 3600000 (knowledge/pending (person done :alice) :garment)))
    (is (= 3600000
           (get-in (person learned :alice)
                   [:citizen/knowledge :garment :progress-ms])))
    (is (= 1800000
           (get-in (person learned :alice)
                   [:citizen/skills :sewing :acquired-ms])))
    (is (= 360000
           (get-in (person learned :edith)
                   [:citizen/skills :sewing :acquired-ms])))))

(deftest family-teaches-for-free-and-outsiders-can-decline
  (let [db (d/db-with (together) [{:household/id :alice, :household/coins 0}])
        family (d/db-with db [{:citizen/id :edith, :citizen/household :alice}])
        taught (town/advance family 3620000)
        refused (town/advance db 40000)]
    (is (= 0 (coins taught :alice)))
    (is (= 3600000 (knowledge/pending (person taught :alice) :garment)))
    (is (nil? (:citizen/action (person refused :edith))))
    (is (= :aware
           (get-in (person (sleep refused :alice) :alice)
                   [:citizen/knowledge :garment :state])))))

(deftest an-interrupted-paid-lesson-credits-and-charges-only-time-used
  (let [db (together)
        ids (mapv #(:db/id (person db %)) [:alice :edith])
        arranged (instruction/schedule db
                                       ids
                                       300000
                                       (constantly false)
                                       (constantly nil))
        agreed (instruction/finish arranged 330000)
        interrupted-at
          (d/db-with
            agreed
            [{:citizen/id :alice,
              :citizen/action (assoc (:citizen/action (person agreed :alice))
                                :complete-ms 930000),
              :study/next-ms 930000}
             {:citizen/id :edith,
              :citizen/action (assoc (:citizen/action (person agreed :edith))
                                :complete-ms 930000)}])
        interrupted (instruction/finish interrupted-at 930000)
        unchanged (instruction/finish interrupted 930000)
        consolidated (sleep interrupted :alice)]
    (is (= 494 (coins interrupted :alice)))
    (is (= (+ 6 (coins agreed :edith)) (coins interrupted :edith)))
    (is (= 600000 (knowledge/pending (person interrupted :alice) :garment)))
    (is (= (coins interrupted :alice) (coins unchanged :alice)))
    (is (= 600000 (knowledge/pending (person unchanged :alice) :garment)))
    (is (= 600000
           (get-in (person consolidated :alice)
                   [:citizen/knowledge :garment :progress-ms])))
    (is (= 300000
           (get-in (person consolidated :alice)
                   [:citizen/skills :sewing :acquired-ms])))))

(deftest observation-and-experiment-reserve-only-the-pupil
  (let [db (together)
        action {:kind :craft, :good :garment, :complete-ms 2100000}
        db (d/db-with db [{:citizen/id :edith, :citizen/action action}])
        ids (mapv #(:db/id (person db %)) [:alice :edith])
        schedule #(instruction/schedule %
                                        ids
                                        300000
                                        (constantly false)
                                        (constantly {:position [541.0 507.0]}))
        observing (schedule db)
        observed (instruction/finish observing 2100000)
        experimenting (schedule
                        (d/db-with
                          db
                          [{:citizen/id :edith, :citizen/position [20.0 20.0]}
                           {:citizen/id :alice,
                            :citizen/inventory {:thread 1, :clothing-block 6},
                            :citizen/knowledge {:garment {:state :aware}}}]))
        finished (instruction/finish experimenting 3900000)]
    (let [later (town/advance observing 1000)]
      (doseq [id [:alice :edith]]
        (is (pos? (get-in (town/inspect-citizen later id)
                          [:motivation :social-ms])))
        (is (empty? (get-in (town/inspect-citizen later id)
                            [:motivation :partners])))))
    (is (= action (:citizen/action (person observed :edith))))
    (is (= 450000 (knowledge/pending (person observed :alice) :garment)))
    (is (zero? (get (:citizen/inventory (person finished :alice))
                    :clothing-block
                    0)))
    (is (= 1800000 (knowledge/pending (person finished :alice) :garment)))))

(deftest a-wealthy-household-can-start-an-external-carpentry-course
  (let [db (d/db-with (together)
                      [{:household/id :alice,
                        :household/coins 25000,
                        :household/needs #{:table}}
                       {:citizen/id :alice, :citizen/clothing-until-ms 50000000}
                       {:citizen/id :edith,
                        :citizen/knowledge (knowledge/initial :carpenter)}])
        done (town/advance db 3630000)]
    (is (= 24920 (coins done :alice)))
    (is (= 3600000 (knowledge/pending (person done :alice) :carpentry)))))

(deftest an-aware-pupil-can-fetch-from-storage-and-reach-the-workshop
  (let [db (d/db-with (together)
                      [{:household/id :alice, :household/coins 0}
                       {:citizen/id :alice,
                        :citizen/knowledge {:garment {:state :aware}}}
                       {:place/id :alice-chest,
                        :chest/inventory {:thread 1, :clothing-block 6}}])
        preparing (town/advance db 1)
        done (town/advance preparing 3800000)]
    (is (= :experiment-trip
           (:kind (:citizen/action (person preparing :alice)))))
    (is (= 1800000 (knowledge/pending (person done :alice) :garment)))
    (is (empty? (select-keys (:chest/inventory
                               (d/entity done [:place/id :alice-chest]))
                             [:thread :clothing-block])))))

(deftest an-inbound-trade-prevents-teaching
  (let [db (d/db-with (together)
                      [{:citizen/id :buyer,
                        :citizen/action
                          {:kind :trade, :seller :edith, :next-turn 310000}}])
        ids (mapv #(:db/id (person db %)) [:alice :edith])
        db (instruction/schedule db
                                 ids
                                 300000
                                 (constantly false)
                                 (constantly nil))]
    (is (nil? (:citizen/action (person db :edith))))))
