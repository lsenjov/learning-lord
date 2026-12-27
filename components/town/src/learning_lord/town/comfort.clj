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
    (equipment/active-footwear town citizen)))

(def ^:private walking-speed 1.4)
(def ^:private footwear-rates {:boots 1.18, :shoes 1.10})
(def ^:private max-footwear-rate (apply max 1.0 (vals footwear-rates)))

(defn- rate [item] (get footwear-rates (:good item) 1.0))

(defn max-travel-distance
  [elapsed-ms]
  (* walking-speed max-footwear-rate (/ elapsed-ms 1000.0)))

(defn speed-factor
  [town citizen]
  (if-let [item (footwear town citizen)]
    (rate item)
    1.0))

(defn travel-ms
  [town citizen distance]
  (let [item (footwear town citizen)
        equipped (if item (min distance (:remaining item)) 0.0)
        speed (* walking-speed (if item (rate item) 1.0))]
    (+ (/ (* 1000.0 equipped) speed)
       (/ (* 1000.0 (- distance equipped)) walking-speed))))

(defn travel-distance
  [town citizen elapsed-ms]
  (let [item (footwear town citizen)
        speed (* walking-speed (if item (rate item) 1.0))
        equipped-ms (if item (/ (* 1000.0 (:remaining item)) speed) 0.0)
        equipped-distance
          (if item (min (:remaining item) (* speed (/ elapsed-ms 1000.0))) 0.0)]
    (+ equipped-distance
       (* walking-speed (/ (max 0.0 (- elapsed-ms equipped-ms)) 1000.0)))))

(defn travel
  [town citizen distance]
  (if-let [item (when (pos? distance) (footwear town citizen))]
    (let [good (:good item)
          equipped-distance (min distance (:remaining item))
          base-ms (/ (* 1000.0 distance) walking-speed)
          saved (/ (* 1000.0 equipped-distance (- 1.0 (/ 1.0 (rate item))))
                   (* walking-speed 3600000.0))
          used (equipment/wear town citizen good equipped-distance)
          used (benefits/record-use used
                                    (d/entity used (:db/id citizen))
                                    good
                                    saved
                                    equipped-distance)]
      [used (- base-ms (* saved 3600000.0))])
    [town (/ (* 1000.0 distance) walking-speed)]))
