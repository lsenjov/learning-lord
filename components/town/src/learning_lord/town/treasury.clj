(ns learning-lord.town.treasury
  (:require [datascript.core :as d]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]))

(defn balances
  [town]
  (let [lord (d/entity town [:town/id :town])]
    (assoc (:town/warehouse lord {}) :coins (:town/treasury lord 0))))

(defn- grant-stock
  [town purse good amount]
  (let [recipient (first (household/members town (:household/id purse)))]
    (loop [[store & others] (household/stores town recipient)
           remaining amount
           changes []]
      (cond (zero? remaining) changes
            (nil? store)
              (throw (ex-info "The household lacks storage space for this grant"
                              {}))
            :else (let [n (min remaining (household/storage-space store good))
                        [stock costs] (goods/add-stock (:chest/inventory store
                                                                         {})
                                                       (:chest/costs store {})
                                                       good
                                                       n
                                                       0)]
                    (recur others
                           (- remaining n)
                           (cond-> changes
                             (pos? n) (conj {:db/id (:db/id store),
                                             :chest/inventory stock,
                                             :chest/costs costs}))))))))

(defn give
  [town owner good amount]
  (let [purse (d/entity town [:household/id owner])
        available (get (balances town) good 0)]
    (when-not (and purse
                   (pos-int? amount)
                   (or (= good :coins) (goods/grams good)))
      (throw (ex-info "Choose a household and a positive quantity" {})))
    (when (> amount available)
      (throw (ex-info "The grant exceeds the available balance" {})))
    (d/db-with town
               (if (= :coins good)
                 [{:town/id :town, :town/treasury (- available amount)}
                  {:db/id (:db/id purse),
                   :household/coins (+ (:household/coins purse) amount)}]
                 (let [stock (:town/warehouse (d/entity town [:town/id :town]))
                       stock (if (= amount available)
                               (dissoc stock good)
                               (update stock good - amount))]
                   (conj (grant-stock town purse good amount)
                         {:town/id :town, :town/warehouse stock}))))))
