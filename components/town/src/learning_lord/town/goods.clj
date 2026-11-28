(ns learning-lord.town.goods)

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

(def garment-life-ms (* 20 24 60 60 1000))

(defn clothing-due? [wear-until time] (>= time (or wear-until 0)))
