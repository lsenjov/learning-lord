(ns learning-lord.town.food
  (:require [learning-lord.town.industry :as industry]
            [learning-lord.town.goods :as stock]))

(def ^:private goods
  {:roots {:grams-per-unit 1, :kcal-per-gram 1},
   :berries {:grams-per-unit 1, :kcal-per-gram 1/2},
   :potatoes {:grams-per-unit 1, :kcal-per-gram 4/5},
   :onions {:grams-per-unit 1, :kcal-per-gram 2/5}})

(def staples [:roots :berries :potatoes :onions])
(def edible (into (vec (sort (keys industry/meals))) staples))

(def harvest {:roots 50, :berries 50})
(def batch-ms (* 15 60 1000))
(def block-ms (* 4 batch-ms))
(def provision-kcal 2400)
(def reserve-kcal (* 2 provision-kcal))
(def meal-kcal 600)

(def ^:private ms-per-kcal 36000)

(defn initial-deadline [time] (+ time (* 600 ms-per-kcal)))

(defn energy-kcal [deadline time] (/ (- deadline time) ms-per-kcal))

(defn kcal-per-unit
  [good]
  (let [{:keys [grams-per-unit kcal-per-gram]} (goods good)]
    (if grams-per-unit
      (* grams-per-unit kcal-per-gram)
      (industry/meals good 0))))

(defn carried-kcal
  [inventory]
  (transduce (map (fn [good] (* (get inventory good 0) (kcal-per-unit good))))
             +
             edible))

(defn replenish [deadline kcal] (+ deadline (long (* kcal ms-per-kcal))))

(defn portion
  "Return the remaining stock and unfilled calories."
  [source kcal-needed]
  (reduce (fn [[[inventory costs :as source] needed] good]
            (let [kcal (kcal-per-unit good)
                  eaten (min (get inventory good 0) (long (quot needed kcal)))]
              (if (pos? eaten)
                (let [[inventory costs]
                        (stock/remove-stock inventory costs good eaten)]
                  [[inventory costs] (- needed (* eaten kcal))])
                [source needed])))
    [source kcal-needed]
    edible))

(defn eat-while-hungry
  "Settle hunger in portions of up to 600 kcal at the same decision."
  [stock deadline time]
  (loop [stock stock
         deadline deadline]
    (if (and (<= deadline time) (pos? (carried-kcal (first stock))))
      (let [[stock needed] (portion stock meal-kcal)]
        (recur stock (replenish deadline (- meal-kcal needed))))
      [stock deadline])))
