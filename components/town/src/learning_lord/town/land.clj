(ns learning-lord.town.land
  (:require [datascript.core :as d]))

(defn grants
  [town]
  (into {}
        (keep (fn [{:keys [e v]}]
                (let [household (d/entity town e)]
                  (when-let [plots (:household/land household)] [v plots]))))
        (d/datoms town :aevt :household/id)))

(defn- valid-rect?
  [[left top right bottom :as rect]]
  (and (vector? rect)
       (= 4 (count rect))
       (every? number? rect)
       (every? #(Double/isFinite (double %)) rect)
       (< left right)
       (< top bottom)))

(defn- within-world?
  [town [left top right bottom]]
  (let [[width height] (:town/dimensions (d/entity town [:town/id :town]))]
    (and (<= 0 left right width) (<= 0 top bottom height))))

(defn overlaps?
  [[left top right bottom] [other-left other-top other-right other-bottom]]
  (and (< (max left other-left) (min right other-right))
       (< (max top other-top) (min bottom other-bottom))))

(defn- covered-by?
  [plots [left top right bottom]]
  (let [xs (->> plots
                (mapcat (fn [[x1 _ x2 _]] [(max left x1) (min right x2)]))
                (filter #(<= left % right))
                (concat [left right])
                distinct
                sort)]
    (every? (fn [[x1 x2]]
              (let [x (/ (+ x1 x2) 2.0)
                    ys (->> plots
                            (keep (fn [[a y1 b y2]]
                                    (when (and (< a x b)
                                               (< (max top y1) (min bottom y2)))
                                      [(max top y1) (min bottom y2)])))
                            (sort-by first))]
                (loop [end top
                       [[y1 y2] & more] ys]
                  (cond (>= end bottom) true
                        (or (nil? y1) (> y1 end)) false
                        :else (recur (max end y2) more)))))
            (partition 2 1 xs))))

(defn grant
  [town household-id rect]
  (let [household (d/entity town [:household/id household-id])
        current (get (grants town) household-id [])
        other-grants (mapcat val (dissoc (grants town) household-id))]
    (when-not household
      (throw (ex-info "Unknown household" {:household household-id})))
    (when-not (and (valid-rect? rect) (within-world? town rect))
      (throw (ex-info "Land grant must be a valid rectangle within the town"
                      {:household household-id, :rect rect})))
    (when (some #(overlaps? rect %) (concat current other-grants))
      (throw (ex-info "Land grant overlaps existing land"
                      {:household household-id, :rect rect})))
    (d/db-with town
               [{:db/id (:db/id household),
                 :household/land (conj current rect)}])))

(defn covers?
  [town household-id rect]
  (let [plots (get (grants town) household-id)]
    (boolean (and plots
                  (valid-rect? rect)
                  (within-world? town rect)
                  (covered-by? plots rect)))))

(defn free?
  [town rect]
  (boolean (and (valid-rect? rect)
                (within-world? town rect)
                (not-any? #(overlaps? rect %) (mapcat val (grants town))))))

(defn field-bounds [[x y]] [(- x 4) (- y 4) (+ x 4) (+ y 4)])

(defn buildable?
  [town owner bounds]
  (and (or (empty? (d/datoms town :aevt :household/land))
           (covers? town owner bounds))
       (not-any? (fn [{:keys [e]}]
                   (overlaps? bounds
                              (field-bounds (:place/position (d/entity town
                                                                       e)))))
                 (d/datoms town :aevt :field/owner))))
