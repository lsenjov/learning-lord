(ns learning-lord.desktop.camera
  (:import (java.awt Component)
           (java.awt.event MouseAdapter MouseEvent MouseWheelEvent)))

(def min-zoom 0.25)
(def max-pixels-per-metre 100.0)
(def click-drag-threshold 4)

(defn create
  "Pan is in metres so resizing the survey preserves its centre."
  []
  (atom {:zoom 1.0, :pan [0.0 0.0]}))

(defn scale
  [{:keys [zoom]} [map-width map-height] [view-width view-height]]
  (let [fit (max 0.0
                 (min (/ (- view-width 88.0) map-width)
                      (/ (- view-height 88.0) map-height)))]
    (min max-pixels-per-metre (* (max 0.000001 fit) zoom))))

(defn project
  [camera map-size view-size [x y]]
  (let [scale (scale camera map-size view-size)
        [pan-x pan-y] (:pan camera)
        [map-width map-height] map-size
        [view-width view-height] view-size]
    [(+ (/ view-width 2.0) (* (- (+ x pan-x) (/ map-width 2.0)) scale))
     (+ (/ view-height 2.0) (* (- (+ y pan-y) (/ map-height 2.0)) scale))]))

(defn unproject
  [camera map-size view-size [x y]]
  (let [scale (scale camera map-size view-size)
        [pan-x pan-y] (:pan camera)
        [map-width map-height] map-size
        [view-width view-height] view-size]
    [(+ (- (/ map-width 2.0) pan-x) (/ (- x (/ view-width 2.0)) scale))
     (+ (- (/ map-height 2.0) pan-y) (/ (- y (/ view-height 2.0)) scale))]))

(defn zoom-at
  [camera map-size view-size point wheel-rotation]
  (let [base-scale (scale (assoc camera :zoom 1.0) map-size view-size)
        max-zoom (max 1.0 (/ max-pixels-per-metre base-scale))
        next-zoom (-> (* (:zoom camera) (Math/pow 1.12 (- wheel-rotation)))
                      (max min-zoom)
                      (min max-zoom))
        zoomed (assoc camera :zoom next-zoom)
        before (unproject camera map-size view-size point)
        after (unproject zoomed map-size view-size point)]
    (update zoomed :pan #(mapv + % (mapv - after before)))))

(defn install-listeners!
  [^Component component camera map-size on-click & [drawing]]
  (let [press (atom nil)
        point (fn [^MouseEvent e] [(.getX e) (.getY e)])
        drag (fn [event]
               (when-let [{:keys [start pan dragged? draw?]} @press]
                 (let [delta (mapv - (point event) start)]
                   (when (or dragged?
                             (> (reduce + (map abs delta))
                                click-drag-threshold))
                     (swap! press assoc :dragged? true)
                     (if draw?
                       (swap! drawing assoc :end (point event))
                       (let [pixels (scale @camera
                                           map-size
                                           [(.getWidth component)
                                            (.getHeight component)])]
                         (swap! camera assoc
                           :pan
                           (mapv + pan (mapv #(/ % pixels) delta)))))
                     (.repaint component)))))
        mouse-listener
          (proxy [MouseAdapter] []
            (mousePressed [event]
              (let [draw? (and drawing (:finish @drawing))]
                (when draw?
                  (swap! drawing assoc :start (point event) :end (point event)))
                (reset! press {:start (point event),
                               :draw? draw?,
                               :pan (:pan @camera)})))
            (mouseDragged [event] (drag event))
            (mouseReleased [event]
              (when @press
                (drag event)
                (if (:draw? @press)
                  (let [{:keys [start end finish]} @drawing
                        world #(mapv (fn [x] (Math/round (double x)))
                                 (unproject @camera
                                            map-size
                                            [(.getWidth component)
                                             (.getHeight component)]
                                            %))]
                    (swap! drawing dissoc :start :end)
                    (when (and finish (:dragged? @press))
                      (let [a (world start)
                            b (world end)]
                        (finish (into (mapv min a b) (mapv max a b)))))
                    (.repaint component))
                  (when-not (:dragged? @press) (on-click (point event))))
                (reset! press nil)))
            (mouseWheelMoved [^MouseWheelEvent event]
              (swap! camera zoom-at
                map-size
                [(.getWidth component) (.getHeight component)]
                [(.getX event) (.getY event)]
                (.getWheelRotation event))
              (.repaint component)))]
    (.addMouseListener component mouse-listener)
    (.addMouseMotionListener component mouse-listener)
    (.addMouseWheelListener component mouse-listener)
    component))
