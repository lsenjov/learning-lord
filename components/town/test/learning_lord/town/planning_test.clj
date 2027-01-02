(ns learning-lord.town.planning-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.conversation :as chat]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.demand :as demand]
            [learning-lord.town.interface :as town]
            [learning-lord.town.household :as household]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.learning :as learning]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.water :as water]
            [learning-lord.town.planning :as planning]))

(defn person [db id] (d/entity db [:citizen/id id]))
(defn pair [db] (mapv #(person db %) [:alice :hugh]))
(defn- dry-home
  []
  (d/db-with
    (town/initial-town)
    [{:household/id :alice, :household/jug? true, :household/water-ml 0}
     {:citizen/id :alice,
      :citizen/position [541.0 507.0],
      :citizen/inventory {:flax 200, :salad 600},
      :citizen/costs {:flax 16}}
     {:citizen/id :hugh,
      :citizen/position [541.0 507.0],
      :citizen/inventory {:flax 200, :salad 600},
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

(deftest a-water-refill-estimate-includes-the-jug-fill-time
  (let [db (dry-home)
        alice (person db :alice)
        home (household/home-point db alice)
        well (water/target db alice home)
        room (household/room-geometry db)
        metres (+ (navigation/path-distance room (:citizen/position alice) home)
                  (* 2 (navigation/path-distance room home (:position well))))
        estimate (#'planning/estimate db alice {:goal :water} 0)]
    (is (= (+ (/ metres (* 1.4 3600)) 1/30) (:hours estimate)))))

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

(deftest a-full-pack-only-rules-out-harvesting-when-unloading-is-impossible
  (let [db (d/db-with (dry-home)
                      [{:household/id :alice, :household/water-ml 3000}
                       {:citizen/id :alice,
                        :citizen/inventory {:flax 24399, :salad 601},
                        :citizen/knowledge {:potatoes {:state :known},
                                            :forage {:state :known}},
                        :citizen/fields {:crop {:position [541.0 507.0],
                                                :state {:crop :potatoes,
                                                        :growth 259200000,
                                                        :water 0,
                                                        :at 0,
                                                        :weeded? true}}}}])]
    (is (= :alice (:owner (planning/topic db (pair db) 0))))
    (let [full (d/db-with db
                          [{:place/id :alice-chest,
                            :chest/inventory {:flax 100000}}])]
      (is (= :hugh (:owner (planning/topic full (pair full) 0)))))))

(defn- supplied-home
  []
  (d/db-with
    (dry-home)
    [{:conversation/start-ms 0}
     {:place/id :alice-chest,
      :chest/inventory {:salad 11000},
      :chest/costs {:salad 50}}
     {:household/id :alice, :household/water-ml 3000, :household/bowls 2}
     {:citizen/id :alice,
      :citizen/hydration [900 0],
      :citizen/activity :idle,
      :citizen/clothing-until-ms 99999999}
     {:citizen/id :hugh,
      :citizen/hydration [900 0],
      :citizen/activity :idle,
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
                        :citizen/inventory {:salad 600, :bowl 1}}])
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
               :citizen/inventory {:salad 600, :clothing-block 6, :thread 1},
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
                        :citizen/inventory {:salad 600, :flax 120}}])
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
        end (planning/complete-action started moved (person started :hugh) 2)]
    (is (= 120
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
                      [{:citizen/id :alice, :citizen/inventory {:salad 600}}
                       {:citizen/id :hugh,
                        :citizen/inventory {:salad 600},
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
    (with-redefs [learning-lord.town.trade/step (fn [_ _ _ _ _ ceiling & _]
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

(deftest a-material-errand-leaves-the-helpers-meal-in-the-pack
  (let [db (d/db-with (supplied-home)
                      [{:place/id :alice-chest,
                        :chest/inventory {:potatoes 3250, :onions 11000}}
                       {:citizen/id :hugh,
                        :citizen/inventory {:potatoes 750},
                        :citizen/trade-memory
                          {:people {:will {:position [375.0 144.0],
                                           :profession :farmer}},
                           :quotes {[:will :potatoes] 1/100}}}])
        spec {:goal :potatoes,
              :task :material,
              :requester :alice,
              :target 5050,
              :intent "bring home potatoes"}
        db (plans/accept db
                         (pair db)
                         :hugh
                         spec
                         (:e (first (d/datoms db :aevt :conversation/start-ms)))
                         0)
        hugh (person db :hugh)
        bid (#'planning/supply-choice db hugh spec 0 :bid)
        job (planning/work db hugh 0)
        extra (d/db-with db
                         [{:citizen/id :hugh,
                           :citizen/inventory {:potatoes 1000, :salad 200}}])
        helper (person extra :hugh)
        delivery (planning/work extra helper 0)]
    (is (= 1800 (get-in bid [:action :wanted])))
    (is (= [:trade :potatoes 1800] ((juxt :kind :good :wanted) job)))
    (is (= 1800 (#'economy/domestic-order db hugh 0 job)))
    (is (= [:potatoes 500] ((juxt :deliver :quantity) delivery)))
    (is (= 1300 (#'economy/domestic-order extra helper 0 job)))))

(deftest delivery-rechecks-the-meal-on-arrival
  (let [db (supplied-home)
        action (household/delivery db (person db :hugh) :potatoes 500)
        here (d/db-with db
                        [{:citizen/id :hugh,
                          :citizen/position (:position action),
                          :citizen/inventory {:potatoes 1000},
                          :citizen/action action}])
        after (household/transfer here (person here :hugh) action)]
    (is (= 750 (get-in (person after :hugh) [:citizen/inventory :potatoes])))
    (is (= 250
           (get-in (d/entity after [:place/id :alice-chest])
                   [:chest/inventory :potatoes])))))

(defn- encounter
  [db]
  (some (fn [t]
          (let [next-db (chat/advance db [] t (constantly false))]
            (when (:citizen/conversation (person next-db :alice)) [next-db t])))
        (range 60000 3600000 60000)))

(defn- turn
  [db time]
  (chat/progress-active db (chat/active db) time (constantly false)))

(deftest plan-at-home-without-breakfast-or-prior-trades
  (let [db (d/db-with (supplied-home)
                      [{:household/id :alice, :household/water-ml 0}])
        [db t] (encounter db)
        asked (turn db (+ t 10000))
        agreed (turn asked (+ t 20000))
        talk (first (town/conversations agreed :alice))]
    (is (= "Household plans" (:subject talk)))
    (is (empty? (town/plans asked :alice)))
    (is (= :accepted (:status (first (town/plans agreed :alice)))))
    (is (= 2 (count (:turns (town/conversation agreed (:id talk))))))))

(deftest a-failed-water-run-can-be-reassigned-after-a-timed-report
  (let [db (agree (d/db-with (supplied-home)
                             [{:household/id :alice, :household/water-ml 0}])
                  :hugh
                  :water)
        db (d/db-with db [{:citizen/id :hugh, :citizen/discovered-places {}}])
        failed (planning/reconcile db (person db :hugh) 100)
        [db t] (encounter failed)
        before (turn db (+ t 9999))
        heard (turn before (+ t 10000))
        asked (turn heard (+ t 20000))
        agreed (turn asked (+ t 30000))
        talk (first (town/conversations heard :alice))
        details (town/conversation heard (:id talk))]
    (is (= :failed (:status (first (town/plans failed :alice)))))
    (is (plans/expecting (person before :alice) :water t))
    (is (nil? (plans/expecting (person heard :alice) :water (+ t 10000))))
    (is (.startsWith (first (get-in details [:learned :alice]))
                     (str (town/citizen-name heard :hugh) " told me")))
    (is (= :alice (:citizen (first (town/plans agreed :alice)))))
    (is (= 2 (count (town/plans agreed :alice))))))

(deftest members-can-see-a-full-jug-when-they-get-home
  (let [db (agree (d/db-with (supplied-home)
                             [{:household/id :alice, :household/water-ml 0}])
                  :hugh
                  :water)
        db (d/db-with db
                      [{:household/id :alice, :household/water-ml 3000}
                       {:citizen/id :alice, :citizen/position [100.0 144.0]}])
        db (planning/reconcile db (person db :hugh) 100)
        away (planning/reconcile db (person db :alice) 101)
        home (d/db-with away
                        [{:citizen/id :alice, :citizen/position [541.0 507.0]}])
        seen (planning/reconcile home (person home :alice) 102)]
    (is (= :superseded (:status (first (town/plans away :alice)))))
    (is (plans/expecting (person away :alice) :water 101))
    (is (nil? (plans/expecting (person seen :alice) :water 102)))
    (is (some #(= :observed (:memory/event %))
              (:memory/_citizen (person seen :alice))))))

(deftest wait-for-a-busy-loom
  (let [db (supplied-home)
        loom (d/entity db [:place/id :alice-loom])
        db (d/db-with db
                      [{:citizen/id :alice,
                        :citizen/inventory {:salad 600, :thread 6},
                        :citizen/discovered-places
                          {:alice-loom {:id :alice-loom,
                                        :kind :loom,
                                        :position (:place/position loom)}}}
                       {:citizen/id :hugh,
                        :citizen/action {:kind :craft,
                                         :workstation :alice-loom,
                                         :good :cloth,
                                         :complete-ms 5000}}])
        db (plans/accept db
                         (pair db)
                         :alice
                         {:goal :cloth,
                          :task :material,
                          :requester :hugh,
                          :target 1,
                          :intent "get cloth"}
                         (:e (first (d/datoms db :aevt :conversation/start-ms)))
                         0)
        waiting (planning/reconcile db (person db :alice) 1)
        ready (d/db-with waiting
                         [[:db/retract [:citizen/id :hugh] :citizen/action]])]
    (let [missing-thread (d/db-with db
                                    [{:household/id :alice, :household/coins 0}
                                     {:citizen/id :alice,
                                      :citizen/inventory {:cloth 1},
                                      :citizen/knowledge
                                        {:cloth {:state :known},
                                         :clothing-block {:state :known}}}])]
      (is (not (economy/waiting-for-station? missing-thread
                                             (person missing-thread :alice)
                                             1
                                             :clothing-block
                                             1))))
    (is (nil? (planning/work db (person db :alice) 1)))
    (is (= :accepted (:status (first (town/plans waiting :alice)))))
    (is (= :craft (:kind (planning/work ready (person ready :alice) 5000))))))

(deftest distinguish-lost-food-sources-from-food-already-on-the-way
  (let [db (d/db-with (dry-home)
                      [{:conversation/start-ms 0}
                       {:household/id :alice, :household/coins 0}
                       {:citizen/id :hugh, :citizen/knowledge {}}])
        db (plans/accept db
                         (pair db)
                         :hugh
                         {:goal :food, :target 9600, :intent "get food"}
                         (:e (first (d/datoms db :aevt :conversation/start-ms)))
                         0)
        carried (d/db-with db
                           [{:citizen/id :alice,
                             :citizen/inventory {:salad 9000}}])
        result (fn [db]
                 (:status (first (town/plans
                                   (planning/reconcile db (person db :hugh) 100)
                                   :alice))))]
    (is (= :failed (result db)))
    (is (= :failed (result carried)))))

(deftest a-known-but-unreachable-forest-is-not-a-fallback
  (let [db (d/db-with (dry-home)
                      [{:conversation/start-ms 0}
                       {:household/id :alice, :household/coins 0}
                       {:citizen/id :hugh,
                        :citizen/knowledge {:forage {:state :known}},
                        :citizen/discovered-places
                          {:trees {:kind :forest, :position [0.0 0.0]}},
                        :citizen/explored-regions
                          (set (map :center
                                 (learning-lord.town.exploration/regions
                                   (dry-home))))}])
        db (plans/accept db
                         (pair db)
                         :hugh
                         {:goal :food, :target 9600, :intent "get food"}
                         (:e (first (d/datoms db :aevt :conversation/start-ms)))
                         0)
        route learning-lord.town.navigation/route]
    (with-redefs [learning-lord.town.navigation/route
                    (fn [room start end]
                      (when-not (= end [0.0 0.0]) (route room start end)))]
      (is (= :failed
             (:status (first (town/plans
                               (planning/reconcile db (person db :hugh) 1)
                               :alice))))))))

(deftest sleep-adjusts-only-the-volunteers-future-bids
  (let [db (d/db-with (supplied-home)
                      [{:household/id :alice, :household/water-ml 0}
                       {:citizen/id :alice, :citizen/inventory {:salad 600}}
                       {:citizen/id :hugh, :citizen/inventory {:salad 600}}])
        {:keys [owner spec]} (planning/topic db (pair db) 0)
        other (if (= owner :alice) :hugh :alice)
        db (agree db owner :water)
        plan (first (plans/assigned db (person db owner)))
        db (plans/begin db plan 1000)
        ended (+ 1000 (* 3 (:baseline-ms spec)))
        done (plans/close db plan :fulfilled ended "The jug is full.")
        informed (planning/hear done
                                (planning/encounter done (pair done) ended)
                                (:db/id (:commitment/conversation plan))
                                ended)
        asleep
          (learning/start informed (person informed owner) 57600000 79200000)
        learned (learning/finish-all asleep)
        next-day 86400000]
    (is (= 1 (plans/time-factor (person asleep owner) :water)))
    (is (nil? (:lesson (first (town/plans asleep :alice)))))
    (is (= 5/4 (plans/time-factor (person learned owner) :water)))
    (is (= 1 (plans/time-factor (person learned owner) :food)))
    (is (= 1 (plans/time-factor (person learned other) :water)))
    (is (empty? (plans/learn learned owner)))
    (is (empty? (plans/learn learned other)))
    (is (re-find #"25% more" (:lesson (first (town/plans learned :alice)))))
    (is (= owner (:owner (planning/topic informed (pair informed) next-day))))
    (is (= other (:owner (planning/topic learned (pair learned) next-day))))))

(deftest
  failed-promises-are-reviewed-before-waking-but-superseded-plans-are-skipped
  (let [db (agree (d/db-with (supplied-home)
                             [{:household/id :alice, :household/water-ml 0}])
                  :hugh
                  :water)
        plan (first (plans/assigned db (person db :hugh)))
        unnecessary (plans/close db plan :superseded 10 "No longer needed.")
        failed (planning/bedtime db (person db :hugh) 57600000)
        learned (-> failed
                    (learning/start (person failed :hugh) 57600000 79200000)
                    learning/finish-all)]
    (is (empty? (plans/learn unnecessary :hugh)))
    (is (= :failed (:status (first (town/plans learned :alice)))))
    (is (> (plans/time-factor (person learned :hugh) :water) 1))
    (is (empty? (plans/learn learned :hugh)))
    (is (some #(= :failed (:memory/event %))
              (:memory/_citizen (person learned :hugh))))))

(deftest a-volunteer-cannot-learn-from-someone-elses-delivery
  (let [db (agree (d/db-with (supplied-home)
                             [{:household/id :alice, :household/water-ml 0}])
                  :hugh
                  :water)
        db (plans/begin db (first (plans/assigned db (person db :hugh))) 10000)
        filled (d/db-with db [{:household/id :alice, :household/water-ml 3000}])
        filled (planning/complete-action db filled (person db :alice) 30000)
        home (planning/reconcile filled (person filled :hugh) 40000)]
    (is (= :superseded (:status (first (town/plans home :alice)))))
    (is (empty? (plans/learn home :hugh)))))

(deftest material-errands-follow-only-the-original-shortage
  (let [db (d/db-with (supplied-home)
                      [{:citizen/id :alice, :citizen/inventory {:salad 600}}])
        ask (fn [db time type]
              (d/db-with db
                         (questions/raise (person db :alice)
                                          type
                                          :flax
                                          time
                                          {:kind :no-supplier,
                                           :purpose :production,
                                           :wanted 120})))
        db (-> db
               (ask 0 :supplier)
               (ask 0 :availability))
        spec (first (filter #(= :flax (:goal %))
                      (#'planning/supplies db (person db :alice) 0)))
        agreed (plans/accept db
                             (pair db)
                             :hugh
                             spec
                             (:e (first
                                   (d/datoms db :aevt :conversation/start-ms)))
                             1)
        promise (first (plans/assigned agreed (person agreed :hugh)))
        qs (questions/active (person agreed :alice))
        less (d/db-with agreed
                        (for [q qs]
                          [:db/add (:db/id q) :question/target-stock 80]))
        closed (d/db-with less
                          (mapcat #(questions/close % :obsolete 2 "No work.")
                            qs))]
    (is (= 120 (:target spec)))
    (is (= spec (:commitment/spec (d/entity less (:db/id promise)))))
    (is (= spec (:commitment/spec (d/entity closed (:db/id promise)))))))

(deftest paying-for-ones-own-materials-fulfils-the-errand-once
  (let [base (supplied-home)
        order {:kind :trade, :good :flax, :responsibility :flax}
        db (d/db-with base
                      (questions/raise (person base :alice)
                                       :supplier :flax
                                       0 {:kind :no-supplier,
                                          :purpose :production,
                                          :wanted 100}))
        agreed (plans/accept db
                             (pair db)
                             :alice
                             {:goal :flax,
                              :task :material,
                              :requester :alice,
                              :target 300,
                              :intent "get flax"}
                             (:e (first
                                   (d/datoms db :aevt :conversation/start-ms)))
                             1)
        before (-> agreed
                   (planning/start (person agreed :alice) :shopping order 2)
                   (d/db-with [{:citizen/id :alice, :citizen/action order}]))
        pay
          (fn [n]
            (let [paid (d/db-with before
                                  [{:citizen/id :alice,
                                    :citizen/action {:kind :collect,
                                                     :good :flax,
                                                     :quantity n,
                                                     :coins 10}}])
                  after (d/db-with paid
                                   (questions/purchase
                                     {:memory/citizen (person paid :alice),
                                      :memory/good :flax,
                                      :memory/outcome :accepted,
                                      :memory/occurred-ms 3}))]
              (planning/complete-action before after (person before :alice) 3)))
        paid (pay 100)
        collected (d/db-with paid
                             [[:db/retract [:citizen/id :alice] :citizen/action]
                              {:citizen/id :alice,
                               :citizen/inventory {:flax 300}}])
        end (planning/complete-action paid collected (person paid :alice) 4)]
    (is (= :in-progress (:status (first (town/plans (pay 99) :alice)))))
    (is (= :fulfilled (:status (first (town/plans paid :alice)))))
    (is (= (town/plans paid :alice) (town/plans end :alice)))))

(deftest a-helper-sources-only-the-shortfall-in-shared-storage
  (let [db (d/db-with (supplied-home)
                      [{:place/id :alice-chest,
                        :chest/inventory {:thread 3, :salad 11000}}
                       {:citizen/id :alice, :citizen/inventory {:thread 4}}
                       {:citizen/id :hugh, :citizen/inventory {:flax 200}}])
        spec {:goal :thread, :task :material, :requester :alice, :target 5}]
    (doseq [mode [:bid :work]]
      (let [choice (#'planning/supply-choice db (person db :hugh) spec 0 mode)]
        (is (= :thread (get-in choice [:action :good])))
        (is (= 5 (get-in choice [:action :domestic-quantity])))))))
