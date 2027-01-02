(ns learning-lord.town.food
  (:require [learning-lord.town.kitchen :as kitchen]
            [learning-lord.town.lots :as lots]
            [learning-lord.town.goods :as stock]))

(def ^:private goods
  {:roots {:grams-per-unit 1, :kcal-per-gram 1},
   :berries {:grams-per-unit 1, :kcal-per-gram 1/2},
   :potatoes {:grams-per-unit 1, :kcal-per-gram 4/5},
   :onions {:grams-per-unit 1, :kcal-per-gram 2/5}})

(def staples [:roots :berries :potatoes :onions])
(def prepared (vec (sort (keys kitchen/meals))))
(def edible (into prepared staples))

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
  (if (contains? kitchen/meals good)
    (get kitchen/meals good 0)
    (let [{:keys [grams-per-unit kcal-per-gram]} (goods good)]
      (if grams-per-unit (* grams-per-unit kcal-per-gram) 0))))

(defn prepared-kcal
  [inventory]
  (reduce + 0 (map #(get inventory % 0) prepared)))

(defn meal-lots [inventory] (mapcat #(stock/meal-lots inventory %) prepared))

(defn- composition
  [lot]
  (let [ingredients (:ingredients lot {})
        total (reduce + 0 (vals ingredients))]
    (if (pos? total) (update-vals ingredients #(/ % total)) {})))

(defn- variation
  [a b]
  (/ (reduce +
       0
       (for [ingredient (into (set (keys a)) (keys b))]
         (Math/abs (double (- (get a ingredient 0) (get b ingredient 0))))))
     2.0))

(defn satisfaction
  "Return a meal's satisfaction at a 600 kcal serving size."
  [citizen lot]
  (let [history (:citizen/meal-history citizen [])
        groups (kitchen/groups (:ingredients lot {}))
        group-score (* 2.5 (max 0 (dec (count groups))))
        normalized (composition lot)
        novel? (every? (fn [old]
                         (or (not= (:good lot) (:good old))
                             (>= (variation normalized (composition old)) 0.2)))
                       history)
        novelty-score (if novel? 5.0 0.0)]
    (+ group-score novelty-score)))

(defn record-meal
  [history lot]
  (let [history (conj (vec history) lot)
        excess (- (reduce + 0 (map :kcal history)) 1800)]
    (loop [history history
           excess excess]
      (if (pos? excess)
        (let [oldest (first history)
              kcal (:kcal oldest 0)]
          (if (<= kcal excess)
            (recur (subvec history 1) (- excess kcal))
            (into [(lots/scale oldest (- kcal excess))] (rest history))))
        history))))

(defn carried-kcal
  [inventory]
  (+ (kitchen/cold-kcal inventory) (prepared-kcal inventory)))

(defn replenish [deadline kcal] (+ deadline (long (* kcal ms-per-kcal))))

(declare consume-meal)

(defn portion
  "Return the remaining stock and unfilled calories."
  [source kcal-needed]
  (let [[stock needed] (consume-meal source {} kcal-needed)] [stock needed]))

(defn consume-meal
  [source citizen kcal-needed]
  (loop [source source
         needed kcal-needed
         eaten []
         citizen citizen]
    (if-not (pos? needed)
      [source needed eaten]
      (if-let [{:keys [lot]}
                 (first (sort-by
                          (fn [{:keys [lot score]}] [(- score)
                                                     (:prepared-ms lot 0)])
                          (map (fn [lot]
                                 {:lot lot, :score (satisfaction citizen lot)})
                            (meal-lots (first source)))))]
        (let [quantity (min needed (:kcal lot))
              [inventory costs _ taken] (stock/remove-stock (first source)
                                                            (second source)
                                                            (:good lot)
                                                            quantity
                                                            [lot])]
          (let [served (if (seq taken) taken [(lots/scale lot quantity)])
                history (reduce record-meal
                          (:citizen/meal-history citizen [])
                          served)]
            (recur [inventory costs]
                   (- needed quantity)
                   (into eaten served)
                   (assoc (into {} citizen) :citizen/meal-history history))))
        [source needed eaten]))))

(defn eat-while-hungry
  "Settle hunger in portions of up to 600 kcal at the same decision."
  ([stock deadline time] (eat-while-hungry {} stock deadline time))
  ([citizen stock deadline time]
   (loop [stock stock
          deadline deadline
          eaten []
          citizen citizen]
     (if (and (<= deadline time) (pos? (prepared-kcal (first stock))))
       (let [[stock needed lots] (consume-meal stock citizen meal-kcal)
             amount (- meal-kcal needed)]
         (recur stock
                (replenish deadline amount)
                (into eaten lots)
                (update (into {} citizen)
                        :citizen/meal-history
                        #(reduce record-meal (or % []) lots))))
       [stock deadline eaten]))))
