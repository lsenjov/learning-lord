(ns learning-lord.town.pottery-test
  (:require [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.economy :as economy]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.knowledge :as knowledge]))

(def potter :settlement-1-1)
(defn- person [db id] (d/entity db [:citizen/id id]))
(defn- house [db id] (d/entity db [:household/id id]))
(defn- settle
  []
  (town/settle (town/initial-town) [20.0 20.0 100.0 100.0] :potter 1))
(defn- pause-others
  [db ids]
  (d/db-with db
             (for [{:keys [e v]} (d/datoms db :aevt :citizen/id)
                   :when (not (ids v))]
               {:db/id e, :citizen/wake-ms 50000000})))

(deftest the-potter-digs-gathers-fires-and-equips-the-household
  (let [base (d/db-with (pause-others (settle) #{potter})
                        [[:db/retractEntity [:place/id :market-square]]])
        kiln (d/entity base [:place/id :settlement-1-kiln])
        p (person base potter)
        db (d/db-with base
                      [{:citizen/id potter,
                        :citizen/hydration [900 0],
                        :citizen/discovered-places
                          (assoc (:citizen/discovered-places p)
                            :forest {:kind :forest,
                                     :id :forest,
                                     :position [576.0 1005.0]})}])
        start (town/advance db 10000)
        finished (nth (iterate #(town/advance % 1000) start) 30600)
        stock (household/stock finished (person finished potter))
        purse (house finished :settlement-1)]
    (is (knowledge/known? p :water-jug))
    (is (= :settlement-1 (:place/owner kiln)))
    (is (= :clay-deposit
           (:workstation (:citizen/action (person start potter)))))
    (is (:household/jug? purse))
    (is (= 1 (:household/bowls purse)))
    (is (= 1 (:water-jug stock)))
    (is (= 3 (:bowl stock)))
    (is (pos? (:place/released-ms (d/entity finished
                                            [:place/id :settlement-1-kiln])
                                  0)))))

(deftest firing-requires-kiln-and-each-batch-consumes-its-fuel-and-clay
  (doseq [[good clay output] [[:bowl 2000 4] [:water-jug 3000 2]]]
    (let [db (pause-others (settle) #{potter})
          p (person db potter)
          site (economy/craft-location db p good)
          blocked
            (d/db-with db [{:place/id :settlement-1-kiln, :place/owner :alice}])
          ready (d/db-with db
                           [{:citizen/id potter,
                             :citizen/action site,
                             :citizen/position (:position site),
                             :citizen/inventory
                               {:clay clay, :firewood 1, :roots 8000},
                             :citizen/hydration [900 0]}])
          working (town/advance ready 1)
          finished (town/advance working 7199999)]
      (is (nil? (economy/craft-location blocked (person blocked potter) good)))
      (is (= {:roots 8000} (:citizen/inventory (person working potter))))
      (is (= 7200000 (:complete-ms (:citizen/action (person working potter)))))
      (is (= output
             (get (:citizen/inventory (person finished potter)) good))))))

(defn- jug-home
  [ml]
  (d/db-with
    (pause-others (town/initial-town) #{:alice :hugh})
    [{:household/id :alice, :household/jug? true, :household/water-ml ml}
     {:citizen/id :alice, :citizen/hydration [900 0]}
     {:citizen/id :hugh, :citizen/hydration [900 0]}]))

(deftest one-resident-fetches-and-everyone-can-drink-at-home
  (let [db (jug-home 0)
        walking (town/advance db 10000)
        filling (town/advance walking 50000)
        returning (town/advance filling 120000)
        filled (town/advance returning 80000)
        drinks (town/advance (-> (jug-home 3000)
                                 (town/make-thirsty :alice)
                                 (town/make-thirsty :hugh))
                             10000)
        dry (town/advance (d/db-with (town/set-well-water db false)
                                     [{:place/id :dry-well,
                                       :well/has-water? false}])
                          160000)]
    (is (= #{:collect :fill}
           (set (map #(get-in (person walking %) [:citizen/action :stage])
                  [:alice :hugh]))))
    (doseq [in-flight [walking filling returning]]
      (let [legacy (d/db-with in-flight
                              [[:db/retract [:household/id :alice]
                                :household/jug-away?]])
            resumed (town/advance legacy 1)]
        (is (:household/jug-away? (house resumed :alice)))))
    (is (:household/jug-away? (house filling :alice)))
    (is (= 1
           (count (filter #(= :water-run
                              (:kind (:citizen/action (person filling %))))
                    [:alice :hugh]))))
    (is (not (:household/jug-away? (house filled :alice))))
    (is (not (:household/jug-away? (house dry :alice))))
    (is (= 0 (:household/water-ml (house filling :alice))))
    (is (= 0 (:household/water-ml (house returning :alice))))
    (is (= 3000 (:household/water-ml (house filled :alice))))
    (is (= 1800 (:household/water-ml (house drinks :alice))))
    (is (= 1800
           (get-in (town/inspect-citizen drinks :hugh) [:household :water-ml])))
    (is (zero? (:household/water-ml (house dry :alice))))))

(deftest a-known-potter-can-sell-the-first-jug-for-whole-coins
  (let [base (pause-others (settle) #{:alice potter})
        here (:citizen/position (person base :alice))
        db (d/db-with base
                      [{:citizen/id :alice,
                        :citizen/hydration [900 0],
                        :citizen/trade-memory {:people {potter {:position here,
                                                                :profession
                                                                  :potter}}}}
                       {:citizen/id potter,
                        :citizen/position here,
                        :citizen/hydration [900 0],
                        :citizen/idle-until-ms 300000,
                        :citizen/inventory {:roots 4800, :water-jug 1}}])
        done (town/advance db 80000)
        deal (first (filter #(= :water-jug (:good %)) (town/ledger done)))]
    (is (= :accepted (:outcome deal)))
    (is (= 55 (:coins deal)))
    (is (= -55 (get-in (house done :alice) [:household/receipts :housewares])))
    (is (:household/jug? (house done :alice)))))

(deftest a-commercial-fuel-purchase-can-use-the-pottery-margin
  (let [db (settle)
        here (:citizen/position (person db potter))
        db (d/db-with db
                      [{:household/id :settlement-1,
                        :household/jug? true,
                        :household/water-ml 3000,
                        :household/bowls 1,
                        :household/economy {:rolling {:effective-rate 30}}}
                       {:citizen/id :agnes,
                        :citizen/position here,
                        :citizen/inventory {:firewood 1},
                        :citizen/costs {:firewood 8}}
                       {:citizen/id potter,
                        :citizen/inventory {:clay 5000, :roots 4800},
                        :citizen/trade-memory
                          {:people {:agnes {:profession :woodcutter,
                                            :position here}},
                           :quotes {[:agnes :firewood] 8}}}])
        p (person db potter)
        action (economy/decision db p 0 false)
        [negotiating] (economy/step db p action 0 1000 nil)]
    (is (= :firewood (:good action)))
    (is (nil? (:domestic action)))
    (is (>= (:maximum (:citizen/action (person negotiating potter))) 8))))

(deftest the-potter-must-have-room-for-a-full-clay-batch
  (let [db (settle)
        job (economy/craft-location db (person db potter) :clay)
        db (d/db-with db
                      [{:citizen/id potter,
                        :citizen/position (:position job),
                        :citizen/action job,
                        :citizen/inventory {:roots 22000}}])
        p (person db potter)
        [cancelled time] (economy/step db p job 0 1000 nil)]
    (is (nil? (economy/craft-location db p :clay)))
    (is (not= :clay (:good (economy/decision db p 0 false))))
    (is (zero? time))
    (is (nil? (:citizen/action (person cancelled potter))))))
