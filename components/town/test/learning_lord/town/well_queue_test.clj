(ns learning-lord.town.well-queue-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.interface :as town]
            [learning-lord.town.trade-experience :as experience]
            [learning-lord.town.memory :as memory]))

(defn- person [db id] (d/entity db [:citizen/id id]))
(defn- action [db id] (:citizen/action (person db id)))

(defn- at-wells
  [visits]
  (let [db (town/initial-town)
        places (into {} (map (juxt :id identity)) (town/places db))]
    (d/db-with db
               (for [{:keys [e v]} (d/datoms db :aevt :citizen/id)]
                 (if-let [well (places (visits v))]
                   {:db/id e,
                    :citizen/position (:position well),
                    :citizen/discovered-places {(:id well) well}}
                   {:db/id e, :citizen/wake-ms 100000000})))))

(deftest drink-jug-and-farm-share-one-first-come-queue
  (let [db (at-wells
             {:joan :chapel-well, :hugh :chapel-well, :alice :chapel-well})
        well (get-in (person db :joan)
                     [:citizen/discovered-places :chapel-well])
        [x y :as spot] (:position well)
        ready (d/db-with db
                         [{:household/id :alice,
                           :household/jug? true,
                           :household/water-ml 0}
                          {:citizen/id :hugh,
                           :citizen/action {:kind :water-run,
                                            :stage :fill,
                                            :position spot,
                                            :well well,
                                            :home [(+ x 7) y],
                                            :started-ms 0}}
                          {:citizen/id :joan,
                           :citizen/action {:kind :farm,
                                            :job :water,
                                            :section :joan-section-1,
                                            :position [150 550],
                                            :well well,
                                            :started-ms 0}}])
        drinking (town/advance ready 1)
        filling (town/advance drinking 59999)
        returning (town/advance filling 120000)
        delivered (town/advance returning 5000)
        volume #(:household/water-ml (d/entity % [:household/id :alice]))]
    (is (= :seeking-water (:citizen/activity (person drinking :alice))))
    (is (= [60000 nil nil]
           (mapv #(:complete-ms (action drinking %)) [:alice :hugh :joan])))
    (is (= [900 60000] (:citizen/hydration (person filling :alice))))
    (is (= 180000 (:complete-ms (action filling :hugh))))
    (is (nil? (:complete-ms (action filling :joan))))
    (is (= :full (:stage (action returning :hugh))))
    (is (= [300 0] (:citizen/hydration (person returning :hugh))))
    (is (= 480000 (:complete-ms (action returning :joan))))
    (is (= 0 (volume returning)))
    (is (= 3000 (volume delivered)))))

(deftest dry-or-inaccessible-wells-release-queued-draws
  (let [started (town/advance (at-wells {:joan :chapel-well,
                                         :will :chapel-well})
                              10000)
        dry (town/advance (town/set-well-water started false) 1)
        private (town/advance (d/db-with started
                                         [{:place/id :chapel-well,
                                           :place/owner :will}])
                              1)
        wet? #(get (memory/remembered-availability %1 %2 :draw :water)
                   :chapel-well)]
    (doseq [id [:joan :will]]
      (is (false? (wet? dry id)))
      (is (not= :chapel-well (get-in (action dry id) [:well :id])))
      (is (= [300 0] (:citizen/hydration (person dry id)))))
    (is (true? (wet? private :joan)))
    (is (not= :chapel-well (get-in (action private :joan) [:well :id])))
    (is (= 70000 (:complete-ms (action private :will))))))

(deftest abandoning-a-draw-loses-the-turn
  (let [started (town/advance (at-wells {:alice :chapel-well,
                                         :hugh :chapel-well})
                              10000)]
    (doseq [edit [[:db/retract [:citizen/id :alice] :citizen/action]
                  [:db/add [:citizen/id :alice] :citizen/position
                   [599.0 550.0]]]]
      (let [returned (town/advance (d/db-with started [edit]) 1000)]
        (is (= 70000 (:complete-ms (action returned :hugh))))
        (is (<= 10000 (:queued-ms (action returned :alice))))
        (is (nil? (:complete-ms (action returned :alice))))))))

(deftest fast-forward-preserves-ties-and-independent-wells
  (let [initial (at-wells
                  {:joan :chapel-well, :alice :chapel-well, :will :dry-well})
        jumped (town/advance initial 120000)
        stepped (nth (iterate #(town/advance % 1000) initial) 120)]
    (doseq [db [jumped stepped]]
      (is (= [[900 60000] [900 120000] [900 60000]]
             (mapv #(:citizen/hydration (person db %))
               [:alice :joan :will]))))))

(deftest walking-in-ticks-cannot-turn-an-earlier-arrival-into-a-tie
  (let [db (at-wells {:alice :chapel-well, :will :chapel-well})
        [x y] (:citizen/position (person db :will))
        ready (d/db-with db
                         [{:citizen/id :alice,
                           :citizen/position [(+ x 1.4058) y]}
                          {:citizen/id :will,
                           :citizen/position [(+ x (* 0.6 1.4056))
                                              (+ y (* 0.8 1.4056))]}])]
    (doseq [arrived [(town/advance ready 1100)
                     (nth (iterate town/tick ready) 11)]]
      (is (= 1004 (:queued-ms (action arrived :will))))
      (is (= 61004 (:complete-ms (action arrived :will))))
      (is (= 1005 (:queued-ms (action arrived :alice))))
      (is (nil? (:complete-ms (action arrived :alice)))))))

(deftest midnight-cannot-give-a-jug-priority-over-a-simultaneous-drink
  (let [midnight (* 18 3600000)
        db (at-wells {:alice :chapel-well, :hugh :chapel-well})
        well (get-in (person db :alice)
                     [:citizen/discovered-places :chapel-well])
        [x y :as spot] (:position well)
        from [(+ x 1.4) y]
        ready (d/db-with db
                         [{:town/id :town, :town/time-ms (- midnight 1000)}
                          {:household/id :alice,
                           :household/jug? true,
                           :household/water-ml 0}
                          {:citizen/id :alice, :citizen/position from}
                          {:citizen/id :hugh,
                           :citizen/position from,
                           :citizen/action {:kind :water-run,
                                            :stage :fill,
                                            :position spot,
                                            :well well,
                                            :home from,
                                            :started-ms (- midnight 1000)}}])]
    (doseq [start [ready
                   (d/db-with ready
                              [{:citizen/id :alice,
                                :citizen/position spot,
                                :citizen/idle-until-ms midnight,
                                :citizen/hydration [301 (- midnight 36000)]}])
                   (d/db-with ready
                              [{:citizen/id :alice,
                                :citizen/position spot,
                                :citizen/wake-ms midnight}])]
            after [(town/advance start 1001)
                   (-> start
                       (town/advance 1000)
                       (town/advance 1))]]
      (is (= midnight
             (:queued-ms (action after :alice))
             (:queued-ms (action after :hugh))))
      (is (= (+ midnight 60000) (:complete-ms (action after :alice))))
      (is (nil? (:complete-ms (action after :hugh)))))))

(deftest midnight-service-precedes-new-conversations
  (let [midnight (* 18 3600000)
        db (at-wells {:edith :chapel-well, :hugh :chapel-well})
        well (get-in (person db :edith)
                     [:citizen/discovered-places :chapel-well])
        [x y :as spot] (:position well)
        awake {:citizen/hydration [900 midnight],
               :citizen/last-bedtime-ms 57600000,
               :citizen/energy-deadline-ms 90000000}
        news (experience/transaction (person db :edith)
                                     nil
                                     {:wanted 1000, :maximum 150}
                                     {:buyer :edith,
                                      :seller :thomas,
                                      :time-ms (dec midnight),
                                      :good :flax,
                                      :quantity 1000,
                                      :outcome :accepted,
                                      :coins 120})
        ready (d/db-with db
                         (into [{:town/id :town, :town/time-ms (dec midnight)}
                                {:household/id :edith, :household/jug? true}
                                (assoc awake
                                  :citizen/id :edith
                                  :citizen/position [(+ x 0.0014) y]
                                  :citizen/activity :fetching-water
                                  :citizen/action {:kind :water-run,
                                                   :stage :fill,
                                                   :position spot,
                                                   :well well,
                                                   :home [(+ x 7) y],
                                                   :started-ms (- midnight
                                                                  1000)})
                                (assoc awake
                                  :citizen/id :hugh
                                  :citizen/position [(inc x) y]
                                  :citizen/activity :idle
                                  :citizen/idle-until-ms (+ midnight 100000))]
                               news))
        drawing (town/advance ready 1)]
    (is (= (+ midnight 120000) (:complete-ms (action drawing :edith))))
    (is (empty? (town/conversations drawing :edith)))
    (is (nil? (get-in (person drawing :edith)
                      [:citizen/last-conversations :hugh])))))

(deftest an-idle-farmer-can-claim-the-well-at-midnight
  (let [midnight (* 18 3600000)
        db (at-wells {:joan :chapel-well})
        field (d/entity db [:place/id :joan-section-1])
        state {:crop :flax, :at midnight, :water 0, :growth 0, :weeded? false}
        ready (d/db-with db
                         [{:town/id :town, :town/time-ms (dec midnight)}
                          {:db/id (:db/id field), :field/state state}
                          {:citizen/id :joan,
                           :citizen/activity :idle,
                           :citizen/idle-until-ms midnight,
                           :citizen/hydration [900 midnight],
                           :citizen/last-bedtime-ms 57600000,
                           :citizen/energy-deadline-ms 90000000,
                           :citizen/fields {:joan-section-1 {:position
                                                               (:place/position
                                                                 field),
                                                             :state state}}}])
        fill (action (town/advance ready 1) :joan)]
    (is (= :water (:job fill)))
    (is (= midnight (:queued-ms fill)))
    (is (= (+ midnight 300000) (:complete-ms fill)))))
