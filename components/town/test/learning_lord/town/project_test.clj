(ns learning-lord.town.project-test
  (:require [clojure.test :refer [deftest is testing]]
            [datascript.core :as d]
            [learning-lord.town.project :as project]))

(def hour-ms 3600000)

(defn- town-with
  [attrs]
  (d/db-with
    (d/empty-db)
    [(merge
       {:db/id 1, :citizen/id :worker, :citizen/inventory {}, :citizen/costs {}}
       attrs)]))

(deftest project-start-commits-stage-inputs-once
  (let [town (town-with {:citizen/inventory {:wood 4},
                         :citizen/costs {:wood 12}})
        citizen (d/entity town 1)
        plan (project/begin citizen
                            :thing [{:technique :carpentry,
                                     :hours 1,
                                     :inputs {:wood 2},
                                     :workstation :bench}]
                            100 false)
        started (project/start town citizen plan :fixture-1 100)
        worker (d/entity started 1)]
    (is (= {:wood 2} (:citizen/inventory worker)))
    (is (= 6 (:input-cost (:citizen/project worker))))
    (is (= :fixture-1 (:workstation (:citizen/project worker))))
    (is (= :fixture-1 (:workstation (:citizen/action worker))))
    (is (= true (:committed? (:citizen/project worker))))))

(deftest project-start-merges-context-and-uses-skill-duration
  (let [town (town-with {:citizen/skills {:carpentry {:multiplier 1}}})
        citizen (d/entity town 1)
        plan (assoc (project/begin citizen
                                   :thing [{:technique :carpentry, :hours 1}]
                                   0 false)
               :context {:position [2 3], :activity :making-thing})
        started (project/start town citizen plan nil 0)
        action (:citizen/action (d/entity started 1))]
    (is (= (* 1 hour-ms) (:duration-ms action)))
    (is (= [2 3] (:position action)))
    (is (= :making-thing (:activity action)))))

(deftest salad-project-does-not-replace-an-existing-project
  (let [existing {:method :table, :stages []}
        town (town-with {:citizen/project existing,
                         :citizen/skills {:food-preparation {:multiplier 1}}})
        citizen (d/entity town 1)
        plan (project/begin citizen
                            :salad [{:technique :food-preparation, :hours 1/10}]
                            0 false)
        started (project/start town citizen plan nil 0)
        worker (d/entity started 1)
        [done status] (project/advance started worker (* hour-ms 1/10))]
    (is (= 300000 (:duration-ms (:citizen/action worker))))
    (is (false? (project/interruptible? worker 1)))
    (is (= existing (:citizen/project worker)))
    (is (= :salad (:method (:citizen/cold-project worker))))
    (is (= :finished status))
    (is (= existing (:citizen/project (d/entity done 1))))
    (is (nil? (:citizen/cold-project (d/entity done 1))))))

(deftest interruptions-preserve-work-and-station-without-paused-time
  (let [town (town-with {:citizen/skills {:carpentry {:multiplier 1}}})
        citizen (d/entity town 1)
        plan (project/begin citizen
                            :thing [{:technique :carpentry,
                                     :hours 2,
                                     :continuous? false}]
                            0 false)
        started (project/start town citizen plan :fixture-1 0)
        [paused status saved]
          (project/advance started (d/entity started 1) hour-ms)
        after-pause (d/entity paused 1)
        resumed
          (project/start paused after-pause saved :fixture-1 (* 20 hour-ms))
        [done final-status]
          (project/advance resumed (d/entity resumed 1) (* 21 hour-ms))]
    (is (= :paused status))
    (is (= hour-ms (:remaining-ms (:citizen/project after-pause))))
    (is (= :fixture-1 (:workstation (:citizen/project after-pause))))
    (is (= :finished final-status))
    (is (nil? (:citizen/project (d/entity done 1))))
    (is (nil? (:citizen/action (d/entity done 1))))))

(deftest completion-advances-and-releases-current-station
  (let [town (town-with {:citizen/skills {:first-tech {:multiplier 1},
                                          :second-tech {:multiplier 1}}})
        citizen (d/entity town 1)
        plan (project/begin citizen
                            :thing [{:technique :first-tech, :hours 1}
                                    {:technique :second-tech, :hours 1}]
                            0 false)
        started (project/start town citizen plan :first-fixture 0)
        [next-db status next-project]
          (project/advance started (d/entity started 1) hour-ms)]
    (is (= :next status))
    (is (nil? (:workstation next-project)))
    (is (= 1 (:index next-project)))
    (is (nil? (:citizen/action (d/entity next-db 1))))
    (is (= next-project (:citizen/project (d/entity next-db 1))))))

(deftest failed-experiment-records-one-outcome-after-final-stage
  (let [town (town-with {:citizen/skills {:first-tech {:multiplier 1}},
                         :citizen/techniques {}})
        citizen (d/entity town 1)
        plan (assoc (project/begin citizen
                                   :thing [{:technique :first-tech, :hours 1}]
                                   0 true)
               :experiment-success? false)
        started (project/start town citizen plan nil 0)
        [done status]
          (project/advance started (d/entity started 1) (* 10 hour-ms))
        worker (d/entity done 1)]
    (is (= :failed status))
    (is (= {:failures 1, :last-ms (* 10 hour-ms), :success? false}
           (get-in worker [:citizen/experiments :thing])))
    (is (nil? (:citizen/project worker)))))
