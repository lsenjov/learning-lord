(ns learning-lord.town.exploration-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.interface :as town]
            [learning-lord.town.simulation :as simulation]))

(defn- target
  [centers routes]
  (with-redefs [exploration/regions (constantly (mapv #(hash-map :center %)
                                                  centers))
                household/room-geometry (constantly nil)
                navigation/path-distance (fn [_ _ center] (routes center))]
    (exploration/target :town {} [0 0])))

(deftest target-ties-are-broken-by-center
  (let [calls (atom {})
        distance navigation/distance]
    (with-redefs [navigation/distance (fn [position center]
                                        (swap! calls update center (fnil inc 0))
                                        (distance position center))]
      (is (= {:position [0 10]} (target [[10 0] [0 10]] (constantly 10))))
      (is (= {[10 0] 1, [0 10] 1} @calls)))))

(deftest target-keeps-shortest-walkable-route
  (is (= {:position [2 0]}
         (target [[0 1] [1 0] [2 0] [50 0]] {[0 1] ##Inf, [1 0] 10, [2 0] 3}))))

(deftest target-returns-nil-when-all-centers-are-unreachable
  (is (nil? (target [[1 0] [2 0]] (constantly ##Inf)))))

(deftest sight-candidates-cover-boundaries-and-preserve-grid-order
  (let [points [{:position [-6.0 0.0], :id :first}
                {:position [0.0 0.0], :id :second}
                {:position [180.0 0.0], :id :third}]
        index (navigation/sight-point-index points :position)]
    (is (= [:first :second]
           (mapv :id (navigation/sight-candidates index [-84.0 0.0]))))))

(deftest thirsty-walks-keep-their-target-between-work-choices
  (let [initial (town/initial-town :exploration)
        citizen-id [:citizen/id :joan]
        start (d/db-with initial
                         [{:db/id citizen-id,
                           :citizen/position [90.0 144.0],
                           :citizen/discovered-places {},
                           :citizen/explored-regions #{},
                           :citizen/hydration [300 0]}])
        calls (atom [])
        original @#'simulation/work-choice
        moved (with-redefs [simulation/work-choice
                              (fn [db citizen time]
                                (swap! calls conj time)
                                (original db citizen time))]
                (town/advance start 5000))
        citizen (d/entity moved citizen-id)]
    (is (< (count @calls) 5))
    (is (not= [90.0 144.0] (:citizen/position citizen)))
    (is (= :seeking-water (:citizen/activity citizen)))
    (is (some? (:citizen/walk citizen)))
    (is (nil? (:citizen/action citizen)))))

(deftest thirsty-citizen-uses-a-well-discovered-at-the-slice-end
  (let [initial (town/initial-town :exploration)
        citizen-id [:citizen/id :joan]
        start (d/db-with initial
                         [{:place/id :chapel-well,
                           :place/position [88.6 144.0],
                           :well/has-water? true}
                          {:db/id citizen-id,
                           :citizen/position [90.0 144.0],
                           :citizen/discovered-places {},
                           :citizen/explored-regions #{},
                           :citizen/hydration [300 0]}])
        moved (town/advance start 1000)
        citizen (d/entity moved citizen-id)]
    (is (= :well
           (get-in citizen [:citizen/discovered-places :chapel-well :kind])))
    (is (= :drink (get-in citizen [:citizen/action :kind])))
    (is (= 1000 (get-in citizen [:citizen/action :started-ms])))
    (is (not= [90.0 144.0] (:citizen/position citizen)))))

(deftest thirsty-walk-ends-when-its-target-region-is-covered
  (let [initial (town/initial-town :exploration)
        citizen-id [:citizen/id :joan]
        center [48.0 144.0]
        unexplored (into #{} (map :center) (exploration/regions initial))
        start (d/db-with initial
                         [{:db/id citizen-id,
                           :citizen/position [62.0 144.0],
                           :citizen/discovered-places {},
                           :citizen/explored-regions (disj unexplored center),
                           :citizen/hydration [300 0]}])
        covered (town/advance start 1000)
        citizen (d/entity covered citizen-id)]
    (is (contains? (:citizen/explored-regions citizen) center))
    (is (nil? (:citizen/walk citizen)))))

(deftest unchanged-supplies-at-home-do-not-restart-a-search
  (let [db (town/initial-town)
        id [:citizen/id :alice]
        c (d/entity db id)
        walk (#'simulation/begin-walk
              db
              c
              0
              :seeking-water
              {:position [432.0 432.0]})
        walking (d/db-with db
                           [{:db/id id,
                             :citizen/activity :seeking-water,
                             :citizen/walk walk}])
        changed (d/db-with walking
                           [{:household/id :alice, :household/water-ml 3000}])
        resume #(#'simulation/resume-walk % (d/entity % id) 100 200)]
    (is (household/at-home? db c))
    (is (resume walking))
    (is (nil? (resume changed)))))

(deftest inspecting-a-well-interrupts-a-water-search
  (let [id [:citizen/id :joan]
        db (d/db-with (town/initial-town :exploration)
                      [{:db/id id, :citizen/position [274.0 138.0]}])
        dry (-> db
                (town/set-well-water false)
                (town/observe-well :joan))
        walk (#'simulation/begin-walk
              dry
              (d/entity dry id)
              0
              :seeking-water
              {:position [336.0 144.0]})
        walking (d/db-with dry
                           [{:db/id id,
                             :citizen/activity :seeking-water,
                             :citizen/walk walk}])
        wet (town/set-well-water walking true)
        seen (town/observe-well wet :joan)]
    (is (:citizen/walk (d/entity wet id)))
    (is (nil? (:citizen/walk (d/entity seen id))))))

(deftest a-water-search-reacts-to-new-sources-of-food-and-drink
  (let [id [:citizen/id :joan]
        db (d/db-with (town/initial-town :exploration)
                      [{:db/id id,
                        :citizen/discovered-places {},
                        :citizen/energy-deadline-ms 0,
                        :citizen/hydration [300 0]}])
        walk (#'simulation/begin-walk
              db
              (d/entity db id)
              0
              :seeking-water
              {:position [336.0 144.0]})
        walking (d/db-with db
                           [{:db/id id,
                             :citizen/activity :seeking-water,
                             :citizen/walk walk}])
        resume (fn [place kind]
                 (let [seen (d/db-with walking
                                       [{:db/id id,
                                         :citizen/discovered-places
                                           {place {:id place,
                                                   :kind kind,
                                                   :position [90.0 144.0]}}}])]
                   (#'simulation/resume-walk seen (d/entity seen id) 100 200)))]
    (is (resume :rock :rock))
    (is (nil? (resume :public :chest)))
    (is (nil? (resume :joan-home :home)))))

(deftest a-farmer-reconsiders-water-search-when-a-known-harvest-is-ready
  (let [id [:citizen/id :joan]
        crop {:crop :flax,
              :at 0,
              :growth (- farming/maturity-ms 5000),
              :water 10000,
              :weeded? true}
        db (d/db-with (town/initial-town :exploration)
                      [{:db/id id,
                        :citizen/fields {:plot {:state crop}},
                        :citizen/hydration [900 0]}])
        walk (#'simulation/begin-walk
              db
              (d/entity db id)
              0
              :seeking-water
              {:position [336.0 144.0], :purpose :work-travel})
        walking (d/db-with db
                           [{:db/id id,
                             :citizen/activity :seeking-water,
                             :citizen/walk walk}])
        resume #(#'simulation/resume-walk walking (d/entity walking id) % 6000)]
    (is (resume 4999))
    (is (nil? (resume 5000)))))

(deftest movement-stops-at-a-field-deadline-inside-a-slice
  (let [id [:citizen/id :joan]
        db (d/db-with (town/initial-town :exploration)
                      [[:db/retractEntity [:citizen/id :will]]
                       {:db/id id,
                        :citizen/hydration [900 0],
                        :citizen/fields {:plot {:state {:crop :flax,
                                                        :at 0,
                                                        :weeded? true,
                                                        :water 10000,
                                                        :growth
                                                          (- farming/maturity-ms
                                                             550)}}}}])
        choose (fn [_ _ time]
                 (if (< time 550)
                   [:seeking-water
                    {:position [336.0 144.0], :purpose :work-travel}]
                   [:idle nil]))]
    (with-redefs [simulation/work-choice choose]
      (doseq [first-step [0 250]]
        (let [after (-> db
                        (town/advance first-step)
                        (town/advance (- 1000 first-step)))]
          (is (= 550 (:citizen/idle-since-ms (d/entity after id)))))))))

(defn- commerce-walk
  [db]
  (let [id [:citizen/id :joan]
        target {:position [48.0 48.0], :looking-for [:flax]}
        walk (#'simulation/begin-walk db (d/entity db id) 0 :exploring target)]
    (d/db-with
      db
      [{:db/id id, :citizen/activity :exploring, :citizen/walk walk}])))

(defn- continuing?
  [db time]
  (boolean (#'simulation/resume-walk
            db
            (d/entity db [:citizen/id :joan])
            time
            (inc time))))

(deftest personal-trade-opportunities-interrupt-commercial-exploration
  (let [base (d/db-with (town/initial-town :exploration)
                        [{:citizen/id :joan,
                          :citizen/position [90.0 144.0],
                          :citizen/explored-regions #{},
                          :citizen/hydration [900 0],
                          :citizen/availability {:flax {:will {:wait-until
                                                                 2000}}}}])
        walking (commerce-walk base)
        near (d/db-with walking
                        [{:citizen/id :will, :citizen/position [170.0 144.0]}])
        far (d/db-with walking
                       [{:citizen/id :will, :citizen/position [180.0 144.0]}])
        news (d/db-with walking
                        [{:citizen/id :joan,
                          :citizen/availability {:flax {:will {:kind
                                                                 :restock}}}}])]
    (is (continuing? walking 1999))
    (is (not (continuing? walking 2000)))
    (is (continuing? far 100))
    (is (not (continuing? near 100)))
    (is (not (continuing? news 100)))))

(deftest a-supplier-retry-waits-until-the-next-decision-boundary
  (let [id [:citizen/id :joan]
        db (d/db-with (town/initial-town :exploration)
                      [[:db/retractEntity [:citizen/id :will]]
                       {:db/id id,
                        :citizen/hydration [900 0],
                        :citizen/explored-regions #{},
                        :citizen/availability {:flax {:will {:wait-until
                                                               550}}}}])
        calls (atom [])
        choose (fn [_ _ time]
                 (swap! calls conj time)
                 [:exploring {:position [336.0 144.0], :looking-for [:flax]}])]
    (with-redefs [simulation/work-choice choose]
      (let [after (town/advance db 1000)]
        (is (= [0] @calls))
        (town/advance after 1000)
        (is (= [0 1000] @calls))))))

(deftest sight-rechecks-remembered-positions-after-a-landmark-moves
  (let [old [96.0 96.0]
        new [576.0 576.0]
        db (d/db-with
             (town/initial-town)
             [{:place/id :marker, :place/kind :rock, :place/position old}])
        memory (simulation/sight db [12.0 96.0] nil)
        moved (d/db-with db [{:place/id :marker, :place/position new}])
        known (fn [db position]
                (get-in (simulation/sight db position memory)
                        [:citizen/discovered-places :marker :position]))]
    (is (some? (household/room-geometry db)))
    (is (= old (known moved [320.0 320.0])))
    (is (nil? (known moved old)))
    (is (= new (known moved new)))
    (is (= old (known db old)))))
