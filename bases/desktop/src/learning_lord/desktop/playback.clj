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

(defn snapshot!
  "Wait off the event thread for playback to commit any outstanding learning."
  [state]
  (let [request (promise)
        {:keys [stopped snapshot]}
          (swap! state #(if (or (:stopped %) (:snapshot %))
                          %
                          (assoc % :snapshot request)))]
    (when stopped (throw (ex-info "Town simulation stopped" {})))
    (let [result @snapshot]
      (if (instance? Throwable result) (throw result) result))))

(defn- stop!
  [state]
  (let [[{:keys [snapshot]}] (swap-vals! state
                                         #(-> %
                                              (assoc :stopped true)
                                              (dissoc :snapshot)))]
    (when snapshot (deliver snapshot (ex-info "Town simulation stopped" {})))))

(defn- step!
  [state]
  (let [{:keys [snapshot], :as before} @state
        [after error]
          (try [(if snapshot
                  (-> before
                      (update :db town/finish-learning)
                      (dissoc :snapshot))
                  (tick before (System/nanoTime))) nil]
               (catch clojure.lang.ExceptionInfo error
                 (let [{:keys [learning-failure citizen-loop]} (ex-data error)
                       title (cond citizen-loop "Citizen stuck"
                                   learning-failure "Learning failed"
                                   :else (throw error))]
                   [(-> before
                        (assoc :rate :pause
                               :failure {:title title,
                                         :message (.getMessage error)})
                        (dissoc :snapshot)) error])))]
    ;; An edit, pause or snapshot request invalidates both results and
    ;; failures.
    (when (and (locking state (compare-and-set! state before after)) snapshot)
      (deliver snapshot (or error (:db after))))))

(defn start!
  [initial]
  (let [state (atom {:rate 1, :db initial, :nanos (System/nanoTime)})
        thread (Thread. (fn []
                          (try (while (not (:stopped @state))
                                 (step! state)
                                 (Thread/sleep
                                   (if (#{:ff :fff} (:rate @state)) 1 30)))
                               (catch InterruptedException _)
                               (finally (stop! state))))
                        "Town simulation")]
    (.setDaemon thread true)
    (.start thread)
    {:state state, :stop (fn [] (stop! state) (.interrupt thread))}))
