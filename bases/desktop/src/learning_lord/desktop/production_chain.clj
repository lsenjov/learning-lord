(ns learning-lord.desktop.production-chain
  (:require [clojure.set :as set]
            [learning-lord.desktop.chain-paint :as paint]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout Dimension FlowLayout Graphics2D Point)
           (javax.swing JPanel)))

(defn- branches
  [good methods]
  (if-not (next methods)
    {good (:inputs (first methods) [])}
    (let [common (apply set/intersection (map (comp set :inputs) methods))
          junction [:or good]]
      (reduce (fn [graph {:keys [method inputs]}]
                (let [remaining (filterv (complement common) inputs)
                      named [:method method good]]
                  (if (= 1 (count remaining))
                    (update graph junction conj (first remaining))
                    (-> graph
                        (update junction conj named)
                        (assoc named remaining)))))
        {good (conj (vec (sort common)) junction), junction []}
        methods))))

(defn graph
  [root]
  (loop [todo [root]
         links {}]
    (if-let [good (peek todo)]
      (if (contains? links good)
        (recur (pop todo) links)
        (let [methods (town/production-inputs good)]
          (recur (into (pop todo) (mapcat :inputs methods))
                 (merge links (branches good methods)))))
      links)))

(defn- depths
  [graph]
  ;; A shared input belongs below its deepest consumer.
  (loop [remaining graph
         depth 0
         result {}]
    (if (empty? remaining)
      result
      (let [inputs (set (mapcat val remaining))
            row (remove inputs (keys remaining))]
        (when (empty? row)
          (throw (ex-info "Cycle in production recipes"
                          {:goods (keys remaining)})))
        (recur (apply dissoc remaining row)
               (inc depth)
               (into result (map #(vector % depth)) row))))))

(defn- paths
  [graph depth]
  ;; Reserve narrow lanes through intermediate rows for long arrows.
  (for [[from inputs] graph
        to inputs]
    (conj (into [from]
                (for [i (range (inc (depth from)) (depth to))]
                  [:lane from to i]))
          to)))

(defn- sweep
  [rows neighbours]
  (reduce (fn [ordered row]
            (let [positions (zipmap (first ordered) (range))
                  fallback (zipmap row (range))
                  centre (fn [node]
                           (if-let [links (neighbours node)]
                             (/ (reduce + (map (comp positions second) links))
                                (count links))
                             (fallback node)))]
              (cons (sort-by centre row) ordered)))
    ()
    rows))

(defn- ordered-rows
  [root paths]
  ;; Sort by neighbouring positions in both directions so shared inputs
  ;; pull their consumers together as well as the other way around.
  (let [segments (mapcat #(partition 2 1 %) paths)
        children (group-by first segments)
        parents (group-by first (map reverse segments))
        next-row #(distinct (map second (mapcat children %)))
        rows (take-while seq (iterate next-row [root]))]
    (reverse (sweep (sweep (reverse rows) children) parents))))

(defn- slot
  [node]
  (case (when (vector? node) (first node))
    :lane 28
    :or 60
    160))

(defn- row-positions
  [width index row]
  (let [left (quot (- width (reduce + (map slot row))) 2)
        offsets (reductions + left (map slot row))]
    (map (fn [id x] [id [(+ x (quot (slot id) 2)) (+ 33 (* 72 index))]])
      row
      offsets)))

(defn layout
  [root]
  (let [links (graph root)
        routes (paths links (depths links))
        rows (ordered-rows root routes)
        width (+ 8 (apply max (map #(reduce + (map slot %)) rows)))
        positions (into {} (mapcat (partial row-positions width) (range) rows))]
    {:root root,
     :width width,
     :height (- (* 72 (count rows)) 6),
     :nodes (select-keys positions (keys links)),
     :edges (mapv #(mapv positions %) routes)}))

(defn panel
  []
  (let [diagram (volatile! nil)
        counts (volatile! nil)
        canvas (proxy [JPanel] []
                 (paintComponent [graphics]
                   (proxy-super paintComponent graphics)
                   (when-let [drawing @diagram]
                     (let [g (.create ^Graphics2D graphics)]
                       (try (.translate
                              g
                              (quot (- (.getWidth this) (:width drawing)) 2)
                              0)
                            (paint/draw g drawing @counts)
                            (finally (.dispose g)))))))
        scroll (theme/scroll canvas)
        legend (doto (JPanel. (FlowLayout. FlowLayout/CENTER 20 4))
                 (.setOpaque false)
                 (.add (doto (theme/label "Available")
                         (.setForeground theme/available-color)))
                 (.add (doto (theme/label "Unfulfilled")
                         (.setForeground theme/unfulfilled-color))))]
    (.setBackground canvas theme/paper)
    (.setPreferredSize scroll (Dimension. 392 300))
    (.setUnitIncrement (.getHorizontalScrollBar scroll) 20)
    {:panel (doto (JPanel. (BorderLayout.))
              (.setBackground theme/paper)
              (.add legend BorderLayout/NORTH)
              (.add scroll BorderLayout/CENTER)),
     :show (fn [good current]
             (vreset! counts current)
             (when (not= good (:root @diagram))
               (let [{:keys [width height]} (vreset! diagram (layout good))
                     viewport (.getViewport scroll)]
                 (.setPreferredSize canvas (Dimension. width height))
                 (.setSize canvas (.getPreferredSize canvas))
                 (.revalidate canvas)
                 (.setViewPosition
                   viewport
                   (Point. (max 0 (quot (- width (.getWidth viewport)) 2)) 0))))
             (.repaint canvas))}))
