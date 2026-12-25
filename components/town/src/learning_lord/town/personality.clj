(ns learning-lord.town.personality)

(def trait-names
  [:openness :conscientiousness :extraversion :agreeableness :neuroticism])

(def neutral 0.5)

(defn traits
  ([citizen]
   (merge (zipmap trait-names (repeat neutral)) (:citizen/traits citizen)))
  ([seed citizen-id]
   (into {}
         (map (fn [trait]
                (let [random (java.util.SplittableRandom.
                               (long (hash [seed (str citizen-id) trait])))]
                  [trait (/ (+ (.nextDouble random) (.nextDouble random)) 2)]))
           trait-names))))
