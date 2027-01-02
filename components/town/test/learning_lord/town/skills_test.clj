(ns learning-lord.town.skills-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.interface :as town]
            [learning-lord.town.learning :as learning]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.skills :as skills]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))
(defn- skill
  [db id subject]
  (some #(when (= subject (:skill %)) %) (town/skills db id)))

(deftest initial-skills-are-personal
  (let [db (town/initial-town)
        legacy (d/db-with db
                          [[:db/retract [:citizen/id :alice] :citizen/skills]
                           [:db/retract [:citizen/id :joan] :citizen/skills]
                           [:db/retract [:citizen/id :joan] :citizen/home]])
        settled (town/settle db [20.0 20.0 100.0 100.0] :weaver 2)]
    (doseq [[id subjects] [[:joan #{:cultivation :irrigation :harvesting}]
                           [:alice #{:spinning :weaving}]
                           [:edith #{:cutting :sewing}]
                           [:agnes #{:felling :sawing :splitting}]
                           [:thomas #{:woodworking :construction}]]]
      (let [rows (town/skills db id)]
        (is (= 15 (count rows)))
        (is (= subjects
               (set (map :skill (filter #(= :skilled (:proficiency %)) rows)))))
        (is (every? #(= (if (subjects (:skill %)) 720000000 0) (:starting-ms %))
                    rows))))
    (is (= (town/skills db :alice) (town/skills legacy :alice)))
    (is (nil? (:citizen/home (citizen (town/make-thirsty legacy :joan) :joan))))
    (is (= (skills/initial :weaver)
           (:citizen/skills (citizen (town/advance legacy 1) :alice))))
    (is (= 2
           (count (filter #(= :settlement-1 (:household %))
                    (town/peasants settled)))))
    (doseq [{:keys [name household]} (town/peasants settled)
            :when (= household :settlement-1)]
      (is (= (skills/initial :weaver)
             (:citizen/skills (citizen settled name)))))))

(deftest continuous-proficiency-and-exclusive-practice-weights
  (doseq [[hours label multiplier]
            [[0 :novice 3] [5 :novice 5/2] [10 :beginner 2] [50 :competent 3/2]
             [200 :skilled 1] [350 :skilled 37/40] [500 :expert 17/20]
             [2000 :master 7/10] [3000 :master 7/10]]]
    (let [record (#'skills/record 0 (skills/hours-ms hours))]
      (is (= [label multiplier] ((juxt :proficiency :multiplier) record)))
      (is (= (skills/hours-ms hours) (:experience-ms record)))
      (is (= (>= hours 2000) (nil? (:next-proficiency record))))))
  (is (= [100 150 75 75 50 25 10 0]
         (map #(skills/contribution 100 %)
           [:independent :supervised :experimentation :failed :instruction
            :observation :teaching :conversation]))))

(deftest project-work-inverts-skill-and-tool-time
  (let [skilled {:citizen/skills {:construction
                                    (#'skills/record (skills/hours-ms 200) 0)}}
        novice {:citizen/skills {:construction (#'skills/record 0 0)}}
        expert {:citizen/skills {:construction
                                   (#'skills/record (skills/hours-ms 500) 0)}}
        finite-tool (assoc skilled :tools {:hammer (/ 1000 3600000)})]
    (is (= 1000 (skills/project-work-ms {} :building 1000)))
    (is (= 333 (skills/project-work-ms novice :building 1000)))
    (is (= 1176 (skills/project-work-ms expert :building 1000)))
    (is (= 1125 (skills/project-work-ms finite-tool :building 900)))
    (is (= 1350 (skills/project-work-ms finite-tool :building 1100)))))

(deftest activity-experience-is-variant-specific-hands-on-time
  (let [db (town/initial-town)
        db (d/db-with db
                      [{:citizen/id :alice,
                        :citizen/skills (skills/initial :potter)}
                       {:memory/citizen [:citizen/id :alice],
                        :memory/type :practice,
                        :practice/detail-for [:citizen/id :alice],
                        :practice/pending? true,
                        :practice/data {:skill :pottery,
                                        :activity :bowl,
                                        :mode :independent,
                                        :duration-ms 3000,
                                        :experience-ms 3000,
                                        :day 1}}
                       {:memory/citizen [:citizen/id :alice],
                        :memory/type :practice,
                        :practice/detail-for [:citizen/id :alice],
                        :practice/pending? true,
                        :practice/data {:skill :pottery,
                                        :activity :water-jug,
                                        :mode :instruction,
                                        :duration-ms 5000,
                                        :experience-ms 2500,
                                        :day 1}}])
        learned (d/db-with db (skills/learn db :alice))
        citizen (citizen learned :alice)
        experience (skills/activity-experience citizen)]
    (is (= (+ (skills/hours-ms 200) 3000) (:bowl experience)))
    (is (= (skills/hours-ms 200) (:water-jug experience)))
    (is (= 3000 (get-in citizen [:citizen/activity-experience :bowl])))))

(defn- spinner
  [hours]
  (let [db (town/initial-town :economy)]
    (d/db-with db
               (cons {:citizen/id :alice,
                      :citizen/hydration [900 0],
                      :citizen/skills
                        {:spinning (#'skills/record (skills/hours-ms hours) 0)},
                      :citizen/inventory {:salad 2400, :flax 200},
                      :citizen/action {:kind :craft,
                                       :good :thread,
                                       :activity :spinning,
                                       :position (:citizen/position
                                                   (citizen db :alice))}}
                     (for [id [:joan :will :hugh :edith :robert]]
                       [:db/retractEntity [:citizen/id id]])))))

(defn- sleep
  [db id]
  (let [time (town/time-ms db)]
    (-> (learning/start db (citizen db id) time (calendar/civil-time-ms time))
        town/finish-learning)))

(deftest timed-work-only-changes-efficiency-after-sleep
  (doseq [[hours expected] [[0 10800000] [200 3600000] [2000 2520000]]]
    (let [working (town/advance (spinner hours) 1)
          done (town/advance working (dec expected))
          pending (skill done :alice :spinning)
          learned (sleep done :alice)
          after (skill learned :alice :spinning)
          again (skill (sleep learned :alice) :alice :spinning)]
      (is (= expected
             (:complete-ms (:citizen/action (citizen working :alice)))))
      (is (= 5 (:thread (:citizen/inventory (citizen done :alice)))))
      (is (= expected
             (:pending-ms pending)
             (:acquired-ms after)
             (:last-gain-ms after)
             (:acquired-ms again)))
      (is
        (= 0 (:acquired-ms pending) (:pending-ms after) (:last-gain-ms again)))
      (is (= 1 (count (:recent after))))
      (is (= (= 2000 hours) (= (:multiplier pending) (:multiplier after))))
      (is (= expected (:duration-ms (first (:recent after))))))))

(deftest interrupted-practice-is-invariant-to-step-size
  (let [db (spinner 200)
        stop
          (fn [db]
            (->
              (economy/advance-project db (citizen db :alice) (town/time-ms db))
              (d/db-with [[:db/retract [:citizen/id :alice] :citizen/action]
                          [:db/add [:citizen/id :alice] :citizen/idle-until-ms
                           90000]])
              (town/advance 1)
              (sleep :alice)))
        once (town/advance db 30000)
        split (nth (iterate #(town/advance % 100) db) 300)
        result (stop once)]
    (is (= 30000 (:pending-ms (skill once :alice :spinning))))
    (is (= (town/skills result :alice) (town/skills (stop split) :alice)))
    (is (= 30000 (:acquired-ms (skill result :alice :spinning))))
    (is (= [0 30000 :independent 30000]
           ((juxt :start-ms :end-ms :mode :experience-ms)
             (first (:recent (skill result :alice :spinning))))))))

(deftest only-handling-and-active-professional-work-count
  (doseq [[id action subject]
            [[:joan {:kind :farm, :job :sow} :cultivation]
             [:joan {:kind :farm, :job :weed} :cultivation]
             [:joan {:kind :farm, :job :harvest} :harvesting]
             [:joan {:kind :farm, :job :water, :stage :fill} :irrigation]
             [:joan {:kind :farm, :job :water, :stage :deliver} :irrigation]
             [:alice {:kind :craft, :good :cloth} :weaving]
             [:edith {:kind :craft, :good :clothing-block} :cutting]
             [:edith {:kind :craft, :good :garment} :sewing]
             [:agnes {:kind :craft, :good :logs} :felling]
             [:agnes {:kind :craft, :good :planks} :sawing]]]
    (let [db (town/initial-town)
          well (when (= :fill (:stage action))
                 (first (filter #(= :well (:kind %)) (town/places db))))
          worker (cond-> {:citizen/id id,
                          :citizen/action (assoc action :complete-ms 5000)}
                   well (assoc :citizen/position (:position well))
                   well (assoc-in [:citizen/action :well] well))
          working (town/advance (d/db-with db [worker]) 1000)]
      (is (= 1000 (:pending-ms (skill working id subject))) [id action])))
  (doseq [action
            [{:kind :trade, :complete-ms 3000}
             {:kind :breakfast, :complete-ms 3000} {:kind :craft, :good :cloth}
             {:kind :farm, :job :water, :stage :deliver}
             {:kind :build-object, :complete-ms 3000, :waiting-for-site? true}]]
    (is (nil? (skills/sync-practice nil {:citizen/action action} 0)))))

(deftest rollups-preserve-lifetime-learning
  (let [db (sleep (town/advance (spinner 200) 3600000) :alice)
        later (fn [db day]
                (sleep (d/db-with db
                                  [{:town/id :town,
                                    :town/time-ms (* (dec day)
                                                     calendar/day-ms)}])
                       :alice))
        week (later db 7)
        daily (later week 8)
        monthly (later daily 31)
        yearly (later monthly 361)]
    (is (= 1 (count (:recent (skill week :alice :spinning)))))
    (doseq [[db bucket] [[daily :day] [monthly :month] [yearly :year]]]
      (let [summaries (filter #(= :practice-summary (:memory/type %))
                        (:memory/_citizen (citizen db :alice)))]
        (is (= [bucket] (map :memory/period summaries)))
        (is (= {:count 1, :duration-ms 3600000, :experience-ms 3600000}
               (get (:practice/totals (first summaries))
                    [:spinning :thread :independent])))
        (is (empty? (:recent (skill db :alice :spinning))))
        (is (= 3600000 (:acquired-ms (skill db :alice :spinning))))))
    (is (empty? (d/datoms yearly :aevt :practice/due)))))

(deftest older-saves-retain-practice-across-compaction
  (let [alice [:citizen/id :alice]
        practice {:memory/citizen alice,
                  :memory/type :practice,
                  :practice/detail-for alice,
                  :practice/data {:skill :pottery,
                                  :activity :bowl,
                                  :mode :independent,
                                  :duration-ms 1000,
                                  :experience-ms 1000,
                                  :day 2}}
        db (d/db-with (town/initial-town)
                      [[:db/retract alice :citizen/activity-experience]
                       {:town/id :town, :town/time-ms (* 10 calendar/day-ms)}
                       {:memory/citizen alice,
                        :memory/type :practice-summary,
                        :practice/totals {[:pottery :bowl :independent]
                                            {:duration-ms 9000}}} practice
                       (assoc practice :practice/pending? true)])
        learned (d/db-with db (skills/learn db :alice))
        total #(:bowl (skills/activity-experience (citizen % :alice)))]
    (is (= 10000 (total db)))
    (is (empty? (:practice/_detail-for (citizen learned :alice))))
    (is (= 11000
           (total learned)
           (total (d/db-with learned (skills/learn learned :alice)))))))
