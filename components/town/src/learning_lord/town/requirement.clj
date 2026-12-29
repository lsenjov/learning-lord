(ns learning-lord.town.requirement
  (:require [learning-lord.town.goods :as goods]))

(defn shortfall
  "Amount still needed from a citizen's view of supply."
  [goal target stock]
  (max 0
       (- target
          (case goal
            :clothing (goods/clothing-count stock)
            (get stock goal 0)))))
