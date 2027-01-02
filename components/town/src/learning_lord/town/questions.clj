(ns learning-lord.town.questions
  (:require [learning-lord.town.supply :as supply]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.commitments :as plans]
            [learning-lord.town.food :as food]
            [clojure.string :as str]
            [learning-lord.town.names :as names]
            [datascript.core :as d]
            [learning-lord.town.availability :as availability]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.household :as household]
            [learning-lord.town.speech :as speech]
            [learning-lord.town.trade-experience :as experience]))

(defn active [citizen] (:question/_active-for citizen))

(defn requirement
  [good purpose]
  (cond (and (= :food purpose) (pos? (food/kcal-per-unit good))) :food
        ;; Older purchases of alternative garments used the generic
        ;; purpose.
        (or (= purpose :clothing)
            (and (= purpose :purchase) (goods/garment? good)))
          :clothing))

(defn goal
  [q]
  (requirement (:question/good q) (:purpose (peek (:question/causes q)))))

(defn clothing-goal?
  [citizen time]
  (or (goods/clothing-due? (:citizen/clothing-until-ms citizen) time)
      (plans/expecting citizen :garment time)))

(defn relevant?
  [q time]
  (let [owner (:question/citizen q)
        town (d/entity-db owner)]
    (case (goal q)
      :food (pos? (supply/food-to-buy town owner time))
      :clothing (and (clothing-goal? owner time)
                     (supply/clothing-needed? owner
                                              time
                                              (supply/planned-stock town
                                                                    owner)))
      true)))

(defn- outstanding
  [citizen type good cause]
  ;; A recipe can still need potatoes after another food fills the reserve.
  (some (fn [q]
          (when (and (= type (:question/type q))
                     (= good (:question/good q))
                     (= (requirement good (:purpose cause)) (goal q)))
            q))
        (active citizen)))

(defn- price-question
  [q]
  (outstanding (:question/citizen q)
               :price
               (:question/good q)
               (peek (:question/causes q))))

(defn raise
  "Return transactions for a new problem or new evidence about an existing one."
  [citizen type good time cause]
  (let [q (outstanding citizen type good cause)
        causes (:question/causes q [])
        repeated? (if-let [interaction (:interaction cause)]
                    (some #(and (= interaction (:interaction %))
                                (= (:kind cause) (:kind %)))
                          causes)
                    (some #(= (:kind cause) (:kind %)) causes))]
    (if repeated?
      ;; Trying to shop again can establish that an answer gave no
      ;; reachable lead.
      (if (and (= :no-supplier (:kind cause))
               (= :answered (:question/status q)))
        [[:db/add (:db/id q) :question/status :open]]
        [])
      [(merge (if q
                {:db/id (:db/id q)}
                {:question/citizen (:db/id citizen),
                 :question/active-for (:db/id citizen),
                 :question/type type,
                 :question/good good,
                 :question/opened-ms time,
                 ;; The order records only what was missing, not the total
                 ;; needed.
                 :question/target-stock
                   (or (:target-stock cause)
                       (+ (get (household/stock (d/entity-db citizen) citizen)
                               good
                               0)
                          (or (:wanted cause) 1))),
                 :question/attempts []})
              {:question/status :open,
               :question/importance
                 (min 5 (+ (if (= :food (:purpose cause)) 2 1) (count causes))),
               :question/causes (conj causes cause)})])))

(defn close
  [q status time reason]
  [[:db/retract (:db/id q) :question/active-for]
   {:db/id (:db/id q),
    :question/status status,
    :question/closed-ms time,
    :question/closed-reason reason}])

(defn- failure-cause
  [{:memory/keys [citizen interaction good partner occurred-ms outcome wanted
                  purpose commission]}]
  (let [seller (names/citizen-name (d/entity-db citizen) partner)
        what (speech/goods good nil)
        shortage? (= :out-of-stock outcome)]
    (cond-> {:interaction (:db/id interaction),
             :seller partner,
             :purpose purpose,
             :kind (if shortage? :shortage :failed-purchase),
             :time-ms occurred-ms,
             :text (if shortage?
                     (str seller " had no " what " available.")
                     (str "I couldn't buy " what " from " seller "."))}
      wanted (assoc :wanted wanted)
      commission (assoc :commission commission))))

(defn- price-gap?
  [{:memory/keys [outcome expected-unit-price negotiated last-ask]}]
  (and (= :rejected outcome)
       (:coins last-ask)
       expected-unit-price
       (pos? expected-unit-price)
       (pos? negotiated)
       (> (:coins last-ask) (* 3/2 expected-unit-price negotiated))))

(defn purchase
  "Update only the buyer's questions from the settled personal account."
  [{:memory/keys [citizen good occurred-ms outcome commission purchased wanted],
    :as memory}]
  (if (= :accepted outcome)
    (let [town (d/entity-db citizen)
          acquired (delay (get (household/planning-stock town citizen) good 0))
          stocked? (delay (zero? (household/food-needed town citizen)))]
      (into []
            (mapcat
              (fn [q]
                (let [cause (peek (:question/causes q))
                      same? (= good (:question/good q))
                      reserve? (= :food (:purpose cause))]
                  (when (and (= commission (:commission cause))
                             (or same?
                                 (and reserve?
                                      (pos? (food/kcal-per-unit good))
                                      @stocked?)))
                    ;; Commission purchases only need to cover the
                    ;; outstanding site balance.
                    (if (cond commission (>= purchased wanted)
                              reserve? @stocked?
                              :else (>= @acquired (:question/target-stock q)))
                      (close q :resolved occurred-ms "I bought what I needed.")
                      [[:db/add (:db/id q) :question/status :open]])))))
            (active citizen)))
    (let [cause (failure-cause memory)
          previous (outstanding citizen :supplier good cause)
          shortage? (and (= :shortage (:kind cause))
                         (some #(and (= :shortage (:kind %))
                                     (<= (- occurred-ms (:time-ms %))
                                         (* 7 calendar/day-ms)))
                               (rseq (:question/causes previous []))))]
      (cond-> (raise citizen :supplier good occurred-ms cause)
        shortage? (into (raise citizen :availability good occurred-ms cause))
        (price-gap? memory)
          (into (raise
                  citizen
                  :price
                  good
                  occurred-ms
                  (assoc cause
                    :kind :price-gap
                    :text
                      "The asking price was much higher than I expected.")))))))

(defn- summary
  [{:question/keys [type good opened-ms attempts status], id :db/id}]
  {:id id,
   :text (speech/question-text type good),
   :subject (str (str/capitalize (speech/goods good nil))
                 " "
                 (case type
                   :supplier "suppliers"
                   :availability "availability"
                   :price "prices")),
   :since-ms opened-ms,
   :asked (count attempts),
   :status status})

(defn questions
  [town citizen-id]
  (->> (:question/_citizen (d/entity town [:citizen/id citizen-id]))
       (sort-by (juxt :question/opened-ms :db/id) #(compare %2 %1))
       (mapv summary)))

(defn- attempt-detail
  [town {:keys [conversation answer-index], :as attempt}]
  (let [answer (when answer-index
                 (get (:conversation/turns (d/entity town conversation))
                      answer-index))]
    (cond-> (dissoc attempt :answer-index)
      answer (assoc :answer (speech/spoken town answer (:time-ms answer)))
      (:interaction answer) (assoc :source (speech/learned town answer)))))

(defn question
  [town id]
  (let [q (d/entity town id)]
    (when (:question/type q)
      (assoc (summary q)
        :reason (str/join " " (distinct (map :text (:question/causes q))))
        :importance (:question/importance q)
        :closed-reason (:question/closed-reason q)
        :attempts (mapv #(attempt-detail town %) (:question/attempts q))))))

(defn- asked-recently?
  [q recipient time]
  (some #(= recipient (:recipient %))
        (take-while #(< (- time (:asked-ms %)) calendar/day-ms)
                    (rseq (:question/attempts q)))))

(defn- ask
  [q recipient time]
  (let [exclude (some #(when (<= time (:exclude-until-ms % -1)) (:seller %))
                      (rseq (:question/causes q)))]
    (cond-> {:kind :question,
             :speaker (:citizen/id (:question/citizen q)),
             :recipient recipient,
             :question-id (:db/id q),
             :question-type (:question/type q),
             :good (:question/good q),
             :occurred-ms (:question/opened-ms q),
             :relevant? true}
      exclude (assoc :excluding exclude))))

(defn topic
  [citizens time]
  (let [news (speech/topic citizens time)
        candidates
          (for [owner citizens
                q (active owner)
                :when (and (= :open (:question/status q)) (relevant? q time))
                other citizens
                :let [id (:citizen/id other)]
                :when (and (not= (:db/id owner) (:db/id other))
                           (not-any? #(and (= (:question/good q)
                                              (:question/good %))
                                           (asked-recently? % id time))
                                     (active owner)))
                :let [age (- time (:question/opened-ms q))
                      last-asked (:asked-ms (peek (:question/attempts q)))
                      score (+ (:question/importance q)
                               (if (and last-asked
                                        (< (- time last-asked) calendar/day-ms))
                                 -2
                                 0)
                               (min 2 (quot age calendar/day-ms))
                               (if (speech/relevant? other (:question/good q))
                                 2
                                 0))]]
            [score age (:db/id q) id q])
        [score _ _ who q] (last (sort-by #(subvec % 0 4) candidates))]
    (if (and q
             (or (nil? news)
                 (>= score
                     (+ (if (:relevant? news) 2 0)
                        (if (< (- time (:occurred-ms news)) calendar/day-ms)
                          1
                          0)))))
      (ask q who time)
      news)))

(defn- seller
  [{:keys [speaker originator role partner]}]
  (if (= :seller role) (or originator speaker) partner))

(defn- evidence
  [citizen {:keys [question-type good about excluding speaker]} time]
  (let [accounts
          (for [memory (concat (experience/recent citizen time)
                               (availability/current-restocks citizen time))
                :when (= good (:memory/good memory))
                :let [event (speech/account memory time)]
                :when (and event
                           (not= speaker (seller event))
                           (or (nil? (:partner event))
                               (not= speaker
                                     (if (= :buyer (:role event))
                                       (or (:originator event) (:speaker event))
                                       (:partner event))))
                           (not= excluding (seller event))
                           (if (= :price question-type)
                             (and (:coins event)
                                  (or (nil? about)
                                      (= about (:interaction event))))
                             (#{:deal :quote :out-of-stock :restock}
                              (:kind event))))]
            event)
        recent (sort-by (juxt :occurred-ms (comp nil? :informant) :interaction)
                        accounts)]
    (if (= :price question-type)
      (last recent)
      (let [latest (vals (into {} (map (juxt seller identity)) recent))
            positive (if (= :availability question-type)
                       #{:deal :restock}
                       #{:deal :quote :restock})
            direct? #(boolean (and (not (:sold-out? %)) (positive (:kind %))))]
        (last (sort-by (juxt direct? :occurred-ms :interaction) latest))))))

(defn answer
  [town {:keys [recipient question-id question-type about], :as turn} time]
  (let [citizen (d/entity town [:citizen/id recipient])
        event (evidence citizen turn time)]
    (cond-> (assoc (or event {:speaker recipient, :kind :unknown})
              :answer-to question-id)
      (and (= :deal (:kind event)) (not= :price question-type)) (dissoc :coins
                                                                  :quantity)
      about (assoc :about about))))

(defn- useful?
  [q turn time]
  (let [owner (:question/citizen q)]
    (boolean
      (and (some #{(:citizen/id owner)} (:learners turn))
           (case (:question/type q)
             :price (:coins turn)
             (:supplier :availability)
               (and (or (and (= :stock-answer (:kind turn))
                             (pos? (:available turn)))
                        (= :deal (:kind turn))
                        (= :restock (:kind turn))
                        (and (= :supplier (:question/type q))
                             (= :quote (:kind turn))))
                    (#{:deal :quote :restock}
                     (get (experience/supplier-reports owner time (:good turn))
                          (seller turn)))))))))

(defn- follow-up
  [q turn time]
  (let [cause (peek (:question/causes q))]
    (raise (:question/citizen q)
           :price
           (:good turn)
           time
           (assoc (select-keys cause [:purpose :wanted :commission])
             :target-stock (:question/target-stock q)
             :kind :follow-up
             :time-ms time
             :interaction (:interaction turn)
             :text "I heard about a sale but don't know the price."))))

(defn record-turn
  "Record only completed turns. An interruption can leave an attempt unanswered."
  [town turn conversation index]
  (let [{:keys [question-id answer-to time-ms recipient]} turn]
    (cond question-id (let [q (d/entity town question-id)]
                        [[:db/add question-id :question/attempts
                          (conj (:question/attempts q)
                                {:asked-ms time-ms,
                                 :recipient recipient,
                                 :conversation conversation})]])
          answer-to (let [q (d/entity town answer-to)
                          useful (useful? q turn time-ms)
                          attempts (:question/attempts q)
                          attempt (assoc (peek attempts)
                                    :answer-ms time-ms
                                    :answer-index index
                                    :useful? useful)]
                      (cond-> [[:db/add answer-to :question/attempts
                                (conj (pop attempts) attempt)]]
                        useful (conj [:db/add answer-to :question/status
                                      :answered])
                        (and useful
                             (= :deal (:kind turn))
                             (not (:coins turn))
                             (nil? (price-question q)))
                          (into (follow-up q turn time-ms))))
          :else [])))

(defn reply
  [town turn time]
  (cond (and (:question-id turn) (:wanted turn)) {:kind :stock-answer,
                                                  :role :seller,
                                                  :speaker (:recipient turn),
                                                  :recipient (:speaker turn),
                                                  :answer-to (:question-id
                                                               turn),
                                                  :good (:good turn),
                                                  :wanted (:wanted turn)}
        (:question-id turn) (answer town turn time)
        (and (:answer-to turn) (= :deal (:kind turn)) (not (:coins turn)))
          (let [q (d/entity town (:answer-to turn))
                price (price-question q)]
            (when (and (:useful? (peek (:question/attempts q)))
                       (= :open (:question/status price))
                       (not (asked-recently? price (:speaker turn) time)))
              (assoc (ask price (:speaker turn) time)
                :about (:interaction turn))))))
