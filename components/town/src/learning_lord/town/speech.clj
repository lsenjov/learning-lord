(ns learning-lord.town.speech
  (:require [clojure.string :as str]
            [datascript.core :as d]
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
         (cond (= outcome :accepted)
                 {:kind :deal, :quantity purchased, :coins coins}
               (= outcome :out-of-stock) {:kind :out-of-stock}
               (:coins last-ask) {:kind :quote,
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

(defn- listener?
  [{:keys [speaker originator partner]} citizen]
  (let [id (:citizen/id citizen)]
    (and (not= speaker id) (not= originator id) (not= partner id))))

(defn topic
  ([citizens time] (topic citizens time nil))
  ([citizens time previous]
   (let [experiences (mapv #(vec (experience/recent % time)) citizens)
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

(defn- person [id] (str/capitalize (str/replace (name id) "-" " ")))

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

(defn- traders
  [{:keys [speaker originator informant role partner kind]} spoken?]
  (let [buyer? (= role :buyer)
        subject? (= buyer? (boolean (#{:deal :failed} kind)))
        source (if (and spoken? originator (= originator informant))
                 (if subject? "they" "them")
                 (person (or originator speaker)))
        other (person partner)]
    (if buyer? [source other] [other source])))

(defn- retold
  [{:keys [kind variant informant good occurred-ms quoted-ms], :as turn}
   time-ms]
  (let [[buyer seller] (traders turn true)
        source (person informant)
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
                   (when price (str " for " price)))
        :quote (str seller " quoted " buyer " " price " for " amount)
        :out-of-stock (str seller " had no " (goods good nil) " to sell " buyer)
        :failed (str buyer " couldn't buy " (goods good nil) " from " seller))
      " "
      when-text
      (when (= kind :quote) ", but the trade fell through")
      ".")))

(defn spoken
  [{:keys [kind variant partner role good occurred-ms], :as turn} time-ms]
  (cond
    (= :question kind) (cond (:about turn) "How much did that cost?"
                             (:excluding turn) (str "Who sells "
                                                    (goods good nil)
                                                    " besides "
                                                    (person (:excluding turn))
                                                    "?")
                             :else (question-text (:question-type turn) good))
    (= :unknown kind) (nth ["Sorry, I don't know."
                            "I'm afraid I couldn't tell you."
                            "I haven't heard."]
                           variant)
    (= :acknowledgement kind)
      (nth ["I see." "That's good to know." "Thanks for telling me."] variant)
    (:originator turn) (retold turn time-ms)
    (and (= :deal kind) (not (:coins turn)))
      (str (if (= role :buyer) "I bought some " "I sold some ")
           (goods good nil)
           (if (= role :buyer) " from " " to ")
           (person partner)
           " "
           (date-text occurred-ms time-ms)
           ".")
    (:about turn) (let [[amount price] (terms turn)]
                    (str price " for " amount "."))
    :else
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
                  2 (str
                      (if buyer? (str "I paid " other) (str other " paid me"))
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
  [{:keys [kind speaker originator informant good occurred-ms], :as turn}]
  (let [[buyer seller] (traders turn false)
        [amount price] (when (:coins turn) (terms turn))
        account (case kind
                  :deal (str buyer
                             " bought "
                             (or amount (str "some " (goods good nil)))
                             " from "
                             seller
                             (when price (str " for " price)))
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
         " on Day " (calendar/calendar-day occurred-ms)
         "." (when originator
               (str " "
                    (person speaker)
                    " heard it from "
                    (person informant)
                    ".")))))

(defn- existing
  [citizen interaction time]
  (let [db (d/entity-db citizen)]
    (some (fn [{:keys [e]}]
            (let [memory (d/entity db e)]
              (when (= interaction (:db/id (:memory/interaction memory)))
                memory)))
          (d/datoms db :avet :memory/trade-at [(:db/id citizen) time]))))

(defn reports
  [citizens {:keys [speaker originator interaction occurred-ms good], :as turn}
   conversation-id time-ms]
  (if-not interaction
    []
    (let [source (or originator speaker)
          original (assoc (select-keys turn
                                       [:partner :interaction :occurred-ms :good
                                        :role :kind :quantity :coins
                                        :quoted-ms])
                     :speaker source)]
      (vec
        (for [citizen citizens
              :when (listener? turn citizen)
              :let [known (existing citizen interaction occurred-ms)]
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
