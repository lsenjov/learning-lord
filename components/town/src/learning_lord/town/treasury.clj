(ns learning-lord.town.treasury
  (:require [datascript.core :as d]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.warehouse :as warehouse]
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
    (assoc (if (= attr :household/coins)
             (warehouse/stock town)
             (:town/warehouse account {}))
      :coins (get account attr 0))))

(defn receive
  ([town payer good amount] (receive town payer good amount nil))
  ([town payer good amount physical-lots]
   (if (d/entity town [:household/id household/estate-id])
     (warehouse/receive town payer good amount physical-lots)
     (let [root (d/entity town [:town/id :town])]
       (d/db-with town
                  [{:db/id (:db/id root),
                    :town/warehouse (first (goods/add-stock
                                             (:town/warehouse root)
                                             {}
                                             good
                                             amount
                                             0
                                             physical-lots))}])))))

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
  (let [recipient (first (household/members town (:household/id purse)))
        estate? (some? (d/entity town [:household/id household/estate-id]))
        source (:town/warehouse (d/entity town [:town/id :town]) {})
        physical-lots (if estate?
                        (warehouse/stock-lots town good)
                        (goods/meal-lots source good))
        [tx left] (warehouse/distribute (household/stores town recipient)
                                        good
                                        amount
                                        physical-lots)]
    (when (pos? left)
      (throw (ex-info "The household lacks storage space for this grant" {})))
    (if estate?
      (warehouse/retry-pending
        (d/db-with town (into tx (warehouse/withdraw town good amount))))
      (d/db-with town
                 (conj tx
                       {:town/id :town,
                        :town/warehouse
                          (first
                            (goods/remove-stock source {} good amount))})))))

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
    (if (= :coins good)
      (d/db-with town
                 [(coin-change town (- amount))
                  {:db/id (:db/id purse),
                   :household/coins (+ (:household/coins purse) amount)}])
      (grant-stock town purse good amount))))
