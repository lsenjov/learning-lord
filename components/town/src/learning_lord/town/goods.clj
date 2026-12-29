(ns learning-lord.town.goods
  (:require [learning-lord.town.industry :as industry]))

(defn stock-cost
  [inventory costs good quantity]
  (let [held (get inventory good 0)]
    (if (pos? held) (* quantity (/ (get costs good 0) held)) 0)))

(defn add-stock
  [inventory costs good quantity total-cost]
  [(update (or inventory {}) good (fnil + 0) quantity)
   (update (or costs {}) good (fnil + 0) total-cost)])

(defn remove-stock
  [inventory costs good quantity]
  (let [held (get inventory good 0)
        cost (stock-cost inventory costs good quantity)]
    (when-not (<= 0 quantity held)
      (throw (ex-info "Insufficient stock"
                      {:good good, :held held, :requested quantity})))
    (if (= held quantity)
      [(dissoc inventory good) (dissoc costs good) cost]
      [(update inventory good - quantity)
       (if (contains? costs good) (update costs good - cost) costs) cost])))

(def garments [:garment :woollen-garment :reinforced-garment])
(def garment? (set garments))
(defn clothing-count [stock] (reduce + (map #(get stock % 0) garments)))
(defn units
  [stock goal]
  (if (= goal :garment) (clothing-count stock) (get stock goal 0)))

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
  (reduce-kv (fn [total good quantity] (+ total (* quantity (grams good 1))))
             0
             stock))

(defn fits
  [stock kind good]
  (max 0 (quot (- (capacity kind) (weight stock)) (grams good 1))))

(defn pack-space
  [citizen good]
  (if (= good :sheep)
    (max 0 (- 1 (get (:citizen/inventory citizen) :sheep 0)))
    (fits (:citizen/inventory citizen {}) :pack good)))

(defn move
  [[stock costs] [target basis] good quantity]
  (let [[stock costs cost] (remove-stock stock costs good quantity)]
    [[stock costs] (add-stock target basis good quantity cost)]))
