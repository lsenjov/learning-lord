(ns learning-lord.desktop.plans-test
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [clojure.test :refer [deftest is]]
            [learning-lord.desktop.plans :as plans]
            [learning-lord.town.interface :as town]))

(defn- components
  [root]
  (tree-seq #(instance? java.awt.Container %)
            #(.getComponents ^java.awt.Container %)
            root))

(defn- table-with
  [panel column]
  (first (filter #(and (instance? javax.swing.JTable %)
                       (some #{column}
                             (map (fn [i] (.getColumnName % i))
                               (range (.getColumnCount %)))))
           (components panel))))

(defn- detail
  [panel]
  (.getText (first (filter #(instance? javax.swing.JTextArea %)
                     (components panel)))))

(deftest household-plans-show-task-history
  (let [db (volatile! (town/initial-town))
        task {:id 7,
              :title "Repair loom",
              :reason "The loom is damaged",
              :citizen :alice,
              :status :in-progress,
              :created-ms 0,
              :deadline-ms 20,
              :progress "Replacing the beam",
              :outcome nil,
              :conversation 9,
              :lesson nil}
        {:keys [panel refresh]} (with-redefs [town/plans (fn [_ _] [task])
                                              town/citizen-plans (fn [_ _]
                                                                   [task])
                                              town/time-ms (constantly 0)
                                              town/calendar-day (constantly 1)
                                              town/conversation (fn [_ _] nil)]
                                  (plans/panel db :home nil))
        table (table-with panel "Task")]
    (is (= 4 (.getColumnCount table)))
    (is (= "Today" (.getValueAt table 0 0)))
    (is (= "Repair loom" (.getValueAt table 0 1)))
    (with-redefs [town/plans (fn [_ _] [(assoc task :status :fulfilled)])
                  town/time-ms (constantly 86400000)
                  town/conversation (fn [_ _] nil)]
      (refresh))
    (is (= "Day 1" (.getValueAt table 0 0)))
    (is (= "Fulfilled" (.getValueAt table 0 3)))))

(deftest citizen-plans-show-the-conversation-that-created-the-promise
  (with-redefs [town/citizen-plans (fn [_ id]
                                     (is (= :hugh id))
                                     [{:id 1,
                                       :conversation 4,
                                       :title "Fill the jug",
                                       :citizen id,
                                       :created-ms 10,
                                       :status :accepted}])
                town/conversation (fn [_ id]
                                    (is (= 4 id))
                                    {:start-ms 0,
                                     :participants [:alice :hugh],
                                     :turns [{:time-ms 10,
                                              :speaker :hugh,
                                              :text "I'll fetch water."}],
                                     :learned {}})]
    (let [view (plans/panel (atom (town/initial-town)) :alice :hugh)]
      (is (re-find #"I'll fetch water" (detail (:panel view)))))))

(def ^:private order
  {:buyer :hugh,
   :seller :edith,
   :quantity 12,
   :good :cloth,
   :fulfilled 8,
   :seen 4,
   :collected 2,
   :coins 120,
   :paid 80,
   :chest :edith-chest,
   :status :active,
   :accepted-ms 0,
   :deadline-ms 86400000})

(defn- agreement
  [o]
  {:advance/order o,
   :advance/waiting (:buyer o),
   :advance/due (:deadline-ms o)})

(defn- row
  [table]
  (mapv #(.getValueAt table 0 %) (range (.getColumnCount table))))

(deftest household-orders-share-selection-with-other-plans
  (let [sale (assoc order
               :buyer :will
               :seller :alice
               :chest :alice-chest)
        db (atom (d/db-with (town/initial-town)
                            [(agreement order) (agreement sale)]))
        task {:id 7,
              :title "Repair loom",
              :citizen :alice,
              :created-ms 0,
              :status :accepted}]
    (with-redefs [town/plans (fn [_ _] [task])]
      (let [{:keys [panel refresh]} (plans/panel db :alice nil)
            sales (table-with panel "Buyer")
            purchases (table-with panel "Seller")
            tasks (table-with panel "Task")]
        (is (= [(town/citizen-name @db :alice) (town/citizen-name @db :will)
                "12 cloth" "8/12" "Day 2"]
               (row sales)))
        (is (= [(town/citizen-name @db :hugh) (town/citizen-name @db :edith)
                "12 cloth" "2/12" "Day 2"]
               (row purchases)))
        (is (str/includes? (detail panel)
                           (str (town/citizen-name @db :will)
                                " ordered 12 cloth from "
                                (town/citizen-name @db :alice))))
        (.setRowSelectionInterval purchases 0 0)
        (is (= -1 (.getSelectedRow sales)))
        (doseq [line [(str (town/citizen-name @db :hugh)
                           " ordered 12 cloth from "
                           (town/citizen-name @db :edith)) "Due Day 2 06:00:00"
                      "Ready for collection: 6" "Known to buyer as ready: 2"
                      (str "Collection point: "
                           (town/household-name @db :edith)
                           " chest") "Agreed price: 120 coins"
                      "80 coins paid, 40 reserved"]]
          (is (str/includes? (detail panel) line)))
        (.clearSelection purchases)
        (is (= "" (detail panel)))
        (.setRowSelectionInterval tasks 0 0)
        (is (= -1 (.getSelectedRow purchases)))
        (is (str/includes? (detail panel) "Repair loom"))
        (.setRowSelectionInterval purchases 0 0)
        (swap! db d/db-with
          [(agreement (assoc order
                        :seller :robert
                        :deadline-ms 80000000))])
        (refresh)
        (is (= 1 (.getSelectedRow purchases)))
        (is (str/includes? (detail panel)
                           (str "from " (town/citizen-name @db :edith))))))))

(deftest citizen-orders-refresh-through-expiry-and-collection
  (let [db (atom (d/db-with (town/initial-town) [(agreement order)]))
        id (:e (first (d/datoms @db :aevt :advance/order)))
        buyer (plans/panel db :alice :hugh)
        seller (plans/panel db :edith :edith)
        purchases (table-with (:panel buyer) "Seller")
        sales (table-with (:panel seller) "Buyer")
        buyer-history (table-with (:panel buyer) "Outcome")
        seller-history (table-with (:panel seller) "Outcome")
        expired (assoc order
                  :status :expired
                  :ended-ms 86400000)
        checked (assoc expired
                  :final? true
                  :seen 8)]
    (is (= [(town/citizen-name @db :hugh) "12 cloth" "8/12" "Day 2"]
           (row sales)))
    (is (= [(town/citizen-name @db :edith) "12 cloth" "2/12" "Day 2"]
           (row purchases)))
    (swap! db d/db-with
      [[:db/retract id :advance/due] [:db/add id :advance/order expired]])
    ((:refresh seller))
    ((:refresh buyer))
    (is (zero? (.getRowCount sales)))
    (is (= [(town/citizen-name @db :hugh) (town/citizen-name @db :edith)
            "12 cloth" "8/12" "Expired"]
           (row seller-history)))
    (is (str/includes? (detail (:panel seller)) "Ended Day 2 06:00:00"))
    (is (zero? (.getRowCount buyer-history)))
    (is (str/includes? (detail (:panel buyer))
                       "Expired · awaiting buyer check"))
    (is (str/includes? (detail (:panel buyer)) "80 coins paid, 0 reserved"))
    (swap! db d/db-with [[:db/add id :advance/order checked]])
    ((:refresh buyer))
    (is (str/includes? (detail (:panel buyer)) "Expired · awaiting collection"))
    (is (zero? (.getRowCount buyer-history)))
    (swap! db d/db-with
      [[:db/add id :advance/order (assoc checked :collected 8)]
       [:db/retract id :advance/waiting]])
    ((:refresh buyer))
    (is (zero? (.getRowCount purchases)))
    (is (= (row seller-history) (row buyer-history)))
    (is (str/includes? (detail (:panel buyer)) "8 fulfilled, 8 collected"))
    (is (str/includes? (detail (:panel buyer)) "Ended Day 2 06:00:00"))))

(deftest fulfilled-orders-awaiting-a-check-show-the-full-goods-name
  (let [ready (assoc order
                :good :reinforced-garment
                :status :fulfilled
                :fulfilled 12
                :paid 120)
        db (d/db-with (town/initial-town)
                      [{:advance/order ready, :advance/waiting :hugh}])
        {:keys [panel]} (plans/panel (atom db) :alice nil)
        table (table-with panel "Seller")
        goods (.getColumn table "Goods")
        metrics (.getFontMetrics table (.getFont table))]
    (is (> (.getPreferredWidth goods)
           (.stringWidth metrics "12 reinforced garment")))
    (is (str/includes? (detail panel) "Fulfilled · awaiting buyer check"))
    (is (str/includes? (detail panel) "Ready for collection: 10"))
    (is (str/includes? (detail panel) "Known to buyer as ready: 2"))))

(deftest task-header-is-pinned-when-there-are-no-orders
  (let [base (town/initial-town)
        db (atom base)
        {:keys [panel refresh]} (plans/panel db :alice nil)
        scroll (.getTopComponent panel)
        table (table-with panel "Task")
        header (.getTableHeader table)]
    (is (= header (.getView (.getColumnHeader scroll))))
    (reset! db (d/db-with base [(agreement order)]))
    (refresh)
    (is (= (.getParent table) (.getParent header)))
    (is (< (.getComponentZOrder (.getParent table) header)
           (.getComponentZOrder (.getParent table) table)))
    (reset! db base)
    (refresh)
    (is (= header (.getView (.getColumnHeader scroll))))))

(deftest household-history-follows-other-plans-and-keeps-the-selected-order
  (let [task {:id 1,
              :title "Repair loom",
              :citizen :alice,
              :created-ms 0,
              :status :accepted}
        finished (assoc order
                   :status :fulfilled
                   :ended-ms 3600000
                   :fulfilled 12
                   :paid 120)
        db (atom (d/db-with (town/initial-town) [(agreement order)]))
        id (:e (first (d/datoms @db :aevt :advance/order)))]
    (with-redefs [town/plans (fn [_ _] [task])]
      (let [{:keys [panel refresh]} (plans/panel db :alice nil)
            tasks (table-with panel "Task")
            history (table-with panel "Outcome")
            task-box (.getParent tasks)
            history-box (.getParent history)
            stack (.getParent task-box)]
        (is (not (.isVisible history-box)))
        (swap! db d/db-with
          [[:db/retract id :advance/due] [:db/add id :advance/order finished]])
        (refresh)
        (is (zero? (.getRowCount history)))
        (swap! db d/db-with
          [[:db/retract id :advance/waiting]
           [:db/add id :advance/order
            (assoc finished
              :final? true
              :seen 12
              :collected 12)]])
        (refresh)
        (is (.isVisible history-box))
        (is (< (.getComponentZOrder stack task-box)
               (.getComponentZOrder stack history-box)))
        (is (= [(town/citizen-name @db :hugh) (town/citizen-name @db :edith)
                "12 cloth" "12/12" "Fulfilled"]
               (row history)))
        (is (= 0 (.getSelectedRow history)))
        (is (str/includes? (detail panel) "Ended Day 1 07:00:00"))
        (is (str/includes? (detail panel) "120 coins paid, 0 reserved"))
        (.setRowSelectionInterval tasks 0 0)
        (is (str/includes? (detail panel) "Repair loom"))
        (.setRowSelectionInterval history 0 0)
        (is (str/includes? (detail panel)
                           (str (town/citizen-name @db :hugh)
                                " ordered 12 cloth from "
                                (town/citizen-name @db :edith))))))))
