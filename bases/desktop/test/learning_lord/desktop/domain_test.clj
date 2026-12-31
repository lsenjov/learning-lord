(ns learning-lord.desktop.domain-test
  (:require [datascript.core :as d]
            [clojure.test :refer [deftest is]]
            [learning-lord.desktop.domain :as domain]
            [learning-lord.town.interface :as town])
  (:import [java.awt.image BufferedImage]))

(deftest caravan-permissions-show-the-selected-good
  (let [state (atom {:db (town/initial-town)})
        edit (fn [item apply?]
               (with-redefs [domain/confirm
                               (fn [_ title panel]
                                 (let [[_ first-box _ exports] (.getComponents
                                                                 panel)]
                                   (if exports
                                     (do (is (= (str "Citizen caravan trade - "
                                                     item)
                                                title))
                                         (is (.isSelected first-box))
                                         (is (= apply? (.isSelected exports)))
                                         (.setSelected exports (not apply?))
                                         apply?)
                                     (do (.setSelectedItem first-box item)
                                         true))))]
                 (domain/caravan-permissions! nil state)))]
    (edit "Onions" true)
    (edit "Onions" false)
    (is (not (town/caravan-allowed? (:db @state) nil :onions :export)))
    (is (town/caravan-allowed? (:db @state) nil :onions :import))
    (is (town/caravan-allowed? (:db @state) nil :charcoal :export))))

(deftest caravan-tariffs-apply-to-the-domain-only
  (let [state (atom {:db (town/initial-town)})]
    (doseq [[label policy] [["Import tariff" :import-tariff]
                            ["Export tariff" :export-tariff]]]
      (with-redefs [domain/confirm
                      (fn [_ _ panel]
                        (let [[_ scope _ kind] (.getComponents panel)]
                          (.setSelectedIndex scope 1)
                          (.setSelectedItem kind label)
                          (is (= "Domain" (.getSelectedItem scope)))
                          (is (not (.isEnabled scope)))
                          (.setSelectedItem kind "Revenue")
                          (is (.isEnabled scope))
                          (.setSelectedItem kind label)
                          true))
                    domain/edit-policy! (fn [_ _ scope kind] [scope kind])]
        (is (= [:domain policy] (domain/taxes! nil state)))))))

(deftest estate-preview-and-quote-follow-the-selection
  (let [db (town/expanded-town 4)
        home (town/room-layout db :lord-home)
        {:keys [panel quote]} (#'domain/estate-form db home)
        [controls preview] (.getComponents panel)
        [_ kind _ site] (.getComponents controls)
        image (BufferedImage. 440 290 BufferedImage/TYPE_INT_RGB)
        g (.createGraphics image)]
    (try (.setSize preview 440 290)
         (.setSelectedIndex site 1)
         (is (= (second (town/estate-sites db :building))
                (select-keys @quote [:kind :position :shell])))
         (.paint preview g)
         (.setSelectedItem kind "Extension")
         (is (nil? @quote))
         (.setSelectedItem kind "Chest")
         (is (= :chest (:kind @quote)))
         (.paint preview g)
         (let [state (atom {:db db})]
           (with-redefs [domain/estate-choice (fn [_ _ _ _] true)]
             (domain/estate! nil state)
             (is (= :building (:kind (town/estate-status (:db @state)))))
             (domain/estate! nil state)
             (is (nil? (town/estate-status (:db @state))))
             (is (= (town/treasury db) (town/treasury (:db @state))))))
         (finally (.dispose g)))))

(deftest progress-follows-the-active-order
  (let [db (town/expanded-town 4)
        home (town/room-layout db :lord-home)
        quote (town/estate-quote db (first (town/estate-sites db :chest)))
        ordered (town/accept-estate-quote db quote)
        state (atom {:db ordered})
        {:keys [refresh panel]}
          (#'domain/order-details home (town/estate-status ordered) state)]
    (is (true? (refresh)))
    (swap! state update :db town/cancel-estate-order)
    (is (false? (refresh)))
    (is (= 1 (.getComponentCount panel)))))

(deftest designating-a-room-uses-the-previewed-id
  (let [db (town/expanded-town 0)
        shell (:shell (first (town/estate-sites db :building)))
        state (atom {:db (d/db-with db
                                    [{:place/id :lord-home,
                                      :home/additions [(assoc shell
                                                         :id :annex
                                                         :building
                                                           :annex)]}])})]
    (with-redefs [domain/estate-choice (constantly :warehouse)
                  domain/confirm
                    (fn [_ _ panel]
                      (let [[controls preview] (.getComponents panel)
                            box (last (.getComponents controls))
                            image (BufferedImage. 440
                                                  290
                                                  BufferedImage/TYPE_INT_RGB)
                            g (.createGraphics image)]
                        (.setSelectedIndex box 1)
                        (try (.setSize preview 440 290)
                             (.paint preview g)
                             (finally (.dispose g)))
                        true))]
      (domain/estate! nil state)
      (is (= :annex (:room (town/warehouse (:db @state)))))
      (is (= "Room 2"
             (.getText (second (first (#'domain/warehouse-rows
                                       (:db @state))))))))))
