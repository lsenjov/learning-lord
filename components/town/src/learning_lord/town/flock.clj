(ns learning-lord.town.flock
  (:require [datascript.core :as d]))

(def day-ms 86400000)
(def wool-batch-g 1200)
(def care-window-ms day-ms)
(def sheep-per-100-square 1)
(def breeding-cycle-ms (* 5 day-ms))

(defn pen-for
  [town owner]
  (some (fn [{:keys [e]}]
          (let [pen (d/entity town e)]
            (when (and (= :sheep-pen (:place/kind pen))
                       (= owner (:place/owner pen)))
              pen)))
        (d/datoms town :aevt :place/kind)))

(defn- household-for
  [town owner]
  (some (fn [{:keys [e v]}] (when (= owner v) (d/entity town e)))
        (d/datoms town :aevt :household/id)))

(defn seed
  "Give the owner's sheep pen the rear half of one household plot and an initial pair."
  [town owner]
  (if-let [pen (pen-for town owner)]
    (let [plots (:household/land (household-for town owner))
          [left top right bottom] (first plots)
          pasture [left (/ (+ top bottom) 2) right bottom]]
      (d/db-with town
                 [{:db/id (:db/id pen),
                   :pasture/bounds pasture,
                   :flock/state {:sheep 2,
                                 :wool-g 0,
                                 :at-ms 0,
                                 :tended-ms 0,
                                 :reproduction-ms 0}}]))
    town))

(defn- capacity
  [pen]
  (let [[left top right bottom] (:pasture/bounds pen)]
    (max 2
         (long (Math/floor (* sheep-per-100-square
                              (/ (* (- right left) (- bottom top)) 100.0)))))))

(defn project
  "Project grazing and wool since the last observation, stopping after care expires."
  [pen time]
  (let [{:keys [sheep wool-g wool-remainder at-ms tended-ms reproduction-ms],
         :or {sheep 2,
              wool-g 0,
              wool-remainder 0,
              at-ms 0,
              tended-ms 0,
              reproduction-ms 0}}
          (:flock/state pen)
        from (max at-ms tended-ms)
        active-to (min time (+ tended-ms care-window-ms))
        elapsed (max 0 (- active-to from))
        capacity (capacity pen)
        wool-work (+ wool-remainder (* sheep elapsed 100))
        wool (min (* 900 sheep) (+ wool-g (quot wool-work day-ms)))
        reproduction (if (>= sheep capacity) 0 (+ reproduction-ms elapsed))
        births (if (< sheep capacity)
                 (min (- capacity sheep) (quot reproduction breeding-cycle-ms))
                 0)]
    (assoc (into {} pen)
      :flock/state {:sheep (+ sheep births),
                    :wool-g wool,
                    :wool-remainder (mod wool-work day-ms),
                    :at-ms time,
                    :tended-ms tended-ms,
                    :reproduction-ms (if (pos? births)
                                       (mod reproduction breeding-cycle-ms)
                                       reproduction)})))

(defn ready?
  [pen time recipe]
  (let [state (:flock/state (project pen time))]
    (case recipe
      :wool (>= (:wool-g state) wool-batch-g)
      :sheep (> (:sheep state) 2)
      :tend (>= (- time (:tended-ms state)) (* 3/4 care-window-ms))
      false)))

(defn work
  "Apply one flock job, returning [updated-town produced-good-map]."
  [town pen time recipe]
  (let [pen (d/entity town (:db/id pen))
        ready? (ready? pen time recipe)
        projected (project pen time)
        state (:flock/state projected)
        state (when ready?
                (case recipe
                  :wool (update state :wool-g - wool-batch-g)
                  :sheep (update state :sheep dec)
                  :tend (assoc state :tended-ms time)
                  state))
        output (if ready?
                 (case recipe
                   :wool {:wool wool-batch-g}
                   :sheep {:sheep 1}
                   {})
                 {})]
    [(if ready?
       (d/db-with town [{:db/id (:db/id pen), :flock/state state}])
       town) output]))
