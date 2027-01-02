(ns learning-lord.town.warehouse
  (:require [datascript.core :as d]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.lots :as lots]))

(def owner ::warehouse)
(def storage? #{:chest :wardrobe})

(defn room [town] (:town/warehouse-room (d/entity town [:town/id :town])))

(defn free-grams
  [store]
  (max 0
       (- (goods/capacity (:place/kind store))
          (goods/weight (:chest/inventory store))
          (:chest/reserved-grams store 0))))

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

(defn stock-lots
  [town good]
  (vec (mapcat #(goods/meal-lots (:chest/inventory %) good) (stores town))))

(defn- pending
  [town]
  (let [root (d/entity town [:town/id :town])]
    ;; Older estates recorded quantities without the original payer.
    (cond-> (:town/pending-receipts root {})
      (seq (:town/warehouse root)) (assoc :previous-balance
                                     (:town/warehouse root)))))

(defn- pending-lots
  [town]
  (:town/pending-receipt-lots (d/entity town [:town/id :town]) {}))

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
  ([fixtures good quantity] (distribute fixtures good quantity nil))
  ([fixtures good quantity physical-lots]
   (loop [[store & others] fixtures
          remaining quantity
          remaining-lots physical-lots
          tx []]
     (if (or (zero? remaining) (nil? store))
       [tx remaining]
       (let [n (min remaining
                    (if (seq remaining-lots)
                      (lots/fitting remaining-lots (free-grams store))
                      (storage-space store good)))]
         (if (zero? n)
           (recur others remaining remaining-lots tx)
           (let [[arriving next-lots] (if (seq remaining-lots)
                                        (lots/split remaining-lots n)
                                        [[] []])
                 [stock costs] (goods/add-stock (:chest/inventory store {})
                                                (:chest/costs store {})
                                                good
                                                n
                                                0
                                                arriving)]
             (recur others
                    (- remaining n)
                    next-lots
                    (conj tx
                          {:db/id (:db/id store),
                           :chest/inventory stock,
                           :chest/costs costs})))))))))

(defn- deposit
  [town receipts physical-lots]
  (let [[db waiting waiting-lots]
          (reduce (fn [[db waiting waiting-lots] [payer good amount]]
                    (let [stock (get receipts payer)
                          supplied (get-in physical-lots [payer good])
                          batches (goods/meal-lots
                                    (if (seq supplied)
                                      (lots/replace-lots stock good supplied)
                                      stock)
                                    good)
                          [tx left] (distribute (stores db) good amount batches)
                          moved (- amount left)
                          [_ remaining] (if (seq batches)
                                          (lots/split batches moved)
                                          [[] []])
                          db (if (seq tx) (d/db-with db tx) db)]
                      [db
                       (cond-> waiting (pos? left) (assoc-in [payer good] left))
                       (cond-> waiting-lots
                         (and (pos? left) (seq remaining))
                           (assoc-in [payer good] remaining))]))
            [town {} {}]
            (for [[payer goods] (sort-by key receipts)
                  [good amount] (sort-by key goods)]
              [payer good amount]))]
    (d/db-with db
               [[:db/retract [:town/id :town] :town/warehouse]
                {:town/id :town,
                 :town/pending-receipts waiting,
                 :town/pending-receipt-lots waiting-lots}])))

(defn retry-pending
  [town]
  (let [receipts (pending town)]
    (if (seq receipts) (deposit town receipts (pending-lots town)) town)))

(defn receive
  ([town payer good amount] (receive town payer good amount nil))
  ([town payer good amount physical-lots]
   (let [receipts (update-in (pending town) [payer good] (fnil + 0) amount)]
     (deposit town
              receipts
              (cond-> (pending-lots town)
                (seq physical-lots)
                  (update-in [payer good] (fnil into []) physical-lots))))))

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
