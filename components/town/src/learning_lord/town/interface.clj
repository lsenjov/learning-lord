(ns learning-lord.town.interface
  (:require [learning-lord.town.memory :as memory]
            [learning-lord.town.simulation :as simulation]
            [learning-lord.town.trade :as trade]))

(def dimensions simulation/dimensions)
(def places simulation/places)
(def initial-town simulation/initial-town)
(def time-ms simulation/time-ms)
(def clock-minute simulation/clock-minute)
(def peasants simulation/peasants)
(def explored-regions simulation/explored-regions)
(def discovered-places simulation/discovered-places)
(def set-well-water simulation/set-well-water)
(def observe-well simulation/observe-well)
(def make-thirsty simulation/make-thirsty)
(def advance simulation/advance)
(def tick simulation/tick)
(def remembered-sources memory/remembered-sources)
(def sleep memory/sleep)
(def ledger trade/ledger)
