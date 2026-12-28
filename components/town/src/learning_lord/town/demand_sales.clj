(ns learning-lord.town.demand-sales
  (:require [datascript.core :as d]
            [learning-lord.town.production :as production]
            [learning-lord.town.trade-experience :as experience]))

(defn- seller-memories
  [members time]
  (->> members
       (mapcat #(experience/recent % time))
       (filter #(and (#{:trade :enquiry} (:memory/type %))
                     (= :seller (:memory/role %))))
       (reduce (fn [unique m]
                 (assoc unique
                   (or (:db/id (:memory/interaction m)) (:db/id m)) m))
         {})
       vals
       (group-by :memory/good)))

(def ^:private request-key :memory/partner)

(defn- used-request?
  [members good key started time]
  ;; A repeat must not become fresh when the first inquiry ages out of the
  ;; sales window. A sale ends the earlier inquiry for this product.
  (when started
    (let [last-event
            (fn [member]
              (let [db (d/entity-db member)
                    id (:db/id member)]
                (first
                  (for [{:keys [a v e]}
                          (d/rseek-datoms db :avet :memory/trade-at [id time])
                        :while (and (= a :memory/trade-at) (= id (first v)))
                        :let [m (d/entity db e)]
                        :when (and (#{:trade :enquiry} (:memory/type m))
                                   (= :seller (:memory/role m))
                                   (= good (:memory/good m))
                                   (or (= :accepted (:memory/outcome m))
                                       (and (= :out-of-stock
                                               (:memory/outcome m))
                                            (<= (:memory/occurred-ms m) started)
                                            (= key (request-key m)))))]
                    m))))
          latest (last (sort-by (juxt :memory/occurred-ms :db/id)
                                (keep last-event members)))]
      (= :out-of-stock (:memory/outcome latest)))))

(defn- estimate
  [members time good memories started sold?]
  (let [sales (filter #(and (= :trade (:memory/type %))
                            (= :accepted (:memory/outcome %))
                            (not (:memory/clearance? %))
                            (pos? (:memory/purchased % 0)))
                memories)
        latest (last (sort-by (juxt :memory/occurred-ms :db/id) sales))
        {:keys [quantity profession]} (production/recipes good)
        days (if (= :farmer profession) 4 1)
        base (max (:memory/purchased latest 0)
                  (/ (* days (transduce (map :memory/purchased) + sales)) 7))
        wanted (:memory/wanted latest 0)
        fresh? #(> (:memory/occurred-ms %) (or started -1))
        grow? (and latest
                   quantity
                   (> wanted base)
                   (:sold-out? (:trade/entry (:memory/interaction latest))))
        ;; Quantity changes from one buyer remain one need. A sale resets
        ;; it.
        last-sale (reduce max
                    -1
                    (for [m memories
                          :when (= :accepted (:memory/outcome m))]
                      (:memory/occurred-ms m)))
        requests (filter #(and (= :out-of-stock (:memory/outcome %))
                               (> (:memory/occurred-ms %) last-sale))
                   memories)
        grouped (group-by request-key requests)
        request? (some (fn [[key requests]]
                         (and (every? fresh? requests)
                              (not
                                (used-request? members good key started time))))
                       grouped)]
    {:sales (if grow? (min wanted (+ base quantity)) base),
     :trial? (boolean (or request?
                          (and (nil? started)
                               (not sold?)
                               (not-any? #(= :accepted (:memory/outcome %))
                                         memories))))}))

(defn forecast
  [members time]
  (let [by-good (seller-memories members time)
        starts (reduce #(merge-with max %1 (:citizen/demand-sales-started %2))
                 {}
                 members)
        sold (into #{}
                   (mapcat #(keys
                              (get-in % [:citizen/trade-memory :prices :sell])))
                   members)
        goods (into sold (concat (keys starts) (keys by-good)))]
    (into {}
          (for [good goods]
            [good
             (estimate members
                       time
                       good
                       (by-good good)
                       (starts good)
                       (sold good))]))))

(defn record-start
  "Spend trial evidence when labour is committed, even if all output is taxed."
  [town citizen good time]
  (d/db-with town
             [[:db/add (:db/id citizen) :citizen/demand-sales-started
               (assoc (:citizen/demand-sales-started citizen {}) good time)]]))
