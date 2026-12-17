(ns learning-lord.town.breakfast-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.food :as food]
            [learning-lord.town.interface :as town]))

(def ^:private hour-ms 3600000)
(def ^:private minute-ms 60000)
(def ^:private dawn-ms (* 24 hour-ms))
(def ^:private members [:alice :hugh])

(defn- people [db] (mapv #(d/entity db [:citizen/id %]) members))

(defn- field [db key] (mapv key (people db)))

(defn- ready
  [alice hugh chest]
  (d/db-with (town/initial-town)
             (concat [{:town/id :town, :town/time-ms (dec dawn-ms)}
                      {:place/id :alice-chest,
                       :chest/inventory chest,
                       :chest/costs chest}]
                     (map (fn [id wake inventory]
                            {:citizen/id id,
                             :citizen/activity :sleeping,
                             :citizen/energy-deadline-ms dawn-ms,
                             :citizen/sleep-outcome {:surface :floor,
                                                     :night-ms (* 16 hour-ms)},
                             :citizen/hydration [900 (dec dawn-ms)],
                             :citizen/last-bedtime-ms (* 16 hour-ms),
                             :citizen/wake-ms wake,
                             :citizen/inventory inventory,
                             :citizen/costs inventory})
                       members
                       [dawn-ms (+ dawn-ms hour-ms)]
                       [alice hugh]))))

(defn- unfurnished
  [db]
  (d/db-with db
             (mapv (fn [id] [:db/retractEntity [:place/id id]])
               [:alice-table :alice-chair :hugh-chair])))

(defn- breakfast?
  [db]
  (some #{:eating-breakfast :gathering-for-breakfast}
        (field db :citizen/activity)))

(deftest the-first-natural-wake-can-bring-breakfast-forward-by-an-hour
  (doseq [order [members (reverse members)]]
    (let [[early late] order
          db (d/db-with (ready {:roots 600} {:roots 600} {})
                        [{:citizen/id early, :citizen/wake-ms dawn-ms}
                         {:citizen/id late,
                          :citizen/wake-ms (+ dawn-ms hour-ms)}])
          awake (town/advance db 1)
          too-late (d/db-with db
                              [{:citizen/id late,
                                :citizen/wake-ms (+ dawn-ms hour-ms 1)}])
          alone (town/advance too-late 1)]
      (is (= [:gathering-for-breakfast :gathering-for-breakfast]
             (field awake :citizen/activity)))
      (is (= [nil nil] (field awake :citizen/wake-ms)))
      (is (not (breakfast? alone)))
      (is (= (+ dawn-ms hour-ms 1)
             (:citizen/wake-ms (d/entity alone [:citizen/id late]))))
      (is (= {} (:citizen/inventory (d/entity alone [:citizen/id early])))))))

(deftest unavailable-breakfast-leaves-the-other-resident-asleep
  (doseq [db [(ready {:roots 600} {:roots 599} {})
              (d/db-with (ready {} {} {:roots 1200})
                         [{:place/id :alice-chest, :place/owner :joan}])
              (d/db-with (ready {:roots 1200} {} {})
                         [{:citizen/id :hugh,
                           :citizen/position [228.0 120.0]}])]]
    (let [awake (town/advance db 1)]
      (is (not (breakfast? awake)))
      (is (= [nil (+ dawn-ms hour-ms)] (field awake :citizen/wake-ms))))))

(deftest breakfast-starts-on-arrival-and-lasts-fifteen-minutes
  (let [db (d/db-with (unfurnished (ready {:roots 1200} {} {}))
                      [{:citizen/id :hugh, :citizen/position [232.5 102.0]}])
        ;; Hugh starts 4.5 meters from the meeting point and walks at 1.4
        ;; m/s.
        walking (town/advance db 3215)
        served (town/advance walking 1)
        fine (town/advance (nth (iterate town/tick db) 32) 16)
        last-ms (town/advance served (dec (* 15 minute-ms)))
        finished (town/advance last-ms 1)]
    (is (= [{:roots 1200} {}] (field walking :citizen/inventory)))
    (is (= [:gathering-for-breakfast :gathering-for-breakfast]
           (field walking :citizen/activity)))
    (doseq [meal [served fine last-ms]]
      (is (= [[228.0 102.0] [228.0 102.0]] (field meal :citizen/position)))
      (is (= [:eating-breakfast :eating-breakfast]
             (field meal :citizen/activity)))
      (is
        (= [{} {}] (field meal :citizen/inventory) (field meal :citizen/costs)))
      (is (= (repeat 2 (food/initial-deadline dawn-ms))
             (field meal :citizen/energy-deadline-ms))))
    (is (not (breakfast? finished)))))

(deftest breakfast-uses-the-chest-only-at-its-access-point
  (let [db (ready {:roots 600} {} {:onions 2000})
        walking (town/advance db 1000)
        served (town/advance db 60000)
        chest #(d/entity % [:place/id :alice-chest])]
    (is (= {:onions 2000} (:chest/inventory (chest walking))))
    (is (= #{:alice-chair :hugh-chair}
           (set (map :chair (field served :citizen/action)))))
    (is (apply not= (field served :citizen/position)))
    (is (= [{} {}]
           (field served :citizen/inventory)
           (field served :citizen/costs)))
    (is (= {:onions 500}
           (:chest/inventory (chest served))
           (:chest/costs (chest served))))
    (is (= (repeat 2 (food/initial-deadline dawn-ms))
           (field served :citizen/energy-deadline-ms)))))

(deftest shortages-require-two-real-meals-and-standing-is-allowed
  (doseq [[kind db]
            [[:table (unfurnished (ready {:roots 1800} {:roots 1800} {}))]
             [:chair
              (d/db-with (ready {:roots 1800} {:roots 1800} {})
                         [[:db/retractEntity [:place/id :hugh-chair]]])]]]
    (let [first-meal (town/advance db minute-ms)
          needs #(get-in (town/inspect-citizen % :alice) [:household :needs])
          next-day (+ dawn-ms (* 24 hour-ms))
          again (d/db-with
                  first-meal
                  (into [{:town/id :town, :town/time-ms (dec next-day)}]
                        (mapcat (fn [id] [[:db/retract [:citizen/id id]
                                           :citizen/action]
                                          {:citizen/id id,
                                           :citizen/wake-ms next-day,
                                           :citizen/last-bedtime-ms
                                             (- next-day (* 8 hour-ms)),
                                           :citizen/sleep-outcome
                                             {:night-ms (- next-day
                                                           (* 8 hour-ms))}}])
                          members)))
          second-meal (town/advance again minute-ms)]
      (is (empty? (needs first-meal)))
      (is (= [kind] (needs second-meal)))
      (is (= [:eating-breakfast :eating-breakfast]
             (field first-meal :citizen/activity)))
      (is (= (if (= kind :table) 0 1)
             (count (keep :chair (field first-meal :citizen/action))))))))

(deftest breakfast-can-draw-from-two-reachable-stores
  (let [db (-> (ready {} {} {:roots 400})
               (town/add-object :alice :wardrobe :wardrobe [227.0 100.0])
               (d/db-with [{:place/id :wardrobe,
                            :chest/inventory {:roots 800},
                            :chest/costs {:roots 800}}]))
        private (d/db-with db [{:place/id :wardrobe, :place/owner :will}])
        served (town/advance db 120000)]
    (is (not (breakfast? (town/advance private 1))))
    (is (= {:roots 1200}
           (get-in (town/inspect-citizen db :hugh) [:household :inventory])))
    (is (= [:eating-breakfast :eating-breakfast]
           (field served :citizen/activity)))
    (is (= #{:alice-chair :hugh-chair}
           (set (map #(get-in (town/inspect-citizen served %)
                              [:breakfast :chair])
                  members))))
    (is (= {}
           (get-in (town/inspect-citizen served :alice) [:household :inventory])
           (get-in (town/inspect-citizen served :alice) [:household :costs])))))

(deftest breakfast-conversation-starts-at-service-and-costs-no-extra-time
  (let [base (ready {:roots 1200} {} {:roots 9600})
        db (d/db-with base
                      [{:db/id "interaction", :trade/entry {:time-ms 1}}
                       {:memory/type :trade,
                        :memory/interaction "interaction",
                        :memory/citizen [:citizen/id :alice],
                        :memory/trade-at [(:db/id (first (people base))) 1],
                        :memory/originator :alice,
                        :memory/partner :will,
                        :memory/good :flax,
                        :memory/role :buyer,
                        :memory/outcome :out-of-stock,
                        :memory/occurred-ms 1}])
        meal (town/advance db 60000)
        history (town/conversations meal :hugh)
        {:keys [start-ms end-ms id subject]} (first history)
        served (first (field meal :citizen/action))
        finish (:complete-ms served)]
    (is (= 1 (count history)))
    (is (= "Breakfast" subject))
    (is (= (:serve-ms served) start-ms))
    (is (= 20000 (- end-ms start-ms)))
    (is (= [:alice :hugh] (mapv :speaker (:turns (town/conversation meal id)))))
    (is (= (+ start-ms (* 15 minute-ms)) finish))
    (is (not (breakfast? (town/advance meal (- finish (town/time-ms meal))))))))

(deftest a-turn-finishing-as-breakfast-ends-is-complete
  (let [base (ready {:roots 1200} {} {:roots 9600})
        alice (:db/id (first (people base)))
        db (d/db-with base
                      (mapcat (fn [time]
                                (let [id (str "purchase-" time)]
                                  [{:db/id id, :trade/entry {:time-ms time}}
                                   {:memory/type :trade,
                                    :memory/interaction id,
                                    :memory/citizen alice,
                                    :memory/trade-at [alice time],
                                    :memory/originator :alice,
                                    :memory/partner :will,
                                    :memory/good :flax,
                                    :memory/role :buyer,
                                    :memory/outcome :out-of-stock,
                                    :memory/occurred-ms time}]))
                        (range 90)))
        meal (town/advance db minute-ms)
        finish (:complete-ms (first (field meal :citizen/action)))
        done (town/advance meal (- finish (town/time-ms meal)))
        history (town/conversation done
                                   (:id (first (town/conversations done
                                                                   :alice))))]
    (is
      (= 90 (count (:turns history)) (count (get-in history [:learned :hugh]))))
    (is (= finish (:end-ms history) (:time-ms (peek (:turns history)))))
    (is (= "Breakfast ended." (:end-reason history)))))

(deftest a-bowl-for-each-diner-shortens-shared-breakfast
  (doseq [[n minutes] [[1 15] [2 12]]]
    (let [db (d/db-with (ready {:roots 600} {:roots 600} {})
                        [{:household/id :alice, :household/bowls n}])
          meal (first (field (town/advance db 1) :citizen/action))]
      (is (= (* minutes minute-ms) (- (:complete-ms meal) (:serve-ms meal)))))))

(deftest only-the-completed-promise-creates-a-task
  (let [base (ready {:roots 1200} {} {})
        first-step (town/advance base 1)
        serve (:serve-ms (first (field first-step :citizen/action)))
        asked (town/advance base (- (+ serve 19999) (town/time-ms base)))
        interrupted (town/advance (d/db-with asked
                                             [{:citizen/id :alice,
                                               :citizen/wake-ms (+ serve
                                                                   40000)}])
                                  1)
        agreed (town/advance asked 1)
        plan (first (town/plans agreed :alice))
        transcript (town/conversation agreed (:conversation plan))]
    (is (empty? (town/plans asked :alice)))
    (is (empty? (town/plans interrupted :alice)))
    (is (= :accepted (:status plan)))
    (is (= "Restock food" (:title plan)))
    (is (= (+ serve 20000) (:created-ms plan)))
    (is (= 2 (count (:turns transcript))))
    (is (= "I'll bring home more food." (:text (last (:turns transcript)))))
    (is (= [plan] (town/citizen-plans agreed (:citizen plan))))
    (is (every? seq (vals (:learned transcript))))))

(deftest the-volunteer-actually-refills-the-jug
  (let [db (d/db-with (ready {:roots 1200} {} {:roots 9600})
                      [{:household/id :alice,
                        :household/jug? true,
                        :household/water-ml 600}])
        breakfast (town/advance db 60000)
        plans (town/plans breakfast :alice)
        finish (:complete-ms (first (field breakfast :citizen/action)))
        walking (town/advance breakfast
                              (- (+ finish 10000) (town/time-ms breakfast)))
        done (town/advance walking 160000)]
    (is (= ["Fill the jug"] (mapv :title plans)))
    (is (= :in-progress (:status (first (town/plans walking :alice)))))
    (is (= [(:citizen (first plans))]
           (for [p (people walking)
                 :when (= :water-run (:kind (:citizen/action p)))]
             (:citizen/id p))))
    (is (= :fulfilled (:status (first (town/plans done :alice)))))
    (is (= 3000
           (get-in (town/inspect-citizen done :hugh) [:household :water-ml])))))
