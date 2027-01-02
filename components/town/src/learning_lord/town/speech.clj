(ns learning-lord.town.speech
  (:require [clojure.string :as str]
            [learning-lord.town.names :as names]
            [datascript.core :as d]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.knowledge :as knowledge]
            [learning-lord.town.production :as production]
            [learning-lord.town.trade-experience :as experience])
  (:import (java.util Locale)))

(defn relevant?
  [citizen good]
  (or (knowledge/known? citizen good)
      (some (fn [[product {:keys [inputs]}]]
              (and (knowledge/known? citizen product)
                   (or (= good product) (contains? inputs good))))
            production/recipes)))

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
         (cond (= outcome :accepted) {:kind :deal,
                                      :quantity purchased,
                                      :coins coins,
                                      :sold-out? (:sold-out? (:trade/entry
                                                               interaction))}
               (= outcome :out-of-stock) {:kind :out-of-stock}
               (:coins last-ask) {:kind :quote,
                                  :closed-ms occurred-ms,
                                  :occurred-ms (or (:time-ms last-ask)
                                                   occurred-ms),
                                  :quantity negotiated,
                                  :coins (:coins last-ask),
                                  :quoted-ms (:time-ms last-ask)}
               :else {:kind :failed})))

(defn- terms-at
  [memory time]
  (when-let [terms (:memory/terms memory)]
    (when (<= (:learned-ms terms) time) terms)))

(defn account
  [memory time]
  (case (:memory/type memory)
    :trade (fact memory)
    :restock {:kind :restock,
              :role :seller,
              :speaker (:citizen/id (:memory/citizen memory)),
              :originator (:memory/originator memory),
              :interaction (:db/id (:memory/interaction memory)),
              :good (:memory/good memory),
              :occurred-ms time}
    :report (let [terms (terms-at memory time)]
              (when-let [original (or (:fact terms) (:memory/fact memory))]
                (assoc original
                  :speaker (:citizen/id (:memory/citizen memory))
                  :originator (:speaker original)
                  :informant (or (:informant terms)
                                 (:memory/informant memory)))))
    nil))

(defn- partial-deal?
  [memory time]
  (let [fact (:memory/fact memory)]
    (and (= :deal (:kind fact))
         (nil? (:coins fact))
         (nil? (terms-at memory time)))))

(defn- new-information?
  [memory event time]
  (or (nil? memory)
      (and (:coins event) (= :deal (:kind event)) (partial-deal? memory time))))

(defn- existing
  [citizen interaction]
  (when interaction
    (let [db (d/entity-db citizen)]
      (some (fn [{:keys [e]}]
              (let [m (d/entity db e)]
                (when (and (= (:db/id citizen) (:db/id (:memory/citizen m)))
                           (not= :restock (:memory/type m)))
                  m)))
            (d/datoms db :avet :memory/interaction interaction)))))

(defn- listener?
  [{:keys [speaker originator partner kind interaction]} citizen]
  (let [id (:citizen/id citizen)]
    (and (not= speaker id)
         (not= originator id)
         (not= partner id)
         (not (and (= :restock kind) (existing citizen interaction))))))

(defn topic
  ([citizens time] (topic citizens time nil))
  ([citizens time previous]
   (let [experiences (mapv #(vec (concat (experience/recent % time)
                                         (availability/current-restocks %
                                                                        time)))
                       citizens)
         known (mapv #(into {}
                            (map (juxt (comp :db/id :memory/interaction)
                                       identity))
                            %)
                 experiences)
         candidates
           (for [memory (mapcat identity experiences)
                 :let [{:keys [interaction speaker good occurred-ms], :as event}
                         (account memory time)
                       listeners (keep-indexed #(when (and (new-information?
                                                             (get (known %1)
                                                                  interaction)
                                                             event
                                                             time)
                                                           (listener? event %2))
                                                  %2)
                                               citizens)]
                 :when (and interaction (seq listeners))]
             [(boolean (some #(relevant? % good) listeners))
              (not= (:speaker previous) speaker) (= (:good previous) good)
              occurred-ms (= :trade (:memory/type memory)) (:db/id memory)
              event])]
     (when-let [winner (last (sort candidates))]
       (assoc (peek winner) :relevant? (first winner))))))

(defn acknowledgement [citizen] {:speaker citizen, :kind :acknowledgement})

(defn utterance
  ([fact time-ms] (utterance fact time-ms nil))
  ([fact time-ms previous]
   (let [choice (mod (hash [(:interaction fact) (:speaker fact) time-ms]) 3)]
     (assoc fact
       :variant
         (if (= choice (:variant previous)) (mod (inc choice) 3) choice)))))

(defn goods
  [good quantity]
  (case good
    :garment (if (= 1 quantity) "garment" "garments")
    :clothing-block (if (= 1 quantity) "clothing block" "clothing blocks")
    :water-jug (if (= 1 quantity) "water jug" "water jugs")
    :bowl (if (= 1 quantity) "bowl" "bowls")
    :firewood (if (= 1 quantity) "bundle of firewood" "bundles of firewood")
    :logs (if (= 1 quantity) "log" "logs")
    :planks (if (= 1 quantity) "plank" "planks")
    (name good)))

(defn question-text
  [type good]
  (let [what (goods good nil)]
    (case type
      :supplier (str "Who sells " what "?")
      :availability (str "Has anyone managed to buy " what " recently?")
      :price (str "How much have people been paying for " what "?"))))

(defn subject
  [{:keys [good kind]}]
  (str (str/capitalize (goods good nil))
       (case kind
         :question " enquiries"
         :deal " sales"
         :out-of-stock " supplies"
         :quote " prices"
         :restock " supplies"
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

(defn- production-plan-text
  [town {:keys [speaker good quantity inputs]} citizen]
  (let [self? (= speaker (:citizen/id citizen))
        speaker-name (names/citizen-name town speaker)
        output (str (number-text quantity) " " (goods good quantity))
        materials
          (->> inputs
               (map (fn [[material priorities]] [material
                                                 (reduce + (vals priorities))]))
               (sort-by first)
               (map (fn [[material amount]]
                      (str (number-text amount) " " (goods material amount))))
               seq)]
    (str (if self? "I plan to make " (str speaker-name " plans to make "))
         output
         (when materials (str ", using " (str/join ", " materials)))
         " today.")))

(defn- traders
  [town {:keys [speaker originator informant role partner kind]} spoken?]
  (let [buyer? (= role :buyer)
        subject? (= buyer? (boolean (#{:deal :failed} kind)))
        source (if (and spoken? originator (= originator informant))
                 (if subject? "they" "them")
                 (names/citizen-name town (or originator speaker)))
        other (when partner (names/citizen-name town partner))]
    (if buyer? [source other] [other source])))

(defn- retold
  [town
   {:keys [kind variant informant good occurred-ms quoted-ms sold-out?],
    :as turn} time-ms]
  (let [[buyer seller] (traders town turn true)
        source (names/citizen-name town informant)
        [amount price] (when (:coins turn) (terms turn))
        when-text (date-text (or quoted-ms occurred-ms) time-ms)
        lead (case variant
               0 (str source " told me that ")
               1 (str "I heard from " source " that ")
               2 (str source " said "))]
    (str
      lead
      (case kind
        :deal (str buyer
                   " bought "
                   (or amount (str "some " (goods good nil)))
                   " from "
                   seller
                   (when price (str " for " price))
                   (when sold-out? ", but they sold out afterward"))
        :quote (str seller " quoted " buyer " " price " for " amount)
        :out-of-stock (str seller " had no " (goods good nil) " to sell " buyer)
        :restock (str seller " had " (goods good nil) " available")
        :failed (str buyer " couldn't buy " (goods good nil) " from " seller))
      " "
      when-text
      (when (= kind :quote) ", but the trade fell through")
      ".")))

(defn- restock-time
  [time]
  (let [minutes (quot (mod (calendar/civil-time-ms time) calendar/day-ms)
                      60000)]
    (format "%02d:%02d on Day %d"
            (quot minutes 60)
            (mod minutes 60)
            (calendar/calendar-day time))))

(defn- amount-text [good n] (str (number-text n) " " (goods good n)))

(defn spoken
  [town
   {:keys [kind speaker variant partner role good occurred-ms sold-out?],
    :as turn} time-ms]
  (cond
    (= :production-plan kind)
      (production-plan-text town turn {:citizen/id speaker})
    (= :stock-answer kind)
      (cond (= (:available turn) (:wanted turn)) "I do."
            (pos? (:available turn))
              (str "I can offer " (number-text (:available turn)) ".")
            :else (str "I've none to spare."
                       (when-let [at (:restock-ms turn)]
                         (str " I should have some around "
                              (restock-time at)
                              "."))))
    (= :question kind)
      (cond (:wanted turn) (str "Do you have "
                                (amount-text good (:wanted turn))
                                " for sale?")
            (:about turn) "How much did that cost?"
            (:excluding turn) (str "Who sells "
                                   (goods good nil)
                                   " besides "
                                   (names/citizen-name town (:excluding turn))
                                   "?")
            :else (question-text (:question-type turn) good))
    (= :unknown kind) (nth ["Sorry, I don't know."
                            "I'm afraid I couldn't tell you."
                            "I haven't heard."]
                           variant)
    (= :acknowledgement kind)
      (nth ["I see." "That's good to know." "Thanks for telling me."] variant)
    (and (:originator turn) (not= (:speaker turn) (:originator turn)))
      (retold town turn time-ms)
    (= :restock kind) (str "I have " (goods good nil) " available.")
    (and (= :deal kind) (not (:coins turn)))
      (str (if (= role :buyer) "I bought some " "I sold some ")
           (goods good nil)
           (if (= role :buyer) " from " " to ")
           (names/citizen-name town partner)
           " "
           (date-text occurred-ms time-ms)
           (when sold-out? " and that was the last of it")
           ".")
    (:about turn) (let [[amount price] (terms turn)]
                    (str price " for " amount "."))
    :else
      (let [buyer? (= role :buyer)
            other (names/citizen-name town partner)
            what (goods good nil)
            [amount price] (when (:coins turn) (terms turn))
            when-text (date-text (or (:quoted-ms turn) occurred-ms) time-ms)]
        (case kind
          :deal (str
                  (case variant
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
                    2 (str
                        (if buyer? (str "I paid " other) (str other " paid me"))
                        " "
                        price
                        " for "
                        amount
                        " "
                        when-text
                        "."))
                  (when sold-out?
                    (if buyer?
                      " The seller sold out afterward."
                      " I sold out afterward.")))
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
  [town {:keys [kind speaker originator informant good occurred-ms], :as turn}]
  (case kind
    :production-plan (production-plan-text town turn {})
    :question (str (names/citizen-name town speaker)
                   " wanted "
                   (amount-text good (:wanted turn))
                   ".")
    :stock-answer
      (str (names/citizen-name town speaker)
           " had " (cond (zero? (:available turn)) (str "no " (goods good nil))
                         (= (:available turn) (:wanted turn))
                           (str "at least "
                                (amount-text good (:available turn)))
                         :else (amount-text good (:available turn)))
           " for sale."
             (when-let [at (:restock-ms turn)]
               (str " They expected more around " (restock-time at) ".")))
    (let [[buyer seller] (traders town turn false)
          [amount price] (when (:coins turn) (terms turn))
          account (case kind
                    :restock (str (names/citizen-name town originator)
                                  " had "
                                  (goods good nil)
                                  " available")
                    :deal (str buyer
                               " bought "
                               (or amount (str "some " (goods good nil)))
                               " from "
                               seller
                               (when price (str " for " price))
                               (when (:sold-out? turn)
                                 " and that was the last of it"))
                    :quote (str seller
                                " quoted "
                                buyer
                                " "
                                price
                                " for "
                                amount
                                " on Day "
                                (calendar/calendar-day (or (:quoted-ms turn)
                                                           occurred-ms))
                                ". The trade fell through")
                    :out-of-stock
                      (str seller " had no " (goods good nil) " to sell " buyer)
                    :failed (str buyer
                                 " couldn't buy " (goods good nil)
                                 " from " seller))]
      (str account
           " on Day " (calendar/calendar-day (or (:closed-ms turn) occurred-ms))
           "." (when informant
                 (str " "
                      (names/citizen-name town speaker)
                      " heard it from "
                      (names/citizen-name town informant)
                      "."))))))

(defn reports
  [citizens {:keys [speaker originator interaction occurred-ms good], :as turn}
   conversation-id time-ms]
  (if (or (not interaction) (> (- time-ms occurred-ms) availability/week-ms))
    []
    (let [source (or originator speaker)
          original (assoc (select-keys turn
                                       [:partner :interaction :occurred-ms :good
                                        :role :kind :quantity :coins :quoted-ms
                                        :closed-ms :sold-out?])
                     :speaker source)]
      (vec
        (for [citizen citizens
              :when (listener? turn citizen)
              :let [known (existing citizen interaction)]
              :when (new-information? known turn time-ms)]
          (if known
            ;; The price may have arrived through a different participant.
            ;; Leave the first account and its provenance intact.
            {:db/id (:db/id known),
             :memory/citizen (:db/id citizen),
             :memory/terms {:fact original,
                            :informant speaker,
                            :learned-ms time-ms,
                            :conversation conversation-id}}
            {:memory/type :report,
             :memory/citizen (:db/id citizen),
             :memory/trade-at [(:db/id citizen) occurred-ms],
             :memory/interaction interaction,
             :memory/originator source,
             :memory/informant speaker,
             :memory/occurred-ms occurred-ms,
             :memory/learned-ms time-ms,
             :memory/conversation conversation-id,
             :memory/good good,
             :memory/fact original}))))))
