(ns learning-lord.town.production
  (:require [learning-lord.town.goods :as goods]))

(def recipes
  {:potatoes {:inputs {}, :quantity 3000, :hours 7/2, :profession :farmer},
   :onions {:inputs {}, :quantity 6000, :hours 7/2, :profession :farmer},
   :flax {:inputs {}, :quantity 1000, :hours 7/2, :profession :farmer},
   :thread {:inputs {:flax 200}, :quantity 5, :hours 1, :profession :weaver},
   :cloth {:inputs {:thread 6}, :quantity 2, :hours 1, :profession :weaver},
   :clothing-block {:inputs {:cloth 1, :thread 1},
                    :quantity 1,
                    :hours 1,
                    :profession :tailor},
   :garment {:inputs {:clothing-block 6, :thread 1},
             :quantity 1,
             :hours 1,
             :profession :tailor}})

(def minimum-hourly-return 20)
(def stock-target-hours 8)

(defn stock-hours
  [good quantity]
  (if-let [recipe (recipes good)]
    (* quantity (/ (:hours recipe) (:quantity recipe)))
    0))

(defn hourly-return
  [good prices]
  (let [{:keys [inputs quantity hours]} (recipes good)
        input-value (reduce-kv (fn [total input amount]
                                 (+ total (* amount (get prices input 0))))
                               0
                               inputs)]
    (/ (- (* quantity (get prices good 0)) input-value) hours)))

(defn ranked-jobs
  ([profession inventory prices] (ranked-jobs profession inventory prices 0))
  ([profession inventory prices extra-hours]
   (->> recipes
        (keep (fn [[good recipe]]
                (when (= profession (:profession recipe))
                  (let [earnings (* (hourly-return good prices)
                                    (/ (:hours recipe)
                                       (+ (:hours recipe) extra-hours)))
                        stock (stock-hours good (get inventory good 0))]
                    (when (and (>= earnings minimum-hourly-return)
                               (or (empty? (:inputs recipe))
                                   (< stock stock-target-hours)))
                      [good (/ stock earnings) (- earnings)])))))
        (sort-by (juxt second #(nth % 2) first))
        (mapv first))))

(defn missing-inputs
  [good inventory]
  (into {}
        (keep (fn [[input quantity]]
                (let [shortfall (- quantity (get inventory input 0))]
                  (when (pos? shortfall) [input shortfall]))))
        (:inputs (recipes good))))

(defn next-job
  [good inventory]
  (let [missing (missing-inputs good inventory)
        profession (:profession (recipes good))
        intermediate (first (sort (filter #(= profession
                                              (:profession (recipes %)))
                                    (keys missing))))]
    (if intermediate
      (next-job intermediate inventory)
      {:good good, :missing missing})))

(defn commit-inputs
  [inventory costs good]
  (reduce-kv (fn [[inventory costs total] input quantity]
               (let [[inventory costs cost]
                       (goods/remove-stock inventory costs input quantity)]
                 [inventory costs (+ total cost)]))
             [inventory costs 0]
             (:inputs (recipes good))))

(defn complete-job
  [inventory costs good input-cost]
  (let [{:keys [hours quantity]} (recipes good)]
    (goods/add-stock inventory
                     costs
                     good
                     quantity
                     (+ input-cost (* minimum-hourly-return hours)))))

(defn material-plan
  ([profession inventory prices]
   (material-plan profession inventory prices nil))
  ([profession inventory prices first-target]
   (loop [inventory inventory
          hours 0
          plan []]
     (if-let [target (or (when (empty? plan) first-target)
                         (first (ranked-jobs profession inventory prices)))]
       (let [{:keys [good missing]} (next-job target inventory)
             recipe (recipes good)
             hours (+ hours (:hours recipe))]
         (if (> hours 12)
           plan
           (let [inventory (reduce-kv (fn [stock input quantity]
                                        (assoc stock
                                          input (max 0
                                                     (- (get stock input 0)
                                                        quantity))))
                                      inventory
                                      (:inputs recipe))]
             (recur (update inventory good (fnil + 0) (:quantity recipe))
                    hours
                    (conj plan {:good good, :missing missing})))))
       plan))))
