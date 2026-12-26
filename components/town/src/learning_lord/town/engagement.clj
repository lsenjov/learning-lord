(ns learning-lord.town.engagement
  (:require [datascript.core :as d]
            [learning-lord.town.needs :as needs]))

(defn- groups
  [town]
  (concat (for [{:keys [e v]} (d/datoms town :aevt :citizen/company)]
            [(:citizen/id (d/entity town e)) (:partner v)])
          (for [{:keys [e]} (d/datoms town :aevt :conversation/state)]
            (:conversation/participants (d/entity town e)))
          (for [{:keys [e v]} (d/datoms town :aevt :study/session)
                :when (#{:household :instruction} (:mode v))]
            [(:citizen/id (d/entity town e)) (:teacher v)])
          (for [{:keys [e v]} (d/datoms town :aevt :citizen/action)
                :when (:next-turn v)
                :let [buyer (d/entity town e)
                      seller (d/entity town [:citizen/id (:seller v)])]
                :when (and seller
                           (not (:citizen/wake-ms buyer))
                           (not (:citizen/wake-ms seller)))]
            [(:citizen/id buyer) (:seller v)])))

(defn sync-partners
  [town time]
  (let [partners
          (reduce (fn [out group]
                    (reduce
                      (fn [m id]
                        (update m id (fnil into #{}) (disj (set group) id)))
                      out
                      group))
            {}
            (groups town))
        previous (for [{:keys [e v]} (d/datoms town :aevt :citizen/needs)
                       :when (seq (:partners v))]
                   (:citizen/id (d/entity town e)))
        tx (for [id (into (set previous) (keys partners))
                 :let [c (d/entity town [:citizen/id id])
                       prior (:citizen/needs c)]
                 :when (and c (not (:citizen/wake-ms c)))
                 :let [state (needs/transition c
                                               time
                                               (:activity prior)
                                               (get partners id #{})
                                               false)]
                 :when state]
             [:db/add (:db/id c) :citizen/needs state])]
    (if (seq tx) (d/db-with town tx) town)))
