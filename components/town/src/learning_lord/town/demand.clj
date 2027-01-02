(ns learning-lord.town.demand
  (:require [learning-lord.town.commitments :as plans]
            [learning-lord.town.requirement :as requirement]
            [learning-lord.town.advance :as advance]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.demand-sales :as sales]
            [learning-lord.town.decision :as decision]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.production :as production]
            [learning-lord.town.supply :as supply]
            [learning-lord.town.tax :as tax]))

(defn- requirements
  [town citizen member-count time]
  (let [purse (household/known-purse town citizen)
        garments (if (goods/clothing-due? (:citizen/clothing-until-ms citizen)
                                          (+ time calendar/day-ms))
                   1
                   0)
        installed (:household/bowls purse 0)
        active (for [memory (:memory/_expecting citizen)
                     :let [plan (:memory/commitment memory)]
                     :when (< time (:commitment/deadline-ms plan))]
                 (:commitment/spec plan))
        promises (into {}
                       (for [{:keys [goal target]} active
                             :when (production/recipes goal)]
                         [goal
                          (if (= goal :bowl) (- target installed) target)]))
        order (when (knowledge/known? citizen :carpentry)
                (construction/assigned-order town citizen))
        materials (if order (construction/required-materials town order) {})
        needs (cond-> {:garment garments}
                (:household/home purse) (assoc :bowl
                                          (- member-count installed) :water-jug
                                          (if (:household/jug? purse) 0 1)))]
    {:needs (merge-with max needs promises materials),
     :materials (into #{}
                      (keep #(when (and (= :material (:task %))
                                        (= (:citizen/id citizen)
                                           (:requester %)))
                               (:goal %)))
                      active),
     :committed (into (set (keys promises)) (keys materials))}))

(defn- food-targets
  ([stock market member-count] (food-targets stock market member-count true))
  ([stock market member-count farmer?]
   (let [crops (if farmer? [:potatoes :onions] food/staples)
         kcal (* (if farmer? 6 1) food/provision-kcal member-count)
         missing (requirement/shortfall :food kcal stock)
         ;; Allocate unsold food before touching goods wanted by customers.
         lots (for [sales? [false true]
                    good crops
                    :let [n (get stock good 0)
                          wanted (min n (get-in market [good :sales] 0))]]
                [good (if sales? wanted (- n wanted))])
         remaining (- kcal (food/carried-kcal (apply dissoc stock crops)))
         [_ needs] (reduce (fn [[remaining needs] [good n]]
                             (let [unit (food/kcal-per-unit good)
                                   used (min (max 0 remaining) (* unit n))]
                               [(- remaining used)
                                (update needs good (fnil + 0) (/ used unit))]))
                     [remaining {}]
                     lots)]
     ;; Either crop can close the same gap. Re-evaluate after each section.
     (if (and farmer? (pos? missing))
       (into {}
             (for [good crops]
               [good
                (+ (get stock good 0) (/ missing (food/kcal-per-unit good)))]))
       needs))))

(defn- compute-context
  [town citizen time]
  (let [member-count (household/member-count town citizen)
        {:keys [expected tomorrow], :as supply}
          (supply/forecast town citizen time)
        market (sales/forecast [citizen] time)
        {:keys [needs], :as requirements}
          (requirements town citizen member-count time)
        obligations (reduce (fn [totals order]
                              (update totals
                                      (:good order)
                                      (fnil + 0)
                                      (advance/outstanding order)))
                      {}
                      (advance/active town citizen))
        ;; Production compares this target with plain garments separately.
        needs (update needs
                      :garment
                      #(if (plans/available? citizen :garment time)
                         (requirement/shortfall :clothing
                                                %
                                                (dissoc tomorrow :garment))
                         0))
        rule (tax/effective town citizen :socage)]
    (merge supply
           requirements
           {:advance obligations,
            :sales market,
            :costs (reduce
                     (fn [costs member]
                       (let [{:keys [kind good coins]} (:citizen/action member)]
                         (cond-> (merge-with + costs (:citizen/costs member))
                           (and (= :collect kind) coins)
                             (update good (fnil + 0) coins))))
                     (household/known-storage-total town citizen :chest/costs)
                     [citizen]),
            :needs (merge-with max
                               needs
                               (food-targets
                                 expected
                                 market
                                 member-count
                                 (= :farmer (:citizen/profession citizen)))),
            :share #(tax/output-share rule %),
            :forecast (tax/forecast-output town citizen)})))

(defn context
  [town citizen time]
  (decision/reuse town citizen time compute-context))
