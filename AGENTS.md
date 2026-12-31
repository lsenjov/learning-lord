# Learning Lord

A game about managing a town of citizens, who learn from what's around them.

## Rules

Citizens should only make decisions based on what they can directly observe and what is in their memories. No magic knowledge.

## Development REPL

Reuse the project's nREPL at `127.0.0.1:7000` to evaluate code in the running Swing JVM. If you need a REPL and no session is running, start one with `bin/dev.sh`. Leave any session you connected to running.

Use `bin/repl '(+ 1 2)'` to evaluate one argument, or pipe Clojure code to `bin/repl` on stdin. Each invocation starts in the `user` namespace in the existing JVM and exits nonzero on connection or evaluation errors.

After editing code, use `bin/repl '(clj-reload.core/reload)'` to reload changed project namespaces and their dependents. This leaves DataScript and other external dependencies alone. Only namespaces present on disk at startup are guaranteed to reload in place.
