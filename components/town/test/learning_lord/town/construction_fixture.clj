(ns learning-lord.town.construction-fixture
  (:require [learning-lord.town.construction :as construction]
            [datascript.core :as d]
            [learning-lord.town.household :as household]
            [learning-lord.town.report :as report]))

(defn legacy-bed
  [db time]
  (let [customer (d/entity db [:household/id :alice])
        site (household/object-site db customer :bed)]
    (d/db-with db
               [(assoc (report/payment customer {:construction -100})
                  :household/bed-order {:kind :bed,
                                        :bed :saved-bed,
                                        :object :saved-bed,
                                        :ordered-ms time,
                                        :carpenter :thomas,
                                        :position site,
                                        :coins 100,
                                        :asked-coins 100})])))

(defn commission
  [town customer time]
  (let [request (or (:household/construction-request (household/purse town
                                                                      customer))
                    (first (construction/household-requests town customer)))
        builder (d/entity town [:citizen/id :thomas])]
    (if request
      (first (construction/commission town customer builder request time))
      town)))

(defn estate
  [town site]
  (let [terms (construction/estate-estimate town site)
        pending (construction/request-estate town site (:limit terms))]
    (commission pending
                (d/entity pending [:citizen/id :lord])
                (:town/time-ms (d/entity town [:town/id :town]) 0))))
