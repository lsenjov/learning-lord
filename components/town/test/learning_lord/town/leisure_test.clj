(ns learning-lord.town.leisure-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.leisure :as leisure]
            [learning-lord.town.demand-fixture :as demand]
            [learning-lord.town.simulation :as simulation]
            [learning-lord.town.needs :as needs]))

(defn- resident
  [social boredom openness]
  {:citizen/traits {:openness openness, :extraversion 0.5},
   :citizen/needs (assoc (needs/current {} 0)
                    :social-ms social
                    :boredom boredom)})

(defn- at-home
  []
  (d/db-with
    (town/initial-town :exploration)
    [[:db/retractEntity [:citizen/id :will]]
     (merge
       (resident 240000.0 0.0 0.5)
       {:citizen/id :joan,
        :citizen/hydration [900 0],
        :citizen/inventory {:roots 4800},
        :citizen/discovered-places
          {:joan-home {:id :joan-home, :kind :home, :position [90.0 144.0]},
           :dry-well {:id :dry-well, :kind :well, :position [180.0 144.0]}}})]))

(defn- joan [db] (d/entity db [:citizen/id :joan]))

(deftest empty-outing-from-home
  (let [db (at-home)
        waiting (town/advance db 299999)
        walking (town/advance waiting 5001)
        visiting (town/advance walking 70000)
        returning (town/advance visiting 225001)
        result (town/inspect-citizen returning :joan)]
    (is (= :idle (:citizen/activity (joan waiting))))
    (is (= :walking (:citizen/activity (joan walking))))
    (is (= :visiting (:citizen/activity (joan visiting))))
    (is (= :going-home (:citizen/activity (joan returning))))
    (is (= 1 (get-in result [:outcomes :dry-well :visits])))
    (is (= 0 (get-in result [:outcomes :dry-well :successes])))
    (is (= 240000.0 (get-in result [:motivation :social-ms])))
    (is (pos? (get-in result [:motivation :exposure-ms [:place :dry-well]])))
    (is (= :seeking-water
           (:citizen/activity
             (joan (town/advance (town/make-thirsty walking :joan) 1)))))))

(deftest alternatives-depend-on-experience-and-cost
  (let [stay {:kind :stay}
        visit {:kind :visit, :place :square, :travel-ms 30000}
        walk {:kind :walk, :place :park, :travel-ms 20000}
        options [stay visit walk]
        eager (resident 240000.0 0.0 1.0)
        hesitant (resident 240000.0 0.0 0.0)
        failed (assoc eager
                 :citizen/outcomes {:square
                                      {:visits 3, :successes 0, :last-ms 0}})
        known (assoc hesitant
                :citizen/social-visits
                  {:places {:square {:morning {:visits 4,
                                               :with-company 4,
                                               :last-ms 0,
                                               :distinct-total 5,
                                               :company-total 4.0}}}})
        choose #(leisure/choose % 0 options)]
    (is (= :stay (:kind (choose hesitant))))
    (is (= :visit (:kind (choose eager))))
    (is (= :visit (:kind (choose known))))
    (is (= :stay (:kind (choose failed))))
    (is (= :visit (:kind (leisure/choose failed (* 30 86400000) options))))
    (is (= :walk (:kind (choose (resident 0.0 100.0 0.5)))))
    (is (= :stay
           (:kind (leisure/choose eager
                                  0
                                  [stay (assoc visit :travel-ms 1800000)]))))))

(deftest discretionary-time-retains-lost-capacity
  (let [db (-> (town/initial-town)
               (d/db-with [{:citizen/id :alice,
                            :citizen/inventory {:thread 6, :roots 4800},
                            :citizen/costs {:thread 30}}
                           {:citizen/id :hugh,
                            :citizen/action {:kind :craft,
                                             :good :cloth,
                                             :workstation :alice-loom,
                                             :complete-ms 3600000}}])
               (demand/sale :alice :cloth 4))]
    (doseq [activity [:walking :visiting]]
      (let [track (fn [town id]
                    (let [db (d/db-with town
                                        [{:citizen/id id,
                                          :citizen/activity activity,
                                          :citizen/idle-since-ms 0,
                                          :citizen/leisure {:kind :visit,
                                                            :at-ms 0,
                                                            :place :square}}])]
                      (#'simulation/track-time
                       db
                       (d/entity db [:citizen/id id])
                       0
                       300000
                       :idle)))
            after (-> db
                      (track :alice)
                      (track :thomas))
            citizen #(d/entity after [:citizen/id %])]
        (is (= :loom (get-in (citizen :alice) [:citizen/capacity :activity])))
        (is (= :blocked
               (get-in (citizen :alice) [:citizen/report-time :category])))
        (is (= :idle
               (get-in (citizen :thomas) [:citizen/workload :activity])))))))

(deftest a-new-duty-interrupts-the-walk-at-the-next-minute
  (doseq [[started seconds] [[305001 55] [390001 30]]]
    (let [walking (town/advance (at-home) started)
          due (d/db-with walking
                         [{:town/id :town,
                           :town/scenario :economy,
                           :town/workstations? true}
                          {:household/id :joan, :household/coins 0}
                          {:citizen/id :joan,
                           :citizen/household :joan,
                           :citizen/inventory {:roots 4800, :garment 1},
                           :citizen/clothing-until-ms 320000}])
          later (nth (iterate #(town/advance % 1000) due) seconds)]
      (is (> (:citizen/clothing-until-ms (joan later)) 360000))
      (is (nil? (leisure/active (joan later)))))))

(deftest interrupted-visits-still-inform-future-decisions
  (let [visit (town/advance (at-home) 390001)
        interrupted (town/advance (town/make-thirsty visit :joan) 1000)]
    (is (= 1
           (get-in (joan interrupted) [:citizen/outcomes :dry-well :visits])))))
