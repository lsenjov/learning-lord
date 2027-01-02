(ns learning-lord.town.world
  (:require [learning-lord.town.kitchen :as kitchen]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.personality :as personality]
            [datascript.core :as d]
            [learning-lord.town.woodland :as woodland]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.household :as household]
            [learning-lord.town.memory :as memory]
            [learning-lord.town.market :as market]
            [learning-lord.town.land :as land]
            [learning-lord.town.names :as names]))

(declare initial-land-grants)

(def ^:private schema
  (merge memory/schema
         {:town/id {:db/unique :db.unique/identity},
          :household/id {:db/unique :db.unique/identity},
          :citizen/id {:db/unique :db.unique/identity},
          :place/id {:db/unique :db.unique/identity},
          :observation/citizen {:db/valueType :db.type/ref},
          :observation/place {:db/valueType :db.type/ref}}))

(def initial-homes [[:joan :joan-home] [:will :will-home]])

(def forest
  {:place/id :forest, :place/kind :forest, :place/position [275.0 246.0]})

(def clay-deposit
  {:place/id :clay-deposit,
   :place/kind :clay-deposit,
   :place/position [246.0 192.0]})

(def ^:private compact-layout
  {:dimensions [504.0 288.0],
   :chapel-well [274.0 138.0],
   :dry-well [180.0 144.0],
   :west-well-wet? false,
   :forest (:place/position forest),
   :joan [90.0 144.0],
   :will [375.0 144.0],
   :alice [228.0 102.0],
   :hugh [330.0 181.0],
   :edith [165.0 208.0],
   :robert [426.0 220.0]})

(def ^:private expanded-layout
  {:dimensions [1152.0 1056.0],
   :chapel-well [598.0 550.0],
   :dry-well [554.0 550.0],
   :west-well-wet? true,
   :forest [576.0 1005.0],
   :clay [576.0 633.0],
   :joan [160.0 550.0],
   :will [992.0 550.0],
   :alice [541.0 507.0],
   :hugh [541.0 507.0],
   :edith [536.0 587.0],
   :robert [615.0 587.0],
   :thomas [608.0 507.0],
   :agnes [576.0 960.0]})

(defn with-clay
  [town]
  (if (d/entity town [:place/id :clay-deposit])
    town
    (d/db-with town [clay-deposit])))

(defn- initial-landmarks
  [layout sight thirsty-water-ml]
  (let [town (d/db-with
               (d/empty-db schema)
               [{:town/id :town,
                 :town/dimensions (:dimensions layout),
                 :town/time-ms 0,
                 :town/food-start-ms 0}
                {:place/id :joan-home,
                 :place/kind :home,
                 :place/position (:joan layout)}
                {:place/id :will-home,
                 :place/kind :home,
                 :place/position (:will layout)}
                {:place/id :chapel-well,
                 :place/kind :well,
                 :place/position (:chapel-well layout),
                 :well/has-water? true}
                {:place/id :dry-well,
                 :place/kind :well,
                 :place/position (:dry-well layout),
                 :well/has-water? (:west-well-wet? layout)}
                {:place/id :south-tree,
                 :place/kind :tree,
                 :place/position [120.0 228.0]}
                {:place/id :north-tree,
                 :place/kind :tree,
                 :place/position [408.0 36.0]}
                {:place/id :west-rock,
                 :place/kind :rock,
                 :place/position [48.0 24.0]}
                {:place/id :east-rock,
                 :place/kind :rock,
                 :place/position [492.0 216.0]}
                (cond-> (assoc forest :place/position (:forest layout))
                  (= expanded-layout layout) (assoc :woodland/bounds
                                               woodland/bounds))])]
    (d/db-with town
               (for [[citizen home] initial-homes
                     :let [position (:place/position
                                      (d/entity town [:place/id home]))]]
                 (assoc (sight town position nil)
                   :citizen/id citizen
                   :citizen/position position
                   :citizen/home home
                   :citizen/hydration [thirsty-water-ml 0]
                   :citizen/activity :seeking-water)))))

(defn with-workstations
  [town]
  (let [world (d/entity town [:town/id :town])]
    (if (and (= :economy (:town/scenario world))
             (not (:town/workstations? world)))
      (d/db-with
        town
        (into
          [{:town/id :town, :town/workstations? true}]
          (mapcat
            (fn [{:keys [e v]}]
              (when (= v :weaver)
                (let [citizen (d/entity town e)
                      home (d/entity town [:place/id (:citizen/home citizen)])
                      position (:place/position home)
                      id (keyword (str (name (:citizen/id citizen)) "-loom"))]
                  (when (and position (not (d/entity town [:place/id id])))
                    [{:place/id id,
                      :place/kind :loom,
                      :place/position position,
                      :place/owner (:citizen/household citizen)}
                     {:db/id e,
                      :citizen/discovered-places
                        (assoc (:citizen/discovered-places citizen)
                          id {:id id, :kind :loom, :position position})}])))))
          (d/datoms town :aevt :citizen/profession)))
      town)))

(defn- populate
  [scenario sight thirsty-water-ml day-ms seed naming-seed]
  (let [seed (or seed 0)
        layout (if (= scenario :households) expanded-layout compact-layout)
        town (d/db-with (initial-landmarks layout sight thirsty-water-ml)
                        [{:db/id [:town/id :town],
                          :town/seed seed,
                          :town/naming-seed (or naming-seed seed)}])]
    (if (= scenario :exploration)
      (d/db-with town
                 (for [citizen [:joan :will]]
                   {:citizen/id citizen,
                    :citizen/activity-experience {},
                    :citizen/traits (personality/traits seed citizen)}))
      (let [residents (cond-> [[:joan :farmer (:joan layout) 2]
                               [:will :farmer (:will layout) 5]
                               [:alice :weaver (:alice layout) 8]
                               [:hugh :weaver (:hugh layout) 12]
                               [:edith :tailor (:edith layout) 15]
                               [:robert :tailor (:robert layout) 18]]
                        (= scenario :households)
                          (conj [:thomas :carpenter (:thomas layout) 20]
                                [:agnes :woodcutter (:agnes layout) 22]))
            town (d/db-with
                   town
                   (cons {:town/id :town, :town/scenario scenario}
                         (mapcat
                           (fn [[name profession position _]]
                             (let [home (keyword (str (clojure.core/name name)
                                                      "-home"))]
                               (concat
                                 [{:place/id home,
                                   :place/kind :home,
                                   :place/profession profession,
                                   :place/position position}
                                  {:household/id name,
                                   :household/coins 10000,
                                   :household/profession profession}]
                                 (when (= profession :woodcutter)
                                   [{:place/id (keyword (str (clojure.core/name
                                                               name)
                                                             "-sawbench")),
                                     :place/kind :sawbench,
                                     :place/position (update position 0 + 32.0),
                                     :place/owner name}])
                                 (when (= profession :farmer)
                                   (farming/sections name position)))))
                           residents)))]
        (let [town (d/db-with
                     town
                     (for [[name profession position wear-days] residents
                           :let [home (keyword (str (clojure.core/name name)
                                                    "-home"))]]
                       (assoc (sight town position nil)
                         :citizen/id name
                         :citizen/position position
                         :citizen/home home
                         :citizen/household name
                         :citizen/knowledge (knowledge/initial profession)
                         :citizen/techniques
                           (knowledge/initial-techniques 0 profession)
                         :citizen/skills (skills/initial profession)
                         :citizen/activity-experience {}
                         :citizen/traits (personality/traits seed name)
                         :citizen/profession profession
                         :citizen/fields
                           (into {}
                                 (map (fn [section] [(:place/id section)
                                                     {:position (:place/position
                                                                  section)}]))
                                 (when (= profession :farmer)
                                   (farming/sections name position)))
                         :citizen/inventory (kitchen/starter-stock 0)
                         :citizen/costs {:roots 480, :berries 240, :salad 80}
                         :citizen/clothing-until-ms (* wear-days day-ms)
                         :citizen/hydration [thirsty-water-ml 0]
                         :citizen/activity :seeking-water)))]
          (if (= scenario :households)
            (let [town (household/install (d/db-with town
                                                     [market/square
                                                      (assoc clay-deposit
                                                        :place/position
                                                          (:clay layout))]))
                  town (d/db-with
                         town
                         (for
                           [[name] residents
                            :let [citizen (d/entity town [:citizen/id name])]]
                           (assoc (sight town (:citizen/position citizen) nil)
                             :db/id (:db/id citizen)
                             :citizen/home-memory
                               (household/home-memory town citizen))))]
              (initial-land-grants town))
            (with-workstations town)))))))

(defn initial-town
  [scenario sight thirsty-water-ml day-ms & [seed naming-seed]]
  (names/assign-initial
    (populate scenario sight thirsty-water-ml day-ms seed naming-seed)))

(defn initial-land-grants
  [town]
  (reduce-kv (fn [town household rect] (land/grant town household rect))
             town
             {:joan [125.0 511.0 195.0 561.0],
              :will [957.0 511.0 1027.0 561.0],
              :alice [527.0 493.0 573.0 537.0],
              :edith [513.0 563.0 559.0 625.0],
              :robert [587.0 555.0 643.0 621.0],
              :thomas [578.0 465.0 619.0 513.0],
              :agnes [566.0 953.0 616.0 991.0]}))
