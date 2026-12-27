(ns learning-lord.town.decision)

(def ^:dynamic ^:private *scope* nil)

(defn within
  "Run one citizen's decision with a fresh cache."
  [town citizen time choose]
  (binding [*scope*
              {:town town, :citizen citizen, :time time, :cache (volatile! {})}]
    (choose town citizen time)))

(defn reuse
  "Reuse a pure calculation of exactly town, citizen and time."
  [town citizen time compute]
  (let [scope *scope*]
    (if (and scope
             (identical? town (:town scope))
             (identical? citizen (:citizen scope))
             (= time (:time scope)))
      (let [cache (:cache scope)]
        (if-let [entry (find @cache compute)]
          (val entry)
          (let [value (compute town citizen time)]
            (vswap! cache assoc compute value)
            value)))
      (compute town citizen time))))
