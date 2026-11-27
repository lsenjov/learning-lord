(ns learning-lord.town.food)

(def ^:private goods
  {:roots {:grams-per-unit 1, :kcal-per-gram 1},
   :berries {:grams-per-unit 1, :kcal-per-gram 1/2},
   :potatoes {:grams-per-unit 1, :kcal-per-gram 4/5},
   :onions {:grams-per-unit 1, :kcal-per-gram 2/5}})

(def harvest {:roots 50, :berries 50})
(def batch-ms (* 15 60 1000))
(def block-ms (* 4 batch-ms))
(def provision-kcal 2400)
(def ^:private meal-kcal 600)

(def ^:private ms-per-kcal 36000)

(defn initial-deadline [time] (+ time (* 600 ms-per-kcal)))

(defn energy-kcal [deadline time] (/ (- deadline time) ms-per-kcal))

(defn kcal-per-unit
  [good]
  (let [{:keys [grams-per-unit kcal-per-gram]} (goods good)]
    (if grams-per-unit (* grams-per-unit kcal-per-gram) 0)))

(defn carried-kcal
  [inventory]
  (transduce (map (fn [good] (* (get inventory good 0) (kcal-per-unit good))))
             +
             (keys goods)))

(defn- eat-meal
  [inventory]
  (let [[inventory remaining]
          (reduce (fn [[inventory remaining] good]
                    (let [kcal (kcal-per-unit good)
                          available (get inventory good 0)
                          eaten (min available (long (quot remaining kcal)))]
                      [(if (= eaten available)
                         (dissoc inventory good)
                         (assoc inventory good (- available eaten)))
                       (- remaining (* eaten kcal))]))
            [inventory meal-kcal]
            [:roots :berries :potatoes :onions])]
    [inventory (long (* ms-per-kcal (- meal-kcal remaining)))]))

(defn eat-while-hungry
  "Settle hunger in portions of up to 600 kcal at the same decision."
  [inventory deadline time]
  (loop [inventory inventory
         deadline deadline]
    (if (and (<= deadline time) (pos? (carried-kcal inventory)))
      (let [[remaining replenished-ms] (eat-meal inventory)]
        (recur remaining (+ deadline replenished-ms)))
      [inventory deadline])))
