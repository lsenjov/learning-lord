(ns learning-lord.town.expansion-test
  (:require [learning-lord.town.simulation :as simulation]
            [learning-lord.town.trade :as trade]
            [learning-lord.town.supply :as supply]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.equipment :as equipment]
            [learning-lord.town.household :as household]
            [clojure.test :refer [is deftest]]
            [datascript.core :as d]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.food :as food]
            [learning-lord.town.interface :as town]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.production :as production]))

(def grain-town (delay (town/expanded-town 1)))

(deftest grain-settlement
  (let [db @grain-town]
    (is (= 8 (count (town/peasants (town/initial-town)))))
    (is (= 18 (count (town/peasants db))))
    (is (= 14 (count (town/plots db))))
    (is (= 180000 (reduce + (map :v (d/datoms db :aevt :household/coins)))))
    (is (= 225 (* 4760 (pricing/baseline :bread))))
    (is (= 4760 (food/carried-kcal {:bread 4760, :flour 1400, :wheat 1600})))
    (is (= #{:hand-grind :coarse-meal}
           (set (production/methods-by-good :coarse-meal))))
    (is (= [[{:bread 4160} {:bread 4160}] 0]
           (food/portion [{:bread 4760} {:bread 4760}] 600)))))

(defn- at-action
  [db id action time]
  (let [at-site (d/db-with db
                           [{:citizen/id id,
                             :citizen/action action,
                             :citizen/position (:position action)}])]
    (first (economy/step at-site
                         (d/entity at-site [:citizen/id id])
                         action
                         time
                         (inc time)
                         nil))))

(defn- finish-stage
  [db id]
  (let [person (d/entity db [:citizen/id id])
        action (:citizen/action person)]
    (first (economy/step db
                         person
                         action
                         (:started-ms action)
                         (:complete-ms action)
                         nil))))

(defn- bake
  [db fuel]
  (let [baker #(d/entity % [:citizen/id :matilda])
        ready (d/db-with db
                         [{:citizen/id :matilda,
                           :citizen/inventory {:flour 1400, fuel 1},
                           :citizen/costs {:flour 170, fuel 5}}
                          {:household/id :matilda,
                           :household/production-water 900}])
        water (economy/prepare-food ready (baker ready) 0)
        fetched (at-action ready :matilda water 0)
        knead (economy/prepare-food fetched (baker fetched) 1)
        dough (at-action fetched :matilda knead 1)
        t (get-in (baker dough) [:citizen/action :complete-ms])
        formed (finish-stage dough :matilda)
        oven (economy/resume-project formed (baker formed))
        baking (at-action formed :matilda oven t)
        result (finish-stage baking :matilda)]
    (let [hungry (d/db-with dough
                            [{:citizen/id :matilda,
                              :citizen/energy-deadline-ms 1000,
                              :citizen/hydration [900 0]}])]
      (is (= 1000 (#'simulation/waiting-until hungry 2 (baker hungry)))))
    (let [lost (d/db-with formed
                          (cons {:citizen/id :matilda, :citizen/inventory {}}
                                (for [{:keys [e]} (d/datoms formed
                                                            :aevt
                                                            :chest/inventory)]
                                  {:db/id e, :chest/inventory {}})))
          discard (economy/resume-project lost (baker lost))
          discarded (at-action lost :matilda discard t)]
      (is (= :abandon (:kind discard)))
      (is (nil? (:citizen/project (baker discarded))))
      (is (empty? (:citizen/inventory (baker discarded)))))
    (is (= :take-water (:kind water)))
    (is (= 100
           (:household/production-water (d/entity fetched
                                                  [:household/id :matilda]))))
    (is (= {:flour 1400, fuel 1} (:citizen/inventory (baker fetched))))
    (is (= {fuel 1} (:citizen/inventory (baker dough))))
    (is (nil? (production/finishing-outputs (baker dough))))
    (is (nil? (economy/restock-estimate dough (baker dough) :bread 2)))
    (is (= {:bread 4760} (production/finishing-outputs (baker baking))))
    (is (= :dough-making (get-in (baker dough) [:citizen/action :technique])))
    (is (nil? (get-in (baker dough) [:citizen/project :workstation])))
    (is (some? (:workstation oven)))
    (is (empty? (:citizen/inventory (baker baking))))
    (is (nil? (economy/craft-location baking
                                      (d/entity baking [:citizen/id :simon])
                                      :bread)))
    (is (= {:bread 4760} (:citizen/inventory (baker result))))
    (is (nil? (:citizen/project (baker result))))
    (is (pos? (:place/released-ms (d/entity result
                                            [:place/id (:workstation oven)]))))
    result))

(deftest baking-commits-water-and-reserves-the-oven
  (bake @grain-town :firewood))

(deftest breakfast-shares-bread-and-leaves-unprepared-roots
  (let [meal (household/breakfast-food [{:citizen/inventory {:bread 1200}}
                                        {:citizen/inventory {:roots 200}}])]
    (is (= [600 600] (:served meal)))
    (is (= [{} {:roots 200}] (mapv :citizen/inventory (:changes meal))))))

(def fishing-town (delay (town/expanded-town 2)))

(defn- perform
  [db id method]
  (let [person #(d/entity % [:citizen/id id])
        action (economy/craft-location db (person db) method)
        at-site (d/db-with db
                           [{:citizen/id id,
                             :citizen/action action,
                             :citizen/position (:position action)}])
        work #(first (economy/step %
                                   (person %)
                                   (:citizen/action (person %))
                                   0
                                   36000000
                                   nil))]
    (work (work at-site))))

(deftest fishing-is-physical-and-the-net-wears-only-in-use
  (let [town @fishing-town
        fisher #(d/entity % [:citizen/id :cecily])
        db (d/db-with town [{:citizen/id :cecily, :citizen/inventory {:net 1}}])
        line (perform db :cecily :fish)
        equipped (equipment/equip db (fisher db) :net)
        caught (perform equipped :cecily :net-fishing)]
    (is (= 26 (count (town/peasants db))))
    (is (= 19 (count (town/plots db))))
    (is (nil? (economy/craft-location db (fisher db) :net-fishing)))
    (is (= {:net 1, :fish 1200} (:citizen/inventory (fisher line))))
    (is (= {:fish 3600} (:citizen/inventory (fisher caught))))
    (is (= 59 (:remaining (equipment/active caught (fisher caught) :net))))
    (is (= 1 (count (:citizen/resource-memory (fisher caught)))))))

(deftest a-pot-is-shared-and-raw-materials-are-not-meals
  (let [db (d/db-with @fishing-town
                      [{:citizen/id :gilbert,
                        :citizen/inventory {:coarse-meal 1550, :firewood 1},
                        :citizen/knowledge {:porridge {:state :known}}}
                       {:household/id :lucy, :household/production-water 3000}])
        person #(d/entity % [:citizen/id :gilbert])
        fetch-action (economy/prepare-food db (person db) 0)
        at-home (d/db-with db
                           [{:citizen/id :gilbert,
                             :citizen/action fetch-action,
                             :citizen/position (:position fetch-action)}])
        fetched (first (economy/step at-home
                                     (person at-home)
                                     fetch-action
                                     0
                                     1
                                     (fn [db _ _ time _] [db time])))
        stage-action (economy/prepare-food fetched (person fetched) 1)
        no-input (d/db-with fetched
                            [{:citizen/id :gilbert,
                              :citizen/inventory {:firewood 1}}])
        hearth (some (fn [{:keys [e v]}]
                       (when (= :hearth v) (d/entity fetched e)))
                     (d/datoms fetched :aevt :place/kind))
        no-station (d/db-with fetched [[:db/retractEntity (:db/id hearth)]])
        at-stage (d/db-with fetched
                            [{:citizen/id :gilbert,
                              :citizen/action stage-action,
                              :citizen/position (:position stage-action)}])
        [started start-time] (economy/step at-stage
                                           (person at-stage)
                                           stage-action
                                           1
                                           2
                                           (fn [db _ _ time _] [db time]))
        work (:citizen/action (person started))
        cooked (first (economy/step started
                                    (person started)
                                    work
                                    start-time
                                    (:complete-ms work)
                                    (fn [db _ _ time _] [db time])))]
    (is (= :take-water (:kind fetch-action)))
    (is (= 600
           (:household/production-water (d/entity fetched
                                                  [:household/id :lucy]))))
    (is (= :craft (:kind stage-action)))
    (is (= :porridge (:good stage-action)))
    (is (nil? (economy/prepare-food no-input (person no-input) 1)))
    (is (nil? (economy/prepare-food no-station (person no-station) 1)))
    (is (= 0 (food/carried-kcal {:coarse-meal 1550, :fish 1200})))
    (is (= 4805 (food/carried-kcal (:citizen/inventory (person cooked)))))
    (is (= 0 (:citizen/work-water (person cooked) 0)))
    (is (= 79
           (:remaining (equipment/active cooked (person cooked) :cooking-pot))))
    (is (= (:complete-ms work)
           (-> (person cooked)
               :citizen/inventory
               meta
               :lots
               :porridge
               first
               :prepared-ms)))))

(def textile-town (delay (town/expanded-town 3)))

(deftest a-live-animal-needs-a-surplus-and-the-butchers-batch-is-indivisible
  (let [db @textile-town
        seller #(d/entity % [:citizen/id :hilda])
        pen (flock/pen-for db :hilda)
        grown (d/db-with db
                         [{:db/id (:db/id pen),
                           :flock/state (assoc (:flock/state pen) :sheep 3)}])
        stocked (d/db-with db
                           [{:citizen/id :robin,
                             :citizen/inventory {:sheep 1},
                             :citizen/costs {:sheep 100}}])
        after (perform stocked :robin :meat)
        butcher (d/entity after [:citizen/id :robin])]
    (is (= 36 (count (town/peasants db))))
    (is (= 27 (count (town/plots db))))
    (is (not (availability/on-sale? db (seller db) :sheep)))
    (is (availability/on-sale? grown (seller grown) :sheep))
    (is (nil? (availability/sale-stock grown (seller grown) :sheep :choose 0)))
    (is (= {:meat 12000, :hide 1, :tallow 2000} (:citizen/inventory butcher)))
    (is (= 140 (reduce + (vals (:citizen/costs butcher)))))))

(deftest unattended-tanning-survives-a-night-and-can-only-be-collected-once
  (let [db (d/db-with @textile-town
                      [{:citizen/id :martha,
                        :citizen/inventory {:hide 1, :bark 1000},
                        :citizen/costs {:hide 20, :bark 2},
                        :citizen/work-water 3000}
                       {:household/id :martha,
                        :household/production-water 3000}])
        person #(d/entity % [:citizen/id :martha])
        started (perform db :martha :leather)
        [vat batch] (first (supply/processing started (person started)))
        time (:ready-ms batch)
        collect (#'economy/collect-batch started (person started) time)
        pickup #(first (economy/step % (person %) collect time (inc time) nil))
        result (pickup started)]
    (is (empty? (:citizen/inventory (person started))))
    (is (nil? (:citizen/action (person started))))
    (is (= (* 37 3600000) time))
    (is (nil? (#'economy/collect-batch started (person started) (dec time))))
    (is (nil? (economy/craft-location started (person started) :leather)))
    (is (= 4
           (get-in (supply/forecast started (person started) 0)
                   [:expected :leather])))
    (is (= {} (:tomorrow (supply/forecast started (person started) 0))))
    (is (= 4 (:leather (:citizen/inventory (person (pickup result))))))
    (let [legacy (d/db-with started
                            [[:db/add (:db/id vat) :place/batch
                              (dissoc batch :producer)]])
          away (d/db-with legacy
                          [{:citizen/id :martha, :citizen/position [0.0 0.0]}])
          local (#'economy/collect-batch legacy (person legacy) time)
          [collected]
            (economy/step legacy (person legacy) local time (inc time) nil)]
      (is (nil? (#'economy/collect-batch away (person away) time)))
      (is (= 4 (:leather (:citizen/inventory (person collected)))))
      (is (nil? (:place/batch (d/entity collected (:db/id vat))))))
    (is (nil? (:place/batch (d/entity result (:db/id vat)))))))

(def industrial-town (delay (town/expanded-town 4)))

(deftest industries-share-the-town-with-the-earlier-professions
  (let [db @industrial-town]
    (is (= [41 31 21]
           [(count (town/peasants db)) (count (town/plots db))
            (count (set (map :v (d/datoms db :aevt :citizen/profession))))]))
    (is (= 410000 (reduce + (map :v (d/datoms db :aevt :household/coins)))))
    (is (= 2
           (get-in (household/inspect db (d/entity db [:citizen/id :william]))
                   [:flock :sheep])))
    (is (= #{:iron :small-smelt} (set (production/methods-by-good :iron))))
    (is (= #{:bread :bread-with-charcoal}
           (set (production/methods-by-good :bread))))))

(deftest mining-wears-only-the-miners-equipped-tools
  (let [db (d/db-with @industrial-town
                      [{:citizen/id :james,
                        :citizen/inventory {:pickaxe 1, :rope 1}}])
        worker #(d/entity % [:citizen/id :james])
        db (reduce #(equipment/equip %1 (worker %1) %2) db [:pickaxe :rope])
        result (perform db :james :ore)]
    (is (= {:ore 4000} (:citizen/inventory (worker result))))
    (is (= 99 (:remaining (equipment/active result (worker result) :rope))))
    (is (< 99
           (:remaining (equipment/active result (worker result) :pickaxe))
           100))
    (is (pos? (get-in (worker result) [:citizen/benefits :pickaxe :uses])))
    (is (< (production/good-hours (worker result) :ore) 1))))

(deftest industrial-batches-are-stored-on-the-workstation
  (doseq [[id method stock ready] [[:elinor :iron {:ore 8000, :charcoal 3} 8]
                                   [:elinor :small-smelt
                                    {:ore 3000, :charcoal 2} 3]
                                   [:warren :charcoal {:firewood 4} 25]]]
    (let [db (d/db-with @industrial-town
                        [{:citizen/id id, :citizen/inventory stock}])
          worker #(d/entity % [:citizen/id id])
          result (perform db id method)]
      (is (empty? (:citizen/inventory (worker result))))
      (is (= [{:good method, :ready-ms (* 3600000 ready)}]
             (:processing (household/inspect result (worker result)))))
      (when (= id :elinor)
        (is (= 99
               (:remaining
                 (equipment/active result (worker result) :crucible))))))))

(deftest smithing-and-alternative-fuel-consume-exact-inputs
  (let [db (d/db-with @industrial-town
                      [{:citizen/id :giles,
                        :citizen/inventory {:tool-head 1, :handle 1}}])
        result (bake (perform db :giles :axe) :charcoal)]
    (is (= {:axe 1}
           (:citizen/inventory (d/entity result [:citizen/id :giles]))))))

(deftest learned-work-can-justify-tools-outside-the-starting-profession
  (let [db (d/db-with @industrial-town
                      [{:citizen/id :james,
                        :citizen/profession :weaver,
                        :citizen/inventory {:pickaxe 1},
                        :citizen/benefits {:pickaxe {:purpose :mine,
                                                     :expected-hours-saved
                                                       20.0}}}])
        worker (d/entity db [:citizen/id :james])
        choice (economy/decision db worker 0 false)]
    (is (= [:install-ware :pickaxe] ((juxt :kind :good) choice)))))

(deftest a-worn-pick-only-saves-time-while-it-lasts
  (let [db (d/db-with @industrial-town
                      [{:citizen/id :james, :citizen/inventory {:pickaxe 1}}])
        worker #(d/entity % [:citizen/id :james])
        db (-> (equipment/equip db (worker db) :pickaxe)
               (equipment/wear (worker db) :pickaxe 999/10))
        mined (perform db :james :ore)]
    (is (= 39/40 (production/good-hours (worker db) :ore)))
    (is (nil? (equipment/active mined (worker mined) :pickaxe)))
    (is (= 1 (production/good-hours (worker mined) :ore)))))

(deftest partial-tool-life-limits-actual-hours-in-darkness
  (let [db (d/db-with @industrial-town
                      [{:citizen/id :edith,
                        :citizen/inventory {:cloth 1, :thread 1, :shears 1}}])
        person #(d/entity % [:citizen/id :edith])
        db (-> (equipment/equip db (person db) :shears)
               (equipment/wear (person db) :shears 991/10))
        action (economy/craft-location db (person db) :clothing-block)
        at-home (d/db-with db
                           [{:citizen/id :edith,
                             :citizen/position (:position action)}])
        dusk (* 12 3600000)
        [working _]
          (economy/step at-home (person at-home) action dusk (inc dusk) nil)]
    (is (= (+ dusk 4590000)
           (get-in (person working) [:citizen/action :complete-ms])))
    (is (some? (equipment/active working (person working) :shears)))
    (let [done (finish-stage working :edith)]
      (is (nil? (equipment/active done (person done) :shears))))))

(deftest commercial-pies-order-only-the-missing-vegetables
  (let [stock {:potatoes 1600, :flour 1200, :firewood 1}
        costs {:potatoes 160, :flour 60, :firewood 1}
        db (d/db-with @grain-town
                      [{:citizen/id :matilda,
                        :citizen/inventory stock,
                        :citizen/costs costs,
                        :citizen/knowledge {:vegetable-pie {:state :known}}}])
        baker (d/entity db [:citizen/id :matilda])
        context (assoc (economy/production-context db baker 0)
                  :needs {:potatoes 800}
                  :tomorrow stock
                  :costs costs
                  :ingredients {}
                  :advance {}
                  :sales {}
                  :resale {})
        prices (assoc pricing/starting-prices
                 :roots 100
                 :potatoes 1/100
                 :onions 1
                 :vegetable-pie 1/10)]
    (with-redefs [trade/shopping-target (fn [_ _ _ g _ _]
                                          (case g
                                            :onions {:quote 3/50}
                                            :potatoes {:quote 1}
                                            nil))
                  trade/expected-price (fn [_ _ g] (prices g))
                  trade/decision
                    (fn [_ _ _ good n]
                      (when (= :onions good)
                        {:kind :trade, :good good, :wanted n, :seller :alice}))
                  economy/production-context (fn [& _] context)]
      (let [action (:action (#'economy/craft-or-shop db baker 0 context))
            [job] (#'economy/purchase-plan db baker 0 action)]
        (is (= :onions (:good action)))
        (is (= 800 (:wanted action)))
        (is (= {:onions 800} (:missing job)))
        (is (= {:potatoes 800, :flour 1200, :firewood 1, :onions 800}
               (:inputs job)))
        (is (= 80 (get-in job [:owned-costs :potatoes])))
        (is (= 5280 (:quantity job)))
        (is (= {:onions 800} (:missing (economy/material-needs db baker 0))))
        (is (pos? (pricing/bid-limit :onions 800 [job] prices prices 1000)))))))

(deftest interrupted-mining-spends-one-rope-use
  (let [db (d/db-with @industrial-town
                      [{:citizen/id :james, :citizen/inventory {:rope 1}}])
        worker #(d/entity % [:citizen/id :james])
        ready (equipment/equip db (worker db) :rope)
        mining (at-action ready
                          :james
                          (economy/craft-location ready (worker ready) :ore)
                          0)
        paused (economy/advance-project mining (worker mining) 300000)
        resume (economy/resume-project paused (worker paused))
        resumed (at-action paused :james resume 600000)
        done (finish-stage resumed :james)]
    (is (= {:ore 4000} (:citizen/inventory (worker done))))
    (is (= 99 (:remaining (equipment/active done (worker done) :rope))))
    (is (= 1 (get-in (worker done) [:citizen/benefits :rope :uses])))))

(deftest an-expected-delivery-cannot-start-a-batch
  (let [db (d/db-with @fishing-town
                      [{:citizen/id :gilbert,
                        :citizen/inventory {},
                        :citizen/knowledge {:porridge {:state :known}}}
                       {:household/id :lucy, :household/production-water 3000}
                       {:place/id :lucy-chest, :chest/inventory {:firewood 1}}])
        cook (d/entity db [:citizen/id :gilbert])
        forecast (assoc (economy/production-context db cook 0)
                   :tomorrow {:coarse-meal 1550, :firewood 1}
                   :needs {:porridge 600}
                   :ingredients {}
                   :advance {})
        plan (#'economy/craft-or-shop db cook 0 forecast)]
    (is (= 1 (:firewood (household/stock db cook))))
    (is (nil? (:fetch (:action plan))))
    (is (nil? (#'economy/meal-batch db cook :porridge (:tomorrow forecast))))))

(deftest forecasting-consumes-carried-water-before-stored-water
  (let [db (d/db-with @grain-town
                      [{:citizen/id :matilda, :citizen/work-water 800}
                       {:household/id :matilda, :household/production-water 0}])
        baker (d/entity db [:citizen/id :matilda])
        [water ready] (#'economy/forecast-water db baker :bread 1)
        done (#'economy/use-work-supplies water baker :bread 5000)]
    (is (= 1 ready))
    (is (= 0 (:citizen/work-water (d/entity done (:db/id baker)))))
    (is (= 0
           (:household/production-water (d/entity done
                                                  [:household/id :matilda]))))))

(deftest arriving-at-work-after-bedtime-interrupts-immediately
  (let [at 57600123
        db (d/db-with @grain-town
                      [{:citizen/id :matilda,
                        :citizen/project {:index 0,
                                          :stages [{:technique :dough-making}]},
                        :citizen/action {:kind :craft,
                                         :good :bread,
                                         :project? true,
                                         :started-ms at,
                                         :complete-ms (+ at 60000)}}])
        baker (d/entity db [:citizen/id :matilda])]
    (is (= at (#'simulation/waiting-until db at baker)))))

(deftest a-known-flour-quote-applies-to-bread
  (let [db @grain-town
        baker (d/entity db [:citizen/id :matilda])]
    (with-redefs [trade/shopping-target
                    (fn [_ _ time good _ _]
                      (when (and (= 123 time) (= :flour good)) {:quote 2/25}))]
      (let [plan (#'economy/ingredient-planner db baker 123)
            batch (plan :bread {:firewood 1})]
        (is (= {:flour 1400} (:missing batch)))
        (is (= {:flour 2/25} (:quotes batch)))))))

(deftest hunger-interrupts-travel-to-a-workstation-before-commitment
  (let [action {:kind :craft,
                :good :bread,
                :started-ms 0,
                :position [100.0 100.0],
                :batch (production/recipes :bread)}
        db (d/db-with @grain-town
                      [{:citizen/id :matilda,
                        :citizen/action action,
                        :citizen/energy-deadline-ms 1234,
                        :citizen/hydration [900 0]}])
        baker #(d/entity % [:citizen/id :matilda])
        [walking until]
          (with-redefs [simulation/move-towards (fn [db _ _ _ end] [db end])]
            (#'simulation/craft-step db (baker db) action 0 10000))
        [stopped _]
          (#'simulation/craft-step walking (baker walking) action until 10000)]
    (is (= 1234 until))
    (is (nil? (:citizen/action (baker stopped))))
    (is (nil? (:citizen/project (baker stopped))))))
