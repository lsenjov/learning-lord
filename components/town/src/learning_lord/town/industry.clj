(ns learning-lord.town.industry
  (:require [clojure.string :as str]))

(defn label [id] (str/capitalize (str/replace (name id) "-" " ")))

(defn batch
  [stage profession skill workstation hours inputs quantity & [attributes]]
  (merge {:stage stage,
          :profession profession,
          :skill skill,
          :workstation workstation,
          :hours hours,
          :inputs inputs,
          :quantity quantity}
         attributes))

(def recipes
  {:bricks (batch 1 :potter :pottery :kiln 2 {:clay 4000, :firewood 1} 4),
   :wheat (batch 1 :farmer :cultivation nil 7/2 {} 1600),
   :flour (batch 1 :miller :milling :mill 3/4 {:wheat 1600} 1400),
   :coarse-meal (batch 1 :miller :milling :mill 1/2 {:wheat 1600} 1550),
   :hand-grind (batch 1 :miller
                      :milling :hand-mill
                      2 {:wheat 1600}
                      1550 {:output :coarse-meal}),
   :bread (batch 1 :baker
                 :baking :oven
                 5/4 {:flour 1400, :firewood 1}
                 8 {:water-ml 800})})

(def grams {:bricks 1000, :wheat 1, :flour 1, :coarse-meal 1, :bread 250})
(def meals {:bread 600})
(def equipment {:miller [:mill], :baker [:oven :water-barrel]})
(def stations
  (into #{:improved-loom :improved-sawbench :hand-mill} (mapcat val equipment)))
(defn training
  [stage profession]
  (into {}
        (for [[id recipe] recipes
              :when (and (= profession (:profession recipe))
                         (<= (:stage recipe) stage))]
          [id {:state :known, :source :background}])))
