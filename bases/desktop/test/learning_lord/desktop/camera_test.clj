(ns learning-lord.desktop.camera-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.desktop.camera :as camera])
  (:import (java.awt.event MouseEvent)))

(def map-size [80.0 60.0])
(def view-size [800.0 600.0])

(deftest projection-round-trips
  (let [state {:zoom 1.0, :pan [17.0 -23.0]}
        position [12.5 39.0]]
    (is (= position
           (mapv #(/ (Math/round (* 1000000.0 %)) 1000000.0)
             (camera/unproject
               state
               map-size
               view-size
               (camera/project state map-size view-size position)))))))

(deftest zoom-keeps-cursor-world-position-fixed
  (let [state {:zoom 1.0, :pan [0.0 0.0]}
        cursor [173.0 247.0]
        world-before (camera/unproject state map-size view-size cursor)
        next-state (camera/zoom-at state map-size view-size cursor -1)]
    (is (every? #(< % 0.000001)
                (map #(Math/abs (- %1 %2))
                  world-before
                  (camera/unproject next-state map-size view-size cursor))))
    (is (> (:zoom next-state) (:zoom state)))))

(deftest zoom-is-bounded-to-one-hundred-pixels-per-metre
  (let [state {:zoom 1.0, :pan [0.0 0.0]}
        next-state (camera/zoom-at state map-size view-size [400.0 300.0] -100)]
    (is (<= (camera/scale next-state map-size view-size)
            camera/max-pixels-per-metre))))

(deftest tiny-viewports-have-a-finite-projection
  (let [position (camera/project {:zoom 1.0, :pan [0.0 0.0]}
                                 map-size
                                 [0.0 0.0]
                                 [12.0 34.0])]
    (is (every? #(Double/isFinite (double %)) position))))

(deftest listeners-only-pan-after-drag-threshold-and-only-click-on-click
  (let [panel (doto (javax.swing.JPanel.) (.setSize 300 200))
        state (camera/create)
        clicks (atom [])]
    (camera/install-listeners! panel state map-size #(swap! clicks conj %))
    (let [listener (first (.getMouseListeners panel))]
      (.mousePressed
        listener
        (MouseEvent. panel MouseEvent/MOUSE_PRESSED 0 0 10 10 1 false))
      (.mouseDragged
        listener
        (MouseEvent. panel MouseEvent/MOUSE_DRAGGED 0 0 12 11 0 false))
      (.mouseReleased
        listener
        (MouseEvent. panel MouseEvent/MOUSE_RELEASED 0 0 12 11 1 false)))
    (is (= [0.0 0.0] (:pan @state)))
    (is (= [[12 11]] @clicks))
    (reset! clicks [])
    (let [listener (first (.getMouseListeners panel))]
      (.mousePressed
        listener
        (MouseEvent. panel MouseEvent/MOUSE_PRESSED 0 0 10 10 1 false))
      (.mouseDragged
        listener
        (MouseEvent. panel MouseEvent/MOUSE_DRAGGED 0 0 15 15 0 false))
      (is (= [155.0 105.0] (camera/project @state map-size [300 200] [40 30])))
      (.mouseReleased
        listener
        (MouseEvent. panel MouseEvent/MOUSE_RELEASED 0 0 10 10 1 false)))
    (is (= [0.0 0.0] (:pan @state)))
    (is (empty? @clicks))))

(deftest capped-projection-keeps-the-same-anchor
  (let [before @(camera/create)
        after (camera/zoom-at before [1 1] [288 288] [100 150] 1)]
    (is (= (camera/unproject before [1 1] [288 288] [100 150])
           (camera/unproject after [1 1] [288 288] [100 150])))))

(deftest opening-a-record-preserves-the-zoomed-centre
  (let [world [504 288]
        full [1220 730]
        sidebar [806 730]
        state (camera/zoom-at @(camera/create) world full [250 365] -25)]
    (is (= (camera/unproject state world full [610 365])
           (camera/unproject state world sidebar [403 365])))))

(deftest drawing-grants-does-not-pan
  (let [panel (doto (javax.swing.JPanel.) (.setSize 592 376))
        cam (camera/create)
        chosen (atom nil)
        draw (atom {:finish #(reset! chosen %)})]
    (camera/install-listeners! panel cam [504 288] (fn [_] (is false)) draw)
    (doseq [[kind x y] [[501 244 144] [506 64 54] [502 64 54]]]
      (.dispatchEvent panel
                      (java.awt.event.MouseEvent. panel kind 0 0 x y 1 false)))
    (is (= [20 10 200 100] @chosen))
    (is (= [0.0 0.0] (:pan @cam)))))
