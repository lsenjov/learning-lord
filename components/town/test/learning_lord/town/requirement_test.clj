(ns learning-lord.town.requirement-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.conversation :as chat]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as home]
            [learning-lord.town.interface :as town]
            [learning-lord.town.planning :as planning]
            [learning-lord.town.question-needs :as needs]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.requirement :as requirement]))

(deftest the-purpose-determines-which-goods-count
  (let [stock {:potatoes 750, :berries 1000, :woollen-garment 1}]
    (is (= 100 (requirement/shortfall :food 1200 stock)))
    (is (= 450 (requirement/shortfall :potatoes 1200 stock)))
    (is (zero? (requirement/shortfall :clothing 1 stock)))
    (is (= 1 (requirement/shortfall :garment 1 stock)))))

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
                             :citizen/inventory {:reinforced-garment 1}}])
        job (planning/work carried (alice carried) 10)
        started
          (-> (planning/start carried (alice carried) (:activity job) job 10)
              (d/db-with [{:citizen/id :alice,
                           :citizen/action job,
                           :citizen/position (:position job)}]))
        moved (home/transfer started (alice started) job)
        done (planning/complete-action started moved (alice started) 12)
        plan (first (plans/assigned checked (alice checked)))]
    (is (nil? (planning/work waiting (alice waiting) 10)))
    (is (= :accepted (:commitment/status plan)))
    (is (= :reinforced-garment (:deliver job)))
    (is (= :fulfilled (:commitment/status (d/entity done (:db/id plan)))))))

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

(defn- groceries
  [inventory]
  (let [db (d/db-with (household)
                      [{:place/id :alice-chest, :chest/inventory inventory}
                       {:citizen/id :alice,
                        :citizen/trade-memory
                          {:people {:will {:position [375.0 144.0],
                                           :profession :farmer,
                                           :goods #{:potatoes}}}}}])]
    (d/db-with
      db
      (questions/raise
        (alice db)
        :supplier :potatoes
        0 {:purpose :food, :kind :shortage, :wanted 750, :time-ms 0}))))

(deftest purchases-and-questions-cover-the-same-calories
  (let [db (groceries {:roots 8000, :onions 1000})
        collecting #(d/db-with db
                               [{:citizen/id %1,
                                 :citizen/action {:kind :collect,
                                                  :good :berries,
                                                  :quantity %2}}])
        ask #(needs/shortfall % (first (questions/active (alice %))) 1)
        buy #(economy/food-purchase % (alice %) 1)]
    (doseq [[town quantity] [[db 750] [(collecting :alice 1000) 125]
                             [(collecting :alice 1199) 1]
                             [(collecting :hugh 1000) 750]]]
      (is (= :potatoes (:good (buy town))))
      (is (= quantity (:wanted (buy town)) (ask town))))
    (let [enough (collecting :alice 1200)]
      (is (zero? (ask enough)))
      (is (nil? (buy enough))))))

(deftest restocking-thresholds-preserve-partial-progress
  (let [restock (fn [amount active?]
                  (let [db (d/db-with (groceries {:roots amount})
                                      [{:citizen/id :alice,
                                        :citizen/restocking? active?}])]
                    (:citizen/restocking?
                      (alice (home/update-restocking db (alice db))))))]
    (is (true? (restock 4199 false)))
    (is (false? (restock 4200 false)))
    (is (true? (restock 4200 true)))
    (is (true? (restock 8999 true)))
    (is (false? (restock 9000 true)))))

(deftest food-responsibility-yields-to-hunger
  (let [base (groceries {:roots 8000, :onions 1000})
        db (plans/accept base
                         (mapv #(person base %) [:alice :hugh])
                         :hugh
                         {:goal :food, :target 9600, :intent "get food"}
                         (:e (first
                               (d/datoms base :aevt :conversation/start-ms)))
                         0)
        hungry (d/db-with db
                          [{:citizen/id :alice,
                            :citizen/energy-deadline-ms 1,
                            :citizen/inventory {}}])
        ask #(needs/shortfall % (first (questions/active (alice %))) 1)]
    (is (nil? (economy/food-purchase db (alice db) 1)))
    (is (zero? (ask db)))
    (is (= 1500
           (ask hungry)
           (:wanted (economy/food-purchase hungry (alice hungry) 1))))))

(deftest restocking-rechecks-the-gap-at-the-supplier
  (let [db (groceries {:roots 8000, :onions 1000})
        action (economy/food-purchase db (alice db) 1)
        arrive
          (fn [berries]
            (let [here (d/db-with
                         db
                         [{:citizen/id :will, :citizen/position [541.0 507.0]}
                          {:citizen/id :alice, :citizen/action action}
                          {:place/id :alice-chest,
                           :chest/inventory
                             {:roots 8000, :onions 1000, :berries berries}}])
                  [after] (economy/trade-step here (alice here) action 1 2 nil)]
              (:citizen/action (alice after))))]
    (is (= 750 (:wanted (arrive 0))))
    (is (= 125 (:wanted (arrive 1000))))
    (is (nil? (arrive 1200)))))

(deftest food-enquiries-follow-the-current-reserve
  (let [db (groceries {:roots 8000, :onions 1000})
        purchase (fn [inventory good]
                   (let [after (d/db-with db
                                          [{:place/id :alice-chest,
                                            :chest/inventory inventory}])
                         changes (questions/purchase {:memory/citizen (alice
                                                                        after),
                                                      :memory/outcome :accepted,
                                                      :memory/occurred-ms 5,
                                                      :memory/good good})]
                     (d/db-with after changes)))
        partial (purchase {:potatoes 750} :potatoes)
        stocked (purchase {:berries 18000} :berries)
        active #(questions/active (alice %))]
    (is (= :open (:question/status (first (active partial)))))
    (is (= 10500 (needs/shortfall partial (first (active partial)) 6)))
    (is (seq (active (d/db-with partial (needs/transactions partial :alice)))))
    (is (empty? (active stocked)))))

(deftest a-recipe-and-the-reserve-can-both-need-potatoes
  (let [base (groceries {:roots 8000})
        db (d/db-with base
                      (questions/raise (alice base)
                                       :supplier :potatoes
                                       1 {:purpose :production,
                                          :kind :shortage,
                                          :wanted 3000,
                                          :time-ms 1}))
        purposes (fn [town]
                   (set (map #(:purpose (peek (:question/causes %)))
                          (questions/active (alice town)))))
        full (d/db-with db
                        [{:place/id :alice-chest,
                          :chest/inventory {:roots 9000}}])
        bought (d/db-with full
                          (questions/purchase {:memory/citizen (alice full),
                                               :memory/outcome :accepted,
                                               :memory/good :roots,
                                               :memory/occurred-ms 5}))]
    (is (= #{:food :production} (purposes db)))
    (is (= #{:production} (purposes bought)))))

(deftest covered-reserves-do-not-prompt-generic-questions
  (let [db (groceries {:roots 8000})
        pair #(mapv (fn [id] (person % id)) [:alice :hugh])
        topic (questions/topic (pair db) 1)
        started (#'chat/start db (pair db) 1 :breakfast topic false)
        covered (plans/accept started
                              (pair started)
                              :hugh
                              {:goal :food, :target 9600, :intent "get food"}
                              (:db/id (:citizen/conversation (alice started)))
                              2)
        end (chat/progress-active covered
                                  (chat/active covered)
                                  10001
                                  (constantly false))]
    (is (= :question (:kind topic)))
    (is (nil? (questions/topic (pair covered) 3)))
    (is (empty? (chat/active end)))
    (is (empty? (:question/attempts (first (questions/active (alice end))))))))

(deftest repeated-recipe-failures-do-not-exclude-a-reserve-supplier
  (let [db (groceries {:roots 8000})
        q (first (questions/active (alice db)))
        failures (fn [purpose]
                   (map #(hash-map :memory/occurred-ms %
                                   :memory/partner :will
                                   :memory/outcome :unaffordable
                                   :memory/purpose purpose)
                     [1 2 3]))]
    (is (nil? (#'needs/repeated-failure (failures :production) q)))
    (is (= :will (:seller (#'needs/repeated-failure (failures :food) q))))))
