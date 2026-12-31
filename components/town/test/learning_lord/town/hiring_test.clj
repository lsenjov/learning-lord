(ns learning-lord.town.hiring-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.hiring :as hiring]
            [learning-lord.town.interface :as town]))

(defn- citizen [db id] (d/entity db [:citizen/id id]))
(defn- coins [db id] (:household/coins (d/entity db [:household/id id])))
(defn- attempt [db] (:town/hiring-request (d/entity db [:town/id :town])))
(defn- status [db] (:status (attempt db)))
(def duties {:hiring :high, :water :high})

(defn- together
  []
  (let [db (town/expanded-town 0)
        home (hiring/estate-position db)]
    (d/db-with db
               (concat (for [{:keys [e v]} (d/datoms db :aevt :citizen/id)]
                         (if (#{:alice :lord} v)
                           {:db/id e,
                            :citizen/position home,
                            :citizen/hydration [900 0],
                            :citizen/energy-deadline-ms 40000000}
                           {:db/id e, :citizen/wake-ms 50000000}))
                       [{:citizen/id :alice, :citizen/idle-until-ms 500000}]))))

(deftest a-visit-books-and-prepays-one-shift
  (let [db (together)
        request (town/request-hire db :alice duties 160)
        talking (town/advance request 10001)
        hired (town/advance talking 50000)
        shift (:citizen/shift (citizen hired :alice))
        record (first (town/conversations hired :alice))
        restored (d/init-db (map #(apply d/datom %)
                              (edn/read-string (pr-str (mapv (juxt :e :a :v :tx)
                                                         (d/datoms hired
                                                                   :eavt)))))
                            (d/schema hired))
        later (town/advance restored 30000)]
    (is (= :negotiating (status talking)))
    (is (= :lord (:recruiter (attempt hired))))
    (is (= :accepted (status hired)))
    (is (= [93600000 108000000 160] ((juxt :start-ms :end-ms :wage) shift)))
    (is (= :alice (:citizen/household (citizen later :alice))))
    (is (= (- (coins db :lord) 160) (coins later :lord)))
    (is (= (+ (coins db :alice) 160) (coins later :alice)))
    (is (= :finished (:status record)))
    (is (= (:id record) (:id (first (town/conversations later :lord)))))
    (is (= [:lord :alice :lord :alice :lord]
           (mapv :speaker (:turns (town/conversation later (:id record))))))))

(deftest failed-negotiations-do-not-transfer-money
  (doseq [[result cap] [[:declined 60] [:unfunded 160] [:interrupted 160]]]
    (let [started (town/advance (town/request-hire (together) :alice duties cap)
                                10001)
          db (case result
               :unfunded (d/db-with started
                                    [{:household/id :lord, :household/coins 1}])
               :interrupted (d/db-with started
                                       [{:citizen/id :alice,
                                         :citizen/hydration [300 10001]}])
               started)
          done (town/advance db 60000)]
      (is (= result (status done)))
      (is (nil? (:citizen/shift (citizen done :alice))))
      (doseq [id [:lord :alice]] (is (= (coins db id) (coins done id)))))))

(deftest a-missing-lead-waits-and-a-stale-one-ends-the-attempt
  (let [db (town/request-hire (together) :alice duties 160)
        far (d/db-with db
                       [{:citizen/id :alice, :citizen/position [598.0 550.0]}
                        {:citizen/id :lord, :citizen/trade-memory {}}])
        seen (hiring/read-orders far (citizen far :lord) 0)
        stale (d/db-with seen
                         [{:citizen/id :lord,
                           :citizen/trade-memory
                             {:people {:alice {:position [624.5 470.0]}}}}])
        done (town/advance stale 20000)]
    (is (nil? (hiring/target seen (citizen seen :lord) 0)))
    (is (= :pending (status seen)))
    (is (= :missed (status done)))
    (is (empty? (town/conversations done :alice)))))

(deftest orders-only-change-when-read
  (let [db (together)
        read (hiring/read-orders db (citizen db :lord) 0)
        edited (town/set-duties read :lord {:hiring :low, :water :off})
        away (d/db-with edited
                        [{:citizen/id :lord, :citizen/position [598.0 550.0]}])
        unseen (hiring/read-orders away (citizen away :lord) 100)
        back (hiring/read-orders edited (citizen edited :lord) 200)]
    (is (= :high (hiring/priority (citizen unseen :lord) :hiring 100)))
    (is (= :low (hiring/priority (citizen back :lord) :hiring 200)))
    (is (= :off (hiring/priority (citizen back :lord) :water 200)))))

(deftest delegates-negotiate-only-during-their-shift
  (doseq [[until outcome] [[25000 :interrupted] [120000 :accepted]]]
    (let [db (together)
          home (hiring/estate-position db)
          staffed (d/db-with db
                             [{:citizen/id :lord, :citizen/wake-ms 600000}
                              {:citizen/id :hugh,
                               :citizen/position home,
                               :citizen/shift {:start-ms 0,
                                               :end-ms until,
                                               :wage 160,
                                               :estate-position home},
                               :citizen/duties duties,
                               :citizen/hydration [900 0],
                               :citizen/energy-deadline-ms 40000000}
                              [:db/retract [:citizen/id :hugh]
                               :citizen/wake-ms]])
          result (town/advance (town/request-hire staffed :alice duties 160)
                               50000)]
      (is (= :hugh (:recruiter (attempt result))))
      (is (= outcome (status result)))
      (is (= (- (coins db :lord) (if (= :accepted outcome) 160 0))
             (coins result :lord)))
      (is (= (:citizen/household (citizen db :hugh))
             (:citizen/household (citizen result :hugh)))))))

(deftest a-worker-without-water-knowledge-declines
  (let [db (together)
        untrained (d/db-with db [{:citizen/id :alice, :citizen/knowledge {}}])
        done (town/advance (town/request-hire untrained :alice duties 160)
                           30000)]
    (is (= :declined (status done)))
    (is (= (coins db :lord) (coins done :lord)))))

(deftest consecutive-bookings-preserve-the-current-shift
  (let [shift {:start-ms 0, :end-ms 60000, :wage 125}
        db (d/db-with (together)
                      [{:citizen/id :alice,
                        :citizen/shift shift,
                        :citizen/duties {:water :off, :hiring :low}}])
        hired (town/advance (town/request-hire db :alice duties 160) 45000)
        future-shift (:citizen/next-shift (citizen hired :alice))
        later (town/advance hired 20000)]
    (is (= :accepted (status hired)))
    (is (= shift (:citizen/shift (citizen hired :alice))))
    (is (= :low (get-in (citizen hired :alice) [:citizen/duties :hiring])))
    (is (= 160 (:wage future-shift)))
    (is (= (dissoc future-shift :duties)
           (:citizen/shift (citizen later :alice))))
    (is (= duties (:citizen/duties (citizen later :alice))))
    (is (nil? (:citizen/next-shift (citizen later :alice))))
    (is (= (coins hired :lord) (coins later :lord)))))

(deftest a-posted-change-does-not-teleport-to-the-recruiter
  (let [db (d/db-with (together)
                      [{:citizen/id :alice, :citizen/position [624.5 486.0]}])
        moving (town/advance (town/request-hire db :alice duties 160) 5000)
        edited (town/set-duties moving :lord {:hiring :off, :water :high})
        talking (town/advance edited 16000)
        done (town/advance talking 50000)]
    (is (= :seeking (status moving)))
    (is (= :negotiating (status talking)))
    (is (= :interrupted (status done)))
    (is (= (coins db :lord) (coins done :lord)))))
