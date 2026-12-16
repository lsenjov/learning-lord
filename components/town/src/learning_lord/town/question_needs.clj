(ns learning-lord.town.question-needs
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.construction :as construction]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.production :as production]
            [learning-lord.town.questions :as questions]
            [learning-lord.town.trade-experience :as experience]))

(defn- still-producing?
  [citizen good]
  (some (fn [[product {:keys [inputs]}]]
          (and (knowledge/known? citizen product) (contains? inputs good)))
        production/recipes))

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

(defn- reassess
  [town citizen time stock purchases q]
  (let [good (:question/good q)
        {:keys [purpose commission]} (peek (:question/causes q))
        project (when commission (construction/assigned-order town citizen))]
    (cond
      (and commission (not= commission (:object project)))
        (questions/close q
                         :obsolete
                         time
                         "I'm no longer working on this commission.")
      (or (if commission
            (<= (construction/missing-planks town citizen project)
                (get (household/storage-total town citizen :chest/inventory)
                     :planks
                     0))
            (>= (get stock good 0) (:question/target-stock q)))
          (and (= :food purpose) (zero? (household/food-needed town citizen)))
          (and (= :clothing purpose)
               (not (goods/clothing-due? (:citizen/clothing-until-ms citizen)
                                         time))))
        (questions/close q :resolved time "The household has met this need.")
      (and (= :production purpose) (not (still-producing? citizen good)))
        (questions/close q
                         :obsolete
                         time
                         "I no longer use this material in my work.")
      (and (= :answered (:question/status q))
           (#{:supplier :availability} (:question/type q))
           (not-any?
             (if (= :supplier (:question/type q)) #{:deal :quote} #{:deal})
             (vals (experience/supplier-reports citizen time good))))
        [[:db/add (:db/id q) :question/status :open]]
      (= :supplier (:question/type q))
        (when-let [cause (repeated-failure (get purchases good) q)]
          (questions/raise citizen :supplier good time cause)))))

(defn transactions
  [town id]
  (let [citizen (d/entity town [:citizen/id id])]
    (when-let [active (seq (questions/active citizen))]
      (let [time (:town/time-ms (d/entity town [:town/id :town]))
            stock (household/stock town citizen)
            purchases (group-by :memory/good
                                (filter #(= :buyer (:memory/role %))
                                  (experience/recent citizen time)))]
        (into []
              (mapcat #(reassess town citizen time stock purchases %))
              active)))))
