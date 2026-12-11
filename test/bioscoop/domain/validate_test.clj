(ns bioscoop.domain.validate-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest testing is]]
            [bioscoop.dsl :as dsl]
            [bioscoop.domain.records :refer [make-filter
                                             make-filterchain
                                             make-filtergraph]]
            [bioscoop.domain.validate :as validate]
            [bioscoop.error-handling :refer [last-errors]]
            [bioscoop.env :refer [make-env]]))

(defn- f [name] (make-filter name nil))
(defn- chain [& filters] (make-filterchain (vec filters)))
(defn- graph [& chains] (make-filtergraph (vec chains)))
(defn- error-types [errors] (mapv (comp :error-type ex-data) errors))

(defn- errors
  "Run validation with a fresh env and return the accumulated errors."
  [graph]
  (let [env (make-env)]
    (validate/validate graph env)
    @(:errors env)))

(deftest clean-graphs
  (testing "a known single filter has no errors"
    (is (empty? (errors (graph (chain (f "scale")))))))

  (testing "sources and multi-output ends are allowed"
    (is (empty? (errors (graph (chain (f "color") (f "scale") (f "split"))))))
    (is (empty? (errors (graph (chain (f "scale") (f "split")))))))

  (testing "a multi-input first filter is allowed"
    (is (empty? (errors (graph (chain (f "overlay") (f "scale")))))))

  (testing "a single multi-pad filter is allowed"
    (is (empty? (errors (graph (chain (f "overlay"))))))
    (is (empty? (errors (graph (chain (f "split")))))))

  (testing "a sink at the end is allowed"
    (is (empty? (errors (graph (chain (f "scale") (f "nullsink"))))))))

(deftest diagnostics
  (testing "unmodeled dynamic filter"
    (let [errs (errors (graph (chain (f "channelsplit"))))
          data (ex-data (first errs))]
      (is (= [:invalid-filter] (error-types errs)))
      (is (= :unmodeled-dynamic (:status data)))
      (is (= "channelsplit" (:filter-name data)))
      (is (string? (:explanation data)))))

  (testing "unknown filter is reported, not thrown"
    (let [errs (errors (graph (chain (f "not-a-filter"))))
          data (ex-data (first errs))]
      (is (= [:invalid-filter] (error-types errs)))
      (is (= :unknown-filter (:status data)))
      (is (= "not-a-filter" (:filter-name data)))
      (is (string? (:explanation data)))))

  (testing "unmodeled filter skips chain-shape validation"
    (is (= [:invalid-filter]
           (error-types (errors (graph (chain (f "scale")
                                              (f "channelsplit")))))))))

(deftest chain-shape
  (testing "last filter must have one input"
    (let [errs (errors (graph (chain (f "scale") (f "overlay"))))
          data (ex-data (first errs))]
      (is (= [:chain-multipad] (error-types errs)))
      (is (= "overlay" (:filter-name data)))
      (is (= 2 (:inputs data)))
      (is (str/includes? (:explanation data) "must have exactly one input"))))

  (testing "first filter must have one output"
    (let [errs (errors (graph (chain (f "split") (f "scale"))))
          data (ex-data (first errs))]
      (is (= [:chain-multipad] (error-types errs)))
      (is (= "split" (:filter-name data)))
      (is (= 2 (:outputs data)))
      (is (str/includes? (:explanation data) "must have exactly one output"))))

  (testing "interior filters must be 1-in/1-out"
    (let [errs (errors (graph (chain (f "scale") (f "split") (f "scale"))))
          data (ex-data (first errs))]
      (is (= [:chain-multipad] (error-types errs)))
      (is (= "split" (:filter-name data)))
      (is (str/includes? (:explanation data) "one input and one output"))))

  (testing "both boundary violations are reported"
    (let [errs (errors (graph (chain (f "split") (f "hstack"))))]
      (is (= 2 (count errs)))
      (is (= #{"split" "hstack"}
             (set (map (comp :filter-name ex-data) errs)))))))

(deftest env-arity
  (testing "the env arity accumulates and returns the graph"
    (let [g   (graph (chain (f "scale") (f "overlay")))
          env (make-env)]
      (is (identical? g (validate/validate g env)))
      (is (= [:chain-multipad] (error-types @(:errors env)))))))

(deftest end-to-end
  (testing "compile-dsl surfaces chain errors in last-errors"
    (dsl/compile-dsl "(chain (scale 100 100) (overlay))")
    (is (some #(= :chain-multipad (:error-type (ex-data %))) @last-errors)))

  (testing "a valid chain accumulates nothing"
    (dsl/compile-dsl "(chain (overlay) (scale 100 100))")
    (is (empty? @last-errors))))
