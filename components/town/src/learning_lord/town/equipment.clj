(ns learning-lord.town.equipment
  (:require [datascript.core :as d]
            [learning-lord.town.goods :as goods]))

(def life
  {:net [:hours 60],
   :cooking-pot [:batches 80],
   :bowl [:meals 120],
   :water-jug [:refills 100],
   :storage-jar [:uses 100],
   :crucible [:uses 100],
   :blanket [:nights 120],
   :shoes [:meters 60000],
   :boots [:meters 150000],
   :garment [:days 20],
   :woollen-garment [:days 30],
   :reinforced-garment [:days 45],
   :axe [:hours 100],
   :pickaxe [:hours 100],
   :hoe [:hours 100],
   :sickle [:hours 100],
   :shears [:hours 100],
   :knife [:hours 100],
   :hammer [:hours 100],
   :rope [:uses 100]})

(def shared-goods #{:cooking-pot :bowl :water-jug :storage-jar :crucible})

(defn- home
  [town citizen]
  (when-let [owner (:citizen/household citizen)]
    (d/entity town [:household/id owner])))

(defn- install
  [purse user good cost]
  (let [owner (:household/id purse)
        n (inc (:household/item-number purse 0))
        id [owner n]
        [unit life] (life good)
        item {:id id,
              :good good,
              :owner owner,
              :holder (or user owner),
              :user user,
              :cost cost,
              :unit unit,
              :life life,
              :remaining life}]
    (-> purse
        (assoc :household/item-number n)
        (assoc-in [:household/items id] item))))

(defn- stock
  [h]
  (let [p (select-keys h
                       [:db/id :household/id :household/items
                        :household/item-number])]
    (if (:household/items p)
      p
      (reduce #(install %1 nil %2 0)
        p
        (concat (repeat (:household/bowls h 0) :bowl)
                (when (:household/jug? h) [:water-jug]))))))

(defn- mirror
  [p good]
  (let [n (count (filter #(= (:good %) good) (vals (:household/items p))))]
    (case good
      :bowl (assoc p :household/bowls n)
      :water-jug (assoc p
                   :household/jug? (pos? n)
                   :household/water-ml 0)
      p)))

(defn- discard-replaced
  [items user good]
  (let [unit (first (life good))]
    (into {}
          (remove (fn [[_ item]]
                    (and user
                         (= user (:holder item))
                         (or (= :days unit (:unit item))
                             (and (zero? (:remaining item))
                                  (or (= good (:good item))
                                      (= :meters unit (:unit item)))))))
            items))))

(defn equip
  [town citizen good]
  (let [[inventory costs cost] (goods/remove-stock (:citizen/inventory citizen)
                                                   (:citizen/costs citizen {})
                                                   good
                                                   1)
        user (when-not (shared-goods good) (:citizen/id citizen))]
    (d/db-with town
               [{:db/id (:db/id citizen),
                 :citizen/inventory inventory,
                 :citizen/costs costs}
                (-> (stock (home town citizen))
                    (update :household/items discard-replaced user good)
                    (install user good cost)
                    (mirror good))])))

(defn assigned?
  [citizen item]
  (and (= (:holder item) (or (:user item) (:owner item)))
       (or (nil? (:user item)) (= (:citizen/id citizen) (:user item)))))

(defn- active-in
  [items citizen good]
  (some
    #(when (and (= good (:good %)) (pos? (:remaining %)) (assigned? citizen %))
       %)
    (vals items)))

(defn active-at
  [purse citizen good]
  (when purse (active-in (:household/items (stock purse)) citizen good)))

(defn active [town citizen good] (active-at (home town citizen) citizen good))

(defn active-footwear
  [town citizen]
  (when-let [h (home town citizen)]
    (let [items (:household/items h)]
      (or (active-in items citizen :boots) (active-in items citizen :shoes)))))

(defn wear-at
  [town purse citizen good amount]
  (if-let [{:keys [id remaining]} (active-at purse citizen good)]
    (let [p (stock purse)
          left (max 0 (- remaining amount))
          p (if (and (zero? left)
                     (or (shared-goods good) (#{:blanket :net :rope} good)))
              (mirror (update p :household/items dissoc id) good)
              (assoc-in p [:household/items id :remaining] left))]
      (d/db-with town [p]))
    town))

(defn wear
  [town citizen good amount]
  (wear-at town (home town citizen) citizen good amount))

(defn age-clothing
  [town time]
  (reduce
    (fn [db {:keys [e v]}]
      (let [citizen (d/entity db e)
            h (home db citizen)
            item (some #(when (and (= :days (:unit %)) (assigned? citizen %)) %)
                       (vals (:household/items h)))
            left (max 0 (/ (- v time) 86400000))]
        (if (and item (< left (:remaining item)))
          (d/db-with
            db
            [[:db/add (:db/id h) :household/items
              (assoc-in (:household/items h) [(:id item) :remaining] left)]])
          db)))
    town
    (d/datoms town :aevt :citizen/clothing-until-ms)))
