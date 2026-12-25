(ns learning-lord.town.settlement
  (:require [learning-lord.town.world :as world]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.personality :as personality]
            [datascript.core :as d]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.food :as food]
            [learning-lord.town.growth :as growth]
            [learning-lord.town.household :as household]
            [learning-lord.town.land :as land]
            [learning-lord.town.simulation :as sim]))

(def max-members 100)

(def professions [:farmer :weaver :woodcutter :carpenter :tailor :potter])

(defn- next-id
  [town]
  (first (remove #(d/entity town [:household/id %])
           (map #(keyword (str "settlement-" %)) (iterate inc 1)))))

(defn- home-site
  [town owner [left top right bottom] profession]
  (let [[w h] (household/half-size profession)
        surrounding (household/room-geometry town)]
    (first (for [x (range (+ left w 0.5) (- right w) 0.5)
                 y (range (+ top h 0.5) (- bottom h) 0.5)
                 :let [site {:bounds [(- x w) (- y h) (+ x w) (+ y h)]}]
                 :when (and (land/buildable? town owner (:bounds site))
                            (buildings/clear-site? town surrounding site)
                            (not (buildings/occupied? town site)))]
             [x y]))))

(defn- resident
  [id owner home profession position time seed]
  {:citizen/id id,
   :citizen/home home,
   :citizen/household owner,
   :citizen/knowledge (knowledge/initial profession),
   :citizen/skills (skills/initial profession),
   :citizen/activity-experience {},
   :citizen/traits (personality/traits seed id),
   :citizen/profession profession,
   :citizen/position position,
   :citizen/inventory {:roots 8000, :berries 8000},
   :citizen/costs {:roots (/ 8000 15), :berries (/ 8000 30)},
   :citizen/clothing-until-ms (+ time (* 15 86400000)),
   :citizen/energy-deadline-ms (food/initial-deadline time),
   :citizen/hydration [300 time],
   :citizen/activity :seeking-water})

(defn- add-station
  [town owner kind]
  (let [purse (d/entity town [:household/id owner])]
    (if-let [site (household/object-site town purse kind)]
      (household/add-object town
                            owner
                            (keyword (str (name owner) "-" (name kind)))
                            kind
                            site)
      (throw (ex-info (str "No " (name kind) " site fits within this grant")
                      {})))))

(defn settle
  [town rect profession member-count]
  (when-not (and (some #{profession} professions)
                 (pos-int? member-count)
                 (<= member-count max-members))
    (throw (ex-info "Choose a profession and a household size between 1 and 100"
                    {})))
  (when-not (land/free? town rect)
    (throw (ex-info "Settlement needs ungranted land within the town"
                    {:rect rect})))
  (let [owner (next-id town)
        home (keyword (str (name owner) "-home"))
        town (-> town
                 (d/db-with [{:household/id owner, :household/coins 3000}])
                 (land/grant owner rect))
        center (or (home-site town owner rect profession)
                   (throw (ex-info "No clear home site fits within this grant"
                                   {})))
        ids (mapv #(keyword (str (name owner) "-" (inc %)))
              (range member-count))
        base (d/db-with town
                        (concat [{:place/id home,
                                  :place/kind :home,
                                  :place/profession profession,
                                  :place/position center}]
                                (household/furnish owner home center profession)
                                (for [id ids]
                                  (resident id
                                            owner
                                            home
                                            profession
                                            center
                                            (sim/time-ms town)
                                            (:town/seed
                                              (d/entity town [:town/id :town])
                                              0)))))
        base (cond-> base
               (= :woodcutter profession) (add-station owner :sawbench)
               (= :potter profession) (world/with-clay)
               (= :potter profession) (add-station owner :kiln))
        base (if (= :farmer profession)
               (let [result (growth/add-fields
                              base
                              (mapv #(d/entity base [:citizen/id %]) ids)
                              12)]
                 (when (identical? result base)
                   (throw (ex-info
                            "Each farmer needs space for 12 starter fields"
                            {:farmers member-count, :fields-per-farmer 12})))
                 result)
               base)]
    (d/db-with base
               (for [id ids
                     :let [person (d/entity base [:citizen/id id])]]
                 (let [discovery (sim/sight base center person)
                       discovery (if (= :potter profession)
                                   (update discovery
                                           :citizen/discovered-places assoc
                                           :clay-deposit
                                             {:id :clay-deposit,
                                              :kind :clay-deposit,
                                              :position (:place/position
                                                          (d/entity
                                                            base
                                                            [:place/id
                                                             :clay-deposit]))})
                                   discovery)]
                   (assoc discovery :db/id (:db/id person)))))))
