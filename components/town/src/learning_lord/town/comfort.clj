(ns learning-lord.town.comfort
  (:require [learning-lord.town.benefits :as benefits]
            [learning-lord.town.equipment :as equipment]
            [datascript.core :as d]))

(defn expansion?
  [town]
  (and town (boolean (:town/expansion (d/entity town [:town/id :town])))))

(defn- footwear
  [town citizen]
  (when (and town citizen (expansion? town))
    (or (equipment/active town citizen :boots)
        (equipment/active town citizen :shoes))))

(defn- rate
  [item]
  (case (:good item)
    :boots 1.18
    :shoes 1.10
    1.0))

(defn speed-factor
  [town citizen]
  (if-let [item (footwear town citizen)]
    (rate item)
    1.0))

(defn travel-ms
  [town citizen distance]
  (let [item (footwear town citizen)
        equipped (if item (min distance (:remaining item)) 0.0)
        speed (* 1.4 (if item (rate item) 1.0))]
    (+ (/ (* 1000.0 equipped) speed) (/ (* 1000.0 (- distance equipped)) 1.4))))

(defn travel-distance
  [town citizen elapsed-ms]
  (let [item (footwear town citizen)
        speed (* 1.4 (if item (rate item) 1.0))
        equipped-ms (if item (/ (* 1000.0 (:remaining item)) speed) 0.0)
        equipped-distance
          (if item (min (:remaining item) (* speed (/ elapsed-ms 1000.0))) 0.0)]
    (+ equipped-distance
       (* 1.4 (/ (max 0.0 (- elapsed-ms equipped-ms)) 1000.0)))))

(defn travel
  [town citizen distance]
  (if-let [item (when (pos? distance) (footwear town citizen))]
    (let [good (:good item)
          equipped-distance (min distance (:remaining item))
          base-ms (/ (* 1000.0 distance) 1.4)
          saved (/ (* 1000.0 equipped-distance (- 1.0 (/ 1.0 (rate item))))
                   (* 1.4 3600000.0))
          used (equipment/wear town citizen good equipped-distance)
          used (benefits/record-use used
                                    (d/entity used (:db/id citizen))
                                    good
                                    saved
                                    equipped-distance)]
      [used (- base-ms (* saved 3600000.0))])
    [town (/ (* 1000.0 distance) 1.4)]))

(defn sleep
  [town citizen floor?]
  (if (and (expansion? town) floor? (equipment/active town citizen :blanket))
    [(benefits/record-use (equipment/wear town citizen :blanket 1)
                          citizen
                          :blanket
                          0.75
                          1) 29700000]
    [town (* (if (and (expansion? town) floor?) 9 8) 3600000)]))
