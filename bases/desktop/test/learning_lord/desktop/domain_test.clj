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

(deftest estate-preview-and-limit-follow-the-selection
  (let [db (town/expanded-town 4)
        home (town/room-layout db :lord-home)
        {:keys [panel selected limit]} (#'domain/estate-form db home)
        [controls preview] (.getComponents panel)
        [_ kind _ site] (.getComponents controls)
        image (BufferedImage. 440 290 BufferedImage/TYPE_INT_RGB)
        g (.createGraphics image)]
    (try (.setSize preview 440 290)
         (is (= "4094" (.getText limit)))
         (.setText limit "3789")
         (.setSelectedIndex site 1)
         (is (= "3789" (.getText limit)))
         (is (= (second (town/estate-sites db :building))
                (select-keys @selected [:kind :position :shell])))
         (.paint preview g)
         (.setSelectedItem kind "Extension")
         (is (nil? @selected))
         (.setSelectedItem kind "Chest")
         (is (= :chest (:kind @selected)))
         (.paint preview g)
         (let [state (atom {:db db})]
           (with-redefs [domain/estate-choice (fn [_ _ form _]
                                                (when-let [field (:limit form)]
                                                  (.setText field "3800"))
                                                true)]
             (domain/estate! nil state)
             (is (= :building (:kind (town/estate-status (:db @state)))))
             (is (= 3800 (:limit (town/estate-status (:db @state)))))
             (domain/estate! nil state)
             (is (nil? (town/estate-status (:db @state))))
             (is (= (town/treasury db) (town/treasury (:db @state))))))
         (finally (.dispose g)))))

(deftest progress-follows-the-active-order
  (let [db (town/expanded-town 4)
        home (town/room-layout db :lord-home)
        ordered
          (town/request-estate db (first (town/estate-sites db :chest)) 1400)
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

(deftest matching-surnames-are-separate-choices
  (let [db (d/db-with (town/initial-town)
                      [{:household/id :alice, :household/name "Smith"}
                       {:household/id :joan, :household/name "Smith"}])
        box (javax.swing.JComboBox.
              (#'domain/household-choices db [:alice :joan]))]
    (is (= "Smith" (str (.getSelectedItem box))))
    (.setSelectedIndex box 1)
    (is (= "Smith" (str (.getSelectedItem box))))
    (is (= :joan (:id (.getSelectedItem box))))))
