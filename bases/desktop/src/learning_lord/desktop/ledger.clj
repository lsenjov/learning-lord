(ns learning-lord.desktop.ledger
  (:require [clojure.string :as str]
            [learning-lord.desktop.inspection :as inspection]
            [learning-lord.desktop.theme :as theme]
            [learning-lord.town.interface :as town])
  (:import (java.awt BorderLayout FlowLayout Dimension)
           (java.awt.event ItemListener)
           (javax.swing BorderFactory JCheckBox JPanel SwingConstants)
           (javax.swing.table DefaultTableCellRenderer)
           (javax.swing.event ListSelectionListener)))

(def ^:private columns
  ["Time" "Lot" "Unit price" "Total" "Outcome / reason" "Buyer" "Seller"])

(def ^:private outcome-labels
  {:accepted "Completed",
   :rejected "No agreement on price",
   :out-of-stock "Out of stock",
   :unaffordable "Unaffordable",
   :lost-contact "Lost contact",
   :unavailable-at-settlement "Unavailable at settlement"})

(defn- title
  [value]
  (-> value
      name
      (str/replace #"-" " ")
      str/capitalize))

(defn- lot-text
  [{:keys [good quantity]}]
  (str (theme/amount quantity) " " (title good)))

(defn- entry-row
  [db {:keys [time-ms good quantity coins outcome buyer seller agreement]}]
  [(inspection/clock-text time-ms) (lot-text {:good good, :quantity quantity})
   (when (and (= :accepted outcome) (pos? quantity))
     (str (theme/amount (/ coins quantity)) " coins"))
   (when (= :accepted outcome) (str (theme/amount coins) " coins"))
   (if agreement "Advance sale" (get outcome-labels outcome (title outcome)))
   (when buyer (town/citizen-name db buyer))
   (when seller (town/citizen-name db seller))])

(defn- terms
  [{:keys [coins tariff revenue-tax final?]}]
  (cond tariff (str (when final? "Final, ")
                    (if revenue-tax
                      (format "%s duty, %s tax, %s net"
                              tariff
                              revenue-tax
                              (- coins tariff revenue-tax))
                      (format "%s duty, %s total" tariff (+ coins tariff))))
        final? "Final"))

(defn- turn-rows
  [{:keys [restock-ms turns], :as entry}]
  (cond-> (mapv (fn [{:keys [time-ms side action coins], :as turn}]
                  [(inspection/clock-text time-ms) (title side) (title action)
                   (when coins (str (theme/amount coins) " coins"))
                   (terms turn)])
            turns)
    restock-ms (conj [(inspection/clock-text (:time-ms entry)) "Seller"
                      "Restock estimate" nil
                      (inspection/clock-text restock-ms)])))

(def ^:private negotiation-columns ["Time" "Side" "Action" "Offer" "Terms"])

(defn- detail-title
  [{:keys [agreement outcome seller coins tariff revenue-tax]}]
  (cond agreement "Agreement"
        (not (and (= outcome :accepted) tariff)) "Negotiation"
        (= seller :caravan) (format "Import - %s + %s tariff = %s coins paid"
                                    coins
                                    tariff
                                    (+ coins tariff))
        :else (format
                "Export - %s - %s tariff - %s revenue tax = %s coins received"
                coins
                tariff
                revenue-tax
                (- coins tariff revenue-tax))))

(defn- show-details!
  [heading table {:keys [agreement], :as entry}]
  (let [columns (if agreement ["Agreement detail" "Value"] negotiation-columns)]
    (.setText heading (detail-title entry))
    (when (not= (.getColumnCount table) (count columns))
      (.setColumnIdentifiers (.getModel table) (to-array columns)))
    (when-not agreement
      (.setPreferredWidth (.getColumn (.getColumnModel table) 4) 220))
    (theme/rows!
      table
      (if agreement
        [["Agreed quantity" (theme/amount (:quantity agreement))]
         ["Agreed total" (str (theme/amount (:coins agreement)) " coins")]
         ["Deadline" (inspection/clock-text (:deadline-ms agreement))]]
        (turn-rows entry)))))

(defn- newest-first [db] (vec (sort-by :time-ms > (reverse (town/ledger db)))))

(defn- visible-entries
  [entries show-failed?]
  (if show-failed? entries (filterv #(= :accepted (:outcome %)) entries)))

(defn panel
  "Build a read-only snapshot of the trade ledger for embedding in a window."
  [db]
  (let [entries (newest-first db)
        visible (volatile! (visible-entries entries false))
        table (theme/table columns)
        turn-table (theme/table negotiation-columns)
        detail-heading (theme/label "Negotiation")
        failed-box (JCheckBox. "Show failed haggles")
        filter-row (doto (JPanel. (FlowLayout. FlowLayout/LEFT 0 0))
                     (.setOpaque false)
                     (.add failed-box))
        turns-scroll (theme/scroll turn-table)
        turns-panel (doto (JPanel. (BorderLayout. 0 6))
                      (.setOpaque false)
                      (.add detail-heading BorderLayout/NORTH)
                      (.add turns-scroll BorderLayout/CENTER))
        body (doto (JPanel. (BorderLayout. 0 8))
               (.setOpaque false)
               (.add (theme/scroll table) BorderLayout/CENTER)
               (.add turns-panel BorderLayout/SOUTH))
        panel (doto (JPanel. (BorderLayout. 0 8))
                (.setBackground theme/paper)
                (.setBorder (BorderFactory/createCompoundBorder
                              (BorderFactory/createLineBorder theme/russet)
                              (BorderFactory/createEmptyBorder 12 14 12 14)))
                (.add filter-row BorderLayout/NORTH)
                (.add body BorderLayout/CENTER))
        refresh (fn []
                  (let [rows (mapv #(entry-row db %) @visible)]
                    (theme/rows! table rows)
                    (when (seq rows) (.setRowSelectionInterval table 0 0))))
        selection-listener (reify
                             ListSelectionListener
                               (valueChanged [_ event]
                                 (when-not (.getValueIsAdjusting event)
                                   (show-details!
                                     detail-heading
                                     turn-table
                                     (get @visible (.getSelectedRow table))))))]
    (.setPreferredSize turns-scroll (Dimension. 680 148))
    (doseq [[i width] (map-indexed vector [164 141 132 124 240 106 106])
            :let [col (.getColumn (.getColumnModel table) i)]]
      (.setPreferredWidth col width)
      (.setCellRenderer
        col
        (doto (proxy [DefaultTableCellRenderer] []
                (getTableCellRendererComponent [table value selected? focus? row
                                                column]
                  (let [cell (proxy-super getTableCellRendererComponent
                                          table
                                          value
                                          selected?
                                          focus?
                                          row
                                          column)]
                    (.setBorder cell (BorderFactory/createEmptyBorder 0 5 0 5))
                    (.setForeground cell
                                    (if (= :accepted
                                           (:outcome (get @visible row)))
                                      theme/ink
                                      theme/russet))
                    cell)))
          (.setHorizontalAlignment
            (if (#{2 3} i) SwingConstants/RIGHT SwingConstants/LEFT)))))
    (.setForeground failed-box theme/ink)
    (.setBackground failed-box theme/paper)
    (.setFont failed-box (theme/font 15))
    (.setForeground detail-heading theme/ink)
    (.setFont detail-heading (theme/font 17))
    (.addItemListener failed-box
                      (reify
                        ItemListener
                          (itemStateChanged [_ event]
                            (vreset! visible
                                     (visible-entries
                                       entries
                                       (= java.awt.event.ItemEvent/SELECTED
                                          (.getStateChange event))))
                            (refresh))))
    (.addListSelectionListener (.getSelectionModel table) selection-listener)
    (refresh)
    panel))
