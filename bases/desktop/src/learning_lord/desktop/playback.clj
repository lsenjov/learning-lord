(ns learning-lord.desktop.playback
  (:require [learning-lord.town.interface :as town]))

(defn- advance-fastest
  [db]
  (let [started (System/nanoTime)]
    (loop [db (town/advance db 1000)]
      (if (< (- (System/nanoTime) started) 10000000)
        (recur (town/advance db 1000))
        db))))

(defn tick
  [{:keys [rate db nanos], :as state} now]
  (case rate
    :pause state
    :ff (assoc state :db (town/advance db 1000))
    :fff (assoc state :db (advance-fastest db))
    (let [millis (min 2000 (quot (* rate (- now nanos)) 1000000))]
      (if (pos? millis)
        (assoc state
          :db (town/advance db millis)
          :nanos (+ nanos (quot (* millis 1000000) rate)))
        state))))

(defn rate!
  [state rate]
  (swap! state #(if (= rate (:rate %))
                  %
                  (assoc %
                    :rate rate
                    :nanos (System/nanoTime)))))

(defn start!
  [initial]
  (let [state (atom {:rate 1, :db initial, :nanos (System/nanoTime)})
        thread (Thread.
                 (fn []
                   (try (while (not (.isInterrupted (Thread/currentThread)))
                          (let [before @state]
                            ;; A pause or rate change invalidates the
                            ;; in-flight step.
                            (compare-and-set! state
                                              before
                                              (tick before (System/nanoTime)))
                            (Thread/sleep
                              (if (#{:ff :fff} (:rate before)) 1 30))))
                        (catch InterruptedException _)))
                 "Town simulation")]
    (.setDaemon thread true)
    (.start thread)
    {:state state, :stop #(.interrupt thread)}))
