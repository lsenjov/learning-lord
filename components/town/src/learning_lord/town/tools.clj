(ns learning-lord.town.tools
  (:require [datascript.core :as d]
            [learning-lord.town.benefits :as benefits]
            [learning-lord.town.equipment :as equipment]))

(def ^:private by-skill
  {:felling [:axe],
   :splitting [:axe],
   :sawing [:axe],
   :mining [:rope :pickaxe],
   :quarrying [:rope :pickaxe],
   :cultivation [:hoe],
   :harvesting [:sickle],
   :shearing [:shears],
   :cutting [:shears],
   :sewing [:shears],
   :butchery [:knife],
   :cooking [:knife],
   :tanning [:knife],
   :smithing [:hammer],
   :construction [:hammer],
   :woodworking [:axe]})

(defn for-skill? [good skill] (some #{good} (by-skill skill)))

(defn- factor [tool] (if (= tool :rope) 9/10 4/5))

(defn equipped
  [town citizen]
  (let [h (d/entity town [:household/id (:citizen/household citizen)])]
    (into {}
          (for [item (vals (:household/items h))
                :when (and (pos? (:remaining item))
                           (equipment/assigned? citizen item))]
            [(:good item) (:remaining item)]))))

(defn hours
  [citizen skill base]
  (if-let [tools (by-skill skill)]
    (let [held (or (:tools citizen)
                   (when (and (:citizen/household citizen) (not (map? citizen)))
                     (equipped (d/entity-db citizen) citizen)))]
      (reduce (fn [hours good]
                (if-let [left (get held good)]
                  (let [rate (factor good)]
                    (if (= good :rope)
                      (* rate hours)
                      (max (* rate hours) (- hours (* left (dec (/ rate)))))))
                  hours))
        base
        tools))
    base))

(defn work
  [town citizen skill hours]
  ;; Undo the reductions in reverse order so each item gets credit only for
  ;; its own savings.
  (loop [db town
         remaining hours
         [good & more] (reverse (by-skill skill))]
    (if good
      (if-let [item (equipment/active db citizen good)]
        (let [per-use? (= :uses (:unit item))
              assisted (if per-use? remaining (min remaining (:remaining item)))
              units (if per-use? 1 assisted)
              saved (* assisted (dec (/ (factor good))))
              used (-> db
                       (equipment/wear citizen good units)
                       (benefits/record-use (d/entity db (:db/id citizen))
                                            good
                                            saved
                                            units))]
          (recur used (+ remaining saved) more))
        (recur db remaining more))
      db)))
