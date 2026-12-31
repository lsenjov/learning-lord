(ns learning-lord.town.warehouse
  (:require [datascript.core :as d]
            [learning-lord.town.goods :as goods]))

(def owner ::warehouse)
(def storage? #{:chest :wardrobe})

(defn room [town] (:town/warehouse-room (d/entity town [:town/id :town])))

(defn storage-space
  [store good]
  (if (= good :sheep)
    0
    (max 0
         (quot (- (goods/capacity (:place/kind store))
                  (goods/weight (:chest/inventory store))
                  (:chest/reserved-grams store 0))
               (goods/grams good)))))

(defn- stores
  [town]
  (when-let [id (room town)]
    (for [{:keys [e v]} (d/datoms town :aevt :fixture/room)
          :when (= id v)
          :let [store (d/entity town e)]
          :when (and (= owner (:place/owner store))
                     (storage? (:place/kind store)))]
      store)))

(defn stock
  [town]
  (reduce #(merge-with + %1 (:chest/inventory %2)) {} (stores town)))

(defn- pending
  [town]
  (let [root (d/entity town [:town/id :town])]
    ;; Older estates recorded quantities without the original payer.
    (cond-> (:town/pending-receipts root {})
      (seq (:town/warehouse root)) (assoc :previous-balance
                                     (:town/warehouse root)))))

(defn inspect
  [town]
  (let [fixtures (stores town)]
    {:room (room town),
     :pending (pending town),
     :stock (stock town),
     :capacity-grams (reduce +
                       (map #(goods/capacity (:place/kind %)) fixtures)),
     :used-grams (reduce + (map #(goods/weight (:chest/inventory %)) fixtures)),
     :reserved-grams (reduce + (map #(:chest/reserved-grams % 0) fixtures))}))

(defn distribute
  "Plan the portion that fits, leaving the caller to decide whether to accept a partial transfer."
  [fixtures good quantity]
  (loop [[store & others] fixtures
         remaining quantity
         tx []]
    (if (or (zero? remaining) (nil? store))
      [tx remaining]
      (let [n (min remaining (storage-space store good))]
        (if (zero? n)
          (recur others remaining tx)
          (let [[stock costs] (goods/add-stock (:chest/inventory store {})
                                               (:chest/costs store {})
                                               good
                                               n
                                               0)]
            (recur others
                   (- remaining n)
                   (conj tx
                         {:db/id (:db/id store),
                          :chest/inventory stock,
                          :chest/costs costs}))))))))

(defn- deposit
  [town receipts]
  (let [[db waiting] (reduce (fn [[db waiting] [payer good amount]]
                               (let [[tx left]
                                       (distribute (stores db) good amount)]
                                 [(if (seq tx) (d/db-with db tx) db)
                                  (cond-> waiting
                                    (pos? left) (assoc-in [payer good] left))]))
                       [town {}]
                       (for [[payer goods] (sort-by key receipts)
                             [good amount] (sort-by key goods)]
                         [payer good amount]))]
    (d/db-with db
               [[:db/retract [:town/id :town] :town/warehouse]
                {:town/id :town, :town/pending-receipts waiting}])))

(defn retry-pending
  [town]
  (let [receipts (pending town)]
    (if (seq receipts) (deposit town receipts) town)))

(defn receive
  [town payer good amount]
  (deposit town (update-in (pending town) [payer good] (fnil + 0) amount)))

(defn withdraw
  [town good quantity]
  (loop [[store & others] (stores town)
         remaining quantity
         tx []]
    (cond (zero? remaining) tx
          (nil? store) (throw (ex-info "The grant exceeds warehouse stock." {}))
          :else (let [n (min remaining (get (:chest/inventory store) good 0))]
                  (if (zero? n)
                    (recur others remaining tx)
                    (let [[stock costs] (goods/remove-stock
                                          (:chest/inventory store)
                                          (:chest/costs store {})
                                          good
                                          n)]
                      (recur others
                             (- remaining n)
                             (conj tx
                                   {:db/id (:db/id store),
                                    :chest/inventory stock,
                                    :chest/costs costs}))))))))
