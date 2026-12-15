(ns learning-lord.town.calendar)

(def day-ms 86400000)

(defn civil-time-ms [elapsed-ms] (+ (* 6 3600000) elapsed-ms))

(defn calendar-day [elapsed-ms] (inc (quot (civil-time-ms elapsed-ms) day-ms)))
