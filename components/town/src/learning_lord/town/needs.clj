(ns learning-lord.town.needs
  (:require [learning-lord.town.personality :as personality]
            [learning-lord.town.skills :as skills]))

(def max-social-ms 240000.0)
(def ^:private hour-ms 3600000.0)

(defn- sources
  [citizen {:keys [activity partners exposure-ms]}]
  (let [experience (when (keyword? activity)
                     (get (skills/activity-experience citizen) activity 0))
        duration (* hour-ms
                    (+ 1 (/ 3 (inc (/ (or experience 0) (* 100 hour-ms))))))
        curve (fn [k d] [d (+ d (get exposure-ms k 0))])]
    [(when activity (curve activity duration))
     (mapv #(curve [:person %] (* 4 hour-ms)) partners)]))

(defn- rate [[d x] t] (if d (/ d (+ x t)) 0.0))
(defn- integral [[d x] t] (if d (* d (Math/log1p (/ t x))) 0.0))

;; Integrate the overlap in a + b - a*b. Using log1p avoids subtracting
;; nearly equal logarithms for two similarly familiar experiences.
(defn- overlap
  [[a x] [b y] t]
  (cond (nil? a) 0.0
        (= x y) (/ (* a b t) (* x (+ x t)))
        :else (* (/ (* a b) (- y x))
                 (Math/log1p (/ (* t (- y x)) (* x (+ y t)))))))

(defn- mean [f xs] (if (seq xs) (/ (reduce + (map f xs)) (count xs)) 0.0))

(defn- stimulation
  [[work people] t]
  (let [a (rate work t)] (+ a (* (- 1.0 a) (mean #(rate % t) people)))))

(defn- total
  [[work people] t]
  (+ (integral work t) (mean #(- (integral % t) (overlap work % t)) people)))

(defn- boredom
  [initial curves duration]
  ;; Stimulation only decreases. The minimum can occur inside the interval,
  ;; so clamp there before counting any subsequent rise.
  (let [delta (fn [t] (/ (- (* 0.5 t) (* 2 (total curves t))) 60000.0))
        minimum
          (when (< (stimulation curves duration) 0.25 (stimulation curves 0))
            (loop [lo 0.0
                   hi (double duration)]
              (let [mid (/ (+ lo hi) 2)]
                (cond (< (- hi lo) 0.001) (delta mid)
                      (> (stimulation curves mid) 0.25) (recur mid hi)
                      :else (recur lo mid)))))]
    (min 100.0
         (max 0.0 (+ (max initial (- (or minimum 0.0))) (delta duration))))))

(defn- project
  [citizen time]
  (let [{:keys [at-ms activity partners sleeping? social-ms exposure-ms],
         :as state}
          (or (:citizen/needs citizen)
              {:at-ms time,
               :social-ms 0.0,
               :boredom 0.0,
               :exposure-ms {},
               :activity nil,
               :partners #{},
               :sleeping? false})
        dt (- time at-ms)]
    (if (or sleeping? (not (pos? dt)))
      (assoc state :at-ms time)
      (let [curves (sources citizen state)
            keys (cond-> (mapv #(vector :person %) partners)
                   activity (conj activity))
            social (if (seq partners)
                     (max 0.0 (- social-ms dt))
                     (min max-social-ms
                          (+ social-ms
                             (* (/ dt 60.0)
                                (+ 0.5
                                   (:extraversion (personality/traits
                                                    citizen)))))))]
        (assoc state
          :at-ms time
          :social-ms social
          :boredom (boredom (:boredom state) curves dt)
          :exposure-ms
            (reduce #(update %1 %2 (fnil + 0) dt) exposure-ms keys))))))

(defn current
  [citizen time]
  (let [state (project citizen time)]
    (assoc state :stimulation (stimulation (sources citizen state) 0))))

(defn expected
  [citizen time activity partners duration]
  (let [state (assoc (project citizen time)
                :activity activity
                :partners partners)
        curves (sources citizen state)]
    (if (pos? duration)
      (/ (total curves duration) duration)
      (stimulation curves 0))))

(defn satisfied-at
  [citizen time]
  (+ time (long (Math/ceil (:social-ms (project citizen time))))))

(defn transition
  [citizen time activity partners sleeping?]
  (let [old (:citizen/needs citizen)]
    (when (or (nil? old)
              (not= activity (:activity old))
              (not= partners (:partners old))
              (not= sleeping? (:sleeping? old)))
      (cond-> (assoc (project citizen time)
                :activity activity
                :partners partners
                :sleeping? sleeping?)
        (and sleeping? (not (:sleeping? old))) (-> (assoc :exposure-ms {})
                                                   (update :boredom * 0.5))))))
