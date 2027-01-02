(ns learning-lord.town.project
  (:require [datascript.core :as d]
            [learning-lord.town.goods :as goods]
            [learning-lord.town.skills :as skills]
            [learning-lord.town.study :as study]
            [learning-lord.town.techniques :as techniques]
            [learning-lord.town.tools :as tools]
            [learning-lord.town.trade :as trade]))

(def hour-ms 3600000)

(defn- stage-work-ms
  [stage]
  (long (Math/round (double (* hour-ms (:hours stage 0))))))

(defn begin
  [citizen method stages time experiment?]
  (let [records (:citizen/techniques citizen {})
        unknown (first (remove #(or (:practice-only? %)
                                    (techniques/knows? records (:technique %)))
                         stages))
        unknown (:technique unknown)
        experiment-technique (when experiment? unknown)
        draw (mod (bit-and 0x7fffffff
                           (hash [(:citizen/id citizen) method time]))
                  1000000)
        chance (when experiment?
                 (techniques/experiment-chance
                   records
                   experiment-technique
                   (get-in citizen [:citizen/experiments method :failures] 0)))
        success? (when experiment? (< draw (* 1000000 chance)))
        stages (mapv (fn [stage]
                       (assoc stage :remaining-ms (stage-work-ms stage)))
                 stages)]
    {:method method,
     :stages stages,
     :index 0,
     :owner (:citizen/id citizen),
     :started-ms time,
     :experiment? (boolean experiment?),
     :experiment-technique experiment-technique,
     :experiment-success? success?,
     :experiment-draw draw,
     :remaining-ms (stage-work-ms (first stages)),
     :input-cost 0,
     :grams 0}))

(defn- current-stage [project] (get (:stages project) (:index project 0)))

(defn- input-grams
  [inputs]
  (reduce-kv (fn [total good quantity]
               (if (#{:firewood :charcoal} good)
                 total
                 (+ total (* quantity (goods/grams good 1)))))
             0
             inputs))

(defn- commit-stage-inputs
  [citizen stage]
  (let [inputs (:inputs stage {})
        [inventory costs spent]
          (reduce-kv
            (fn [[inventory costs spent] good quantity]
              (let [owned-cost
                      (if (contains? costs good)
                        (goods/stock-cost inventory costs good quantity)
                        (* quantity (trade/expected-price citizen :buy good)))
                    [inventory costs _]
                      (goods/remove-stock inventory costs good quantity)]
                [inventory costs (+ spent owned-cost)]))
            [(:citizen/inventory citizen {}) (:citizen/costs citizen {}) 0]
            inputs)]
    {:citizen/inventory inventory, :citizen/costs costs, ::input-cost spent}))

(defn- cold-project? [project] (= :salad (:method project)))

(defn- multiplier
  [citizen p technique]
  (if (and (:experiment? p)
           (= technique (:experiment-technique p))
           (not (techniques/knows? (:citizen/techniques citizen) technique)))
    (techniques/experiment-multiplier (:citizen/techniques citizen) technique)
    (if (:citizen/skills citizen)
      (get-in citizen [:citizen/skills technique :multiplier] 3)
      1)))

(defn- duration-ms
  [citizen method technique base multiplier]
  (skills/stage-ms method (tools/hours citizen technique (* base multiplier))))

(defn- project-attrs
  [citizen project]
  {:db/id (:db/id citizen),
   (if (cold-project? project) :citizen/cold-project :citizen/project) project})

(defn start
  [town citizen project station-id time]
  (let [citizen (d/entity town (:db/id citizen))
        stage (current-stage project)
        committed (commit-stage-inputs citizen stage)
        stage-cost (::input-cost committed)
        committed (dissoc committed ::input-cost)
        project (-> project
                    (assoc :workstation station-id
                           :stage-start-ms time
                           :remaining-ms (:remaining-ms stage)
                           :committed? true
                           :input-cost (+ (:input-cost project 0) stage-cost)
                           :grams (+ (:grams project 0)
                                     (if (:committed? project)
                                       0
                                       (+ (input-grams (:inputs stage {}))
                                          (:water-ml stage 0)))))
                    (update-in [:stages (:index project)] dissoc :inputs))
        rate (multiplier citizen project (:technique stage))
        base (/ (:remaining-ms project) hour-ms)
        duration
          (duration-ms citizen (:method project) (:technique stage) base rate)
        extra (if (and (:continuous? stage) (:experiment? project))
                (max 0
                     (- duration
                        (duration-ms citizen
                                     (:method project)
                                     (:technique stage)
                                     base
                                     1)))
                0)
        action (merge {:kind :craft,
                       :good (:method project),
                       :complete-ms (+ time duration),
                       :started-ms time,
                       :project? true,
                       :technique (:technique stage),
                       :base-work-ms (:remaining-ms project),
                       :duration-ms duration,
                       :multiplier rate,
                       :investigation-end-ms (+ time extra),
                       :lot (:lot project),
                       :workstation station-id}
                      (:context project))]
    (d/db-with town
               [(merge {:db/id (:db/id citizen)} committed)
                (project-attrs citizen project)
                [:db/add (:db/id citizen) :citizen/action action]])))

(defn interruptible?
  [citizen time]
  (let [action (:citizen/action citizen)
        cold? (= :salad (:good action))
        project
          (if cold? (:citizen/cold-project citizen) (:citizen/project citizen))
        stage (current-stage project)]
    (and (not cold?)
         project
         (= :craft (:kind action))
         (< time (:complete-ms action))
         (or (not (:continuous? stage))
             (< time (:investigation-end-ms action 0))))))

(defn- practice-tx
  [citizen project mode start end]
  (when (and (< start end) (:technique (current-stage project)))
    (study/practice citizen
                    (:method project)
                    (:technique (current-stage project))
                    mode
                    start
                    end)))

(defn- experiment-update
  [citizen project time success?]
  (let [method (:method project)
        prior (get-in citizen [:citizen/experiments method] {:failures 0})
        result (assoc prior
                 :last-ms time
                 :success? success?)]
    [:db/add (:db/id citizen) :citizen/experiments
     (assoc (:citizen/experiments citizen {})
       method (if success? result (update result :failures (fnil inc 0))))]))

(defn- clear-action [citizen] [[:db/retract (:db/id citizen) :citizen/action]])

(defn advance
  [town citizen time]
  (let [citizen (d/entity town (:db/id citizen))
        action (:citizen/action citizen)
        project (if (= :salad (:good action))
                  (:citizen/cold-project citizen)
                  (:citizen/project citizen))
        stage (current-stage project)
        start (max (:stage-start-ms project time) (:started-ms action time))
        elapsed (max 0 (- (min time (:complete-ms action time)) start))
        worked (if (>= time (:complete-ms action))
                 (:remaining-ms project)
                 (skills/hours-ms (/ (tools/base-hours citizen
                                                       (:technique action)
                                                       (/ elapsed hour-ms))
                                     (:multiplier action))))
        remaining (max 0 (- (:remaining-ms project) worked))
        mode (if (:experiment? project) :experiment :independent)
        experiment-outcome (when (:experiment? project)
                             (if (:experiment-success? project)
                               :experiment-success
                               :experiment-failure))
        practice (when-not (:experiment? project)
                   (practice-tx citizen project mode start (+ start elapsed)))
        experiment-segments (cond-> (:experiment-segments project [])
                              (and (:experiment? project) (pos? elapsed))
                                (conj [(:index project) start
                                       (+ start elapsed)]))
        base-tx (concat practice (clear-action citizen))]
    (if (pos? remaining)
      (let [project (assoc project
                      :remaining-ms remaining
                      :experiment-segments experiment-segments
                      :stages (assoc (:stages project)
                                (:index project) (assoc stage
                                                   :remaining-ms remaining)))]
        [(d/db-with town (conj (vec base-tx) (project-attrs citizen project)))
         :paused project])
      (let [index (inc (:index project))]
        (if (< index (count (:stages project)))
          (let [next-stage (get (:stages project) index)
                project (assoc project
                          :index index
                          :remaining-ms (:remaining-ms next-stage)
                          :experiment-segments experiment-segments
                          :committed? false
                          :workstation nil)]
            [(d/db-with town
                        (conj (vec base-tx) (project-attrs citizen project)))
             :next project])
          (let [success? (:experiment-success? project)
                extra (when (:experiment? project)
                        (concat
                          (mapcat (fn [[index from to]]
                                    (or (practice-tx citizen
                                                     (assoc project
                                                       :index index)
                                                     experiment-outcome
                                                     from
                                                     to)
                                        []))
                            experiment-segments)
                          [(experiment-update citizen project time success?)]))
                cold? (cold-project? project)]
            [(d/db-with
               town
               (concat base-tx
                       extra
                       [[:db/retract (:db/id citizen)
                         (if cold? :citizen/cold-project :citizen/project)]]))
             (if (or (not (:experiment? project)) success?) :finished :failed)
             project]))))))

(defn abandon
  [town citizen]
  (let [citizen (d/entity town (:db/id citizen))
        tx (cond-> [[:db/retract (:db/id citizen) :citizen/project]
                    [:db/retract (:db/id citizen) :citizen/cold-project]]
             (:citizen/action citizen) (conj [:db/retract (:db/id citizen)
                                              :citizen/action]))]
    (d/db-with town tx)))
