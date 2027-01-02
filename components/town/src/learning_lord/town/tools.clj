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
   :food-preparation [:knife],
   :meat-preparation [:knife],
   :boiling [:knife],
   :tanning [:knife],
   :smithing [:hammer],
   :construction [:hammer],
   :woodworking [:axe]})

(defn for-skill? [good skill] (some #{good} (by-skill skill)))

(defn- factor [tool] (if (= tool :rope) 9/10 4/5))

(defn- saved-hours [tool assisted] (* assisted (dec (/ (factor tool)))))

(defn equipped
  [town citizen]
  (let [h (d/entity town [:household/id (:citizen/household citizen)])]
    (into {}
          (for [item (vals (:household/items h))
                :when (and (pos? (:remaining item))
                           (equipment/assigned? citizen item))]
            [(:good item) (:remaining item)]))))

(defn- held-tools
  [citizen]
  (or (:tools citizen)
      (when (and (:citizen/household citizen) (not (map? citizen)))
        (equipped (d/entity-db citizen) citizen))))

(defn hours
  [citizen skill base]
  (if-let [tools (by-skill skill)]
    (let [held (held-tools citizen)]
      (reduce (fn [hours good]
                (if-let [left (get held good)]
                  (let [rate (factor good)]
                    (if (= good :rope)
                      (* rate hours)
                      (max (* rate hours) (- hours (saved-hours good left)))))
                  hours))
        base
        tools))
    base))

(defn base-hours
  "Return base work represented by real hours, reversing current tool savings."
  [citizen skill elapsed]
  (if-let [tools (by-skill skill)]
    (let [held (held-tools citizen)]
      (reduce (fn [base good]
                (let [left (get held good)]
                  (if left
                    (+ base
                       (saved-hours good
                                    (if (= good :rope) base (min base left))))
                    base)))
        elapsed
        (reverse tools)))
    elapsed))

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
              saved (saved-hours good assisted)
              used (-> db
                       (equipment/wear citizen good units)
                       (benefits/record-use (d/entity db (:db/id citizen))
                                            good
                                            saved
                                            units))]
          (recur used (+ remaining saved) more))
        (recur db remaining more))
      db)))
