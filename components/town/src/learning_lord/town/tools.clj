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

(defn held-tools
  [citizen]
  (or (:tools citizen)
      (when (and (:citizen/household citizen) (not (map? citizen)))
        (equipped (d/entity-db citizen) citizen))))

(defn estimate
  "Forecast a stage and the tool life available for the following stage."
  [held skill base]
  (reduce
    (fn [[hours tools] good]
      (if-let [left (get tools good)]
        (let [assisted (* (factor good) hours)
              units (if (= good :rope) 1 (min assisted left))
              duration (if (= good :rope)
                         assisted
                         (max assisted (- hours (saved-hours good left))))]
          [duration
           (if (< units left) (update tools good - units) (dissoc tools good))])
        [hours tools]))
    [base held]
    (by-skill skill)))

(defn hours
  [citizen skill base]
  (if (by-skill skill) (first (estimate (held-tools citizen) skill base)) base))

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

(defn work-segment
  [town citizen skill hours pending paused?]
  ;; Undo reductions in reverse order. A use-based tool stays in service
  ;; until the stage ends, when its savings count as a single observation.
  (loop [db town
         remaining hours
         pending pending
         [good & more] (reverse (by-skill skill))]
    (if good
      (if-let [item (equipment/active db citizen good)]
        (let [per-use? (= :uses (:unit item))
              assisted (if per-use? remaining (min remaining (:remaining item)))
              saved (saved-hours good assisted)
              units (if per-use? 1 assisted)
              defer? (and per-use? paused?)
              total (+ saved (get pending good 0))
              used (if defer?
                     db
                     (-> db
                         (equipment/wear citizen good units)
                         (benefits/record-use (d/entity db (:db/id citizen))
                                              good
                                              total
                                              units)))]
          (recur used
                 (+ remaining saved)
                 (if defer? (assoc pending good total) (dissoc pending good))
                 more))
        (recur db remaining pending more))
      [db pending])))

(defn work
  [town citizen skill hours]
  (first (work-segment town citizen skill hours nil false)))
