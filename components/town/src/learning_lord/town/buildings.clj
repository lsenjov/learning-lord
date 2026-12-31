(ns learning-lord.town.buildings
  (:require [learning-lord.town.land :as land]
            [datascript.core :as d]
            [learning-lord.town.room :as room]))

(defn rooms [layout] (or (:rooms layout) (when layout [layout])))

(defn containing
  [layout point]
  (some #(when (room/interior? (:bounds %) point) %) (rooms layout)))

(defn- descriptors
  [home]
  (let [id (:place/id home)
        primary (assoc (:home/room home)
                  :id id
                  :building id)]
    (into [primary] (:home/additions home))))

(defn layout
  [home fixtures]
  (let [descriptions (descriptors home)
        by-room (group-by #(or (:room %) (:place/id home)) fixtures)
        layouts (mapv (fn [{:keys [id door parent], :as desc}]
                        (let [width (:door-width desc room/door-width)
                              links (for [child descriptions
                                          :when (= id (:parent child))]
                                      {:at (:door child),
                                       :to (:id child),
                                       :width room/door-width})]
                          (assoc desc
                            :owner (:place/owner home)
                            :home (:place/id home)
                            :door-width width
                            :fixtures (get by-room id [])
                            :doors (into [{:at door,
                                           :to (or parent :outside),
                                           :width width}]
                                         links))))
                  descriptions)]
    (cond-> (first layouts) (next layouts) (assoc :rooms layouts))))

(defn geometry
  [layout]
  (when layout
    (cond-> (room/with-furniture layout)
      (:rooms layout) (update :rooms #(mapv room/with-furniture %)))))

(defn- separates?
  [[l t r b] [x y xx yy]]
  (or (<= r x) (<= xx l) (<= b y) (<= yy t)))

(defn clear-site?
  [town surrounding {:keys [bounds parent]}]
  (let [[l t r b :as area] (room/outset bounds)
        [w h] (:town/dimensions (d/entity town [:town/id :town]))]
    (and (<= 0 l r w)
         (<= 0 t b h)
         (every? #(or (= parent (:id %))
                      (separates? area (room/outset (:bounds %))))
                 (rooms surrounding))
         (not-any? #(room/interior? area (:v %))
                   (d/datoms town :aevt :place/position)))))

(defn- shell [[x y]] {:bounds [(- x 4.0) (- y 6.0) (+ x 4.0) y], :door [x y]})

(defn- extensions
  [layout]
  (for [{[l t r] :bounds, :keys [id building], :as parent} (rooms layout)
        x (sort-by #(abs (- % (/ (+ l r) 2))) (range (+ l 0.5) r 0.5))
        :let [entry [x (+ t room/clearance)]]
        :when (and (>= (:door-width parent) room/door-width)
                   (room/route parent (room/inner-door parent) entry))]
    (assoc (shell [x t])
      :parent id
      :building building)))

(defn- detached
  [layout]
  (let [[left top right bottom] (:bounds layout)
        middle (/ (+ left right) 2.0)]
    (for [gap [2.0 10.0 18.0 26.0]
          point [[(+ right 4 gap) bottom] [(- left 4 gap) bottom]
                 [middle (- top gap)] [middle (+ bottom 6 gap)]]]
      (shell point))))

(defn expansions
  [town layout surrounding]
  (when (and layout (>= (:door-width layout) room/door-width))
    (filter #(and (land/buildable? town (:owner layout) (:bounds %))
                  (clear-site? town surrounding %))
      (concat (extensions layout) (detached layout)))))

(defn expansion
  [town layout surrounding]
  (first (expansions town layout surrounding)))

(defn occupied?
  [town {:keys [bounds]}]
  (let [area (room/outset bounds)]
    (some (fn [{:keys [e v]}]
            (let [{:keys [from route]} (:citizen/action (d/entity town e))]
              (or (room/interior? area v)
                  (and route
                       (some (fn [[a b]] (room/crosses-interior? area a b))
                             (partition 2 1 (cons from route)))))))
          (d/datoms town :aevt :citizen/position))))

(defn install
  [town home-id id shell]
  (let [home (d/entity town [:place/id home-id])
        addition (assoc shell
                   :id id
                   :building (or (:building shell) id))]
    (d/db-with town
               [{:db/id (:db/id home),
                 :home/additions (conj (:home/additions home []) addition)}])))
