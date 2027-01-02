(ns learning-lord.town.lots)

(defn stock-lots [stock good] (get-in (meta stock) [:lots good] []))

(defn attach
  [stock batches]
  (let [by-good (group-by :good batches)
        existing (or (:lots (meta stock)) {})
        merged
          (reduce-kv
            (fn [m good lots]
              (update m good #(vec (sort-by :prepared-ms (concat % lots)))))
            existing
            by-good)]
    (with-meta stock
      (cond-> (dissoc (meta stock) :lots) (seq merged) (assoc :lots merged)))))

(defn replace-lots
  [stock good batches]
  (let [old (or (:lots (meta stock)) {})
        updated
          (if (seq batches) (assoc old good (vec batches)) (dissoc old good))]
    (with-meta stock
      (cond-> (dissoc (meta stock) :lots)
        (seq updated) (assoc :lots updated)))))

(defn scale
  [lot quantity]
  (let [available (:kcal lot 0)
        fraction (if (pos? available) (/ quantity available) 0)]
    (-> lot
        (assoc :kcal quantity)
        (update :grams (fnil * 0) fraction)
        (update :ingredients
                (fn [ingredients]
                  (into {}
                        (map (fn [[ingredient grams]] [ingredient
                                                       (* grams fraction)]))
                        ingredients))))))

(defn split
  "Take up to quantity kcal, consuming requested lots first."
  ([batches quantity] (split batches quantity nil))
  ([batches quantity preferred]
   (let [priority (zipmap preferred (range))
         order (sort-by #(get priority % Long/MAX_VALUE) batches)]
     (loop [[lot & more] order
            left quantity
            taken []
            remaining []]
       (if (and lot (pos? left))
         (let [amount (min left (:kcal lot))
               rest-kcal (- (:kcal lot) amount)]
           (recur more
                  (- left amount)
                  (conj taken (scale lot amount))
                  (cond-> remaining
                    (pos? rest-kcal) (conj (scale lot rest-kcal)))))
         [taken
          (cond-> (cond-> remaining lot (into (cons lot more)))
            (seq preferred) (->> (sort-by :prepared-ms)
                                 vec))])))))

(defn fitting
  [batches space]
  (loop [[lot & more] batches
         room (max 0 space)
         total 0]
    (cond (nil? lot) total
          (<= (:grams lot) room)
            (recur more (- room (:grams lot)) (+ total (:kcal lot)))
          :else (+ total (quot (* room (:kcal lot)) (:grams lot))))))
