(ns learning-lord.desktop.staff-test
  (:require [clojure.test :refer [deftest is testing]]
            [learning-lord.desktop.staff :as staff]
            [learning-lord.town.interface :as town])
  (:import (java.awt Container)
           (javax.swing AbstractButton JComboBox JLabel JTextField)))

(defn- component-tree
  [^Container component]
  (concat [component] (mapcat component-tree (.getComponents component))))

(defn- labels
  [component]
  (keep #(when (instance? JLabel %) (.getText ^JLabel %))
        (component-tree component)))

(defn- controls
  [component class]
  (filter #(instance? class %) (component-tree component)))

(defn- named-button
  [component text]
  (first (filter #(= text (.getText ^AbstractButton %))
           (controls component AbstractButton))))

(defn- with-panel
  [db report f]
  (let [current (volatile! db)
        errors (atom [])]
    (with-redefs [town/peasants (constantly
                                  (mapv #(select-keys % [:name :household])
                                    report))
                  town/staff (constantly report)
                  town/time-ms (constantly 1500)]
      (let [{:keys [panel refresh]} (staff/panel
                                      current
                                      (fn [update-db]
                                        (vreset! current (update-db @current)))
                                      #(swap! errors conj %))]
        (f panel current errors refresh)))))

(deftest staff-panel-inspects-request-shift-pay-and-activity
  (let [lord {:name :lord,
              :lord? true,
              :duties {:hiring :high, :water :low},
              :activity :idle,
              :request {:candidate :alice,
                        :status :seeking,
                        :recruiter :lord,
                        :cap 160,
                        :duties {:hiring :high, :water :low}},
              :shift nil}
        worker {:name :alice,
                :lord? false,
                :duties {:hiring :off, :water :high},
                :activity :watering,
                :request nil,
                :shift {:start-ms 1000, :end-ms 2000, :wage 120},
                :next-shift {:start-ms 3000,
                             :end-ms 4000,
                             :wage 140,
                             :duties {:hiring :high, :water :low}}}
        report [lord worker (assoc worker :name :hugh)]]
    (with-panel
      (town/initial-town)
      report
      (fn [panel _ _ _]
        (is (some #(.contains ^String %
                              "Hiring attempt: Seeking · recruiter Lord")
                  (labels panel)))
        (is (some #(.contains ^String % "Wage cap: 160 coins") (labels panel)))
        (is (some #(.contains ^String % "Current activity: Idle")
                  (labels panel)))
        (.setSelectedIndex ^JComboBox (first (controls panel JComboBox)) 1)
        (is (not-any? #(.contains ^String % "Wage cap: 160 coins")
                      (labels panel)))
        (let [worker-box (nth (controls panel JComboBox) 3)]
          (.setSelectedIndex ^JComboBox worker-box 1)
          (is (some #(.contains ^String % "Shift: On duty ·") (labels panel)))
          (is (some #(.contains ^String % "Agreed pay: 120 coins")
                    (labels panel)))
          (is (some #(.contains ^String % "Next shift: Scheduled ·")
                    (labels panel)))
          (is (some #(.contains ^String %
                                "Next shift duties: Hiring High, Water Low")
                    (labels panel)))
          (is (some #(.contains ^String % "Agreed pay: 140 coins")
                    (labels panel)))
          (is (some #(.contains ^String % "Current activity: Watering")
                    (labels panel))))))))

(deftest staff-panel-validates-and-submits-request
  (let [lord {:name :lord,
              :lord? true,
              :duties {:hiring :high, :water :high},
              :activity :idle,
              :request nil,
              :shift nil}
        alice {:name :alice,
               :lord? false,
               :duties {:hiring :off, :water :off},
               :activity :idle,
               :request nil,
               :shift nil}
        attempts (atom [])
        errors (atom [])]
    (with-redefs [town/request-hire (fn [db candidate duties cap]
                                      (swap! attempts conj
                                        [candidate duties cap])
                                      db)]
      (with-panel
        (town/initial-town)
        [lord alice]
        (fn [panel _ errors _]
          (let [submit (named-button panel "Request hire")
                cap (first (controls panel JTextField))
                duty-boxes (take 2 (drop 1 (controls panel JComboBox)))]
            (.setText ^JTextField cap "0")
            (.doClick ^AbstractButton submit)
            (is (= ["Enter a whole number greater than zero for the wage cap."]
                   @errors))
            (.setText ^JTextField cap "160")
            (doseq [box duty-boxes] (.setSelectedIndex ^JComboBox box 2))
            (.doClick ^AbstractButton submit)
            (is (= "At least one duty must have a priority." (last @errors)))
            (.setSelectedIndex ^JComboBox (first duty-boxes) 0)
            (.setSelectedIndex ^JComboBox (second duty-boxes) 1)
            (.doClick ^AbstractButton submit)
            (is (= [[:alice {:hiring :high, :water :low} 160]] @attempts))))))))

(deftest staff-panel-allows-edits-only-for-lord-or-hired-worker
  (let [lord {:name :lord,
              :lord? true,
              :duties {:hiring :high, :water :high},
              :activity :idle,
              :request nil,
              :shift nil}
        alice {:name :alice,
               :lord? false,
               :duties {:hiring :off, :water :low},
               :activity :idle,
               :request nil,
               :shift nil}
        updates (atom [])]
    (with-redefs [town/set-duties
                    (fn [db id duties] (swap! updates conj [id duties]) db)]
      (with-panel
        (town/initial-town)
        [lord alice]
        (fn [panel _ _ refresh]
          (let [worker-box (nth (controls panel JComboBox) 3)
                apply-button (named-button panel "Set duties")
                worker-duties (drop 4 (controls panel JComboBox))]
            (is (.isEnabled ^AbstractButton apply-button))
            (.setSelectedIndex ^JComboBox worker-box 1)
            (is (not (.isEnabled ^AbstractButton apply-button)))
            (.setSelectedIndex ^JComboBox worker-box 0)
            (is (.isEnabled ^AbstractButton apply-button))
            (.setSelectedItem ^JComboBox (first worker-duties) "Low")
            (refresh)
            (is (= "Low" (.getSelectedItem ^JComboBox (first worker-duties))))
            (.doClick ^AbstractButton apply-button)
            (is (= [[:lord {:hiring :low, :water :high}]] @updates))))))))
