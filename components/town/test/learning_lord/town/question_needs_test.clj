(ns learning-lord.town.question-needs-test
  (:require [learning-lord.town.demand-fixture :as demand]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.household :as household]
            [learning-lord.town.instruction :as instruction]
            [learning-lord.town.learning :as learning]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.trade-experience :as experience]
            [learning-lord.town.interface :as town]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))

(deftest unmet-food-need-with-no-suppliers-keeps-foraging-fallback
  (let [db (town/initial-town :economy)
        others (for [{:keys [e]} (d/datoms db :aevt :citizen/id)
                     :when (not= :alice (:citizen/id (d/entity db e)))]
                 e)
        db (d/db-with db
                      (concat (map (fn [id] [:db/retractEntity id]) others)
                              [{:citizen/id :alice,
                                :citizen/inventory {},
                                :citizen/discovered-places {},
                                :citizen/position [0 0]}]))
        buyer (citizen db :alice)
        action (economy/decision db buyer 0 true)]
    (is (= :explore-commerce (:activity action)))
    (is (= :forage (:fallback action)))
    (is (= :supplier (get-in action [:questions 0 :type])))
    (is (= :potatoes (get-in action [:questions 0 :good])))
    (is (= :food (get-in action [:questions 0 :cause :purpose])))
    (is (pos? (get-in action [:questions 0 :cause :wanted])))))

(deftest fully-explored-citizens-can-still-ask-for-missing-materials
  (let [base (town/initial-town :economy)
        db (d/db-with base
                      (concat
                        (for [{:keys [e v]} (d/datoms base :aevt :citizen/id)
                              :when (not= v :alice)]
                          [:db/retractEntity e])
                        [{:citizen/id :alice,
                          :citizen/position [228.0 102.0],
                          :citizen/hydration [900 0],
                          :citizen/discovered-places
                            {:forest {:id :forest,
                                      :kind :forest,
                                      :position [275.0 246.0]}},
                          :citizen/explored-regions
                            (set (for [x [48.0 144.0 240.0 336.0 432.0 492.0]
                                       y [48.0 144.0 240.0]]
                                   [x y])),
                          :citizen/inventory {:roots 5000}}]))
        full (d/db-with db
                        [{:citizen/id :alice,
                          :citizen/inventory {:roots 25000}}])
        working (town/advance (d/db-with db
                                         [{:citizen/id :alice,
                                           :citizen/clothing-until-ms 0,
                                           :citizen/discovered-places
                                             (:citizen/discovered-places
                                               (citizen base :alice)),
                                           :citizen/inventory {:roots 5000,
                                                               :flax 1000}}])
                              1000)
        advanced (town/advance db 1000)]
    (is (= ["Who sells garments?"]
           (mapv :text (town/questions working :alice))))
    (is (= :craft (:kind (:citizen/action (citizen working :alice)))))
    (is (empty? (town/questions (town/advance full 1000) :alice)))
    (is (empty? (town/questions db :alice)))
    (is (= :idle (:citizen/activity (citizen advanced :alice))))
    (is (= ["Who sells flax?"] (mapv :text (town/questions advanced :alice))))
    (is (= 1 (count (town/questions (town/advance advanced 60000) :alice))))))

(defn- ask
  [db id type good wanted]
  (d/db-with
    db
    (questions/raise
      (citizen db id)
      type
      good
      0
      {:kind :no-supplier, :purpose :production, :wanted wanted, :time-ms 0})))

(defn- sleep
  [db id]
  (-> db
      (learning/start (citizen db id) 1000 21601000)
      town/finish-learning))

(defn- targets
  [db id]
  (into {}
        (map (juxt :question/good :question/target-stock))
        (questions/active (citizen db id))))

(deftest full-workshops-retire-old-requests-without-losing-history
  (doseq [id [:robert :edith]]
    (let [db (-> (town/initial-town)
                 (ask id :supplier :clothing-block 48)
                 (ask id :availability :clothing-block 48)
                 (ask id :supplier :thread 12))
          original (questions/active (citizen db id))
          db (d/db-with db
                        [{:citizen/id id,
                          :citizen/inventory {:garment 8, :clothing-block 8}}
                         {:db/id (:db/id (first original)),
                          :question/status :answered}])
          after (sleep db id)]
      (is (empty? (questions/active (citizen after id))))
      (is (nil? (#'instruction/need after (citizen after id) 1000)))
      (doseq [q original]
        (let [old (d/entity after (:db/id q))]
          (is (= :obsolete (:question/status old)))
          (is (= (:question/causes q) (:question/causes old)))))
      (is (= 3 (count (town/questions (sleep after id) id)))))))

(deftest one-garment-requires-cloth-and-thread-even-without-a-supplier
  (let [db (-> (town/initial-town)
               (ask :robert :supplier :clothing-block 48)
               (demand/sale :robert :garment 8)
               (ask :robert :price :cloth 11)
               (ask :robert :availability :thread 1)
               (d/db-with [{:citizen/id :robert,
                            :citizen/inventory {:garment 7, :thread 2},
                            :citizen/discovered-places {},
                            :citizen/trade-memory {}}
                           {:place/id :robert-chest,
                            :chest/inventory {:thread 1}}]))
        after (sleep db :robert)
        partial (d/db-with
                  after
                  [{:citizen/id :robert,
                    :citizen/action
                      {:kind :collect, :good :thread, :quantity 2, :coins 12}}])
        paid (d/db-with
               partial
               [{:citizen/id :robert,
                 :citizen/action
                   {:kind :collect, :good :thread, :quantity 4, :coins 24}}])
        thread (first (filter #(= :thread (:question/good %))
                        (questions/active (citizen after :robert))))
        done (sleep paid :robert)]
    (is (= {:cloth 6, :thread 7}
           (targets after :robert)
           (targets (sleep partial :robert) :robert)))
    (is (= 5
           (:thread (household/planning-stock partial
                                              (citizen partial :robert)))))
    (is (= :thread (#'instruction/need partial (citizen partial :robert) 1000)))
    (is (nil? (#'instruction/need paid (citizen paid :robert) 1000)))
    (is (= :resolved (:question/status (d/entity done (:db/id thread)))))
    (is (= {:cloth 6} (targets done :robert)))))

(deftest a-busy-loom-keeps-a-weavers-thread-question
  (let [db (-> (town/initial-town)
               (ask :alice :supplier :thread 6)
               (demand/sale :alice :cloth 4)
               (d/db-with [{:citizen/id :alice,
                            :citizen/knowledge {:cloth {:state :known}}}
                           {:citizen/id :hugh,
                            :citizen/action {:kind :craft,
                                             :good :cloth,
                                             :workstation :alice-loom,
                                             :complete-ms 5000}}]))
        lost (d/db-with db
                        [{:citizen/id :alice, :citizen/discovered-places {}}])]
    (is (= {:thread 12} (targets (sleep db :alice) :alice)))
    (is (empty? (targets (sleep lost :alice) :alice)))))

(deftest buying-a-makeable-input-needs-a-blocked-job-and-a-purchase-attempt
  (let [base (-> (town/initial-town)
                 (ask :robert :supplier :clothing-block 48)
                 (demand/sale :robert :garment 8)
                 (d/db-with [{:citizen/id :robert,
                              :citizen/inventory {:garment 7,
                                                  :clothing-block 5},
                              :citizen/trade-memory
                                {:expected {:sell {:garment {:coins 1000,
                                                             :quantity 1}}}}}]))
        evidence (fn [kind]
                   (d/db-with base
                              (questions/raise (citizen base :robert)
                                               :supplier :clothing-block
                                               1 {:kind kind,
                                                  :purpose :production,
                                                  :interaction 123,
                                                  :wanted 48,
                                                  :time-ms 1})))
        tried (evidence :shortage)
        lead (d/db-with
               tried
               [{:citizen/id :edith,
                 :citizen/position (:citizen/position (citizen tried :robert))}
                {:citizen/id :robert,
                 :citizen/trade-memory
                   (assoc (:citizen/trade-memory (citizen tried :robert))
                     :people {:alice {:profession :weaver,
                                      :position (:citizen/position
                                                  (citizen tried :alice))}})}])
        packed (d/db-with lead
                          [{:citizen/id :robert,
                            :citizen/inventory
                              {:garment 7, :clothing-block 5, :roots 17200}}])
        nested (d/db-with tried
                          [{:citizen/id :robert,
                            :citizen/knowledge {:garment {:state :known},
                                                :clothing-block {:state :known},
                                                :thread {:state :known}},
                            :citizen/inventory
                              {:garment 7, :clothing-block 5, :cloth 6}}])
        ready (d/db-with
                tried
                [{:citizen/id :robert,
                  :citizen/inventory
                    {:garment 7, :clothing-block 5, :thread 1, :cloth 1}}])]
    (is (empty? (targets (sleep base :robert) :robert)))
    (is (empty? (targets (sleep (evidence :repeated-failures) :robert)
                         :robert)))
    (is (= {:clothing-block 6}
           (targets (sleep tried :robert) :robert)
           (targets (sleep nested :robert) :robert)))
    (is (empty? (targets (sleep ready :robert) :robert)))
    (is (= :edith
           (:seller
             (trade/decision lead (citizen lead :robert) 1000 :cloth 1))))
    (is (empty? (targets (sleep lead :robert) :robert)))
    (is (= :household-stock
           (:kind
             (trade/decision packed (citizen packed :robert) 1000 :cloth 1))))
    (is (empty? (targets (sleep packed :robert) :robert)))
    (with-redefs [experience/supplier-reports (constantly {:alice
                                                             :out-of-stock})]
      (is (empty? (targets (sleep lead :robert) :robert))))
    (let [paused (d/db-with lead
                            [{:citizen/id :robert,
                              :citizen/availability
                                {:cloth {:alice {:wait-until ##Inf}}}}])]
      (is (= {:clothing-block 6} (targets (sleep paused :robert) :robert))))))

(deftest a-busy-loom-can-block-both-cloth-and-the-block-made-from-it
  (let [db (d/db-with
             (demand/sale (town/initial-town) :alice :garment 8)
             [[:db/retract [:place/id :alice-loom] :place/owner]
              {:citizen/id :alice,
               :citizen/inventory {:garment 7, :clothing-block 5, :thread 12},
               :citizen/knowledge {:garment {:state :known},
                                   :clothing-block {:state :known},
                                   :cloth {:state :known}},
               :citizen/trade-memory
                 {:expected {:sell {:garment {:coins 10000, :quantity 1},
                                    :cloth {:coins 1, :quantity 1}}}}}
              {:citizen/id :edith,
               :citizen/position [543.0 506.0],
               :citizen/action {:kind :craft,
                                :good :cloth,
                                :workstation :alice-loom,
                                :complete-ms 5000}}])
        db (reduce (fn [town [type good cause]]
                     (d/db-with town
                                (questions/raise (citizen town :alice)
                                                 type
                                                 good
                                                 0
                                                 {:kind cause,
                                                  :purpose :production,
                                                  :interaction 123,
                                                  :wanted 48})))
             db
             [[:supplier :cloth :failed-purchase] [:price :cloth :follow-up]
              [:supplier :clothing-block :shortage]])
        free (d/db-with db [[:db/retract [:citizen/id :edith] :citizen/action]])
        after (sleep db :alice)]
    (is (= {:cloth 1, :clothing-block 6} (targets after :alice)))
    (is (= 3 (count (questions/active (citizen after :alice)))))
    (is (empty? (targets (sleep free :alice) :alice)))))
