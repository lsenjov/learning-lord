(ns learning-lord.desktop.tax-rules
  (:require [clojure.string :as str]
            [learning-lord.town.interface :as town]))

(def kinds [:revenue :wealth :socage :import-tariff :export-tariff])
(def tariffs #{:import-tariff :export-tariff})
(def titles
  {:revenue "Revenue tax",
   :wealth "Wealth tax",
   :socage "Socage",
   :import-tariff "Import tariff",
   :export-tariff "Export tariff"})

(defn title
  [id]
  (some-> id
          name
          (str/replace "-" " ")
          str/capitalize))

(defn household-name
  [data id]
  (or (get-in data [:household-names id]) (title id)))

(defn target
  [data scope]
  (cond (= :domain scope) "Whole town"
        (= :profession (first scope)) (str (title (second scope)) "s")
        :else (household-name data (second scope))))

(defn rate-text
  [n]
  (if (ratio? n) (str n) (.toPlainString (.stripTrailingZeros (bigdec n)))))

(defn- rate [{:keys [rate]}] (str (rate-text rate) "%"))

(defn- goods-text
  [goods]
  (cond (= goods :all) "All goods"
        (empty? goods) "No goods"
        :else (str/join ", " (map title (sort goods)))))

(defn- chain
  [{:keys [households rules]} id kind]
  (filter rules (town/tax-policy-keys id (households id) kind)))

(defn effective-key [data id kind] (first (chain data id kind)))

(defn entries
  [{:keys [rules], :as data} id]
  (if id
    (into [] (keep #(effective-key data id %)) kinds)
    (sort-by (fn [[scope kind]] [(.indexOf kinds kind)
                                 (if (= :domain scope)
                                   0
                                   (if (= :profession (first scope)) 1 2))
                                 (target data scope)])
             (keys rules))))

(defn- covered
  [data [_ kind :as key]]
  (filter #(= key (effective-key data % kind)) (keys (:households data))))

(defn quantity [n noun] (str n " " noun (when (not= n 1) "s")))

(defn row
  [{:keys [rules], :as data} id [scope kind :as key]]
  (let [{:keys [goods], :as rule} (rules key)
        goods-label (when goods
                      (if (and (set? goods) (> (count goods) 3))
                        (str (count goods) " goods")
                        (goods-text goods)))]
    [(str (titles kind) (when (and goods (not id)) (str " · " goods-label)))
     (target data scope)
     (str (rate rule)
          (when (and (not= :domain scope) (zero? (:rate rule))) " exempt"))
     (if id
       (case kind
         :revenue "Sales and commissions"
         :wealth "Coins every 14 days"
         :socage goods-label
         :import-tariff "Caravan purchases"
         :export-tariff "Caravan sales")
       (count (covered data key)))]))

(defn- terms
  [rule]
  (str (rate rule)
       (when-let [goods (:goods rule)]
         (str " on " (str/lower-case (goods-text goods))))))

(defn- source
  [{:keys [rules], :as data} [scope :as key]]
  (str (target data scope) " " (terms (rules key))))

(defn- inherited
  [{:keys [households rules], :as data} [scope kind]]
  (when-not (= scope :domain)
    (let [id (when (= :household (first scope)) (second scope))
          broader (if id
                    (rest (town/tax-policy-keys id (households id) kind))
                    [[:domain kind]])]
      (when-let [key (first (filter rules broader))] (source data key)))))

(defn- who
  [data ids]
  (if (= 1 (count ids))
    (household-name data (first ids))
    (quantity (count ids) "household")))

(defn impact
  [data key rule]
  (let [old (get-in data [:rules key])
        fallback (or (inherited data key) "No tax")
        ids (covered (if rule (assoc-in data [:rules key] rule) data) key)]
    (str (who data ids)
         " · " (if old (terms old) fallback)
         " → " (if rule (terms rule) fallback))))

(defn- town-detail
  [{:keys [rules households], :as data} [scope kind :as key]]
  (let [ids (covered data key)
        excluded (remove (set ids)
                   (for [[h job] households
                         :when (or (= scope :domain)
                                   (= scope [:profession job]))]
                     h))]
    (str (who data ids)
         " · "
         (terms (rules key))
         (when-let [base (inherited data key)] (str " instead of " base))
         (case (count excluded)
           0 nil
           1 (let [h (first excluded)
                   other (rules (effective-key data h kind))]
               (str ". "
                    (household-name data h)
                    (if (zero? (:rate other))
                      " is exempt."
                      (str " pays " (rate other) "."))))
           (str ". " (count excluded) " households have overrides.")))))

(defn details
  [{:keys [rules next-levy], :as data} id [scope kind :as key]]
  (let [rule (rules key)]
    (str
      (if id
        (str/join " → " (map #(source data %) (reverse (chain data id kind))))
        (town-detail data key))
      "\n"
      (if (and (zero? (:rate rule)) (not= :domain scope))
        (str (target data scope)
             (if (= :profession (first scope)) " are exempt." " is exempt."))
        (case kind
          :revenue "Collected when a sale or commission is completed."
          :wealth
            (str
              "Collected from household coins every 14 days. Next levy at the end of day "
              next-levy
              ".")
          :socage
            "The warehouse receives a share of the selected goods as they are produced."
          :import-tariff
            "Buyers pay duty on top of the caravan price. Open quotes keep their original tariff."
          :export-tariff
            "Export duty and revenue tax use the full sale price. Open quotes keep their original tariff.")))))

(defn draft
  [data editing [scope kind :as key] text goods]
  (let [s (str/trim text)
        original (when editing (get-in data [:rules key]))
        n (if (and original (= s (rate-text (:rate original))))
            (:rate original)
            (when (re-matches #"(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)" s)
              (bigdec s)))]
    (cond (nil? scope) {:error "Choose who the tax applies to."}
          (and (not editing) (get-in data [:rules key]))
            {:error
               (str (titles kind) " already set for " (target data scope) ".")}
          (not (and n (<= 0 n 100))) {:error
                                        "Enter a percentage between 0 and 100."}
          (and (= kind :socage) (= #{} goods) (not= goods (:goods original)))
            {:error "Select at least one good."}
          :else {:rule (cond-> {:rate n}
                         (= kind :socage) (assoc :goods goods))})))
