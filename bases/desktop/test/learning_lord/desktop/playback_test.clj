(ns learning-lord.desktop.playback-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.desktop.playback :as playback]
            [learning-lord.town.interface :as town]))

(deftest paced-clock
  (with-redefs [town/advance +]
    (let [state {:db 0, :rate 5, :nanos 1000000}]
      (is (= 500 (:db (playback/tick state 101000000))))
      (is (= 2000 (:db (playback/tick state 2001000000))))
      (is (= 1000 (:db (playback/tick (assoc state :rate :ff) 1000000))))
      (is (zero? (:db (playback/tick (assoc state :rate :pause)
                                     9000000000)))))))

(deftest pause-during-advance
  (let [started (promise)
        finish (promise)]
    (with-redefs [town/advance
                    (fn [db _] (deliver started true) @finish (inc db))]
      (let [{:keys [state stop]} (playback/start! 0)]
        (try (is (deref started 2000 false))
             (playback/rate! state :pause)
             (deliver finish true)
             (Thread/sleep 70)
             (is (zero? (:db @state)))
             (finally (deliver finish true) (stop)))))))

(deftest learning-failure-pauses-playback
  (let [started (promise)
        finish (promise)
        failure (ex-info "learning failed" {:learning-failure true})]
    (with-redefs [town/advance
                    (fn [db _]
                      (deliver started true)
                      (let [result @finish]
                        (if (instance? Throwable result) (throw result) db)))]
      (let [{:keys [state stop]} (playback/start! :initial)]
        (try (is (deref started 2000 false))
             (deliver finish failure)
             (loop [n 100]
               (when (and (pos? n) (nil? (:failure @state)))
                 (Thread/sleep 10)
                 (recur (dec n))))
             (is (= :pause (:rate @state)))
             (is (= "learning failed" (get-in @state [:failure :message])))
             (is (= :initial (:db @state)))
             (finally (deliver finish true) (stop)))))))

(deftest citizen-loop-pauses-at-the-last-committed-town
  (let [state (atom {:db :initial, :rate :fff})
        failure (ex-info "Edith is stuck" {:citizen-loop true})]
    (with-redefs [town/advance (fn [_ _] (throw failure))]
      (#'playback/step! state)
      (is (= :pause (:rate @state)))
      (is (= :initial (:db @state)))
      (is (= {:title "Citizen stuck", :message "Edith is stuck"}
             (:failure @state))))))

(deftest snapshot-finishes-learning-while-paused
  (let [finished (promise)
        initial {:initial true}]
    (with-redefs [town/advance (fn [db _] db)
                  town/finish-learning
                    (fn [db] (deliver finished db) (assoc db :learned true))]
      (let [{:keys [state stop]} (playback/start! initial)]
        (try (playback/rate! state :pause)
             (is (= (assoc initial :learned true) (playback/snapshot! state)))
             (is (= initial @finished))
             (is (= (assoc initial :learned true) (:db @state)))
             (finally (stop)))))))

(deftest snapshot-retries-after-concurrent-domain-edit
  (doseq [stale-error? [false true]]
    (let [started (promise)
          release (promise)
          calls (atom [])
          initial {:initial true}]
      (with-redefs [town/advance (fn [db _] db)
                    town/finish-learning
                      (fn [db]
                        (swap! calls conj db)
                        (when (= 1 (count @calls))
                          (deliver started true)
                          @release
                          (when stale-error?
                            (throw (ex-info "stale" {:learning-failure true}))))
                        (assoc db :learned true))]
        (let [{:keys [state stop]} (playback/start! initial)]
          (try (playback/rate! state :pause)
               (let [result (future (playback/snapshot! state))]
                 (is (deref started 2000 false))
                 (swap! state assoc :db {:initial true, :edit true})
                 (deliver release true)
                 (is (= {:initial true, :edit true, :learned true}
                        (deref result 2000 nil)))
                 (is (nil? (:failure @state)))
                 (is (= [{:initial true} {:initial true, :edit true}] @calls)))
               (finally (deliver release true) (stop))))))))

(deftest failed-snapshot-pauses-and-releases-the-request
  (let [failure (ex-info "learning failed" {:learning-failure true})]
    (with-redefs [town/advance (fn [db _] db)
                  town/finish-learning (fn [_] (throw failure))]
      (let [{:keys [state stop]} (playback/start! :initial)]
        (try (let [result (future (try (playback/snapshot! state)
                                       (catch Exception error error)))]
               (is (identical? failure (deref result 2000 nil)))
               (is (= :pause (:rate @state)))
               (is (= :initial (:db @state)))
               (is (= "learning failed" (get-in @state [:failure :message]))))
             (finally (stop)))))))
