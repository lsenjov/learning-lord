(ns learning-lord.dev
  (:require [cider.nrepl :as cider]
            [clj-reload.core :as reload]
            [clojure.main :as main]
            [learning-lord.desktop.main :as desktop]
            [nrepl.server :as nrepl]))

(defn- init-reload!
  []
  (let [config {:dirs ["components/town/src" "bases/desktop/src"
                       "development/src"]}]
    ;; find-namespaces scans the configured directories.
    (reload/init config)
    ;; Playback and Swing callbacks still refer to the original Vars.
    (reload/init (assoc config :no-unload (reload/find-namespaces)))))

(defn -main
  [& _]
  (init-reload!)
  (with-open [_ (nrepl/start-server :bind "127.0.0.1"
                                    :port 7000
                                    :handler cider/cider-nrepl-handler)]
    (desktop/-main)
    (println "nREPL listening on 127.0.0.1:7000")
    (main/repl :init #(do (in-ns 'user) (apply require main/repl-requires)))
    ;; Editors can launch the app with stdin already closed.
    @(promise)))
