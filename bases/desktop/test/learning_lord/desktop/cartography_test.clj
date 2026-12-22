(ns learning-lord.desktop.cartography-test
  (:require [clojure.test :refer [deftest is]]
            [learning-lord.desktop.cartography :as cart]
            [learning-lord.desktop.heraldry :as heraldry]
            [learning-lord.town.interface :as town]))

(deftest household-designs
  (let [ids (range 192)
        designs (heraldry/arms ids)]
    (is (= 192 (count (set (vals designs)))))
    (is (= (heraldry/arms (take 60 ids)) (select-keys designs (take 60 ids))))))

(deftest both-scales-follow-the-town
  (let [db (town/initial-town)
        cache (volatile! nil)
        size [800 540]
        wide {:zoom 1, :pan [0 0]}
        local {:zoom 60, :pan [24 42]}
        render #(cart/background cache db % size)
        estate (render wide)]
    (is (= 7 (count (get-in estate [:scene :homes]))))
    (is (false? (get-in estate [:view :local?])))
    (is (identical? estate (render wide)))
    (is (true? (get-in (render local) [:view :local?])))
    (is (not (identical? (:image estate) (:image (render local)))))))

(deftest survey-marks-reach-the-far-corner-at-fit-scale
  (let [size [1152 710]
        dimensions (town/dimensions (town/initial-town))
        view (cart/view {:zoom 1, :pan [0 0]} dimensions size)
        points (atom [])
        project (fn [point] (swap! points conj point) ((:project view) point))
        image (java.awt.image.BufferedImage.
                1152
                710
                java.awt.image.BufferedImage/TYPE_INT_RGB)
        g (.createGraphics image)]
    (try (cart/draw g {:dimensions dimensions} (assoc view :project project))
         (is (some (fn [[x y]] (and (> x 1050) (> y 950))) @points))
         (is (every? (fn [[x y]] (and (< x 1152) (< y 1056))) @points))
         (finally (.dispose g)))))

(deftest point-homes
  (let [{:keys [places arms]} (cart/landscape (town/initial-town :economy))
        homes (filter #(= :home (:kind %)) places)]
    (is (= 6 (count homes)))
    (is (every? #(arms (:owner %)) homes))))
