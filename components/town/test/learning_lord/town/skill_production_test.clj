(ns learning-lord.town.skill-production-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.production :as production]
            [learning-lord.town.skills :as skills]))

(deftest individual-profitability-and-a-single-trial
  (let [worker {:citizen/profession :weaver,
                :citizen/skills {:spinning {:multiplier 7/10}}}
        novice (assoc worker :citizen/skills {})
        prices {:flax 1/2, :thread 23}]
    (is (= 7/10 (production/good-hours worker :thread)))
    (is (= 3 (production/good-hours novice :thread)))
    (is (= [:thread] (production/ranked-jobs worker {} prices)))
    (is (empty? (production/ranked-jobs novice {} prices)))
    (is (empty? (production/ranked-jobs worker {:thread 40} prices)))
    (is (= [{:thread 5} {:thread 114}]
           (production/complete-job {} {} prices :thread 100 5 worker)))
    (let [plan (production/material-plan worker {} prices :thread)]
      (is (= 1 (count plan)))
      (is (= 101 (pricing/bid-limit :flax 200 plan prices 1000))))))

(deftest personal-labour-limits-the-planning-horizon
  (let [prices {:flax 1/2, :thread 40}
        novice {:citizen/profession :weaver, :citizen/skills {}}]
    (is (= 4
           (count (production/material-plan novice
                                            {}
                                            {}
                                            prices
                                            prices
                                            nil
                                            (fn [carry _ n] [carry n])
                                            {:sales {:thread {:sales
                                                                100}}}))))))

(deftest crop-hours-include-six-handling-stages
  (let [farmer {:citizen/profession :farmer,
                :citizen/skills {:cultivation {:multiplier 1},
                                 :harvesting {:multiplier 7/10},
                                 :irrigation {:multiplier 2}}}]
    (is (= 37/10 (production/good-hours farmer :potatoes)))
    (is (= 600000 (skills/farm-ms farmer :water)))
    (is (= 2520000 (skills/farm-ms farmer :harvest)))
    (is (empty? (production/ranked-jobs farmer {} {:potatoes 72/3000})))
    (is (= [:potatoes]
           (production/ranked-jobs :farmer {} {:potatoes 72/3000})))))

(deftest commissions-preserve-the-opening-ask
  (let [worker {:citizen/skills {:woodworking {:multiplier 7/10}}}
        novice {:citizen/skills {}}
        quotation (fn [citizen]
                    (#'construction/quotation
                     citizen
                     (#'construction/with-terms {:kind :bed})))]
    (is (= (:asking (quotation worker)) (:asking (quotation novice))))
    (is (= 920 (- (:minimum (quotation novice)) (:minimum (quotation worker)))))
    (is (= 14 (skills/project-hours worker :bed 20)))
    (is (= 240 (skills/project-hours worker :well 80)))))
