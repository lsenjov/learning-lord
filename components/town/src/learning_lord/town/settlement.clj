(ns learning-lord.town.settlement
  (:require [learning-lord.town.kitchen :as kitchen]
            [learning-lord.town.flock :as flock]
            [learning-lord.town.equipment :as equipment]
            [learning-lord.town.resources :as resources]
            [learning-lord.town.industry :as industry]
            [learning-lord.town.world :as world]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.personality :as personality]
            [datascript.core :as d]
            [learning-lord.town.buildings :as buildings]
            [learning-lord.town.food :as food]
            [learning-lord.town.growth :as growth]
            [learning-lord.town.household :as household]
            [learning-lord.town.land :as land]
            [learning-lord.town.names :as names]
            [learning-lord.town.simulation :as sim]))

(def max-members 100)

(def ^:private by-stage
  [[:farmer :weaver :woodcutter :carpenter :tailor :potter] [:miller :baker]
   [:fisher :ropemaker :cook] [:shepherd :butcher :tanner :shoemaker :chandler]
   [:miner :charcoal-burner :smelter :blacksmith]])

(def professions (into [] cat by-stage))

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
   :citizen/inventory (kitchen/starter-stock time),
   :citizen/costs {:roots 480, :berries 240, :salad 80},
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

(defn- establish
  [town rect profession member-count names stage]
  (when-not (and (pos-int? member-count) (<= member-count max-members))
    (throw (ex-info "Choose a profession and a household size between 1 and 100"
                    {})))
  (when-not (land/free? town rect)
    (throw (ex-info "Settlement needs ungranted land within the town"
                    {:rect rect})))
  (let [owner (or (first names) (next-id town))
        home (keyword (str (name owner) "-home"))
        town (-> town
                 (d/db-with [{:household/id owner,
                              :household/coins
                                (if names (* 10000 member-count) 3000)}])
                 (land/grant owner rect))
        center (or (home-site town owner rect profession)
                   (throw (ex-info "No clear home site fits within this grant"
                                   {})))
        ids (or names
                (mapv #(keyword (str (name owner) "-" (inc %)))
                  (range member-count)))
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
        base (names/assign-household base owner ids)
        base (cond-> (resources/seed base profession)
               (= :woodcutter profession) (add-station owner :sawbench)
               (= :potter profession) (world/with-clay)
               (= :potter profession) (add-station owner :kiln))
        base (reduce #(add-station %1 owner %2)
               base
               (industry/equipment profession))
        base (if (#{:cook :smelter} profession)
               (let [good (if (= :cook profession) :cooking-pot :crucible)
                     id (first ids)
                     person (d/entity base [:citizen/id id])
                     db (d/db-with base
                                   [{:db/id (:db/id person),
                                     :citizen/inventory
                                       (assoc (:citizen/inventory person)
                                         good 1)}])]
                 (equipment/equip db (d/entity db (:db/id person)) good))
               base)
        base (if (= :shepherd profession) (flock/seed base owner) base)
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
    (d/db-with
      base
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
                                                 (d/entity base
                                                           [:place/id
                                                            :clay-deposit]))})
                          discovery)]
          (assoc discovery
            :citizen/home-memory (household/home-memory base person)
            :citizen/discovered-places (merge (:citizen/discovered-places
                                                discovery)
                                              (resources/teach base person))
            :db/id (:db/id person)
            :citizen/techniques (knowledge/initial-techniques stage profession)
            :citizen/skills (skills/initial profession stage)
            :citizen/knowledge (knowledge/trained stage profession)))))))

(defn settle
  [town rect profession member-count]
  (when-not (some #{profession} professions)
    (throw (ex-info "Choose an available settlement profession" {})))
  (let [current (:town/expansion (d/entity town [:town/id :town]) 0)
        introduced (first (keep-indexed (fn [stage trades]
                                          (when (some #{profession} trades)
                                            stage))
                                        by-stage))
        stage (max current (or introduced 0))
        db (establish town rect profession member-count nil 4)]
    (if (> stage current)
      (d/db-with db [{:town/id :town, :town/expansion stage}])
      db)))

(def households
  [[1 :farmer [:margaret :walter] [340 295]]
   [1 :farmer [:geoffrey :isabel] [700 255]] [1 :potter [:beatrice] [550 648]]
   [1 :miller [:ralph] [660 456]] [1 :baker [:matilda :simon] [476 510]]
   [1 :baker [:alan] [642 526]] [2 :farmer [:oswin :dora] [806 595]]
   [2 :fisher [:francis :ellen] [420 595]] [2 :fisher [:cecily] [445 673]]
   [2 :cook [:lucy :gilbert] [580 410]] [2 :ropemaker [:henry] [495 450]]
   [3 :farmer [:martin :emily] [320 720]] [3 :weaver [:helen] [608 650]]
   [3 :shepherd [:william :evelyn] [445 275]] [3 :shepherd [:hilda] [640 330]]
   [3 :butcher [:robin] [530 381]] [3 :tanner [:martha] [570 705]]
   [3 :shoemaker [:peter] [655 593]] [3 :chandler [:sybil] [677 678]]
   [4 :miner [:james] [735 432]] [4 :charcoal-burner [:warren] [555 825]]
   [4 :smelter [:elinor] [704 499]] [4 :blacksmith [:giles :grace] [624 411]]])

(defn- plot
  [profession [x y]]
  (let [size (case profession
               :farmer 80
               :shepherd 46
               26)]
    [x y (+ x size) (+ y size)]))

(defn expanded
  ([stage] (expanded stage 0))
  ([stage seed] (expanded stage seed seed))
  ([stage seed naming-seed]
   (let [town (sim/initial-town :households seed naming-seed)
         town (d/db-with
                town
                (concat
                  [{:town/id :town, :town/expansion stage}
                   {:place/id :north-well,
                    :place/kind :well,
                    :well/has-water? true,
                    :place/position [506.0 352.0]}
                   {:place/id :east-well,
                    :place/kind :well,
                    :well/has-water? true,
                    :place/position [752.0 566.0]}]
                  (for [{:keys [e v]} (d/datoms town :aevt :citizen/profession)]
                    {:db/id e,
                     :citizen/techniques (knowledge/initial-techniques stage v),
                     :citizen/skills (skills/initial v stage),
                     :citizen/knowledge (knowledge/trained stage v)})))
         town (reduce (fn [db [level p names xy]]
                        (if (<= level stage)
                          (establish db (plot p xy) p (count names) names stage)
                          db))
                town
                households)
         town (establish town
                         [620 460 658 520]
                         :lord
                         1
                         [household/estate-id]
                         stage)]
     (d/db-with town
                (for [{:keys [e]} (d/datoms town :aevt :citizen/id)
                      :let [person (d/entity town e)]]
                  (assoc (sim/sight town (:citizen/position person) person)
                    :db/id e))))))
