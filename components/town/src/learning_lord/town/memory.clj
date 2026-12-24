(ns learning-lord.town.memory
  (:require [datascript.core :as d]))

(def schema
  {:commitment/household {:db/valueType :db.type/ref},
   :commitment/active-for {:db/valueType :db.type/ref},
   :commitment/citizen {:db/valueType :db.type/ref},
   :commitment/conversation {:db/valueType :db.type/ref},
   :memory/commitment {:db/valueType :db.type/ref},
   :memory/expecting {:db/valueType :db.type/ref},
   :memory/review-for {:db/valueType :db.type/ref},
   :study/pending-for {:db/valueType :db.type/ref},
   :practice/detail-for {:db/valueType :db.type/ref},
   :practice/due {:db/index true},
   :memory/citizen {:db/valueType :db.type/ref},
   :question/citizen {:db/valueType :db.type/ref},
   :question/active-for {:db/valueType :db.type/ref},
   :memory/interaction {:db/valueType :db.type/ref},
   :memory/trade-at {:db/index true},
   :memory/conversation {:db/valueType :db.type/ref},
   :conversation/members {:db/valueType :db.type/ref,
                          :db/cardinality :db.cardinality/many},
   :citizen/conversation {:db/valueType :db.type/ref},
   :citizen/collection-memory {:db/valueType :db.type/ref},
   :memory/restock-for {:db/valueType :db.type/ref},
   :memory/current-for {:db/valueType :db.type/ref},
   :memory/key {:db/index true},
   :memory/due {:db/index true}})

(defn with-schema
  [town]
  ;; Live development towns can predate these attributes. Their first
  ;; transaction needs the reference types before resolving temporary IDs.
  (let [existing (d/schema town)]
    (cond (and (:memory/trade-at existing)
               (:question/active-for existing)
               (:practice/due existing)
               (:study/pending-for existing)
               (:memory/review-for existing)
               (:memory/restock-for existing))
            town
          (:memory/trade-at existing) (d/with-schema town
                                                     (merge existing schema))
          :else (let [db (d/with-schema town (merge existing schema))]
                  (d/db-with db
                             (for [{:keys [e]}
                                     (d/datoms db :aevt :memory/interaction)
                                   :let [memory (d/entity db e)]]
                               [:db/add e :memory/trade-at
                                [(:db/id (:memory/citizen memory))
                                 (:memory/occurred-ms memory)]]))))))

(defn- observations
  [town citizen]
  (let [owner (d/entity town [:citizen/id citizen])]
    (concat (:observation/_citizen owner) (:memory/_current-for owner))))

(defn- rank
  [observation]
  ;; Recording allocates a fresh entity ID, which breaks ties within a
  ;; timestamp.
  [(get observation :observation/time-ms -1)
   (get observation :observation/tick -1) (:db/id observation)])

(defn newer
  [previous observation]
  (if (or (nil? previous) (pos? (compare (rank observation) (rank previous))))
    observation
    previous))

(defn- latest-observations
  [observations]
  (reduce (fn [latest observation]
            (let [{:observation/keys [activity place good key]} observation]
              (update latest
                      (or key [activity (:db/id place) good])
                      newer
                      observation)))
    {}
    observations))

(defn- latest-availability
  [town citizen activities good]
  (vals (latest-observations (filter #(and (activities (:observation/activity
                                                         %))
                                           (= good (:observation/good %)))
                               (observations town citizen)))))

(defn remembered-availability
  [town citizen action good]
  (into {}
        (map (fn [observation] [(:place/id (:observation/place observation))
                                (:observation/available? observation)]))
        (latest-availability town citizen #{action} good)))

(defn remembered-sources
  "Return the places the citizen remembers as sources of the good."
  [town citizen good]
  (into #{}
        (keep #(when (:observation/available? %)
                 (:place/id (:observation/place %))))
        (latest-availability town citizen #{:draw :forage} good)))
