(ns learning-lord.town.conversation-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.conversation :as chat]
            [learning-lord.town.files :as files]
            [learning-lord.town.household :as household]
            [learning-lord.town.interface :as town]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.trade-experience :as experience])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(defn- person [db id] (d/entity db [:citizen/id id]))

(defn- purchase
  [db id time]
  (d/db-with db
             (experience/transaction (person db id)
                                     nil
                                     {:wanted 1000, :maximum 150}
                                     {:buyer id,
                                      :seller :edith,
                                      :time-ms time,
                                      :good :flax,
                                      :quantity 1000,
                                      :outcome :accepted,
                                      :coins 120})))

(defn- together
  []
  (-> (town/initial-town :exploration)
      (d/db-with (mapv (fn [id x]
                         {:citizen/id id,
                          :citizen/position [x 144.0],
                          :citizen/activity :idle,
                          :citizen/idle-until-ms 1800000,
                          :citizen/hydration [900 0],
                          :citizen/profession :weaver})
                   [:joan :will]
                   [90.0 91.0]))
      (purchase :joan 0)))

(defn- detail
  [db]
  (when-let [id (:id (first (town/conversations db :joan)))]
    (town/conversation db id)))

(defn- reports
  [db citizen]
  (filter #(= :report (:memory/type %)) (:memory/_citizen (person db citizen))))

(deftest a-walker-can-meet-someone-at-the-step-boundary
  (let [ready (d/db-with (together)
                         [{:town/id :town, :town/time-ms 89000}
                          [:db/retract [:citizen/id :joan]
                           :citizen/idle-until-ms]
                          {:citizen/id :joan,
                           :citizen/activity :going-home,
                           :citizen/inventory {:roots 4800},
                           :citizen/position [104.0 144.0]}
                          {:citizen/id :will, :citizen/position [101.5 144.0]}])
        after (town/advance ready 1000)]
    (is (= [102.6 144.0] (:citizen/position (person after :joan))))
    (is (= 90000 (:start-ms (detail after))))))

(deftest turns-use-simulation-time-and-shared-history
  (let [db (together)
        started (town/advance db 60000)
        before (town/advance started 9999)
        heard (town/advance before 1)
        finished (town/advance heard 10000)
        report (first (reports heard :will))
        original (first (:memory/_citizen (person db :joan)))
        historical (d/db-with finished [[:db/retractEntity (:db/id original)]])]
    (doseq [[id other] [[:joan :will] [:will :joan]]]
      (let [motivation #(:motivation (town/inspect-citizen % id))]
        (is (pos? (:social-ms (motivation started))))
        (is (zero? (:social-ms (motivation finished))))
        (is (= 20000
               (get-in (motivation finished) [:exposure-ms [:person other]])))
        (is (empty? (:partners (motivation finished))))))
    (is (= :ongoing (:status (detail before))))
    (is (empty? (:turns (detail before))))
    (is (empty? (reports before :will)))
    (is (= [70000] (mapv :time-ms (:turns (detail heard)))))
    (is (= :joan (:memory/originator report) (:memory/informant report)))
    (is (= 0 (:memory/occurred-ms report)))
    (is (= 70000 (:memory/learned-ms report)))
    (is (= (:id (detail heard)) (:db/id (:memory/conversation report))))
    (is (= (:db/id (:memory/interaction original))
           (:db/id (:memory/interaction report))))
    (is (nil? (experience/latest-asking-price (person heard :will) :flax)))
    (is (= :finished (:status (detail finished))))
    (is (= [:joan :will] (mapv :speaker (:turns (detail finished)))))
    (is (= (town/conversations finished :joan)
           (town/conversations finished :will)))
    (is (= {:joan [],
            :will [(str
                     (town/citizen-name db :joan)
                     " bought 1,000 flax from Edith for 120 coins on Day 1.")]}
           (:learned (detail finished))))
    (is (= (detail finished)
           (detail historical)
           (detail (town/advance db 80000))
           (detail (nth (iterate town/tick db) 800))
           (detail (nth (iterate #(town/advance % 1000) db) 80))))
    (is (nil? (speech/topic (mapv #(person historical %) [:joan :will])
                            80000)))))

(deftest citizens-must-be-in-range-awake-and-free-to-speak
  (let [db (together)
        walled (d/db-with
                 db
                 (household/furnish :joan :joan-home [90.0 144.0] :farmer))]
    (doseq [snapshot
              [(d/db-with db
                          [{:citizen/id :will, :citizen/position [92.1 144.0]}])
               (d/db-with walled
                          [{:citizen/id :joan, :citizen/position [93.5 144.0]}
                           {:citizen/id :will, :citizen/position [94.5 144.0]}])
               (d/db-with db [{:citizen/id :joan, :citizen/wake-ms 90000}])
               (d/db-with db
                          [{:citizen/id :will,
                            :citizen/energy-deadline-ms 50000}])]]
      (is (empty? (town/conversations (town/advance snapshot 60000) :joan))))
    (doseq [seller [:joan :will]]
      (let [busy (d/db-with db
                            [{:citizen/id :hugh,
                              :citizen/action {:kind :trade,
                                               :seller seller,
                                               :next-turn 70000}}])]
        (is (empty? (town/conversations
                      (chat/advance busy [] 60000 (constantly false))
                      :will)))))))

(deftest interruption-preserves-only-completed-turns
  (let [started (town/advance (together) 60000)
        before (town/advance started 9999)
        after (town/advance started 10001)
        leave #(town/advance (d/db-with %
                                        [{:citizen/id :will,
                                          :citizen/position [99.0 144.0]}])
                             1)
        interrupted (leave after)
        urgent (town/advance (town/make-thirsty after :will) 1)]
    (is (empty? (:turns (detail (leave before)))))
    (is (empty? (reports (leave before) :will)))
    (is (= "They moved out of earshot." (:end-reason (detail interrupted))))
    (is (= "Someone had a more pressing need." (:end-reason (detail urgent))))
    (doseq [db [interrupted urgent]]
      (is (= 1 (count (:turns (detail db))) (count (reports db :will))))
      (is (every? #(nil? (:citizen/conversation (person db %)))
                  [:will :joan])))))

(deftest a-new-subject-does-not-bypass-the-pair-cooldown
  (let [finished (-> (together)
                     (town/advance 80000)
                     (purchase :will 80000))
        opportunities
          (fn [start]
            (reduce #(chat/advance %1 (chat/active %1) %2 (constantly false))
              finished
              (range start (+ start 1200000) 60000)))]
    (is (= 1 (count (town/conversations (opportunities 120000) :will))))
    (let [history (town/conversations (opportunities 3720000) :will)]
      (is (= 2 (count history)))
      (is (> (:start-ms (first history)) (:end-ms (last history)))))))

(deftest group-breakfast-shares-a-turn-with-each-new-listener
  (let [db (-> (together)
               (d/db-with [{:citizen/id :alice,
                            :citizen/activity :eating-breakfast,
                            :citizen/position [90.0 144.0]}]))
        ids [:joan :will :alice]
        members (mapv #(:db/id (person db %)) ids)
        breakfast (chat/breakfast db members 100)
        after (chat/advance breakfast
                            (chat/active breakfast)
                            10100
                            (constantly false))]
    (is (= ids (:participants (detail after))))
    (is (apply = (map #(town/conversations after %) ids)))
    (is (= [0 1 1] (mapv #(count (reports after %)) ids)))
    (is (= 1 (count (chat/active after))))))

(deftest exported-dialogue-is-self-contained
  (let [path (Files/createTempFile "conversations"
                                   ".edn"
                                   (make-array FileAttribute 0))
        db (town/advance (together) 80000)]
    (try (with-redefs [files/workspace-path (constantly path)]
           (town/dump-town! db))
         (let [{:keys [schema datoms]} (edn/read-string (slurp (.toFile path)))
               restored (d/init-db (map #(apply d/datom %) datoms) schema)]
           (is (= (detail db) (detail restored)))
           (is (= (town/citizen-name db :will)
                  (town/citizen-name restored :will)))
           (is (= (town/household-name db :will)
                  (town/household-name restored :will)))
           (is (= 1 (count (reports restored :will)))))
         (finally (Files/deleteIfExists path)))))

(defn- on-the-road
  [stop?]
  (let [db (d/db-with (together)
                      (mapcat (fn [id] [[:db/retract [:citizen/id id]
                                         :citizen/idle-until-ms]
                                        {:citizen/id id,
                                         :citizen/household id,
                                         :citizen/activity :farming,
                                         :citizen/action {:kind :farm,
                                                          :job :inspect,
                                                          :position [350.0
                                                                     144.0]}}])
                        [:joan :will]))]
    (some (fn [time]
            (let [snapshot (chat/advance db [] time (constantly false))]
              (when (and (detail snapshot)
                         (= stop?
                            (boolean (:citizen/stopped-to-talk?
                                       (person snapshot :will)))))
                (d/db-with snapshot [{:town/id :town, :town/time-ms time}]))))
          (range 10000 1800000 10000))))

(deftest stopping-costs-both-walkers-time-but-talking-while-walking-does-not
  (doseq [stop? [true false]]
    (let [db (on-the-road stop?)
          halfway (town/advance db 10000)
          after (town/advance halfway 10001)]
      (is (= 1 (count (:turns (detail halfway)))))
      (is (= 2 (count (:turns (detail after)))))
      (is (= (if stop? #{:talking} #{:farming})
             (set (map :activity (town/peasants halfway)))))
      (doseq [id [:joan :will]]
        (let [before (:citizen/position (person db id))
              during (person halfway id)
              resumed (person after id)]
          (is (= stop? (= before (:citizen/position during))))
          (is (= (if stop? :personal :travel)
                 (:category (:citizen/report-time during))))
          (is (= :travel (:category (:citizen/report-time resumed))))
          (is (not= before (:citizen/position resumed))))))))

(deftest
  a-need-interrupts-stationary-work-conversations-at-the-same-instant-at-every-speed
  (let [working (d/db-with (together)
                           (for [id [:joan :will]]
                             {:citizen/id id,
                              :citizen/activity :farming,
                              :citizen/action {:kind :farm,
                                               :complete-ms 360000},
                              :citizen/hydration [301 27500]}))
        db (town/advance working 60000)]
    (is (= :ongoing (:status (detail db))))
    (doseq [later [(town/advance db 10000)
                   (nth (iterate #(town/advance % 1000) db) 10)
                   (nth (iterate town/tick db) 100)]]
      (is (= 63500 (:end-ms (detail later))))
      (is (empty? (:turns (detail later))))
      (is (empty? (reports later :will))))))

(deftest haggling-interrupts-both-sides-at-contact-even-at-the-start-of-a-slice
  (let [talking (town/advance (together) 60000)]
    (doseq [[position contact] [[[90.0 145.0] 60000] [[90.0 146.7] 60500]]]
      (let [db (d/db-with talking
                          [{:citizen/id :hugh,
                            :citizen/position position,
                            :citizen/hydration [900 0],
                            :citizen/profession :weaver,
                            :citizen/activity :shopping,
                            :citizen/action {:kind :trade,
                                             :seller :joan,
                                             :good :flax,
                                             :wanted 100,
                                             :activity :shopping}}])]
        (doseq [later [(town/advance db 1000) (nth (iterate town/tick db) 10)]]
          (doseq [[id other] [[:hugh :joan] [:joan :hugh]]]
            (is (= (- 61000 contact)
                   (get-in (town/inspect-citizen later id)
                           [:motivation :exposure-ms [:person other]]))))
          (is (= contact
                 (get-in (person later :hugh) [:citizen/action :contact-ms])
                 (:end-ms (detail later))))
          (is (= "A negotiation began." (:end-reason (detail later))))
          (is (empty? (:turns (detail later)))))))))

(deftest walking-apart-ends-the-conversation-at-the-next-simulation-step
  (let [db (on-the-road false)
        separate (d/db-with db
                            [{:citizen/id :joan,
                              :citizen/action (assoc (:citizen/action
                                                       (person db :joan))
                                                :position [80.0 144.0])}])
        fast (detail (town/advance separate 2000))
        slow (detail (nth (iterate town/tick separate) 10))]
    (doseq [[conversation elapsed] [[slow 400] [fast 1000]]]
      (is (= elapsed (- (:end-ms conversation) (:start-ms conversation))))
      (is (= "They moved out of earshot." (:end-reason conversation)))
      (is (empty? (:turns conversation))))))

(deftest
  a-need-already-due-releases-both-walkers-before-they-spend-another-tick-talking
  (let [db (town/make-thirsty (on-the-road true) :will)
        start (town/time-ms db)
        fast (town/advance db 1000)
        slow (nth (iterate town/tick db) 10)]
    (is (= start (:end-ms (detail fast)) (:end-ms (detail slow))))
    (is (= (get-in (person fast :joan) [:citizen/report-time :since]) start))
    (is (= :travel
           (get-in (person fast :joan) [:citizen/report-time :category])))
    (is (not= (:citizen/position (person db :joan))
              (:citizen/position (person fast :joan))))))

(deftest a-thirsty-waiter-can-talk-until-the-well-is-free
  (let [db (together)
        well (first (filter #(= :chapel-well (:id %)) (town/places db)))
        spot (:position well)
        ready (d/db-with db
                         [{:town/id :town, :town/time-ms 20000}
                          {:citizen/id :hugh,
                           :citizen/position spot,
                           :citizen/hydration [300 0],
                           :citizen/activity :seeking-water,
                           :citizen/action {:kind :drink,
                                            :well well,
                                            :queued-ms 15000,
                                            :complete-ms 75000}}
                          {:citizen/id :will, :citizen/position spot}
                          [:db/retract [:citizen/id :joan]
                           :citizen/idle-until-ms]
                          {:citizen/id :joan,
                           :citizen/position spot,
                           :citizen/hydration [300 0],
                           :citizen/activity :seeking-water,
                           :citizen/action
                             {:kind :drink, :well well, :queued-ms 20000}}])
        talking (town/advance ready 50000)
        drawing (town/advance talking 5000)
        on-turn (town/advance (d/db-with
                                ready
                                [[:db/add [:citizen/id :hugh] :citizen/action
                                  (assoc (:citizen/action (person ready :hugh))
                                    :queued-ms 10000
                                    :complete-ms 70000)]])
                              50000)]
    (is (= :ongoing (:status (detail talking))))
    (is (= [70000] (mapv :time-ms (:turns (detail talking)))))
    (is (= 75000 (:end-ms (detail drawing))))
    (is (= 70000 (:end-ms (detail on-turn))))
    (is (= [70000] (mapv :time-ms (:turns (detail on-turn)))))
    (is (= 135000
           (get-in (person drawing :joan) [:citizen/action :complete-ms])))
    (is (nil? (:citizen/action (person drawing :will))))))

(deftest lost-contact-stops-credit-at-cancellation
  (let [ready (d/db-with (together)
                         [{:citizen/id :hugh,
                           :citizen/position [90.0 145.0],
                           :citizen/hydration [900 0],
                           :citizen/profession :weaver,
                           :citizen/activity :shopping,
                           :citizen/action {:kind :trade,
                                            :seller :joan,
                                            :good :flax,
                                            :wanted 100,
                                            :activity :shopping}}])
        trading (town/advance ready 100)
        apart (d/db-with trading
                         [{:citizen/id :joan,
                           :citizen/position [290.0 145.0]}])]
    (doseq [db [(town/advance apart 1000) (nth (iterate town/tick apart) 10)]
            [id other] [[:joan :hugh] [:hugh :joan]]]
      (is (= 100
             (get-in (town/inspect-citizen db id)
                     [:motivation :exposure-ms [:person other]]))))))

(deftest only-awake-parties-can-reciprocate
  (let [db (d/db-with (together)
                      [{:citizen/id :joan, :citizen/wake-ms 500}
                       {:citizen/id :hugh,
                        :citizen/position [90.0 145.0],
                        :citizen/hydration [900 0],
                        :citizen/profession :weaver,
                        :citizen/activity :shopping,
                        :citizen/action {:kind :trade,
                                         :seller :joan,
                                         :good :flax,
                                         :wanted 100,
                                         :activity :shopping}}])]
    (doseq [later [(town/advance db 1000) (nth (iterate town/tick db) 10)]
            [id other] [[:joan :hugh] [:hugh :joan]]]
      (is (= 500
             (get-in (town/inspect-citizen later id)
                     [:motivation :exposure-ms [:person other]]))))))
