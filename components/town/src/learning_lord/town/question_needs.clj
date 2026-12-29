(ns learning-lord.town.question-needs
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.supply :as supply]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.food :as food]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.trade-experience :as experience]))

(defn- repeated-failure
  [purchases q]
  (let [since (:question/opened-ms q)
        failures (filter #(and (<= since (:memory/occurred-ms %))
                               (#{:out-of-stock :unavailable-at-settlement
                                  :rejected :unaffordable :lost-contact}
                                (:memory/outcome %)))
                   purchases)
        attempts (->> failures
                      (sort-by (juxt :memory/occurred-ms :db/id))
                      (group-by :memory/partner)
                      vals
                      (filter #(>= (count %) 3))
                      (sort-by (comp (juxt :memory/occurred-ms :db/id) peek))
                      last)
        latest (peek attempts)
        seller (:memory/partner latest)]
    (when (and latest (= :open (:question/status q)))
      (assoc (select-keys (peek (:question/causes q))
                          [:purpose :wanted :commission])
        :kind :repeated-failures
        :time-ms (:memory/occurred-ms latest)
        :seller seller
        :exclude-until-ms (+ (:memory/occurred-ms (nth (rseq attempts) 2))
                             (* 7 calendar/day-ms))
        :interaction (:db/id (:memory/interaction latest))
        :text (str "I tried "
                   (str/capitalize (name seller))
                   " "
                   (count attempts)
                   " times this week without success.")))))

(defn- evidence
  [citizen time purchases q]
  (let [good (:question/good q)]
    (cond (and (= :answered (:question/status q))
               (#{:supplier :availability} (:question/type q))
               (not-any? (if (= :supplier (:question/type q))
                           #{:deal :quote :restock}
                           #{:deal :restock})
                         (vals
                           (experience/supplier-reports citizen time good))))
            [[:db/add (:db/id q) :question/status :open]]
          (= :supplier (:question/type q))
            (when-let [cause (repeated-failure (get purchases good) q)]
              (questions/raise citizen :supplier good time cause)))))

(defn- attempted-purchase
  [q]
  (when (and (= :production (:purpose (peek (:question/causes q))))
             (some #(and (= :production (:purpose %))
                         (:interaction %)
                         (#{:shortage :failed-purchase :price-gap} (:kind %)))
                   (:question/causes q)))
    (:question/good q)))

(defn- production-target
  [{:keys [stock inputs missing fallback]} q]
  (let [good (:question/good q)
        held (get stock good 0)
        shortage (or (get missing good) (get fallback good))
        required (get inputs good)]
    (cond shortage (+ held shortage)
          (and required (>= held required)) required)))

(defn- material-forecast
  [town citizen time]
  (update (economy/material-needs town citizen time)
          :fallback
          select-keys
          (keep attempted-purchase (questions/active citizen))))

(defn- clothing-question?
  [purpose good]
  ;; Earlier purchases of alternative garments were recorded as ordinary
  ;; purchases.
  (or (= purpose :clothing) (and (= purpose :purchase) (goods/garment? good))))

(defn- clothing-goal?
  [citizen time]
  (or (goods/clothing-due? (:citizen/clothing-until-ms citizen) time)
      (plans/expecting citizen :garment time)))

(defn shortfall
  [town q time]
  (let [citizen (:question/citizen q)
        good (:question/good q)
        {:keys [purpose commission]} (peek (:question/causes q))
        stock (delay (supply/planned-stock town citizen))]
    (cond commission
            (let [project (construction/assigned-order town citizen)]
              (when (= commission (:object project))
                (get (construction/materials-to-buy town citizen project time)
                     good)))
          (= :production purpose)
            (let [forecast (material-forecast town citizen time)]
              (when-let [target (production-target forecast q)]
                (- target (get (:stock forecast) good 0))))
          (= :food purpose)
            (let [{:keys [kind quantity], item :good} (:citizen/action citizen)
                  paid (if (= :collect kind)
                         (* quantity (food/kcal-per-unit item))
                         0)]
              (long (Math/ceil
                      (double (/ (- (household/food-needed town citizen) paid)
                                 (food/kcal-per-unit good))))))
          (and (clothing-question? purpose good)
               (not (and (clothing-goal? citizen time)
                         (supply/clothing-needed? citizen time @stock))))
            nil
          :else (- (:question/target-stock q) (get @stock good 0)))))

(defn- reassess
  [town citizen time stock forecast purchases q]
  (let [good (:question/good q)
        {:keys [purpose commission]} (peek (:question/causes q))
        project (when commission (construction/assigned-order town citizen))
        production? (and (= :production purpose)
                         (#{:supplier :availability :price} (:question/type q)))
        target (if production?
                 (production-target @forecast q)
                 (:question/target-stock q))
        held (get (if production? (:stock @forecast) stock) good 0)]
    (cond
      (and commission (not= commission (:object project)))
        (questions/close q
                         :obsolete
                         time
                         "I'm no longer working on this commission.")
      (and production? (nil? target))
        (questions/close q
                         :obsolete
                         time
                         "My current work no longer needs this purchase.")
      (or (if commission
            (zero? (get
                     (construction/materials-to-buy town citizen project time)
                     good
                     0))
            (>= held target))
          (and (= :food purpose) (zero? (household/food-needed town citizen)))
          (and (clothing-question? purpose good)
               (or (pos? (goods/clothing-count stock))
                   (not (clothing-goal? citizen time)))))
        (questions/close q :resolved time "The household has met this need.")
      :else (cond-> (evidence citizen time purchases q)
              (not= target (:question/target-stock q))
                (conj [:db/add (:db/id q) :question/target-stock target])))))

(defn transactions
  [town id]
  (let [citizen (d/entity town [:citizen/id id])]
    (when-let [active (seq (questions/active citizen))]
      (let [time (:town/time-ms (d/entity town [:town/id :town]))
            stock (household/stock town citizen)
            forecast (delay (material-forecast town citizen time))
            purchases (group-by :memory/good
                                (filter #(= :buyer (:memory/role %))
                                  (experience/recent citizen time)))]
        (into []
              (mapcat #(reassess town citizen time stock forecast purchases %))
              active)))))
