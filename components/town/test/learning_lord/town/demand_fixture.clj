(ns learning-lord.town.demand-fixture
  (:require [datascript.core :as d]))

(defn sale
  [town id good n]
  (let [seller (:db/id (d/entity town [:citizen/id id]))]
    (d/db-with town
               [{:memory/citizen seller,
                 :memory/type :trade,
                 :memory/role :seller,
                 :memory/good good,
                 :memory/outcome :accepted,
                 :memory/purchased n,
                 :memory/trade-at [seller 0],
                 :memory/occurred-ms 0,
                 :memory/learned-ms 0}])))
