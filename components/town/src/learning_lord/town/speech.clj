(ns learning-lord.town.speech
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.production :as production])
  (:import (java.util Locale)))

(def ^:private week-ms (* 7 calendar/day-ms))

(defn- relevant?
  [citizen good]
  (some (fn [[product {:keys [profession inputs]}]]
          (and (= profession (:citizen/profession citizen))
               (or (= good product) (contains? inputs good))))
        production/recipes))

(defn- fact
  [{:memory/keys [originator partner interaction occurred-ms good outcome role
                  purchased coins last-ask negotiated]}]
  ;; Only retain terms the speaker shares. In particular, a failed sale
  ;; doesn't tell the listener what anyone could afford.
  (merge {:speaker originator,
          :partner partner,
          :interaction (:db/id interaction),
          :occurred-ms occurred-ms,
          :good good,
          :role role}
         (cond (= outcome :accepted)
                 {:kind :deal, :quantity purchased, :coins coins}
               (= outcome :out-of-stock) {:kind :out-of-stock}
               (:coins last-ask) {:kind :quote,
                                  :quantity negotiated,
                                  :coins (:coins last-ask),
                                  :quoted-ms (:time-ms last-ask)}
               :else {:kind :failed})))

(defn- recent
  [citizen time]
  (let [db (d/entity-db citizen)
        id (:db/id citizen)]
    (mapv #(d/entity db (:e %))
      (d/index-range db :memory/trade-at [id (- time week-ms)] [id time]))))

(defn topic
  ([citizens time] (topic citizens time nil))
  ([citizens time previous]
   (let [experiences (mapv #(recent % time) citizens)
         known (mapv #(into #{} (map (comp :db/id :memory/interaction)) %)
                 experiences)
         candidates
           (for [memory (mapcat identity experiences)
                 :when (= :trade (:memory/type memory))
                 :let [interaction (:db/id (:memory/interaction memory))
                       listeners (keep-indexed
                                   #(when-not ((known %1) interaction) %2)
                                   citizens)]
                 :when (and interaction (seq listeners))]
             [(boolean (some #(relevant? % (:memory/good memory)) listeners))
              (not= (:speaker previous) (:memory/originator memory))
              (= (:good previous) (:memory/good memory))
              (:memory/occurred-ms memory) (:db/id memory) memory])]
     (when-let [winner (last (sort candidates))]
       (assoc (fact (peek winner)) :relevant? (first winner))))))

(defn acknowledgement [citizen] {:speaker citizen, :kind :acknowledgement})

(defn utterance
  ([fact time-ms] (utterance fact time-ms nil))
  ([fact time-ms previous]
   (let [choice (mod (hash [(:interaction fact) (:speaker fact) time-ms]) 3)]
     (assoc fact
       :variant
         (if (= choice (:variant previous)) (mod (inc choice) 3) choice)))))

(defn- person [id] (str/capitalize (str/replace (name id) "-" " ")))

(defn- goods
  [good quantity]
  (case good
    :garment (if (= 1 quantity) "garment" "garments")
    :clothing-block (if (= 1 quantity) "clothing block" "clothing blocks")
    :logs (if (= 1 quantity) "log" "logs")
    :planks (if (= 1 quantity) "plank" "planks")
    (name good)))

(defn subject
  [{:keys [good kind]}]
  (str (str/capitalize (goods good nil))
       (case kind
         :deal " sales"
         :out-of-stock " supplies"
         :quote " prices"
         " trade")))

(defn- number-text
  [n]
  (String/format Locale/ENGLISH "%,d" (to-array [(long n)])))

(defn- terms
  [{:keys [quantity coins good]}]
  [(str (number-text quantity) " " (goods good quantity))
   (str (number-text coins) (if (= coins 1) " coin" " coins"))])

(defn- date-text
  [occurred-ms now-ms]
  (let [day (calendar/calendar-day occurred-ms)]
    (case (- (calendar/calendar-day now-ms) day)
      0 "today"
      1 "yesterday"
      (str "on day " day))))

(defn spoken
  [{:keys [kind variant partner role good occurred-ms], :as turn} time-ms]
  (if (= :acknowledgement kind)
    (nth ["I see." "That's good to know." "Thanks for telling me."] variant)
    (let [buyer? (= role :buyer)
          other (person partner)
          what (goods good nil)
          [amount price] (when (:coins turn) (terms turn))
          when-text (date-text (or (:quoted-ms turn) occurred-ms) time-ms)]
      (case kind
        :deal (case variant
                0 (str "I "
                       (if buyer? "bought " "sold ")
                       amount
                       (if buyer? " from " " to ")
                       other
                       " for "
                       price
                       " "
                       when-text
                       ".")
                1 (str other
                       (if buyer? " sold me " " bought ")
                       amount
                       (when-not buyer? " from me")
                       " "
                       when-text
                       " for "
                       price
                       ".")
                2 (str (if buyer? (str "I paid " other) (str other " paid me"))
                       " "
                       price
                       " for "
                       amount
                       " "
                       when-text
                       "."))
        :quote (let [seller (if buyer? other "I")]
                 (case variant
                   0 (str "I spoke with "
                          other
                          " "
                          when-text
                          ". "
                          seller
                          " asked "
                          price
                          " for "
                          amount
                          ", but we didn't trade.")
                   1 (str seller
                          " wanted "
                          price
                          " for "
                          amount
                          (when-not buyer? (str " from " other))
                          " "
                          when-text
                          ". We couldn't make a deal.")
                   2 (str (if buyer?
                            (str other " quoted me ")
                            (str "I quoted " other " "))
                          price
                          " for "
                          amount
                          " "
                          when-text
                          ", but the deal fell through.")))
        :out-of-stock
          (if buyer?
            (case variant
              0 (str other " had no " what " to sell me " when-text ".")
              1 (str "I tried "
                     other
                     " "
                     when-text
                     ", but I couldn't get any "
                     what
                     ".")
              2 (str "I asked "
                     other
                     " for "
                     what
                     " "
                     when-text
                     ". None to spare."))
            (case variant
              0 (str other
                     " wanted "
                     what
                     " "
                     when-text
                     ", but I had none to spare.")
              1 (str "I had no " what " to sell " other " " when-text ".")
              2 (str other
                     " came looking for "
                     what
                     " "
                     when-text
                     ". I had none left to sell.")))
        :failed (case variant
                  0 (str "I couldn't "
                         (if buyer? "buy " "sell ")
                         what
                         (if buyer? " from " " to ")
                         other
                         " "
                         when-text
                         ".")
                  1 (str other
                         " and I couldn't make a deal for "
                         what
                         " "
                         when-text
                         ".")
                  2 (str "I tried trading "
                         what
                         " with "
                         other
                         " "
                         when-text
                         ", but it fell through."))))))

(defn learned
  [{:keys [kind speaker partner role good occurred-ms], :as turn}]
  (let [[buyer seller]
          (map person (if (= role :buyer) [speaker partner] [partner speaker]))
        [amount price] (when (:coins turn) (terms turn))]
    (str
      (case kind
        :deal (str buyer " bought " amount " from " seller " for " price)
        :quote (str seller
                    " quoted "
                    buyer
                    " "
                    price
                    " for "
                    amount
                    " on Day "
                    (calendar/calendar-day (or (:quoted-ms turn) occurred-ms))
                    ". The trade fell through")
        :out-of-stock (str seller " had no " (goods good nil) " to sell " buyer)
        :failed (str buyer " couldn't buy " (goods good nil) " from " seller))
      " on Day "
      (calendar/calendar-day occurred-ms)
      ".")))

(defn reports
  [citizens {:keys [speaker interaction occurred-ms good], :as turn}
   conversation-id time-ms]
  (if-not interaction
    []
    (vec (for [citizen citizens
               :when (and (not= speaker (:citizen/id citizen))
                          (not-any? #(= interaction
                                        (:db/id (:memory/interaction %)))
                                    (recent citizen occurred-ms)))]
           {:memory/type :report,
            :memory/citizen (:db/id citizen),
            :memory/trade-at [(:db/id citizen) occurred-ms],
            :memory/interaction interaction,
            :memory/originator speaker,
            :memory/informant speaker,
            :memory/occurred-ms occurred-ms,
            :memory/learned-ms time-ms,
            :memory/conversation conversation-id,
            :memory/good good,
            :memory/fact (dissoc turn :relevant? :variant)}))))
