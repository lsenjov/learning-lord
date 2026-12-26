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
  {:wool (batch 3 :shepherd :shearing :sheep-pen 1 {} 1200),
   :sheep (batch 3 :shepherd :husbandry :sheep-pen 2 {} 1),
   :tend (batch 3 :shepherd :husbandry :sheep-pen 1/2 {} 0 {:tradable? false}),
   :meat (batch 3 :butcher
                :butchery :butchers-block
                2 {:sheep 1}
                12000 {:joint {:hide 1, :tallow 2000}}),
   :leather (batch 3 :tanner
                   :tanning :tanning-vat
                   1 {:hide 1, :bark 1000}
                   4 {:water-ml 3000, :passive-hours 36}),
   :yarn (batch 3 :weaver :spinning nil 1 {:wool 400} 8),
   :woollen-cloth (batch 3 :weaver :weaving :loom 1 {:yarn 6} 2),
   :woollen-garment
     (batch 3 :tailor :sewing nil 4 {:woollen-cloth 4, :yarn 2} 1),
   :reinforced-garment
     (batch 3 :tailor :sewing nil 5 {:cloth 5, :leather 2, :thread 3} 1),
   :blanket (batch 3 :tailor :sewing nil 2 {:woollen-cloth 4, :yarn 1} 1),
   :candle
     (batch 3 :chandler :chandlery :candle-bench 1 {:tallow 1000, :thread 1} 8),
   :shoes (batch 3
                 :shoemaker
                 :shoemaking
                 :shoemakers-bench
                 2
                 {:leather 2, :thread 1}
                 1),
   :meat-pie (batch 3 :baker
                    :baking :oven
                    3/2 {:meat 1500, :flour 1250, :onions 400, :firewood 1}
                    10 {:water-ml 500}),
   :meat-stew (batch 3 :cook
                     :cooking :hearth
                     1 {:meat 1500, :potatoes 1400, :onions 600, :firewood 1}
                     7 {:water-ml 1800, :requires :cooking-pot}),
   :bricks (batch 1 :potter :pottery :kiln 2 {:clay 4000, :firewood 1} 4),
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
  {:wool 1,
   :sheep 0,
   :meat 1,
   :hide 3000,
   :tallow 1,
   :bark 1,
   :leather 500,
   :yarn 50,
   :woollen-cloth 150,
   :woollen-garment 700,
   :reinforced-garment 1700,
   :blanket 650,
   :candle 130,
   :shoes 1000,
   :meat-pie 300,
   :meat-stew 550,
   :bricks 1000,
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
  {:meat-stew 600,
   :meat-pie 600,
   :bread 600,
   :smoked-fish 600,
   :vegetable-pie 600,
   :porridge 600,
   :vegetable-stew 600,
   :fish-stew 600})
(def equipment
  {:shepherd [:sheep-pen],
   :butcher [:butchers-block],
   :tanner [:tanning-vat :water-barrel],
   :shoemaker [:shoemakers-bench],
   :chandler [:candle-bench],
   :miller [:mill],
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
