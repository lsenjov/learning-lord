(ns learning-lord.town.construction-fixture
  (:require [datascript.core :as d]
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
