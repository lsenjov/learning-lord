(ns learning-lord.town.gathering-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [datascript.core :as d]
            [learning-lord.town.gathering :as gathering]
            [learning-lord.town.files :as files]
            [learning-lord.town.interface :as town]
            [learning-lord.town.navigation :as navigation])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(defn- scene
  [places residents]
  (d/db-with (d/empty-db {:town/id {:db/unique :db.unique/identity},
                          :place/id {:db/unique :db.unique/identity},
                          :citizen/id {:db/unique :db.unique/identity}})
             (concat [{:town/id :town, :town/time-ms 0}] places residents)))

(defn- well [id x] {:place/id id, :place/kind :well, :place/position [x 0.0]})

(defn- resident
  [id x]
  {:citizen/id id, :citizen/position [x 0.0], :citizen/activity :idle})

(defn- move
  [db id position]
  (d/db-with db [{:citizen/id id, :citizen/position position}]))

(defn- inspect [db id] (:gatherings (town/inspect-citizen db id)))

(defn- leave [db id time] (gathering/sample (move db id [30.0 30.0]) time))

(deftest no-nearby-public-place-produces-no-data
  (let [db (scene [(well :well 0.0)
                   (assoc (well :owned-well 50.0) :place/owner :joan)
                   {:place/id :forest,
                    :place/kind :forest,
                    :place/position [50.0 0.0]}]
                  [(resident :joan 50.0)])
        sampled (gathering/sample db 1000)]
    (is (nil? (:citizen/social-visits (d/entity sampled [:citizen/id :joan]))))
    (is (nil? (inspect sampled :joan)))))

(deftest observers-record-different-company-at-separate-wells
  (let [db (scene [(well :west 0.0) (well :east 44.0)]
                  [(resident :joan 0.0) (resident :will 1.0)
                   (resident :alice 44.0)])
        sampled (gathering/sample db 1000)
        finished (leave sampled :joan 2000)
        joan (get-in (inspect finished :joan) [:west :overall])
        alice (get-in (inspect finished :alice) [:east :overall])]
    (is (= 1 (:visits joan)))
    (is (= 1 (:with-company joan)))
    (is (= 1.0 (:mean-distinct-people joan)))
    (is (= 1.0 (:mean-simultaneous-company joan)))
    (is (= 0 (:with-company alice)))
    (is (= 0.0 (:mean-simultaneous-company alice)))))

(deftest quiet-seconds-at-a-well-extend-one-visit
  (let [start (d/db-with (town/initial-town :exploration)
                         [[:db/retractEntity [:citizen/id :will]]
                          {:citizen/id :joan,
                           :citizen/position [274.0 138.0],
                           :citizen/idle-until-ms 60000,
                           :citizen/hydration [900 0],
                           :citizen/activity :idle}])
        later (nth (iterate #(town/advance % 1000) start) 10)
        visit (get-in (inspect later :joan) [:chapel-well :overall])]
    (is (= 1 (:visits visit)))
    (is (= 10000 (:last-ms visit)))
    (is (= 10
           (get-in (d/entity later [:citizen/id :joan])
                   [:citizen/social-visits :active :periods :overall
                    :samples])))))

(deftest a-crowd-counts-everyone-present
  (let [db (scene [(well :well 0.0)]
                  (mapv #(resident % 0.0) [:observer :a :b :c :d :e :f]))
        together (gathering/sample db 1000)
        finished (leave together :observer 2000)
        summary (get-in (inspect finished :observer) [:well :overall])]
    (is (= 1 (:visits summary)))
    (is (= 6.0 (:mean-distinct-people summary)))
    (is (= 6.0 (:mean-simultaneous-company summary)))
    (is (= 1000 (:last-ms summary)))))

(deftest visitors-at-the-same-position-share-contact-ids
  (let [db (scene [(well :well 0.0)]
                  [(resident :observer 0.0) (resident :a 0.0)
                   (resident :b 0.0)])
        direct? navigation/direct?
        direct-calls (atom 0)
        sampled (with-redefs [navigation/direct? (fn [& args]
                                                   (swap! direct-calls inc)
                                                   (apply direct? args))]
                  (gathering/sample db 1000))
        contacts (into {}
                       (map (fn [id] [id
                                      (get-in (d/entity sampled
                                                        [:citizen/id id])
                                              [:citizen/social-visits :active
                                               :periods :overall :people])])
                         [:observer :a :b]))]
    (is (= 3 @direct-calls))
    (is (= {:observer #{:a :b}, :a #{:observer :b}, :b #{:observer :a}}
           contacts))))

(deftest sequential-company-has-lower-simultaneous-company-than-a-crowd
  (let [names [:a :b :c :d :e :f]
        start (scene [(well :well 0.0)]
                     (into [(resident :observer 0.0)]
                           (map #(resident % 30.0) names)))
        sampled
          (reduce (fn [db [index name]]
                    (let [arrive (move db name [0.0 0.0])
                          present (gathering/sample arrive
                                                    (* 1000 (inc (* 2 index))))
                          leave (move present name [30.0 0.0])]
                      (gathering/sample leave (* 1000 (+ 2 (* 2 index))))))
            start
            (map-indexed vector names))
        finished (leave sampled :observer 14000)
        summary (get-in (inspect finished :observer) [:well :overall])]
    (is (= 6.0 (:mean-distinct-people summary)))
    (is (= 0.5 (:mean-simultaneous-company summary)))))

(deftest walls-can-hide-the-well-or-just-the-other-visitor
  (let [db (scene [(well :well 7.0)
                   {:place/id :house,
                    :place/kind :home,
                    :place/owner :joan,
                    :home/room {:bounds [2.0 -1.0 6.0 1.0], :door [4.0 1.0]}}]
                  [(resident :joan 0.0) (resident :will 8.0)])
        visible (d/db-with db [{:place/id :well, :place/position [4.0 4.0]}])
        sampled (gathering/sample visible 1000)]
    (is (nil? (inspect (gathering/sample db 1000) :joan)))
    (doseq [id [:joan :will]]
      (is (= 0 (get-in (inspect sampled id) [:well :overall :with-company]))))))

(deftest changing-periods-count-one-visit-in-each-sampled-period
  (let [db (scene [(well :well 0.0)]
                  [(resident :joan 0.0) (resident :will 0.0)
                   (resident :alice 20.0)])
        morning (gathering/sample db 21599000)
        afternoon (-> morning
                      (move :alice [1.0 0.0])
                      (gathering/sample 21600000))
        finished (leave afternoon :joan 21601000)
        summaries (:well (inspect finished :joan))]
    (is (= {:morning 1, :afternoon 1, :overall 1}
           (update-vals summaries :visits)))
    (is (= {:morning 1.0, :afternoon 2.0, :overall 2.0}
           (update-vals summaries :mean-distinct-people)))
    (is (= 1.5 (get-in summaries [:overall :mean-simultaneous-company])))))

(deftest sleep-ends-an-active-visit
  (let [db (scene [(well :well 0.0)] [(resident :joan 0.0)])
        active (gathering/sample db 1000)
        sleeping (d/db-with active [{:citizen/id :joan, :citizen/wake-ms 9000}])
        finished (gathering/sample sleeping 2000)]
    (is (= 1 (get-in (inspect finished :joan) [:well :overall :visits])))
    (is (nil? (get-in (d/entity finished [:citizen/id :joan])
                      [:citizen/social-visits :active])))))

(deftest equal-visit-weight-ignores-different-visit-durations
  (let [db (scene [(well :well 0.0)]
                  [(resident :observer 0.0) (resident :a 0.0)
                   (resident :b 0.0)])
        crowded (gathering/sample db 1000)
        departed (-> crowded
                     (move :observer [30.0 30.0])
                     (move :a [30.0 30.0])
                     (move :b [30.0 30.0]))
        alone (gathering/sample departed 2000)
        returned (move alone :observer [0.0 0.0])
        long-visit (reduce (fn [snapshot time] (gathering/sample snapshot time))
                     returned
                     (range 3000 13000 1000))
        finished (leave long-visit :observer 13000)
        summary (get-in (inspect finished :observer) [:well :overall])]
    (is (= 2 (:visits summary)))
    (is (= 1.0 (:mean-simultaneous-company summary)))
    (is (= 1.0 (:mean-distinct-people summary)))))

(defn- round-trip
  [db]
  (let [path (Files/createTempFile "gathering"
                                   ".edn"
                                   (make-array FileAttribute 0))]
    (try (with-redefs [files/workspace-path (constantly path)]
           (town/dump-town! db))
         (let [{:keys [schema datoms]} (edn/read-string (slurp (.toFile path)))]
           (d/init-db (map #(apply d/datom %) datoms) schema))
         (finally (Files/deleteIfExists path)))))

(deftest a-well-visit-continues-through-export-and-queue-handoffs
  (let [active (town/advance (town/initial-town) 50000)
        resumed (town/advance (round-trip active) 190000)
        summary (inspect resumed :alice)]
    (is (= summary (inspect (town/advance active 190000) :alice)))
    (is (= 1 (get-in summary [:dry-well :overall :visits])))
    (is (= 2.0 (get-in summary [:dry-well :overall :mean-distinct-people])))
    (is (zero? (get-in summary [:market-square :morning :with-company])))
    (is (= 1
           (get-in (inspect resumed :hugh)
                   [:market-square :morning :with-company])))))
