(ns learning-lord.town.requirement
  (:require [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]))

(defn amount
  "Measure clothing in garments, food in kcal and specific goods in units."
  [goal stock]
  (case goal
    :clothing (goods/clothing-count stock)
    :food (food/carried-kcal stock)
    (get stock goal 0)))

(defn shortfall
  "Amount still needed from a citizen's view of supply."
  [goal target stock]
  (max 0 (- target (amount goal stock))))

(defn food-units
  "Whole units of one food that would cover the remaining calories."
  [missing good]
  (let [kcal (food/kcal-per-unit good)]
    (when (pos? kcal) (long (Math/ceil (double (/ missing kcal)))))))

(defn meal-reserve
  "Units of this good needed to keep one meal in the pack."
  [good pack]
  (let [held (get pack good 0)]
    (if (and (pos? held) (pos? (food/kcal-per-unit good)))
      (min held
           (food-units (shortfall :food food/meal-kcal (dissoc pack good))
                       good))
      0)))

(defn deliverable [goal pack] (- (amount goal pack) (meal-reserve goal pack)))
