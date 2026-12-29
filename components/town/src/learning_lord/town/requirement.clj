(ns learning-lord.town.requirement
  (:require [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]))

(defn shortfall
  "Amount still needed from a citizen's view of supply."
  [goal target stock]
  (max 0
       (- target
          (case goal
            :clothing (goods/clothing-count stock)
            :food (food/carried-kcal stock)
            (get stock goal 0)))))

(defn food-units
  "Whole units of one food that would cover the remaining calories."
  [missing good]
  (let [kcal (food/kcal-per-unit good)]
    (when (pos? kcal) (long (Math/ceil (double (/ missing kcal)))))))
