(ns learning-lord.town.planning-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.interface :as town]
            [learning-lord.town.household :as household]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.planning :as planning]))

(defn person [db id] (d/entity db [:citizen/id id]))
(defn pair [db] (mapv #(person db %) [:alice :hugh]))
(defn- dry-home
  []
  (d/db-with
    (town/initial-town)
    [{:household/id :alice, :household/jug? true, :household/water-ml 0}
     {:citizen/id :alice,
      :citizen/position [228.0 102.0],
      :citizen/inventory {:flax 200, :roots 600},
      :citizen/costs {:flax 16}}
     {:citizen/id :hugh,
      :citizen/position [228.0 102.0],
      :citizen/inventory {:flax 200, :roots 600},
      :citizen/costs {:flax 16},
      :citizen/skills {}}]))

(deftest leave-the-productive-worker-at-home
  (let [db (dry-home)
        [alice hugh] (pair db)
        volunteer (planning/topic db [alice hugh] 0)
        no-well
          (d/db-with db [{:citizen/id :hugh, :citizen/discovered-places {}}])]
    (is (> (economy/opportunity-rate db alice 0)
           (economy/opportunity-rate db hugh 0)))
    (is (= :water (:goal (:spec volunteer))))
    (is (= :hugh (:owner volunteer)))
    (is (= :alice (:owner (planning/topic no-well (pair no-well) 0))))))

(deftest a-known-food-supplier-beats-an-uncertain-search
  (let [db (d/db-with (dry-home)
                      [{:household/id :alice, :household/water-ml 3000}
                       {:citizen/id :alice,
                        :citizen/trade-memory
                          {:people {:will {:position [375.0 144.0],
                                           :profession :farmer}}}}])
        ask (planning/topic db (pair db) 0)]
    (is (= :food (:goal (:spec ask))))
    (is (= :alice (:owner ask)))))

(deftest an-existing-commitment-frees-up-the-other-volunteer
  (let [db (d/db-with (dry-home) [{:conversation/start-ms 0}])
        talk (:e (first (d/datoms db :aevt :conversation/start-ms)))
        db (plans/accept db
                         (pair db)
                         :hugh
                         {:goal :food, :intent "buy food"}
                         talk
                         10000)]
    (is (= :alice (:owner (planning/topic db (pair db) 20000))))))

(deftest a-blocked-commission-is-not-productive-time
  (let [base (town/initial-town)
        site (household/object-site base
                                    (household/purse base (person base :alice))
                                    :bed)
        db (d/db-with base
                      [{:household/id :alice,
                        :household/needs-bed? true,
                        :household/bed-order {:carpenter :thomas,
                                              :position site,
                                              :ordered-ms 0,
                                              :bed :extra}}])
        supplied (d/db-with db
                            [{:citizen/id :thomas,
                              :citizen/inventory {:planks 2}}])]
    (is (zero? (economy/opportunity-rate db (person db :thomas) 0)))
    (let [obsolete (d/db-with supplied
                              [{:household/id :alice,
                                :household/needs-bed? false}])]
      (is (zero?
            (economy/opportunity-rate obsolete (person obsolete :thomas) 0))))
    (is (pos?
          (economy/opportunity-rate supplied (person supplied :thomas) 0)))))

(deftest an-unreachable-cheap-lead-does-not-hide-a-usable-one
  (let [db (d/db-with
             (dry-home)
             [{:citizen/id :alice,
               :citizen/trade-memory
                 {:people {:will {:position [500.0 285.0], :profession :farmer},
                           :joan {:position [90.0 144.0], :profession :farmer}},
                  :quotes {[:will :potatoes] 1/100, [:joan :potatoes] 1/20}}}])
        route learning-lord.town.navigation/route]
    (with-redefs [learning-lord.town.navigation/route
                    (fn [room start finish]
                      (when (not= [500.0 285.0] finish)
                        (route room start finish)))]
      (is (= :joan
             (:seller (learning-lord.town.trade/decision db
                                                         (person db :alice)
                                                         0
                                                         :potatoes
                                                         100)))))))

(deftest a-full-pack-rules-out-harvesting-and-foraging
  (let [db (d/db-with (dry-home)
                      [{:household/id :alice, :household/water-ml 3000}
                       {:citizen/id :alice,
                        :citizen/inventory {:flax 24399, :roots 601},
                        :citizen/knowledge {:potatoes {:state :known},
                                            :forage {:state :known}},
                        :citizen/fields {:crop {:position [228.0 102.0],
                                                :state {:crop :potatoes,
                                                        :growth 259200000,
                                                        :water 0,
                                                        :at 0,
                                                        :weeded? true}}}}])]
    (is (= :hugh (:owner (planning/topic db (pair db) 0))))))

(defn- supplied-home
  []
  (d/db-with
    (dry-home)
    [{:conversation/start-ms 0}
     {:place/id :alice-chest,
      :chest/inventory {:roots 11000},
      :chest/costs {:roots 50}}
     {:household/id :alice, :household/water-ml 3000, :household/bowls 2}
     {:citizen/id :alice,
      :citizen/hydration [900 0],
      :citizen/clothing-until-ms 99999999}
     {:citizen/id :hugh,
      :citizen/hydration [900 0],
      :citizen/clothing-until-ms 99999999}]))

(defn- agree
  [db owner goal]
  (let [offer (planning/topic db (pair db) 0)]
    (is (= [owner goal] [(:owner offer) (:goal (:spec offer))]))
    (plans/accept db
                  (pair db)
                  owner
                  (:spec offer)
                  (:e (first (d/datoms db :aevt :conversation/start-ms)))
                  0)))

(deftest a-bowl-has-to-be-installed
  (let [db (d/db-with (supplied-home)
                      [{:household/id :alice, :household/bowls 1}
                       {:citizen/id :hugh,
                        :citizen/inventory {:roots 600, :bowl 1}}])
        db (agree db :hugh :bowl)
        end (town/advance db 60000)]
    (is (= :install-ware (:kind (planning/work db (person db :hugh) 0))))
    (is (= 2 (:household/bowls (household/purse end (person end :hugh)))))
    (is (= :fulfilled (:status (first (town/plans end :alice)))))))

(deftest a-volunteer-can-sew-for-another-member
  (let [db (d/db-with
             (supplied-home)
             [{:citizen/id :alice, :citizen/clothing-until-ms 0}
              {:citizen/id :hugh,
               :citizen/skills (learning-lord.town.skills/initial :tailor),
               :citizen/knowledge {:garment {:state :known}},
               :citizen/inventory {:roots 600, :clothing-block 6, :thread 1},
               :citizen/costs {:clothing-block 12, :thread 1}}])
        db (agree db :hugh :garment)
        job (planning/work db (person db :hugh) 0)
        end (town/advance db 5200000)]
    (is (= [:craft :garment] ((juxt :kind :domestic) job)))
    (is (= :fulfilled (:status (first (town/plans end :alice)))))
    (is (> (:citizen/clothing-until-ms (person end :alice)) 5200000))))

(deftest a-production-shortage-can-be-met-from-a-volunteers-pack
  (let [db (d/db-with (supplied-home)
                      [{:citizen/id :alice,
                        :citizen/inventory {:roots 600, :flax 120}}])
        db (d/db-with db
                      (questions/raise (person db :alice)
                                       :supplier :flax
                                       0 {:kind :no-supplier,
                                          :purpose :production,
                                          :wanted 120}))
        db (agree db :hugh :flax)
        job (planning/work db (person db :hugh) 0)
        here (d/db-with db
                        [{:citizen/id :hugh,
                          :citizen/position (:position job)}])
        started (planning/start here (person here :hugh) (:activity job) job 1)
        moved (household/transfer started (person started :hugh) job)
        end (planning/reconcile moved (person moved :hugh) 2)]
    (is (= 240
           (get-in (first (plans/assigned db (person db :hugh)))
                   [:commitment/spec :target])))
    (is (nil? (:domestic job)))
    (is (= 80 (:flax (:citizen/inventory (person end :hugh)))))
    (is (= 120
           (:flax (household/storage-total end
                                           (person end :alice)
                                           :chest/inventory))))
    (is (= :fulfilled (:status (first (town/plans end :alice)))))))

(deftest a-material-errand-budgets-the-remembered-quote
  (let [db (d/db-with (supplied-home)
                      [{:citizen/id :alice, :citizen/inventory {:roots 600}}
                       {:citizen/id :hugh,
                        :citizen/inventory {:roots 600},
                        :citizen/trade-memory
                          {:people {:will {:position [375.0 144.0],
                                           :profession :farmer}},
                           :quotes {[:will :flax] 3/10}}}])
        db (d/db-with db
                      (questions/raise (person db :alice)
                                       :supplier :flax
                                       0 {:kind :no-supplier,
                                          :purpose :production,
                                          :wanted 10}))
        db (agree db :hugh :flax)
        job (planning/work db (person db :hugh) 0)]
    (is (= :trade (:kind job)))
    (is (nil? (:domestic job)))
    (with-redefs [learning-lord.town.trade/step (fn [_ _ _ _ _ ceiling]
                                                  (ceiling 10))]
      (is (= 3 (economy/step db (person db :hugh) job 0 1 nil))))))

(deftest a-single-bowl-does-not-cover-two-missing-bowls
  (let [db (d/db-with (supplied-home)
                      [{:household/id :alice, :household/bowls 0}
                       {:citizen/id :alice, :citizen/inventory {:bowl 1}}
                       {:citizen/id :hugh, :citizen/inventory {:bowl 2}}])]
    (is (= :hugh (:owner (planning/topic db (pair db) 0))))))

(deftest a-helper-can-unload-part-of-a-large-order
  (let [db (d/db-with (supplied-home)
                      [{:citizen/id :hugh, :citizen/inventory {:logs 1}}])
        db (plans/accept db
                         (pair db)
                         :hugh
                         {:goal :logs,
                          :task :material,
                          :requester :alice,
                          :target 2,
                          :intent "get logs"}
                         (:e (first (d/datoms db :aevt :conversation/start-ms)))
                         0)
        job (planning/work db (person db :hugh) 0)
        here (d/db-with db
                        [{:citizen/id :hugh,
                          :citizen/position (:position job)}])
        moved (household/transfer here (person here :hugh) job)]
    (is (= :logs (:deliver job)))
    (is (= 1
           (:logs (household/storage-total moved
                                           (person moved :alice)
                                           :chest/inventory))))
    (is (nil? (:logs (:citizen/inventory (person moved :hugh)))))))
