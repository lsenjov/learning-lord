(ns learning-lord.town.files
  (:import (java.nio.file Path)))

(defn workspace-path
  [name]
  (let [cwd (.normalize (.toAbsolutePath (Path/of "." (make-array String 0))))
        directories (iterate #(.getParent ^Path %) cwd)
        root (some (fn [^Path directory]
                     (when (.isFile (.toFile (.resolve directory
                                                       "workspace.edn")))
                       directory))
                   (take-while some? directories))]
    (.resolve ^Path (or root cwd) ^String name)))
