(ns learning-lord.town.construction
  (:require [datascript.core :as d]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.household :as household]
            [learning-lord.town.pricing :as pricing]
            [learning-lord.town.room :as room]
            [learning-lord.town.trade :as trade]))

(def ^:private projects
  {:bed {:planks 2, :hours 2, :labour 80},
   :table {:planks 3, :hours 3, :labour 120},
   :chair {:planks 1, :hours 1, :labour 40},
   :chest {:planks 2, :hours 2, :labour 80},
   :wardrobe {:planks 4, :hours 4, :labour 160},
   :loom {:planks 5, :hours 4, :labour 200},
   :sawbench {:planks 6, :hours 5, :labour 240, :outdoor? true},
   :extension {:planks 8, :hours 6, :labour 240},
   :building {:planks 12, :hours 8, :labour 320},
   :well {:planks 8, :hours 8, :labour 400, :outdoor? true}})
(def ^:private plank-cost (pricing/baseline :planks))
(def ^:private retry-ms 60000)

(defn- project-price
  [kind]
  (let [{:keys [planks labour]} (projects kind)]
    (+ (* planks plank-cost) labour)))

(defn- candidate-purses
  [town]
  (->> (concat (d/datoms town :aevt :household/needs)
               (d/datoms town :aevt :household/needs-bed?))
       (map :e)
       distinct
       (map #(d/entity town %))))

(defn- order-attribute
  [kind]
  (if (= :bed kind) :household/bed-order :household/order))

(defn- order
  [purse]
  (or (:household/order purse)
      (when-let [bed (:household/bed-order purse)]
        (assoc bed
          :kind :bed
          :object (:bed bed)))))

(defn- orders
  [town]
  (for [attribute [:household/bed-order :household/order]
        {:keys [e]} (d/datoms town :aevt attribute)
        :let [purse (d/entity town e)]]
    (assoc (order purse) :customer (:household/id purse))))

(defn- has-planks?
  [carpenter kind]
  (>= (get (:citizen/inventory carpenter) :planks 0) (:planks (projects kind))))

(defn- space-project
  [town purse need]
  (let [layout (household/room-geometry town)]
    (when (and (:household/home purse)
               (= (:home layout) (:household/home purse))
               (not (household/outdoor? need)))
      (when-let [shell (buildings/expansion town layout)]
        (let [kind (if (:parent shell) :extension :building)]
          {:kind kind,
           :need need,
           :shell shell,
           :position (room/outer-door shell),
           :coins (project-price kind)})))))

(defn- proposal
  [town purse citizen]
  (when (and (seq (household/needs purse)) (not (order purse)))
    (let [budget (- (:household/coins purse)
                    (* (pricing/baseline :roots)
                       (household/food-needed town citizen)))]
      (some (fn [need]
              (when (and (projects need) (>= budget (project-price need)))
                (let [site (household/object-site town purse need)
                      ;; A new room needs a table before it can take a
                      ;; chair.
                      table (when (and (not site) (= :chair need))
                              (household/object-site town purse :table))
                      request (cond site {:kind need,
                                          :position site,
                                          :coins (project-price need)}
                                    table {:kind :table,
                                           :need need,
                                           :position table,
                                           :coins (project-price :table)}
                                    :else (space-project town purse need))]
                  (when (and request (>= budget (:coins request))) request))))
            (household/needs purse)))))

(defn- requests
  [town carpenter]
  (for [purse (candidate-purses town)
        :let [customer (:household/id purse)]
        :when (not= customer (:citizen/household carpenter))
        :let [resident (first (household/members town customer))
              project (when resident (proposal town purse resident))]
        :when project]
    project))

(defn demand? [town carpenter] (boolean (seq (requests town carpenter))))

(defn plank-purchase
  [town carpenter time coins]
  (let [stock (get (:citizen/inventory carpenter) :planks 0)
        missing (first (sort (for [{:keys [kind]} (requests town carpenter)
                                   :let [qty (- (:planks (projects kind))
                                                stock)]
                                   :when (pos? qty)]
                               qty)))]
    (when (and missing (>= coins (* missing plank-cost)))
      (if-let [action (trade/decision town carpenter time :planks missing)]
        (assoc action
          :activity :buying-planks
          :unit-price-limit plank-cost)
        {:activity :explore-commerce}))))

(defn- available-carpenter
  [town customer kind]
  (let [booked (into #{} (map :carpenter) (orders town))]
    (some (fn [{:keys [e v]}]
            (when (= v :carpenter)
              (let [citizen (d/entity town e)]
                (when (and (not= customer (:citizen/household citizen))
                           (not (booked (:citizen/id citizen)))
                           (has-planks? citizen kind))
                  citizen))))
          (d/datoms town :aevt :citizen/profession))))

(defn commission
  [town citizen time]
  (let [customer (:citizen/household citizen)
        purse (when customer (d/entity town [:household/id customer]))
        {:keys [kind coins], :as request} (proposal town purse citizen)]
    (if-let [carpenter (when kind (available-carpenter town customer kind))]
      (let [id (keyword (str "commissioned-" (name kind))
                        (str (name customer) "-" time))
            project (assoc request
                      :carpenter (:citizen/id carpenter)
                      :ordered-ms time
                      :object id)]
        (d/db-with town
                   [{:db/id (:db/id purse),
                     :household/coins (- (:household/coins purse) coins),
                     (order-attribute kind) (cond-> project
                                              (= :bed kind) (assoc :bed id))}]))
      town)))

(def commission-bed commission)

(defn decision
  [town citizen]
  (when (= :carpenter (:citizen/profession citizen))
    (when-let [{:keys [customer kind]}
                 (some #(when (= (:citizen/id citizen) (:carpenter %)) %)
                       (orders town))]
      {:kind (if (= kind :bed) :build-bed :build-object),
       :activity (case kind
                   :bed :building-bed
                   :extension :extending-home
                   :building :constructing-building
                   :building-object),
       :customer customer})))

(defn- clear-action
  [carpenter]
  [:db/retract (:db/id carpenter) :citizen/action])

(defn- cancel
  [town carpenter purse kind order time]
  (let [attribute (order-attribute kind)]
    [(d/db-with town
                [(clear-action carpenter) [:db/retract (:db/id purse) attribute]
                 [:db/add (:db/id purse) :household/coins
                  (+ (:household/coins purse) (:coins order))]]) time]))

(defn- work-position
  [town kind position]
  (if (or (#{:extension :building} kind) (:outdoor? (projects kind)))
    position
    (let [layout (household/room-at town position)
          furnished (room/with-object layout kind position)
          fixture (peek (:fixtures furnished))
          entry (room/inner-door furnished)]
      (some #(when (room/route furnished entry %) %)
            (room/access-points furnished fixture)))))

(defn- finish
  [town carpenter purse kind {:keys [object position coins shell]}]
  (let [payee (d/entity town [:household/id (:citizen/household carpenter)])
        {:keys [planks]} (projects kind)
        [inventory costs] (goods/remove-stock (:citizen/inventory carpenter)
                                              (:citizen/costs carpenter {})
                                              :planks
                                              planks)
        attribute (order-attribute kind)]
    (d/db-with
      (if shell
        (buildings/install town (:household/home purse) object shell)
        (household/add-object town (:household/id purse) object kind position))
      [(clear-action carpenter) [:db/retract (:db/id purse) attribute]
       [:db/add (:db/id payee) :household/coins
        (+ (:household/coins payee) coins)]
       {:db/id (:db/id carpenter),
        :citizen/inventory inventory,
        :citizen/costs costs}])))

(defn- update-action
  [town carpenter action]
  (d/db-with town [[:db/add (:db/id carpenter) :citizen/action action]]))

(defn- valid-site?
  [town purse {:keys [kind need shell position]}]
  (if shell
    (and (not (household/object-site town purse need))
         (= shell (buildings/expansion town (household/room-geometry town))))
    (household/site-valid? town purse kind position)))

(defn step
  [town carpenter {:keys [customer complete-ms], :as action} time end
   move-towards]
  (let [purse (d/entity town [:household/id customer])
        {:keys [ordered-ms position kind need shell], :as order} (order purse)
        work-target (:work-position action)]
    (cond
      (not= (:citizen/id carpenter) (:carpenter order))
        [(d/db-with town [(clear-action carpenter)]) time]
      (< time ordered-ms) [town (min ordered-ms end)]
      (or (not (some #{(or need kind)} (household/needs purse)))
          (not (has-planks? carpenter kind))
          (and complete-ms
               (<= complete-ms end)
               (not (valid-site? town purse order))))
        (cancel town carpenter purse kind order time)
      (and complete-ms (> complete-ms end)) [town end]
      complete-ms
        (let [furnished (when-not (or shell (:outdoor? (projects kind)))
                          (room/with-object (household/room-at town position)
                                            kind
                                            position))
              time (max time complete-ms)]
          (if (or (and shell (buildings/occupied? town shell))
                  (and furnished
                       (household/installation-blocker town furnished)))
            [(update-action town
                            carpenter
                            (assoc action :complete-ms (+ time retry-ms))) time]
            [(finish town carpenter purse kind order) time]))
      (nil? work-target)
        (if (valid-site? town purse order)
          (if-let [target (work-position town kind position)]
            [(update-action town carpenter (assoc action :work-position target))
             time]
            (cancel town carpenter purse kind order time))
          (cancel town carpenter purse kind order time))
      (= work-target (:citizen/position carpenter))
        [(update-action town
                        carpenter
                        (assoc action
                          :complete-ms
                            (+ time (* (:hours (projects kind)) 3600000))))
         time]
      :else (let [[moved next-time]
                    (move-towards town carpenter work-target time end)]
              (if (and (< time end) (identical? moved town))
                (cancel town carpenter purse kind order time)
                [moved next-time])))))
