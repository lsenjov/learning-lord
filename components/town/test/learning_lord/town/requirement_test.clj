(ns learning-lord.town.requirement-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.interface :as town]
            [learning-lord.town.planning :as planning]
            [learning-lord.town.question-needs :as needs]
            [learning-lord.town.questions :as questions]))

(defn- person [db id] (d/entity db [:citizen/id id]))
(defn- alice [db] (person db :alice))

(defn- household
  []
  (d/db-with (town/initial-town)
             [{:conversation/start-ms 0}
              {:household/id :alice,
               :household/coins 6000,
               :household/bowls 2,
               :household/jug? true,
               :household/water-ml 3000}
              {:place/id :alice-chest, :chest/inventory {:roots 11000}}
              {:citizen/id :alice,
               :citizen/position [541.0 507.0],
               :citizen/inventory {:roots 600},
               :citizen/hydration [900 0],
               :citizen/clothing-until-ms 0,
               :citizen/trade-memory
                 {:people {:robert {:profession :tailor,
                                    :position [536.0 587.0],
                                    :goods (set goods/garments)}}}}
              {:citizen/id :hugh,
               :citizen/position [541.0 507.0],
               :citizen/inventory {:roots 600},
               :citizen/clothing-until-ms 99999999}]))

(defn- order
  [db good]
  (advance/accept db
                  {:buyer :alice,
                   :seller :edith,
                   :good good,
                   :quantity 1,
                   :coins 333,
                   :chest :edith-chest,
                   :deadline-ms calendar/day-ms}
                  0))

(defn- promise-clothing
  [db owner requester]
  (plans/accept db
                (mapv #(person db %) [:alice :hugh])
                owner
                {:task :clothing,
                 :goal :garment,
                 :requester requester,
                 :target 1,
                 :intent "get a fresh garment"}
                (:e (first (d/datoms db :aevt :conversation/start-ms)))
                0))

(deftest one-order-covers-every-replacement-option
  (let [initial (household)]
    (doseq [wanted goods/garments
            :let [action (economy/domestic-action initial
                                                  (alice initial)
                                                  0
                                                  wanted
                                                  1)]]
      (is (= wanted (:good action)))
      (is (= 1 (#'economy/domestic-order initial (alice initial) 0 action)))
      (doseq [ordered goods/garments
              :let [db (order initial ordered)
                    buyer (alice db)]]
        (is (nil? (economy/domestic-action db buyer 0 wanted 1)))
        (is (zero? (#'economy/domestic-order db buyer 0 action)))
        (is (nil? (economy/clothing-action db buyer 0)))))))

(deftest a-buyer-acts-on-the-last-order-update
  (let [initial (household)
        db (order initial :woollen-garment)
        id (:id (first (advance/orders db)))
        expired (advance/expire db calendar/day-ms)
        seen (advance/observe expired id calendar/day-ms)
        choose #(economy/clothing-action % (alice %) calendar/day-ms)
        wearing
          (d/db-with db [{:citizen/id :alice, :citizen/inventory {:garment 1}}])
        stored (d/db-with db
                          [{:place/id :alice-chest,
                            :chest/inventory {:reinforced-garment 1}}])]
    (is (nil? (choose expired)))
    (is (= :trade (:kind (choose seen))))
    (is (= :dress (:kind (choose wearing))))
    (is (= :reinforced-garment (:fetch (choose stored))))
    (is (empty? (#'planning/supplies db (alice db) 0)))
    (is (empty? (advance/pending db (person db :hugh))))
    (is (nil? (get-in (alice (town/advance db 1000))
                      [:citizen/action :domestic])))))

(deftest an-errand-can-wait-for-an-order-or-deliver-an-alternative
  (let [db (promise-clothing (household) :alice :hugh)
        waiting (order db :woollen-garment)
        checked (planning/reconcile waiting (alice waiting) 10)
        carried (d/db-with checked
                           [{:citizen/id :alice,
                             :citizen/clothing-until-ms 99999999,
                             :citizen/inventory {:reinforced-garment 1}}])]
    (is (nil? (planning/work waiting (alice waiting) 10)))
    (is (= :accepted
           (:commitment/status (first (plans/assigned checked
                                                      (alice checked))))))
    (is (= :reinforced-garment
           (:deliver (planning/work carried (alice carried) 10))))))

(deftest a-promise-or-order-suppresses-other-clothing-enquiries
  (let [initial (household)
        db (d/db-with
             initial
             (questions/raise
               (alice initial)
               :supplier :reinforced-garment
               0 {:purpose :purchase, :kind :shortage, :wanted 1, :time-ms 0}))
        needed #(needs/shortfall % (first (questions/active (alice %))) 1)]
    (is (= 1 (needed db)))
    (doseq [covered [(order db :woollen-garment)
                     (promise-clothing db :hugh :alice)]]
      (is (nil? (needed covered)))
      (is (nil? (economy/clothing-action covered (alice covered) 1))))))

(deftest deliver-a-garment-that-fits-in-storage
  (let [db (-> (household)
               (promise-clothing :alice :hugh)
               (d/db-with
                 [{:place/id :alice-chest, :chest/inventory {:roots 99200}}
                  {:citizen/id :alice,
                   :citizen/clothing-until-ms 99999999,
                   :citizen/inventory {:garment 1, :woollen-garment 1}}]))]
    (is (= :woollen-garment (:deliver (planning/work db (alice db) 1))))))

(deftest a-clothing-errand-can-wait-for-a-loom
  (let [base (household)
        db (-> base
               (promise-clothing :alice :hugh)
               (d/db-with [{:household/id :alice, :household/coins 0}
                           {:citizen/id :alice,
                            :citizen/clothing-until-ms 99999999,
                            :citizen/knowledge {:woollen-garment {:state
                                                                    :known},
                                                :woollen-cloth {:state :known}},
                            :citizen/inventory {:yarn 14}}
                           {:citizen/id :hugh,
                            :citizen/action {:kind :craft,
                                             :workstation :alice-loom,
                                             :good :cloth,
                                             :complete-ms 5000}}]))
        waiting (planning/reconcile db (alice db) 1)
        ready (d/db-with waiting
                         [[:db/retract [:citizen/id :hugh] :citizen/action]])]
    (is (nil? (planning/work db (alice db) 1)))
    (is (= :woollen-cloth (:good (planning/work ready (alice ready) 5000))))))
