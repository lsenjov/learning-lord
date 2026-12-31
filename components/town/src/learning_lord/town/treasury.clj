(ns learning-lord.town.treasury
  (:require [datascript.core :as d]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]))

(defn- coin-account
  [town]
  (if-let [estate (d/entity town [:household/id household/estate-id])]
    [estate :household/coins]
    [(d/entity town [:town/id :town]) :town/treasury]))

(defn coin-change
  [town amount]
  (let [[account attr] (coin-account town)]
    {:db/id (:db/id account), attr (+ (get account attr 0) amount)}))

(defn balances
  [town]
  (let [[account attr] (coin-account town)]
    (assoc (:town/warehouse (d/entity town [:town/id :town]) {})
      :coins (get account attr 0))))

(defn tariff-receipts
  [town]
  (reduce (fn [totals {:keys [v]}]
            (let [{:keys [outcome buyer seller tariff]} v]
              (if (and (= :accepted outcome) tariff)
                (cond (= seller :caravan) (update totals :imports + tariff)
                      (= buyer :caravan) (update totals :exports + tariff)
                      :else totals)
                totals)))
    {:imports 0, :exports 0}
    (d/datoms town :aevt :trade/entry)))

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
    (when (and (= owner household/estate-id) (= good :coins))
      (throw (ex-info "The estate cannot grant coins to itself" {})))
    (when (> amount available)
      (throw (ex-info "The grant exceeds the available balance" {})))
    (d/db-with town
               (if (= :coins good)
                 [(coin-change town (- amount))
                  {:db/id (:db/id purse),
                   :household/coins (+ (:household/coins purse) amount)}]
                 (let [stock (:town/warehouse (d/entity town [:town/id :town]))
                       stock (if (= amount available)
                               (dissoc stock good)
                               (update stock good - amount))]
                   (conj (grant-stock town purse good amount)
                         {:town/id :town, :town/warehouse stock}))))))
