(ns learning-lord.town.interface-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.household :as household]
            [learning-lord.town.exploration :as exploration]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.simulation :as simulation]))

(defn- remembered-water
  [db citizen]
  (town/remembered-sources db citizen :water))

(defn- observation-ids
  [db citizen]
  (into #{}
        (map :db/id)
        (:observation/_citizen (d/entity db [:citizen/id citizen]))))

(defn- move-citizen
  [db citizen position]
  (d/db-with db [[:db/add [:citizen/id citizen] :citizen/position position]]))

(defn- at-time [db ms] (d/db-with db [{:town/id :town, :town/time-ms ms}]))

(deftest market-summary-rolls-over-and-includes-new-trades-for-all-goods
  (let [day-ms (* 24 60 60 1000)
        second-day-ms (* 18 60 60 1000)
        ninetieth-day-ms (+ second-day-ms (* 88 day-ms))
        next-day-ms (+ ninetieth-day-ms day-ms)
        sale (fn [good time-ms quantity coins]
               {:trade/entry {:good good,
                              :time-ms time-ms,
                              :quantity quantity,
                              :coins coins,
                              :outcome :accepted}})
        initial (d/db-with (at-time (town/initial-town) ninetieth-day-ms)
                           [(sale :roots 0 100 100)
                            (sale :roots second-day-ms 2 6)
                            (sale :berries ninetieth-day-ms 10 2)])
        market (town/refresh-market initial nil)
        updated
          (d/db-with
            (at-time initial next-day-ms)
            [(sale :berries next-day-ms 4 1) (sale :roots (dec next-day-ms) 2 1)
             (sale :roots next-day-ms 8 8) (sale :roots next-day-ms 2 6)
             {:trade/entry
                {:good :roots, :time-ms next-day-ms, :outcome :unaffordable}}])
        new-market (town/refresh-market updated market)
        roots (town/market-days new-market :roots)
        berries (town/market-days new-market :berries)]
    (is (= [1]
           (mapv :day
             (town/market-days (town/refresh-market (town/initial-town) nil)
                               :roots))))
    (is (= (vec (range 1 91)) (mapv :day (town/market-days market :roots))))
    (is (= 100 (:units (first (town/market-days market :roots)))))
    (is (= (vec (range 1 91))
           (mapv :day (town/completed-days new-market :roots 90))))
    (is (= 100 (:units (first (town/completed-days new-market :roots 90)))))
    (is (= (vec (range 84 91))
           (mapv :day (town/completed-days new-market :roots 7))))
    (is (= (vec (range 2 92)) (mapv :day roots)))
    (is (= [2 2 10] (filterv pos? (mapv :units roots))))
    (is (= [10 4] (filterv pos? (mapv :units berries))))
    (is (= (mapv :day roots) (mapv :day berries)))
    (is (= 1 (get-in (peek roots) [:failures :unaffordable])))
    (is (= 1/2 (:average (nth roots 88))))
    (is (= {:low 1, :high 3, :average 7/5}
           (select-keys (peek roots) [:low :high :average])))
    (is (= 1/4 (:average (peek berries))))
    (is (= new-market (town/refresh-market updated new-market)))))

(defn- place [db id] (some #(when (= id (:id %)) %) (town/places db)))

(defn- move-to-well
  [db citizen]
  (move-citizen db citizen (:position (place db :chapel-well))))

(deftest well-memory
  (let [initial (town/initial-town :exploration)
        both-observed (-> initial
                          (move-to-well :joan)
                          (move-to-well :will)
                          (town/observe-well :joan)
                          (town/observe-well :will))
        well-dry (town/set-well-water both-observed false)
        joan-observed (town/observe-well well-dry :joan)]
    (is (= #{} (remembered-water initial :joan)))
    (is (= #{:chapel-well} (remembered-water both-observed :joan)))
    (is (= #{:chapel-well} (remembered-water both-observed :will)))
    (is (= #{:chapel-well} (remembered-water well-dry :joan)))
    (is (= #{:chapel-well} (remembered-water well-dry :will)))
    (is (= #{} (remembered-water joan-observed :joan)))
    (is (= #{:chapel-well} (remembered-water joan-observed :will)))
    (is (= #{} (town/remembered-sources joan-observed :will :grain)))
    (is (= 2 (count (observation-ids joan-observed :joan))))
    (is (= 1 (count (observation-ids both-observed :joan))))
    (is (= (observation-ids both-observed :will)
           (observation-ids joan-observed :will)))))

(deftest latest-observation
  (let [wet (-> (town/initial-town :exploration)
                (move-to-well :joan)
                (at-time 23)
                (town/observe-well :joan))
        dry (town/set-well-water wet false)
        same-time (town/observe-well dry :joan)
        refilled (town/set-well-water same-time true)
        observed (town/observe-well (at-time refilled 74) :joan)
        timestamps (map :v (d/datoms observed :aevt :observation/time-ms))]
    (is (= #{} (remembered-water same-time :joan)))
    (is (= #{:chapel-well} (remembered-water observed :joan)))
    (is (= 3 (count (observation-ids observed :joan))))
    (is (= [23 23 74] timestamps))))

(deftest independent-memories
  (let [initial (-> (town/initial-town :exploration)
                    (move-to-well :joan)
                    (move-to-well :will)
                    (town/observe-well :joan)
                    (town/observe-well :will))
        other-observation {:observation/citizen [:citizen/id :joan],
                           :observation/activity :draw,
                           :observation/place [:place/id :chapel-well],
                           :observation/good :water,
                           :observation/available? true,
                           :observation/time-ms (town/time-ms initial)}
        observed (-> initial
                     (town/set-well-water false)
                     (town/observe-well :joan)
                     (town/observe-well :will)
                     (d/db-with
                       [{:db/id -1, :place/id :other-well}
                        (assoc other-observation :observation/place -1)
                        (assoc other-observation :observation/activity :trade)
                        (assoc other-observation :observation/good :grain)]))
        observations (observation-ids observed :joan)]
    (is (= #{:other-well} (remembered-water observed :joan)))
    (is (= #{:chapel-well} (town/remembered-sources observed :joan :grain)))
    (is (= 5 (count observations)))
    (is (every? observations (observation-ids initial :joan)))
    (is (= 2 (count (observation-ids observed :will))))))

(defn- peasant [db name] (some #(when (= name (:name %)) %) (town/peasants db)))

(defn- discovered
  [db citizen id]
  (some #(when (= id (:id %)) %) (town/discovered-places db citizen)))

(defn- until
  [db reached?]
  (let [deadline (+ (town/time-ms db) 1200000)]
    (loop [db db]
      (cond (reached? db) db
            (< (town/time-ms db) deadline) (recur (town/advance db 100))
            :else (throw (ex-info "Simulation did not reach the expected state."
                                  {:time-ms (town/time-ms db)}))))))

(defn- both-drank? [db] (not-any? :thirsty? (town/peasants db)))

(defn- stocked
  [db]
  (d/db-with db
             (for [citizen [:joan :will]]
               {:citizen/id citizen, :citizen/inventory {:roots 7200}})))

(deftest water-exploration
  (let [initial (stocked (town/initial-town :exploration))
        will-sees (until initial #(discovered % :will :chapel-well))
        will-drinks (until will-sees #(not (:thirsty? (peasant % :will))))
        joan-sees-dry (until initial #(discovered % :joan :dry-well))
        joan-inspects (until joan-sees-dry #(seq (observation-ids % :joan)))
        dry-well (place initial :dry-well)
        full-well (place initial :chapel-well)
        exploring (town/tick joan-inspects)
        joan-sees-full (until exploring #(discovered % :joan :chapel-well))
        joan (d/entity joan-sees-full [:citizen/id :joan])
        continuing (-> joan-sees-full
                       (d/db-with [{:db/id (:db/id joan),
                                    :citizen/discovered-places
                                      (dissoc (:citizen/discovered-places joan)
                                        :chapel-well)}])
                       town/tick)
        diverted (town/tick joan-sees-full)
        drank (until diverted both-drank?)]
    (is (= {:home 2, :well 2, :tree 2, :rock 2, :forest 1}
           (frequencies (map :kind (town/places initial)))))
    (doseq [citizen [:joan :will]]
      (is (= 300 (:water-ml (peasant initial citizen))))
      (is (:thirsty? (peasant initial citizen)))
      (is (empty? (filter #(= :well (:kind %))
                    (town/discovered-places initial citizen)))))
    (is (nil? (discovered will-sees :joan :chapel-well)))
    (is (empty? (remembered-water will-sees :will)))
    (is (= #{:chapel-well} (remembered-water will-drinks :will)))
    (is (every? #(<= 60000 (town/time-ms %) 240000)
                [will-drinks joan-inspects drank]))
    (is (= (dissoc dry-well :has-water?)
           (discovered joan-sees-dry :joan :dry-well)))
    (is (empty? (observation-ids joan-sees-dry :joan)))
    (let [[x y] (:position (peasant joan-inspects :joan))
          [wx wy] (:position dry-well)]
      (is (< (Math/hypot (- x wx) (- y wy)) 0.14)))
    (is (:thirsty? (peasant joan-inspects :joan)))
    (is (= (- 300 (/ (town/time-ms joan-inspects) 36000))
           (:water-ml (peasant joan-inspects :joan))))
    (is (= 1 (count (observation-ids joan-inspects :joan))))
    (is (empty? (remembered-water joan-inspects :joan)))
    (is (not= (:position dry-well) (:position (peasant exploring :joan))))
    (is (nil? (discovered exploring :joan :chapel-well)))
    (is (= (observation-ids joan-inspects :joan)
           (observation-ids joan-sees-full :joan)))
    (is (not= (:position (peasant continuing :joan))
              (:position (peasant diverted :joan))))
    (let [[x y] (:position (peasant joan-sees-full :joan))
          [nx ny] (:position (peasant diverted :joan))
          [wx wy] (:position full-well)
          before (Math/hypot (- wx x) (- wy y))
          after (Math/hypot (- wx nx) (- wy ny))
          walked (Math/hypot (- nx x) (- ny y))]
      (is (< after before))
      (is (< (abs (- before (+ walked after))) 1e-9)))
    (is (= (:position full-well) (:position (peasant drank :joan))))
    (is (= #{:chapel-well} (remembered-water drank :joan)))
    (let [later (town/advance drank 251)]
      (is (= (+ (town/time-ms drank) 251) (town/time-ms later)))
      (is (= (mapv #(-> %
                        (update :water-ml - (/ 251 36000))
                        (update :energy-kcal - (/ 251 36000)))
               (town/peasants drank))
             (town/peasants later))))))

(deftest later-thirst
  (let [drank (until (stocked (town/initial-town :exploration)) both-drank?)
        [x y :as well] (:position (place drank :chapel-well))
        thirsty (-> drank
                    (move-citizen :joan [(- x 3.0) (- y 4.0)])
                    (town/make-thirsty :joan))
        first-step (town/advance thirsty 100)
        near-well (town/advance first-step 3400)
        arrived (town/advance near-well 100)]
    (let [[nx ny] (:position (peasant first-step :joan))]
      (is (< (abs (- nx (- x 2.916))) 1e-9))
      (is (< (abs (- ny (- y 3.888))) 1e-9)))
    (is (every? #(:thirsty? (peasant % :joan)) [first-step near-well arrived]))
    (is (= well (:position (peasant arrived :joan))))
    (is (not (:thirsty? (peasant (town/advance arrived 60000) :joan))))))

(deftest exploration-exhausted
  (let [initial (town/set-well-water (town/initial-town :exploration) false)
        regions (set (map :center (exploration/regions initial)))
        exploring (town/advance initial 30000)
        explored (town/advance exploring 1170000)
        later (town/advance explored 100)]
    (is (not= (town/explored-regions exploring :joan)
              (town/explored-regions exploring :will)))
    (doseq [citizen [:joan :will]]
      (is (= regions (town/explored-regions explored citizen)))
      (is (:thirsty? (peasant explored citizen)))
      (is (= :foraging (:activity (peasant explored citizen))))
      (is (empty? (remembered-water explored citizen)))
      (is (= 2 (count (observation-ids explored citizen)))))
    (is (= (mapv #(-> %
                      (update :water-ml - (/ 100 36000))
                      (update :energy-kcal - (/ 100 36000)))
             (town/peasants explored))
           (town/peasants later)))
    (is (= 1200100 (town/time-ms later)))))

(deftest elapsed-time
  (let [initial (town/initial-town :exploration)
        short-step (town/advance initial 99)
        chunks [99 1 71983 153 18617 10517 70849 14031 60000]
        split (reduce town/advance initial chunks)
        whole (town/advance initial (reduce + chunks))]
    (is (= 0 (town/time-ms initial)))
    (is (identical? initial (town/advance initial 0)))
    (is (= 99 (town/time-ms short-step)))
    (let [[x y] (:position (peasant short-step :joan))]
      (is (< (abs (- x 89.8614)) 1e-9))
      (is (= 144.0 y)))
    (is (every? both-drank? [whole split]))
    (is (every? #(= (reduce + chunks) (town/time-ms %)) [whole split]))
    (let [timestamps (map :v (d/datoms split :aevt :observation/time-ms))]
      (is (= 3 (count timestamps)))
      (is (apply < timestamps)))))

(defn- look-from
  [db citizen position]
  (d/db-with
    db
    [(assoc (#'simulation/sight db position (d/entity db [:citizen/id citizen]))
       :db/id [:citizen/id citizen])]))

(deftest circular-sight
  (let [db (d/db-with (town/initial-town :exploration)
                      [{:place/id :inside,
                        :place/kind :tree,
                        :place/position [144.0 132.0]}
                       {:place/id :boundary,
                        :place/kind :tree,
                        :place/position [180.0 84.0]}
                       {:place/id :outside,
                        :place/kind :tree,
                        :place/position [156.0 156.0]}])
        seen (look-from db :joan [96.0 84.0])]
    (is (discovered seen :joan :inside))
    (is (discovered seen :joan :boundary))
    (is (nil? (discovered seen :joan :outside)))
    (is (nil? (discovered seen :will :boundary)))))

(deftest region-coverage
  (let [db (d/db-with (town/initial-town :exploration)
                      [{:town/id :town, :town/dimensions [120.0 108.0]}])
        region [48.0 48.0]
        seen-left (look-from db :joan [0.0 48.0])
        seen-both (look-from seen-left :joan [96.0 48.0])]
    (testing
      "The center and all four corners must be visible together to certify a region"
      (is (not (contains? (town/explored-regions seen-left :joan) region)))
      (is (not (contains? (town/explored-regions seen-both :joan) region))))
    (testing
      "Each center certifies its region, including the partial regions on the boundary"
      (is (= #{[48.0 48.0] [48.0 102.0] [108.0 48.0] [108.0 102.0]}
             (set (map :center (exploration/regions db)))))
      (doseq [{:keys [center]} (exploration/regions db)]
        (is (contains? (town/explored-regions (look-from db :joan center) :joan)
                       center))))))

(deftest exploration-chooses-the-shortest-reachable-route
  (let [db (town/initial-town :exploration)
        start [48.0 140.0]
        near [48.0 144.0]
        far [48.0 48.0]
        choose (fn [distances]
                 (with-redefs [navigation/path-distance
                                 (fn [_ _ point] (distances point ##Inf))]
                   (exploration/target db {} start)))]
    (is (= {:position far} (choose {near 110.0, far 92.0})))
    (is (= {:position far} (choose {near 92.0, far 92.0})))
    (is (= {:position near} (choose {near 4.0, far 92.0})))
    (is (nil? (choose {})))))

(deftest remembered-landmarks
  (let [initial (town/initial-town :exploration)
        [x y :as home] (:position (place initial :joan-home))
        exploring (look-from initial :joan home)
        changed (d/db-with exploring
                           [{:place/id :joan-home, :place/kind :rock}
                            {:place/id :new-tree,
                             :place/kind :tree,
                             :place/position home}])
        distant (look-from changed :joan [(+ x 96.0) y])
        vanished (d/db-with distant
                            [[:db/retractEntity [:place/id :joan-home]]])
        returned (look-from vanished :joan home)]
    (is (= :home (:kind (discovered distant :joan :joan-home))))
    (is (nil? (discovered distant :joan :new-tree)))
    (is (nil? (discovered returned :joan :joan-home)))
    (is (= :tree (:kind (discovered returned :joan :new-tree))))))

(deftest manual-well-inspection
  (let [initial (town/initial-town :exploration)
        well-in-sight (until initial #(discovered % :will :chapel-well))]
    (is (identical? initial (town/observe-well initial :joan)))
    (is (identical? well-in-sight (town/observe-well well-in-sight :will))))
  (let [drank (until (town/initial-town :exploration)
                     #(not (:thirsty? (peasant % :will))))
        [x y :as well] (:position (place drank :chapel-well))
        approaching (-> drank
                        (town/observe-well :will)
                        (town/set-well-water false)
                        (move-citizen :will [(+ x 0.1) y])
                        (town/make-thirsty :will))
        arrived (town/tick approaching)]
    (is (= #{:chapel-well} (remembered-water approaching :will)))
    (let [[nx ny] (:position (peasant arrived :will))]
      (is (< (Math/hypot (- nx x) (- ny y)) 0.04))
      (is (not= well [nx ny])))
    (is (:thirsty? (peasant arrived :will)))
    (is (empty? (remembered-water arrived :will)))))

(def ^:private hour-ms 3600000)
(def ^:private first-bedtime (* 16 hour-ms))

(defn- activity [db citizen] (:activity (peasant db citizen)))

(deftest thirst-deadline
  (let [initial (stocked (town/initial-town :exploration))
        well (:position (place initial :chapel-well))
        drank (-> initial
                  (move-to-well :joan)
                  (look-from :joan well)
                  (town/advance 60000))
        deadline (* 6 hour-ms)
        before (town/advance drank (dec deadline))
        thirsty (town/advance before 1)]
    (is (= 900 (:water-ml (peasant drank :joan))))
    (is (= 800 (:water-ml (peasant (at-time drank (+ 60000 hour-ms)) :joan))))
    (is (= :idle (activity before :joan)))
    (is (= (:position (place initial :joan-home))
           (:position (peasant before :joan))))
    (is (> (:water-ml (peasant before :joan)) 300))
    (is (false? (:thirsty? (peasant before :joan))))
    (is (= :seeking-water (activity thirsty :joan)))
    (is (= 300 (:water-ml (peasant thirsty :joan))))
    (is (:thirsty? (peasant thirsty :joan)))))

(deftest water-before-bed
  (let [ready (-> (town/initial-town :exploration)
                  (at-time first-bedtime)
                  (d/db-with [{:place/id :chapel-well,
                               :place/position [93.0 144.0]}
                              {:place/id :dry-well,
                               :place/position [92.0 144.0],
                               :well/has-water? true}])
                  (look-from :joan [93.0 144.0])
                  (move-to-well :joan)
                  (town/observe-well :joan)
                  (town/set-well-water false)
                  (move-citizen :joan [91.0 144.0]))
        after-first (town/advance ready 1500)
        after-second (town/advance after-first 60700)
        asleep (town/finish-learning (town/advance after-second 1500))]
    (is (= :seeking-water (activity after-first :joan)))
    (is (empty? (remembered-water after-first :joan)))
    (is (= :going-home (activity after-second :joan)))
    (is (= #{:dry-well} (remembered-water after-second :joan)))
    (is (= 3 (count (observation-ids after-second :joan))))
    (is (= :sleeping (activity asleep :joan)))
    (is (= [90.0 144.0] (:position (peasant asleep :joan))))
    (is (empty? (observation-ids asleep :joan)))
    (is (= #{:dry-well} (remembered-water asleep :joan)))
    (is (= [1 2]
           (sort (map :memory/count
                   (:memory/_citizen (d/entity asleep
                                               [:citizen/id :joan]))))))))

(deftest water-discovered-on-the-way-home
  (let [ready (-> (town/initial-town :exploration)
                  (at-time first-bedtime)
                  (d/db-with [[:db/retractEntity [:place/id :chapel-well]]
                              {:place/id :dry-well, :well/has-water? true}])
                  (move-citizen :joan [265.0 144.0]))
        going-home (town/advance ready 500)
        well-seen (town/advance going-home 500)]
    (is (= :going-home (activity going-home :joan)))
    (is (= :seeking-water (activity well-seen :joan)))
    (is (discovered well-seen :joan :dry-well))
    (is (empty? (remembered-water well-seen :joan)))))

(deftest sleep-requires-actual-own-home
  (let [ready (at-time (town/initial-town :exploration) first-bedtime)
        home-replaced (-> ready
                          (d/db-with [[:db/retractEntity [:place/id :joan-home]]
                                      {:place/id :other-home,
                                       :place/kind :home,
                                       :place/position [90.0 144.0]}])
                          (town/advance 1))
        away (-> ready
                 (move-citizen :joan [375.0 144.0])
                 (look-from :joan [375.0 144.0])
                 (d/db-with [[:db/add [:citizen/id :joan]
                              :citizen/discovered-places
                              {:will-home (place ready :will-home)}]])
                 (town/advance 1))]
    (is (= :idle (activity home-replaced :joan)))
    (is (discovered home-replaced :joan :other-home))
    (is (nil? (discovered home-replaced :joan :joan-home)))
    (is (= :idle (activity away :joan)))))

(deftest uninterrupted-sleep
  (let [ready (-> (stocked (town/initial-town :exploration))
                  (at-time (dec first-bedtime))
                  (d/db-with
                    [[:db/retract [:citizen/id :joan] :citizen/hydration]
                     {:place/id :joan-home, :place/position [0.0 0.0]}
                     {:place/id :chapel-well, :place/position [1.0 0.0]}
                     {:citizen/id :joan,
                      :citizen/last-drink-ms (- first-bedtime (* 5 hour-ms))}])
                  (move-citizen :joan [1.4 0.0])
                  (look-from :joan [0.0 0.0]))
        bedtime (town/advance ready 1)
        in-bed (town/advance bedtime 1000)
        before-wake (town/advance in-bed (dec (* 8 hour-ms)))
        awake (town/advance before-wake 1)]
    (is (= 1319 (town/clock-minute ready)))
    (is (= (* 22 60) (town/clock-minute bedtime)))
    (is (= :going-home (activity bedtime :joan)))
    (is (= 400 (:water-ml (peasant bedtime :joan))))
    (is (= :sleeping (activity in-bed :joan)))
    (is (= :sleeping (activity before-wake :joan)))
    (is (:thirsty? (peasant before-wake :joan)))
    (is (neg? (:water-ml (peasant before-wake :joan))))
    (is (= (- (:water-ml (peasant in-bed :joan)) (/ (dec (* 8 hour-ms)) 36000))
           (:water-ml (peasant before-wake :joan))))
    (is (= [0.0 0.0] (:position (peasant before-wake :joan))))
    (is (= :seeking-water (activity awake :joan)))
    (is (= (* 6 60) (town/clock-minute awake)))))

(deftest clock-and-nightly-sleep
  (let [initial (stocked (town/initial-town :exploration))
        before-bed (town/advance initial (dec first-bedtime))
        first-night (town/advance before-bed (inc (* 2 hour-ms)))
        next-morning (town/advance first-night (* 8 hour-ms))
        next-night (town/advance next-morning (* 16 hour-ms))]
    (is (= 360 (town/clock-minute initial)))
    (is (= 1319 (town/clock-minute before-bed)))
    (is (= 0 (town/clock-minute first-night)))
    (is (= 480 (town/clock-minute next-morning)))
    (is (= 0 (town/clock-minute next-night)))
    (doseq [citizen [:joan :will]]
      (doseq [awake [before-bed next-morning]]
        (is (#{:idle :walking :visiting :socialising :going-home}
             (activity awake citizen)))
        (is (false? (get-in (town/inspect-citizen awake citizen)
                            [:motivation :sleeping?]))))
      (is (= :sleeping (activity first-night citizen)))
      (is (= :sleeping (activity next-night citizen)))
      (is (= (:position (peasant initial citizen))
             (:position (peasant first-night citizen))
             (:position (peasant next-night citizen))))
      (is (= #{:chapel-well} (remembered-water next-night citizen))))))

(deftest legacy-citizen
  (let [legacy (-> (town/initial-town :exploration)
                   (d/db-with [[:db/retract [:citizen/id :joan] :citizen/home]
                               [:db/retract [:citizen/id :joan]
                                :citizen/discovered-places]
                               [:db/retract [:citizen/id :joan]
                                :citizen/explored-regions]
                               {:citizen/id :joan, :citizen/thirsty? false}
                               {:citizen/id :guest,
                                :citizen/position [90.0 144.0],
                                :citizen/thirsty? true}])
                   (at-time first-bedtime))
        updated (town/advance legacy 1)
        joan (d/entity updated [:citizen/id :joan])]
    (is (false? (:thirsty? (peasant legacy :joan))))
    (is (false? (:thirsty? (peasant updated :joan))))
    (is (= 900 (:water-ml (peasant legacy :joan))))
    (is (= 300 (:water-ml (peasant legacy :guest))))
    (is (= (- 900 (/ 1 36000)) (:water-ml (peasant updated :joan))))
    (is (= :joan-home (:citizen/home joan)))
    (is (nil? (discovered updated :joan :joan-home)))
    (is (= :idle (activity updated :joan)))
    (is (= :idle (activity updated :guest)))))

(deftest missing-well-before-bed
  (let [ready (-> (town/initial-town :exploration)
                  (at-time first-bedtime)
                  (d/db-with [{:place/id :chapel-well,
                               :place/position [93.0 144.0]}
                              {:place/id :dry-well,
                               :place/position [94.0 144.0],
                               :well/has-water? true}])
                  (move-to-well :joan)
                  (look-from :joan [93.0 144.0])
                  (town/observe-well :joan)
                  (d/db-with [[:db/retractEntity [:place/id :chapel-well]]]))
        resumed (town/advance ready 61000)]
    (is (= :going-home (activity resumed :joan)))
    (is (nil? (discovered resumed :joan :chapel-well)))
    (is (= #{:dry-well} (remembered-water resumed :joan)))
    (is (= 1
           (count (remove (observation-ids ready :joan)
                    (observation-ids resumed :joan)))))))

(deftest staying-put-preserves-the-snapshot-unless-a-route-ends
  (let [start (town/initial-town)
        joan #(d/entity % [:citizen/id :joan])
        stay #(first (simulation/move-towards %
                                              (joan %)
                                              (:citizen/position (joan %))
                                              0
                                              0))
        [walking _]
          (simulation/move-towards start (joan start) [330.0 750.0] 0 1000)]
    (is (identical? start (stay start)))
    (is (some? (:citizen/route (joan walking))))
    (is (nil? (:citizen/route (joan (stay walking)))))))

(deftest walking-reuses-the-route-across-a-pause
  (let [start (town/initial-town)
        joan #(d/entity % [:citizen/id :joan])
        target [330.0 750.0]
        step #(simulation/move-towards %1 (joan %1) target %2 %3)
        [whole arrival] (step start 0 300000)
        [walking _] (step start 0 1000)
        paused (at-time walking 5000)
        [finished until] (with-redefs [navigation/route
                                         (fn [& _]
                                           (throw (ex-info "Replanned" {})))]
                           (let [[outside _] (step paused 5000 9000)]
                             (step outside 9000 300000)))]
    (is (= target
           (:citizen/position (joan whole))
           (:citizen/position (joan finished))))
    (is (= (+ arrival 4000) until))
    (is (nil? (:citizen/route (joan finished))))))

(deftest walking-replans-after-a-change
  (let [joan #(d/entity % [:citizen/id :joan])
        start (town/initial-town)
        target [330.0 750.0]
        [walking _] (simulation/move-towards start (joan start) target 0 1000)
        closed (d/db-with walking
                          [[:db/add [:place/id :joan-home] :home/room
                            (assoc (:home/room
                                     (d/entity walking [:place/id :joan-home]))
                              :door-width 0.0)]])
        moved (move-citizen walking :joan [330.0 760.0])
        [redirected _] (simulation/move-towards walking
                                                (joan walking)
                                                [160.0 550.0]
                                                1000
                                                2000)
        [relocated _]
          (simulation/move-towards moved (joan moved) target 1000 2000)
        [blocked _]
          (simulation/move-towards closed (joan closed) target 1000 2000)]
    (is (= [160.0 550.0] (:citizen/position (joan redirected))))
    (is (= [330.0 758.6] (:citizen/position (joan relocated))))
    (is (identical? closed blocked))))

(deftest a-shortcut-opening-mid-walk-does-not-change-arrival
  (let [start (move-citizen (town/initial-town) :joan [156.5 549.5])
        step #(simulation/move-towards %1
                                       (d/entity %1 [:citizen/id :joan])
                                       [160.0 552.5]
                                       %2
                                       %3)
        [_ whole] (step start 0 10000)
        [walking _] (step start 0 2000)
        [_ split] (step walking 2000 10000)
        datoms (mapv (juxt :e :a :v :tx) (d/datoms walking :eavt))
        restored (d/init-db (map #(apply d/datom %)
                              (edn/read-string (pr-str datoms)))
                            (d/schema walking))]
    (household/room-geometry
      (d/db-with walking [[:db/retract [:place/id :joan-home] :home/room]]))
    (is (= 4643
           whole
           split
           (second (step walking 2000 10000))
           (second (step restored 2000 10000))))))
