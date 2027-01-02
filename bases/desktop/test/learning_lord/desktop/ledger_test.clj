(ns learning-lord.desktop.ledger-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.desktop.ledger :as ledger]
            [learning-lord.town.interface :as town]))

(def ^:private entry-row #'ledger/entry-row)
(def ^:private newest-first #'ledger/newest-first)
(def ^:private visible-entries #'ledger/visible-entries)
(def ^:private turn-rows #'ledger/turn-rows)

(deftest snapshot-entries-are-newest-first
  (let [entries [{:time-ms 100, :outcome :accepted}
                 {:time-ms 300, :outcome :rejected}
                 {:time-ms 200, :outcome :out-of-stock}]]
    (with-redefs [town/ledger (constantly entries)]
      (is (= [300 200 100] (mapv :time-ms (newest-first :snapshot)))))))

(deftest failed-haggles-include-every-failure-reason
  (let [entries [{:outcome :accepted} {:outcome :rejected}
                 {:outcome :out-of-stock} {:outcome :unaffordable}
                 {:outcome :lost-contact}
                 {:outcome :unavailable-at-settlement}]]
    (is (= [:accepted] (mapv :outcome (visible-entries entries false))))
    (is (= (mapv :outcome entries)
           (mapv :outcome (visible-entries entries true))))))

(deftest completed-entry-shows-actual-lot-and-unit-price
  (let [row (entry-row nil
                       {:time-ms 0,
                        :good :flax,
                        :quantity 1000,
                        :coins 140,
                        :outcome :accepted})]
    (is (= "1000 Flax" (nth row 1)))
    (is (= "0.14 coins" (nth row 2)))
    (is (= "140 coins" (nth row 3)))
    (is (= "Completed" (nth row 4))))
  (is (= "Out of stock"
         (nth
           (entry-row
             nil
             {:time-ms 0, :good :flax, :quantity 1000, :outcome :out-of-stock})
           4))))

(deftest unit-price-retains-small-fractional-values
  (is (= "0.008 coins"
         (nth (entry-row nil
                         {:time-ms 0,
                          :good :flax,
                          :quantity 1000,
                          :coins 8,
                          :outcome :accepted})
              2))))

(deftest negotiation-turns-keep-order-and-final-marker
  (let [rows (turn-rows
               {:turns [{:time-ms 0, :side :buyer, :action :offer, :coins 140}
                        {:time-ms 10000,
                         :side :seller,
                         :action :reject,
                         :final? true}]})]
    (is (= 2 (count rows)))
    (is (= "Final" (last (second rows))))))

(deftest caravan-details-distinguish-quotes-from-settlement
  (let [entry {:outcome :accepted, :seller :caravan, :coins 15N, :tariff 1}]
    (is (= "Import - 15 + 1 tariff = 16 coins paid"
           (#'ledger/detail-title entry)))
    (is (= "Export - 35 - 3 tariff - 8 revenue tax = 24 coins received"
           (#'ledger/detail-title
            (assoc entry
              :seller :alice
              :buyer :caravan
              :coins 35N
              :tariff 3
              :revenue-tax 8))))
    (is (= "Negotiation"
           (#'ledger/detail-title (assoc entry :outcome :rejected))))
    (is (= "4 duty, 9 tax, 22 net"
           (#'ledger/terms {:coins 35N, :tariff 4, :revenue-tax 9})))
    (is (= "Final, 1 duty, 16 total"
           (last (first (turn-rows {:turns [{:time-ms 0,
                                             :side :seller,
                                             :action :offer,
                                             :coins 15N,
                                             :final? true,
                                             :tariff 1}]})))))))

(deftest toggle-includes-failures-without-rereading-town
  (let [entry {:time-ms 90,
               :buyer :alice,
               :seller :joan,
               :good :flax,
               :quantity 1000,
               :outcome :accepted,
               :coins 135,
               :turns [{:side :buyer, :action :offer, :time-ms 50, :coins 135}]}
        data (atom [entry
                    (assoc entry
                      :time-ms 95
                      :outcome :out-of-stock
                      :turns [])])]
    (with-redefs [town/ledger (fn [_] @data)]
      (let [db (town/initial-town)
            panel (ledger/panel db)
            widgets (tree-seq #(instance? java.awt.Container %)
                              #(.getComponents %)
                              panel)
            [book turns] (filter #(instance? javax.swing.JTable %) widgets)
            toggle (first (filter #(instance? javax.swing.JCheckBox %)
                            widgets))]
        (is (= 1 (.getRowCount book) (.getRowCount turns)))
        (is (= (mapv #(town/citizen-name db %) [:alice :joan])
               (mapv #(.getValueAt book 0 %) [5 6])))
        (reset! data [])
        (.doClick toggle 0)
        (is (= 2 (.getRowCount book)))
        (is (= 0 (.getRowCount turns)))
        (.doClick toggle 0)
        (is (= 1 (.getRowCount book) (.getRowCount turns)))))))

(deftest selecting-advance-sale-shows-agreement-and-clears-it-for-trades
  (let [ordinary {:time-ms 100,
                  :good :flax,
                  :quantity 200,
                  :coins 30,
                  :outcome :accepted,
                  :turns
                    [{:side :buyer, :action :offer, :time-ms 80, :coins 30}]}
        advance (assoc ordinary
                  :time-ms 110
                  :turns []
                  :agreement {:id 7,
                              :quantity 1000,
                              :coins 140,
                              :deadline-ms 86400000,
                              :accepted-ms 50})]
    (with-redefs [town/ledger (constantly [ordinary advance])]
      (let [db (town/initial-town)
            panel (ledger/panel db)
            widgets (tree-seq #(instance? java.awt.Container %)
                              #(.getComponents %)
                              panel)
            [book details] (filter #(instance? javax.swing.JTable %) widgets)
            selection (.getSelectionModel book)]
        (is (= 2 (.getRowCount book)))
        (is (= ["200 Flax" "0.15 coins" "30 coins" "Advance sale"]
               (mapv #(.getValueAt book 0 %) [1 2 3 4])))
        (is (= 2 (.getColumnCount details)))
        (is (= 3 (.getRowCount details)))
        (.setSelectionInterval selection 1 1)
        (is (= 1 (.getRowCount details)))
        (is (= "Time" (.getColumnName details 0)))
        (.setSelectionInterval selection 0 0)
        (is (= "Agreement detail" (.getColumnName details 0)))
        (is (= [["Agreed quantity" "1000"] ["Agreed total" "140 coins"]
                ["Deadline" "Day 2 06:00:00"]]
               (mapv (fn [row] [(.getValueAt details row 0)
                                (.getValueAt details row 1)])
                 (range (.getRowCount details)))))
        (.setSelectionInterval selection 1 1)
        (is (= 5 (.getColumnCount details)))
        (is (= "Offer" (.getValueAt details 0 2)))))))

(deftest estimates-are-part-of-the-sellers-reply
  (is (= [["Day 1 06:00:00" "Seller" "Restock estimate" nil "Day 2 06:00:00"]]
         (turn-rows {:time-ms 0, :turns [], :restock-ms 86400000}))))
