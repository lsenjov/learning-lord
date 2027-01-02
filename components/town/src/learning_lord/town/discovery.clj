(ns learning-lord.town.discovery
  (:require [learning-lord.town.kitchen :as kitchen]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.personality :as personality]
            [learning-lord.town.production :as production]
            [learning-lord.town.techniques :as tech]))

(def ^:private day 86400000)

(defn- products
  [citizen]
  (let [methods (filter production/recipes (knowledge/known citizen))]
    (into (set (:citizen/products citizen))
          (concat (when (knowledge/known? citizen :water) [:water])
                  (keys (:citizen/inventory citizen))
                  (mapcat (comp keys :chest/inventory)
                    (get-in citizen [:citizen/home-memory :stores]))
                  (keep :memory/good (:memory/_citizen citizen))
                  (mapcat #(keys (:inputs (production/recipes %))) methods)
                  (mapcat #(keys (production/outputs %)) methods)
                  (map production/output
                    (keys (:citizen/witnessed citizen)))))))

(defn- evidence
  [citizen time]
  (let [goods (products citizen)
        old (set (:citizen/products citizen))
        recent? #(and % (< (- time %) day))]
    {:products goods,
     :equipment
       (into goods (keep :kind) (vals (:citizen/discovered-places citizen))),
     :witnessed (set (for [[method at] (:citizen/witnessed citizen)
                           :when (recent? at)]
                       method)),
     :practised (into #{}
                      (keep #(get-in % [:practice/data :skill]))
                      (filter :practice/pending?
                        (:practice/_detail-for citizen))),
     :recent (into (set (remove old goods))
                   (concat (keep :question/good (:question/_active-for citizen))
                           (keep #(when (recent? (:memory/occurred-ms %))
                                    (:memory/good %))
                                 (:memory/_citizen citizen))))}))

(defn- candidate
  [citizen method {:keys [products equipment witnessed recent practised]}]
  (let [{:keys [workstation requires water-ml]} (production/recipes method)
        materials (cond-> (into (set (kitchen/materials (production/recipes
                                                          method)
                                                        products))
                                (keys (production/outputs method)))
                    water-ml (conj :water))
        fixtures (set (remove nil? [workstation requires]))
        required (tech/required method)
        missing (concat (map #(vector :product %) (remove products materials))
                        (map #(vector :equipment %) (remove equipment fixtures))
                        (map #(vector :technique %)
                          (knowledge/missing-techniques citizen method)))
        reminders (cond-> (into (set (filter recent materials))
                                (filter practised required))
                    (witnessed method) (conj method))]
    (when (and (seq reminders)
               (seq (tech/steps method))
               (not (knowledge/known? citizen method))
               (not (next missing)))
      {:missing (first missing),
       :evidence reminders,
       :weight (+ 1 (count reminders) (if (witnessed method) 2 0))})))

(defn- draw
  [citizen time candidates]
  (let [total (reduce + (map :weight candidates))
        openness (:openness (personality/traits citizen))
        random (java.util.SplittableRandom. (long (hash [(:citizen/id citizen)
                                                         time :idea])))]
    (when (and (pos? total) (< (.nextDouble random) (+ 0.1 (* 0.8 openness))))
      (loop [[idea & more] candidates
             x (.nextInt random (int total))]
        (if (< x (:weight idea)) idea (recur more (- x (:weight idea))))))))

(defn remember
  [citizen time]
  ;; Evaluate every connection against the same pre-consolidation memories.
  (let [context (evidence citizen time)
        old (:citizen/ideas citizen {})
        choices (for [method (sort (keys production/recipes))
                      :let [idea (candidate citizen method context)]
                      :when idea]
                  (assoc idea
                    :method method
                    :reinforced-ms time))
        reminders (filter #(old (:method %)) choices)
        fresh (draw citizen time (remove #(old (:method %)) choices))
        ideas (reduce (fn [m {:keys [method], :as idea}]
                        (update
                          m
                          method
                          #(merge {:created-ms time} % (dissoc idea :weight))))
                old
                (cond-> reminders fresh (conj fresh)))]
    (cond-> []
      (not= old ideas) (conj [:db/add (:db/id citizen) :citizen/ideas ideas])
      (not= (:products context) (:citizen/products citizen))
        (conj [:db/add (:db/id citizen) :citizen/products
               (:products context)]))))

(defn investigation
  [citizen time]
  (let [{:keys [openness conscientiousness neuroticism]} (personality/traits
                                                           citizen)
        boredom (/ (get-in citizen [:citizen/needs :boredom] 0) 100)
        opportunities
          (for [[method {:keys [reinforced-ms]}] (:citizen/ideas citizen)
                :let [recipe (production/recipes method)
                      good (production/output method)
                      {:keys [failures last-ms], :or {failures 0}}
                        (get (:citizen/experiments citizen) method)
                      trade? (= (:profession recipe)
                                (:citizen/profession citizen))
                      need? (some #(and (= good (:question/good %))
                                        (> (count (:question/causes %)) 1))
                                  (:question/_active-for citizen))
                      curious? (> (+ openness boredom) 1.25)]
                :when (and recipe
                           (not (knowledge/known? citizen method))
                           (< (- time reinforced-ms) day)
                           (or (nil? last-ms) (> reinforced-ms last-ms))
                           (or trade? need? curious?))]
            [(- (+ (if need? 3 0)
                   (if trade? 1 0)
                   (* openness boredom)
                   (* conscientiousness (min 1 failures)))
                (* neuroticism (inc failures))) method])]
    (second (last (sort (filter #(pos? (first %)) opportunities))))))
