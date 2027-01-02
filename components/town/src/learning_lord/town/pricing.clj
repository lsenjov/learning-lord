(ns learning-lord.town.pricing
  (:require [learning-lord.town.goods :as goods]
            [learning-lord.town.production :as production]))

(def baseline-hourly-return 40)

(defn- reference-price
  [good]
  (case good
    :bark 1/500
    :tend 0
    (if-let [method (if (production/recipes good)
                      good
                      (first (production/methods-by-good good)))]
      (let [{:keys [inputs hours quantity]} (production/recipes method)
            total (+ (* baseline-hourly-return hours)
                     (reduce-kv (fn [sum input n]
                                  (+ sum (* n (reference-price input))))
                                0
                                inputs))]
        ;; Preserve the original reference prices for the carpenter's
        ;; quotes.
        (* total
           (if (#{:planks :firewood} good)
             (/ 1 quantity)
             (get production/unit-shares [method good] 0))))
      (get {:roots 2/15, :berries 1/15} good 0))))

(def starting-prices
  (into {}
        (map (fn [good] [good (reference-price good)]))
        (concat (for [[good recipe] production/recipes
                      :when (:tradable? recipe true)
                      output-good (keys (production/outputs good))]
                  output-good)
                [:roots :berries])))

(defn baseline [good] (or (starting-prices good) (reference-price good)))

(defn seller-floor
  ([inventory costs good quantity]
   (seller-floor inventory costs good quantity 0))
  ([inventory costs good quantity discount]
   (let [default-unit-cost (/ (baseline good) 2)
         total (if (contains? costs good)
                 (goods/stock-cost inventory costs good quantity)
                 (* quantity default-unit-cost))]
     (long (Math/ceil (double (* total (- 1 discount))))))))

(defn bid-limit
  ([material quantity plan prices coins]
   (bid-limit material quantity plan prices prices coins))
  ([material quantity plan buy-prices sell-prices coins]
   (loop [remaining quantity
          jobs plan
          maximum 0]
     (if (and (pos? remaining) (seq jobs))
       (let [{:keys [good missing owned-costs labour-hours quantity], :as job}
               (first jobs)
             buy-prices (merge buy-prices (:quotes job))
             recipe (production/recipes good)
             hours (:hours recipe)
             inputs (:inputs job (:inputs recipe))
             shortfall (get missing material 0)
             allocated (min remaining shortfall)
             value (if (pos? allocated)
                     (let [other-cost
                             (reduce-kv
                               (fn [total input amount]
                                 (let [needed (get missing input 0)
                                       unit-price
                                         (get buy-prices input (baseline input))
                                       held-cost (get owned-costs
                                                      input
                                                      (* (- amount needed)
                                                         unit-price))]
                                   (+ total
                                      held-cost
                                      (if (= material input)
                                        0
                                        (* needed unit-price)))))
                               0
                               inputs)
                           prices (merge starting-prices sell-prices)
                           margin (- (if quantity
                                       (* quantity
                                          (prices (production/output good)))
                                       (production/proceeds good prices))
                                     other-cost
                                     (* (or labour-hours hours)
                                        production/minimum-hourly-return))]
                       (* allocated (/ (max 0 margin) shortfall)))
                     0)]
         (recur (- remaining allocated) (rest jobs) (+ maximum value)))
       (long (Math/floor (double (min coins maximum))))))))

(defn starting-ask
  ([baseline minimum stock-hours] (starting-ask baseline minimum stock-hours 1))
  ([baseline minimum stock-hours batch-hours]
   (let [span (- 8 batch-hours)
         fill (if (pos? span)
                (max 0 (min 1 (/ (- stock-hours batch-hours) span)))
                0)]
     (max minimum (Math/round (double (* baseline (- 11/10 (* 1/5 fill)))))))))

(defn starting-bid
  [baseline maximum]
  (min maximum (Math/round (double (* baseline 9/10)))))

(defn offer
  [opening limit offer-index offer-count]
  (if (<= offer-count 1)
    opening
    (Math/round (double (+ opening
                           (* (- limit opening)
                              (/ offer-index (dec offer-count))))))))
