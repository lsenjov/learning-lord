(ns learning-lord.town.leisure
  (:require [datascript.core :as d]
            [learning-lord.town.calendar :as calendar]
            [learning-lord.town.gathering :as gathering]
            [learning-lord.town.household :as household]
            [learning-lord.town.navigation :as navigation]
            [learning-lord.town.needs :as needs]
            [learning-lord.town.personality :as personality]))

(def wait-ms 300000)

(defn- evidence
  [time summary]
  (if-let [last-ms (:last-ms summary)]
    (/ (:visits summary)
       (inc (/ (max 0 (- time last-ms)) (double calendar/day-ms))))
    0.0))

(defn- score
  [citizen time estimates state choice]
  (let [{:keys [kind place travel-ms]} choice
        periods (get estimates place)
        summary (or (get periods (gathering/period time)) (:overall periods))
        outcomes (get (:citizen/outcomes citizen) place)
        observations (evidence time summary)
        trials (evidence time outcomes)
        novelty (/ 1.0 (+ 1 observations trials))
        openness (:openness (personality/traits citizen))
        company (case kind
                  :visit
                    (* novelty
                       (+ 0.4
                          (* observations
                             (/ (:with-company summary 0) (:visits summary 1)))
                          (* trials
                             (/ (:successes outcomes 0) (:visits outcomes 1)))))
                  :company 1.0
                  0.0)
        stimulation
          (case kind
            (:visit :walk)
              (needs/expected citizen time [:place place] #{} wait-ms)
            :company
              (needs/expected citizen time nil #{(:partner choice)} wait-ms)
            0.0)
        social (* company (/ (:social-ms state) needs/max-social-ms))
        variety (* stimulation (/ (:boredom state) 100.0))
        novelty-bonus
          (if place (* (+ social variety) novelty (- openness 0.5)) 0.0)
        cost (/ (or travel-ms 0) 1800000.0)
        score (case kind
                :stay 0.2
                :home (- 0.4 cost)
                (- (+ social variety novelty-bonus) cost))]
    (assoc choice
      :score score
      :expected-company company
      :expected-stimulation stimulation
      :reasons {:social social,
                :variety variety,
                :novelty novelty-bonus,
                :travel cost})))

(defn choose
  [citizen time choices]
  (let [estimates (gathering/estimates citizen)
        state (needs/current citizen time)]
    (assoc (first (sort-by (comp - :score)
                           (map #(score citizen time estimates state %)
                             choices)))
      :at-ms time)))

(defn options
  [town citizen home travel-ms]
  (let [position (:citizen/position citizen)
        world (household/room-geometry town)
        public (into {} (gathering/public-places town))]
    (concat [{:kind :stay}]
            (when home
              [{:kind :home,
                :position home,
                :travel-ms (travel-ms world position home)}])
            (for [[id memory] (sort-by key (:citizen/discovered-places citizen))
                  :let [point (:position memory)
                        gathering? (= point (get public id))]
                  :when (and point
                             (not= position point)
                             (or gathering?
                                 (#{:tree :rock :clay-deposit :forest}
                                  (:kind memory)))
                             (navigation/route world position point))
                  :let [kind (if gathering? :visit :walk)]]
              {:kind kind,
               :place id,
               :position point,
               :travel-ms (travel-ms world position point)}))))

(defn active
  [citizen]
  (let [choice (:citizen/leisure citizen)]
    (when (and choice (= (:at-ms choice) (:citizen/idle-since-ms citizen)))
      choice)))

(defn- interaction-ms
  [citizen time]
  (reduce +
    (for [[k duration] (:exposure-ms (needs/current citizen time))
          :when (and (vector? k) (= :person (first k)))]
      duration)))

(defn arrive
  [town citizen time]
  (let [choice (active citizen)]
    (d/db-with
      town
      [{:db/id (:db/id citizen),
        :citizen/activity (if (= :walk (:kind choice)) :idle :visiting),
        :citizen/leisure (assoc choice
                           :arrived-ms time
                           :prior-contact-ms (interaction-ms citizen time))}])))

(defn finish
  [town citizen time]
  (let [{:keys [kind place arrived-ms prior-contact-ms], :as choice}
          (:citizen/leisure citizen)
        closed [:db/add (:db/id citizen) :citizen/leisure
                (dissoc choice :prior-contact-ms)]]
    (if (and (= :visit kind) (< arrived-ms time))
      (let [met? (> (interaction-ms citizen time) prior-contact-ms)
            outcomes (:citizen/outcomes citizen {})
            prior (get outcomes place {:visits 0, :successes 0})
            result (-> prior
                       (update :visits inc)
                       (update :successes + (if met? 1 0))
                       (assoc :last-ms time))]
        (d/db-with town
                   [closed
                    [:db/add (:db/id citizen) :citizen/outcomes
                     (assoc outcomes place result)]]))
      (d/db-with town [closed]))))
