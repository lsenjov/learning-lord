(ns learning-lord.town.demand
  (:require [learning-lord.town.calendar :as calendar]
            [learning-lord.town.commitments :as plans]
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
  [town citizen members time]
  (let [purse (household/purse town citizen)
        garments (count (filter #(goods/clothing-due?
                                   (:citizen/clothing-until-ms %)
                                   (+ time calendar/day-ms))
                          members))
        installed (:household/bowls purse 0)
        active (for [plan (plans/active town citizen)
                     :when (< time (:commitment/deadline-ms plan))
                     :let [spec (plans/current-spec town plan)]
                     :when (pos? (:target spec 0))]
                 spec)
        promises (into {}
                       (for [{:keys [goal target]} active
                             :when (production/recipes goal)]
                         [goal
                          (if (= goal :bowl) (- target installed) target)]))
        materials (reduce (partial merge-with +)
                    {}
                    (for [member members
                          :when (knowledge/known? member :carpentry)
                          :let [order (construction/assigned-order town member)]
                          :when order]
                      (construction/required-materials town order)))
        needs (cond-> {:garment garments}
                (:household/home purse) (assoc :bowl
                                          (- (count members) installed)
                                            :water-jug
                                          (if (:household/jug? purse) 0 1)))]
    {:needs (merge-with max needs promises materials),
     :materials (into #{}
                      (keep #(when (and (= :material (:task %))
                                        (= (:citizen/id citizen)
                                           (:requester %)))
                               (:goal %)))
                      active),
     :committed (into (set (keys promises))
                      (keep (fn [[g n]] (when (pos? n) g)))
                      materials)}))

(defn- food-targets
  ([stock market members] (food-targets stock market members true))
  ([stock market members farmer?]
   (let [crops [:potatoes :onions]
         kcal (* (if farmer? 6 1) food/provision-kcal members)
         held (food/carried-kcal stock)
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
     (if (and farmer? (< held kcal))
       (into {}
             (for [good crops]
               [good
                (+ (get stock good 0)
                   (/ (- kcal held) (food/kcal-per-unit good)))]))
       needs))))

(defn- compute-context
  [town citizen time]
  (let [members (vec (household/members town (:citizen/household citizen)))
        {:keys [expected tomorrow], :as supply}
          (supply/forecast town citizen members time)
        market (sales/forecast members time)
        {:keys [needs], :as requirements}
          (requirements town citizen members time)
        alternatives (- (goods/clothing-count tomorrow)
                        (get tomorrow :garment 0))
        needs (update needs :garment #(max 0 (- % alternatives)))
        rule (tax/effective town citizen :socage)]
    (merge supply
           requirements
           {:sales market,
            :costs (reduce
                     (fn [costs member]
                       (let [{:keys [kind good coins]} (:citizen/action member)]
                         (cond-> (merge-with + costs (:citizen/costs member))
                           (and (= :collect kind) coins)
                             (update good (fnil + 0) coins))))
                     (household/storage-total town citizen :chest/costs)
                     members),
            :needs (merge needs
                          (food-targets expected
                                        market
                                        (count members)
                                        (some #(= :farmer
                                                  (:citizen/profession %))
                                              members))),
            :share #(tax/output-share rule %),
            :forecast (tax/forecast-output town citizen)})))

(defn context
  [town citizen time]
  (decision/reuse town citizen time compute-context))
