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
