(ns learning-lord.town.world
  (:require [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.skills :as skills]
            [datascript.core :as d]
            [learning-lord.town.farming :as farming]
            [learning-lord.town.household :as household]
            [learning-lord.town.memory :as memory]
            [learning-lord.town.land :as land]))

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

(defn with-clay
  [town]
  (if (d/entity town [:place/id :clay-deposit])
    town
    (d/db-with town [clay-deposit])))

(defn- initial-landmarks
  [sight thirsty-water-ml]
  (let [town (d/db-with (d/empty-db schema)
                        [{:town/id :town,
                          :town/dimensions [504.0 288.0],
                          :town/time-ms 0,
                          :town/food-start-ms 0}
                         {:place/id :joan-home,
                          :place/kind :home,
                          :place/position [90.0 144.0]}
                         {:place/id :will-home,
                          :place/kind :home,
                          :place/position [375.0 144.0]}
                         {:place/id :chapel-well,
                          :place/kind :well,
                          :place/position [274.0 138.0],
                          :well/has-water? true}
                         {:place/id :dry-well,
                          :place/kind :well,
                          :place/position [180.0 144.0],
                          :well/has-water? false}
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
                          :place/position [492.0 216.0]} forest])]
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

(defn initial-town
  [scenario sight thirsty-water-ml day-ms]
  (let [town (initial-landmarks sight thirsty-water-ml)]
    (if (= scenario :exploration)
      town
      (let [residents (cond-> [[:joan :farmer [90.0 144.0] 2]
                               [:will :farmer [375.0 144.0] 5]
                               [:alice :weaver [228.0 102.0] 8]
                               [:hugh :weaver [330.0 181.0] 12]
                               [:edith :tailor [165.0 208.0] 15]
                               [:robert :tailor [426.0 220.0] 18]]
                        (= scenario :households)
                          (conj [:thomas :carpenter [313.0 62.0] 20]
                                [:agnes :woodcutter [335.0 69.0] 22]))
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
                         :citizen/skills (skills/initial profession)
                         :citizen/profession profession
                         :citizen/fields
                           (into {}
                                 (map (fn [section] [(:place/id section)
                                                     {:position (:place/position
                                                                  section)}]))
                                 (when (= profession :farmer)
                                   (farming/sections name position)))
                         :citizen/inventory {:roots 8000, :berries 8000}
                         :citizen/costs {:roots (/ 8000 15),
                                         :berries (/ 8000 30)}
                         :citizen/clothing-until-ms (* wear-days day-ms)
                         :citizen/hydration [thirsty-water-ml 0]
                         :citizen/activity :seeking-water)))]
          (if (= scenario :households)
            (let [town (household/install (with-clay town))
                  town (d/db-with
                         town
                         (for
                           [[name] residents
                            :let [citizen (d/entity town [:citizen/id name])]]
                           (assoc (sight town (:citizen/position citizen) nil)
                             :db/id (:db/id citizen))))]
              (initial-land-grants town))
            (with-workstations town)))))))

(defn initial-land-grants
  [town]
  (reduce-kv (fn [town household rect] (land/grant town household rect))
             town
             {:joan [55.0 105.0 125.0 155.0],
              :will [340.0 105.0 410.0 155.0],
              :alice [214.0 88.0 260.0 132.0],
              :edith [142.0 184.0 188.0 246.0],
              :robert [398.0 188.0 454.0 254.0],
              :thomas [283.0 20.0 324.0 68.0],
              :agnes [325.0 62.0 375.0 100.0]}))
