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
                 8 {:water-ml 800}),
   :cord (batch 2 :ropemaker :ropemaking :ropewalk 1 {:flax 400} 8),
   :rope (batch 2 :ropemaker :ropemaking :ropewalk 3/4 {:cord 6} 1),
   :net (batch 2 :ropemaker :netting :ropewalk 3 {:cord 16} 1),
   :fish (batch 2 :fisher :fishing :fishing-spot 1 {} 1200),
   :net-fishing (batch 2 :fisher
                       :fishing :fishing-spot
                       1 {}
                       3600 {:output :fish, :requires :net}),
   :smoked-fish
     (batch 2 :fisher :smoking :drying-rack 1/2 {:fish 2400, :firewood 1} 5),
   :cooking-pot
     (batch 2 :potter :pottery :kiln 3/2 {:clay 3000, :firewood 1} 2),
   :storage-jar (batch 2 :potter :pottery :kiln 1 {:clay 2500, :firewood 1} 1),
   :vegetable-pie (batch
                    2 :baker
                    :baking :oven
                    3/2 {:flour 1200, :potatoes 1200, :onions 400, :firewood 1}
                    8 {:water-ml 500}),
   :porridge (batch 2 :cook
                    :cooking :hearth
                    1/2 {:coarse-meal 1550, :firewood 1}
                    8 {:water-ml 2400, :requires :cooking-pot}),
   :vegetable-stew (batch 2 :cook
                          :cooking :hearth
                          1 {:potatoes 3000, :onions 1500, :firewood 1}
                          5 {:water-ml 1800, :requires :cooking-pot}),
   :fish-stew (batch 2 :cook
                     :cooking :hearth
                     1 {:fish 2400, :potatoes 1200, :onions 600, :firewood 1}
                     7 {:water-ml 2000, :requires :cooking-pot})})

(def grams
  {:bricks 1000,
   :wheat 1,
   :flour 1,
   :coarse-meal 1,
   :bread 250,
   :cord 50,
   :rope 300,
   :net 800,
   :fish 1,
   :smoked-fish 300,
   :cooking-pot 1500,
   :storage-jar 2000,
   :vegetable-pie 350,
   :porridge 450,
   :vegetable-stew 650,
   :fish-stew 600})
(def meals
  {:bread 600,
   :smoked-fish 600,
   :vegetable-pie 600,
   :porridge 600,
   :vegetable-stew 600,
   :fish-stew 600})
(def equipment
  {:miller [:mill],
   :baker [:oven :water-barrel],
   :cook [:hearth :water-barrel],
   :ropemaker [:ropewalk],
   :fisher [:drying-rack]})
(def stations
  (into #{:improved-loom :improved-sawbench :hand-mill} (mapcat val equipment)))
(defn training
  [stage profession]
  (into {}
        (for [[id recipe] recipes
              :when (and (= profession (:profession recipe))
                         (<= (:stage recipe) stage))]
          [id {:state :known, :source :background}])))
