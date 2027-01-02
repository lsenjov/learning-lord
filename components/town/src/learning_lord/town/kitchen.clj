(ns learning-lord.town.kitchen
  (:require [clojure.string :as str]))

(def ^:private kcal
  {:roots {:cold 100, :cooked 125},
   :potatoes {:cold 80, :cooked 100},
   :onions {:cold 40, :cooked 50},
   :berries {:cold 50, :cooked 50},
   :fish {:cooked 125},
   :meat {:cooked 200},
   :coarse-meal {:cooked 310},
   :flour {:cooked 340}})

(def ^:private groups-by-good
  {:roots #{:vegetable},
   :potatoes #{:vegetable},
   :onions #{:vegetable},
   :berries #{:fruit},
   :fish #{:protein},
   :meat #{:protein},
   :coarse-meal #{:grain},
   :flour #{:grain}})

(def ^:private vegetables [:roots :potatoes :onions])
(def ^:private proteins [:fish :meat])
(def ^:private cold-foods [:roots :potatoes :onions :berries])

(defn- meal-kcal
  [ingredients cooked?]
  (reduce-kv (fn [total good amount]
               (+ total
                  (* (/ amount 100)
                     (get-in kcal [good (if cooked? :cooked :cold)] 0))))
             0
             ingredients))

(defn- stage
  ([technique inputs] {:technique technique, :inputs inputs})
  ([technique inputs opts] (merge (stage technique inputs) opts)))

(defn- heat
  [technique workstation]
  (stage technique {:firewood 1} {:workstation workstation, :continuous? true}))

(defn- boil
  [ml & [meal]]
  (cond-> (assoc (heat :boiling :hearth)
            :requires :cooking-pot
            :water-ml ml)
    meal (assoc-in [:inputs :coarse-meal] meal)))

(defn- pie
  [& fillings]
  (into [(stage :pastry-making {:flour 1200} {:water-ml 500})]
        (concat fillings [(heat :baking :oven)])))

(defn- recipe
  [good level profession hours stages]
  ;; A representative batch gives the market a reference price before any
  ;; real batch exists.
  (let [inputs (into {}
                     (for [stage stages
                           [category n] (:inputs stage)]
                       [(get {:cold :roots,
                              :vegetable :roots,
                              :protein (if (= good :smoked-meat) :fish :meat)}
                             category
                             category) n]))
        ml (reduce + (keep :water-ml stages))]
    (cond-> {:good good,
             :stage level,
             :profession profession,
             :skill (:technique (first stages)),
             :workstation (some :workstation stages),
             :hours hours,
             :inputs inputs,
             :quantity (meal-kcal inputs (not= good :salad)),
             :stages (mapv #(assoc % :hours (/ hours (count stages))) stages)}
      (pos? ml) (assoc :water-ml ml)
      (some :requires stages) (assoc :requires (some :requires stages))
      (#{:salad :roasted-vegetables} good) (assoc :practice-only? true))))

(def recipes
  (let [veg #(stage :food-preparation {:vegetable %})
        meat #(stage :meat-preparation {:protein %})
        roast (heat :roasting :hearth)]
    (into
      {}
      (map (juxt :good identity))
      [(recipe :salad 1 :domestic 1/12 [(stage :food-preparation {:cold 1000})])
       (recipe :roasted-vegetables 1 :cook 1/2 [(veg 2000) roast])
       (recipe :roasted-meat 3 :cook 1/2 [(meat 2000) roast])
       (recipe :porridge 2 :cook 1/2 [(boil 2400 1550)])
       (recipe :vegetable-soup 2 :cook 3/4 [(veg 5000) (boil 2500)])
       (recipe :meat-stew 3 :cook 1 [(meat 1500) (veg 1500) (boil 1800)])
       (recipe :pottage 3 :cook 1 [(veg 1000) (meat 500) (boil 2000 600)])
       (recipe :bread
               1 :baker
               5/4 [(stage :dough-making {:flour 1400} {:water-ml 800})
                    (heat :baking :oven)])
       (recipe :vegetable-pie 2 :baker 3/2 (pie (veg 1600)))
       (recipe :meat-pie 3 :baker 3/2 (pie (meat 1000) (veg 600)))
       (recipe :fruit-pie
               2 :baker
               3/2 (pie (stage :food-preparation {:berries 1600})))
       (recipe :smoked-meat
               2 :fisher
               1/2 [(assoc-in (heat :smoking :drying-rack)
                      [:inputs :protein]
                      2400)])])))

(def meals (zipmap (keys recipes) (repeat 1)))

(defn charcoal
  [recipe]
  (cond-> recipe
    true (update :inputs
                 #(-> %
                      (dissoc :firewood)
                      (assoc :charcoal 1)))
    (:stages recipe) (update :stages
                             (fn [stages]
                               (mapv (fn [s]
                                       (if (contains? (:inputs s) :firewood)
                                         (update s
                                                 :inputs
                                                 #(-> %
                                                      (dissoc :firewood)
                                                      (assoc :charcoal 1)))
                                         s))
                                 stages)))
    true (assoc :fuel :charcoal)))



(defn category-foods
  [category]
  (case category
    :vegetable vegetables
    :protein proteins
    :fruit [:berries]
    :cold cold-foods
    [category]))

(defn materials
  [recipe products]
  (if-let [stages (:stages recipe)]
    (for [stage stages
          category (keys (:inputs stage))]
      (or (some products (category-foods category)) category))
    (keys (:inputs recipe))))

(defn price-per-calorie
  [unit-price good cooking?]
  (let [energy (get-in kcal [good (if cooking? :cooked :cold)])]
    (if (and energy (pos? energy)) (/ (unit-price good) energy) ##Inf)))

(defn- stock-amount [stock good] (max 0 (get stock good 0)))

(defn- allocate-category
  [category amount stock unit-price cooking?]
  (let [choices (sort-by (juxt #(price-per-calorie unit-price % cooking?)
                               identity)
                         (filter #(pos? (stock-amount stock %))
                           (category-foods category)))]
    (loop [foods choices
           left amount
           used {}]
      (if (or (zero? left) (empty? foods))
        (when (zero? left) used)
        (let [good (first foods)
              take-amount (min left (stock-amount stock good))]
          (recur (next foods)
                 (- left take-amount)
                 (cond-> used (pos? take-amount) (assoc good take-amount))))))))

(defn- resolve-inputs
  [stage-defs stock unit-price cooking?]
  (loop [stages stage-defs
         available stock
         resolved []
         ingredients {}]
    (if-let [s (first stages)]
      (let [[inputs remaining food-used]
              (reduce-kv (fn [[inputs remaining foods] item amount]
                           (cond (#{:vegetable :protein :fruit :cold} item)
                                   (if-let [allocation (allocate-category
                                                         item
                                                         amount
                                                         remaining
                                                         unit-price
                                                         cooking?)]
                                     [(merge inputs allocation)
                                      (reduce-kv #(update %1 %2 - %3)
                                                 remaining
                                                 allocation)
                                      (merge-with + foods allocation)]
                                     (reduced nil))
                                 (>= (stock-amount remaining item) amount)
                                   [(assoc inputs item amount)
                                    (update remaining item - amount)
                                    (if (contains? kcal item)
                                      (update foods item (fnil + 0) amount)
                                      foods)]
                                 :else (reduced nil)))
                         [{} available {}]
                         (:inputs s))]
        (when inputs
          (recur (next stages)
                 remaining
                 (conj resolved (assoc s :inputs inputs))
                 (merge-with + ingredients food-used))))
      {:stages resolved, :ingredients ingredients})))

(defn- resolved-batch
  [method recipe stock unit-price]
  (let [cooking? (not= method :salad)
        amount (when (= method :salad)
                 (min 1000
                      (reduce + 0 (map #(stock-amount stock %) cold-foods))))
        recipe (if (and amount (pos? amount))
                 (-> recipe
                     (assoc :hours (* (:hours recipe) (/ amount 1000)))
                     (update :stages
                             (fn [stages]
                               (mapv #(-> %
                                          (assoc-in [:inputs :cold] amount)
                                          (update :hours * (/ amount 1000)))
                                 stages))))
                 recipe)
        result (when (or (not= method :salad) (pos? (or amount 0)))
                 (resolve-inputs (:stages recipe) stock unit-price cooking?))]
    (when result
      (let [ingredients (:ingredients result)
            water (:water-ml recipe 0)
            retention (case method
                        (:bread :vegetable-pie :meat-pie :fruit-pie) 9/10
                        (:roasted-vegetables :roasted-meat) 3/4
                        :smoked-meat 3/5
                        1)
            food-grams (reduce + 0 (vals ingredients))
            energy (meal-kcal ingredients cooking?)]
        (-> recipe
            (assoc :good method
                   :stages (:stages result)
                   :ingredients ingredients
                   :inputs (apply merge-with + (map :inputs (:stages result)))
                   :quantity energy
                   :grams (* (+ food-grams water) retention)))))))

(defn resolve-batch
  [recipe stock unit-price]
  (when recipe (resolved-batch (:good recipe) recipe stock unit-price)))

(defn substitute
  [recipe project stock price]
  (let [index (:index project)
        stage (get-in recipe [:stages index])
        previous (get-in project [:stages index :inputs])]
    (when-let [new (resolve-inputs [stage] stock price true)]
      (let [kept (merge-with -
                             (get-in project [:lot :ingredients])
                             (select-keys previous (keys kcal)))
            ingredients (into {}
                              (filter (comp pos? val))
                              (merge-with + kept (:ingredients new)))]
        (-> project
            (assoc-in [:stages index :inputs] (get-in new [:stages 0 :inputs]))
            (assoc-in [:lot :ingredients] ingredients)
            (assoc-in [:lot :kcal] (meal-kcal ingredients true)))))))

(defn- ingredient-variants
  [stage-defs stock]
  (let [categories (distinct (for [s stage-defs
                                   item (keys (:inputs s))
                                   :when (#{:vegetable :protein :fruit :cold}
                                          item)]
                               item))]
    (reduce (fn [variants category]
              (let [goods (filter #(pos? (stock-amount stock %))
                            (category-foods category))]
                (for [variant variants
                      good goods]
                  (assoc variant category good))))
      [{}]
      categories)))

(defn batches
  [recipe stock unit-price]
  (let [method (:good recipe)]
    (->> (ingredient-variants (:stages recipe) stock)
         (map (fn [priority]
                (let [first-choice (set (vals priority))]
                  (resolved-batch method
                                  recipe
                                  stock
                                  #(if (first-choice %) -1 (unit-price %))))))
         (remove nil?)
         (distinct)
         (sort-by (fn [batch]
                    (/ (reduce-kv (fn [cost good amount]
                                    (+ cost (* amount (unit-price good))))
                                  0
                                  (:ingredients batch))
                       (:quantity batch))))
         (seq))))

(defn cold-kcal [stock] (meal-kcal (select-keys stock cold-foods) false))

(defn groups
  [ingredients]
  (let [total (reduce + 0 (vals ingredients))]
    (if (pos? total)
      (->> ingredients
           (reduce-kv (fn [totals good amount]
                        (reduce #(update %1 %2 (fnil + 0) amount)
                          totals
                          (get groups-by-good good #{})))
                      {})
           (keep (fn [[group amount]] (when (>= (* 10 amount) total) group)))
           set)
      #{})))

(def ^:private labels
  {:roots "root",
   :potatoes "potato",
   :onions "onion",
   :berries "berry",
   :fish "fish",
   :meat "meat",
   :coarse-meal "coarse meal",
   :flour "flour"})

(defn label
  [{:keys [good ingredients]}]
  (let [generic (str/replace (name good) "-" " ")
        contents (->> (dissoc ingredients :flour :coarse-meal)
                      (filter (fn [[g n]] (and (labels g) (pos? n))))
                      (sort-by (fn [[g n]] [(- n) (name g)]))
                      (map (comp labels key))
                      (str/join " and "))]
    (str/capitalize
      (if (empty? contents)
        generic
        (case good
          :smoked-meat (str "smoked " contents)
          (:roasted-meat :roasted-vegetables) (str "roasted " contents)
          :vegetable-soup (str contents " soup")
          :meat-stew (str contents " stew")
          (:vegetable-pie :meat-pie :fruit-pie) (str contents " pie")
          (str contents " " generic))))))

(defn starter-stock
  [time]
  (with-meta {:roots 7200, :berries 7200, :salad 1200}
    {:lots {:salad [{:good :salad,
                     :ingredients {:roots 800, :berries 800},
                     :kcal 1200,
                     :grams 1600,
                     :prepared-ms time}]}}))
