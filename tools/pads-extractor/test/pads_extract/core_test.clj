(ns pads-extract.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [pads-extract.core :as pads]))

(def filters (pads/extract))

(deftest known-filters
  (testing "scale has one video input and one video output"
    (is (= [{:name "default" :media :video}]
           (get-in filters ["scale" :inputs])))
    (is (= [{:name "default" :media :video}]
           (get-in filters ["scale" :outputs]))))

  (testing "overlay has two video inputs"
    (is (= [{:name "main" :media :video}
            {:name "overlay" :media :video}]
           (get-in filters ["overlay" :inputs]))))

  (testing "split declares dynamic outputs"
    (is (contains? (get-in filters ["split" :flags]) :dynamic-outputs)))

  (testing "sources have no inputs, sinks no outputs"
    (is (= [] (get-in filters ["color" :inputs])))
    (is (= [] (get-in filters ["nullsink" :outputs]))))

  (testing "audio filter pads are audio"
    (is (= [{:name "default" :media :audio}]
           (get-in filters ["volume" :inputs]))))

  (testing "dynamic multi-pad filters expose flags and empty static pads"
    (is (contains? (get-in filters ["concat" :flags]) :dynamic-inputs))
    (is (= [] (get-in filters ["concat" :inputs])))
    (is (contains? (get-in filters ["amix" :flags]) :dynamic-inputs))
    (is (= [] (get-in filters ["amix" :inputs])))))

(deftest deterministic
  (is (= filters (pads/extract))))
