(ns learning-lord.town.goods
  (:require [learning-lord.town.industry :as industry]
            [learning-lord.town.lots :as lots]))

(defn stock-cost
  [inventory costs good quantity]
  (let [held (get inventory good 0)]
    (if (pos? held) (* quantity (/ (get costs good 0) held)) 0)))

(defn meal-lots
  [stock good]
  (let [batches (lots/stock-lots stock good)
        gap (- (get stock good 0) (reduce + 0 (map :kcal batches)))]
    (cond-> batches
      (and (industry/meals good) (pos? gap))
        (conj {:good good,
               :ingredients {},
               :grams (* gap (industry/grams good)),
               :kcal gap,
               :prepared-ms 0}))))

(defn add-stock
  ([inventory costs good quantity total-cost]
   (add-stock inventory costs good quantity total-cost nil))
  ([inventory costs good quantity total-cost physical-lots]
   [(lots/attach (update (or inventory {}) good (fnil + 0) quantity)
                 (or physical-lots []))
    (update (or costs {}) good (fnil + 0) total-cost)]))

(defn remove-stock
  ([inventory costs good quantity]
   (remove-stock inventory costs good quantity nil))
  ([inventory costs good quantity ordered-lots]
   (let [held (get inventory good 0)
         cost (stock-cost inventory costs good quantity)]
     (when-not (<= 0 quantity held)
       (throw (ex-info "Insufficient stock"
                       {:good good, :held held, :requested quantity})))
     (let [available (meal-lots inventory good)
           [selected remaining-lots]
             (if (seq available)
               (lots/split available quantity ordered-lots)
               [[] []])
           stock (if (= held quantity)
                   (dissoc inventory good)
                   (update inventory good - quantity))]
       (cond-> [(if (seq available)
                  (lots/replace-lots stock good remaining-lots)
                  stock)
                (cond (= held quantity) (dissoc costs good)
                      (contains? costs good) (update costs good - cost)
                      :else costs) cost]
         (seq selected) (conj selected))))))

(def garments [:garment :woollen-garment :reinforced-garment])
(def garment? (set garments))
(defn clothing-count [stock] (reduce + (map #(get stock % 0) garments)))

(def garment-life-ms (* 20 24 60 60 1000))

(defn clothing-due? [wear-until time] (>= time (or wear-until 0)))

(def grams
  (merge industry/grams
         {:roots 1,
          :berries 1,
          :potatoes 1,
          :onions 1,
          :flax 1,
          :thread 40,
          :cloth 120,
          :clothing-block 160,
          :garment 1000,
          :clay 1,
          :bowl 500,
          :water-jug 1500,
          :firewood 2000,
          :logs 20000,
          :planks 9000}))

(def capacity {:chest 100000, :wardrobe 150000, :pack 25000})

(defn weight
  [stock]
  (let [lots-by-good (:lots (meta stock) {})]
    (reduce-kv (fn [total good quantity]
                 (let [batches (get lots-by-good good [])
                       physical-quantity (reduce + 0 (map :kcal batches))
                       physical-weight (reduce + 0 (map :grams batches))]
                   (+ total
                      physical-weight
                      (* (max 0 (- quantity physical-quantity))
                         (grams good 1)))))
               0
               stock)))

(defn fits
  [stock kind good]
  (max 0 (quot (- (capacity kind) (weight stock)) (grams good 1))))

(defn free-grams
  [citizen]
  (let [p (:citizen/project citizen)]
    (max 0
         (- (capacity :pack)
            (weight (:citizen/inventory citizen {}))
            (:citizen/work-water citizen 0)
            (if (:workstation p) 0 (:grams p 0))))))

(defn pack-space
  ([citizen good] (pack-space citizen good nil))
  ([citizen good batches]
   (cond (= good :sheep) (max 0
                              (- 1 (get (:citizen/inventory citizen) :sheep 0)))
         (seq batches) (lots/fitting batches (free-grams citizen))
         :else (quot (free-grams citizen) (grams good 1)))))

(defn move
  [[stock costs] [target basis] good quantity]
  (let [[stock costs cost physical-lots]
          (remove-stock stock costs good quantity)]
    [[stock costs] (add-stock target basis good quantity cost physical-lots)]))
