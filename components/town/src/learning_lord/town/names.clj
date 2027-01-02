(ns learning-lord.town.names
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [datascript.core :as d])
  (:import (java.util Random)))

(defn- read-list
  [path]
  (let [entries (->> (slurp (io/resource path) :encoding "UTF-8")
                     str/split-lines
                     (map str/trim)
                     (remove str/blank?)
                     distinct
                     vec)]
    (when (empty? entries) (throw (ex-info "Empty name list" {:path path})))
    entries))

(defonce ^:private male (read-list "names/male.txt"))
(defonce ^:private female (read-list "names/female.txt"))
(defonce ^:private surnames (read-list "names/surnames.txt"))

(defn- legacy-label
  [id]
  (some-> id
          name
          (str/replace "-" " ")
          str/capitalize))

(defn citizen-name
  [town id]
  (or (when (and town id) (:citizen/name (d/entity town [:citizen/id id])))
      (legacy-label id)))

(defn household-name
  [town id]
  (or (when (and town id) (:household/name (d/entity town [:household/id id])))
      (legacy-label id)))

(defn- home-resident
  [town home]
  (some (fn [{:keys [e v]}] (when (= home v) (d/entity town e)))
        (d/datoms town :aevt :citizen/home)))

(defn- place-number
  [town place owner]
  (let [attr (if (:field/owner place) :field/owner :place/owner)
        previous (take-while #(< (:e %) (:db/id place))
                             (d/datoms town :aevt attr))
        matches (filter #(and (= owner (:v %))
                              (= (:place/kind place)
                                 (:place/kind (d/entity town (:e %)))))
                  previous)]
    (when (seq matches) (str " " (inc (count matches))))))

(defn place-name
  [town id]
  (let [place (when id (d/entity town [:place/id id]))
        kind (:place/kind place)
        resident (when (and (= kind :home) (not (:place/owner place)))
                   (home-resident town id))
        owner (or (:place/owner place)
                  (:field/owner place)
                  (:citizen/household resident))
        surname (when owner
                  (:household/name (d/entity town [:household/id owner])))]
    (cond (= kind :home) (str (or surname
                                  (:citizen/name resident)
                                  (some-> (legacy-label id)
                                          (str/replace #" home$" "")))
                              "'s home")
          (and surname kind) (str surname
                                  " "
                                  (str/replace (name kind) "-" " ")
                                  (place-number town place owner))
          :else (legacy-label id))))

(defn- draw
  [^Random random entries]
  (nth entries (.nextInt random (count entries))))

(defn- draw-surname
  [random used]
  ;; A first name or surname can contain spaces. Count each valid split.
  (let [firsts (into (set male) female)
        taken (frequencies (for [full used
                                 [i c] (map-indexed vector full)
                                 :when (and (= c \space)
                                            (firsts (subs full 0 i)))]
                             (subs full (inc i))))
        groups (group-by #(get taken % 0) surnames)]
    (draw random (groups (apply min (keys groups))))))

(defn- draw-first
  [^Random random surname used]
  (let [[preferred other] (if (.nextBoolean random) [male female] [female male])
        free? #(not (used (str % " " surname)))]
    (draw random
          (or (not-empty (filterv free? preferred))
              (not-empty (filterv free? other))
              preferred))))

(defn assign-household
  [town owner ids]
  (if (= :lord owner)
    town
    (let [world (d/entity town [:town/id :town])
          seed (:town/naming-seed world (:town/seed world 0))
          random (Random. (long (hash [seed owner])))
          used (into #{} (map :v) (d/datoms town :aevt :citizen/name))
          surname (draw-surname random used)
          household (d/entity town [:household/id owner])]
      (loop [ids (seq ids)
             used used
             tx (if household
                  [{:db/id (:db/id household), :household/name surname}]
                  [])]
        (if-let [id (first ids)]
          (let [full-name (str (draw-first random surname used) " " surname)]
            (recur (next ids)
                   (conj used full-name)
                   (conj tx {:citizen/id id, :citizen/name full-name})))
          (d/db-with town tx))))))

(defn assign-initial
  [town]
  (let [owner #(or (:citizen/household (d/entity town [:citizen/id %])) %)
        groups (group-by owner (map :v (d/datoms town :aevt :citizen/id)))]
    (reduce (fn [db [id members]] (assign-household db id members))
      town
      (sort-by key groups))))
