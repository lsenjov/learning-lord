(ns learning-lord.desktop.theme
  (:import (java.awt Color Font)
           (java.awt.event ActionListener)
           (javax.swing BorderFactory
                        JButton
                        JLabel
                        JScrollPane
                        JTable
                        ListSelectionModel)
           (javax.swing.table DefaultTableModel)))

;; Swing selects the first equal item, even when two residents share a name.
(defrecord NamedChoice [id label]
  Object
    (toString [_] label))

(defn named-choices
  [ids display]
  (to-array (map #(->NamedChoice % (display %)) ids)))

(def ink (Color. 0x422B19))
(def paper (Color. 0xFBF0D2))
(def russet (Color. 0x883F28))
(def gold (Color. 0xD6AE6C))
(def rule (Color. 0xCBAE81))
(def available-color (Color. 101 123 72))
(def unfulfilled-color (Color. 151 57 32))
(defn amount
  [value]
  (let [symbols (java.text.DecimalFormatSymbols/getInstance
                  java.util.Locale/ROOT)]
    (.format (java.text.DecimalFormat. "0.######" symbols) (double value))))

(defn font [size] (Font. Font/SERIF Font/PLAIN size))

(defn label
  [text]
  (doto (JLabel. (str text)) (.setFont (font 16)) (.setForeground ink)))

(defn control
  [button run]
  (doto button
    (.setContentAreaFilled false)
    (.setOpaque true)
    (.setBackground (if (.isSelected button) gold paper))
    (.addChangeListener (reify
                          javax.swing.event.ChangeListener
                            (stateChanged [_ _]
                              (.setBackground button
                                              (if (or (.isSelected button)
                                                      (.isPressed (.getModel
                                                                    button)))
                                                gold
                                                paper)))))
    (.setForeground ink)
    (.setFont (font 16))
    (.setBorder (BorderFactory/createCompoundBorder
                  (BorderFactory/createLineBorder rule)
                  (BorderFactory/createEmptyBorder 6 10 6 10)))
    (.addActionListener (reify
                          ActionListener
                            (actionPerformed [_ _] (run))))))

(defn button [text run] (control (JButton. text) run))

(defn scroll
  [component]
  (let [pane (JScrollPane. component)]
    (.setBackground (.getViewport pane) paper)
    (.setBorder pane (BorderFactory/createLineBorder rule))
    (.setUnitIncrement (.getVerticalScrollBar pane) 20)
    pane))

(defn table
  [columns]
  (let [model (proxy [DefaultTableModel] [(to-array columns) 0]
                (isCellEditable [_ _] false))
        table (JTable. model)]
    (doto (.getTableHeader table)
      (.setBackground ink)
      (.setForeground paper)
      (.setFont (.deriveFont (font 16) (int Font/BOLD)))
      (.setReorderingAllowed false))
    (doto table
      (.setBackground paper)
      (.setForeground ink)
      (.setSelectionBackground gold)
      (.setSelectionForeground ink)
      (.setSelectionMode ListSelectionModel/SINGLE_SELECTION)
      (.setGridColor rule)
      (.setFont (font 16))
      (.setRowHeight 31)
      (.setFillsViewportHeight true))))

(defn rows!
  [^JTable table rows]
  (let [^DefaultTableModel model (.getModel table)]
    (.setRowCount model 0)
    (doseq [row rows] (.addRow model ^objects (to-array row)))))
