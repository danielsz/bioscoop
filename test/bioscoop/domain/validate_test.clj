(ns bioscoop.domain.validate-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest testing is]]
            [bioscoop.dsl :as dsl]
            [bioscoop.macro :refer [bioscoop]]
            [bioscoop.domain.records :refer [make-filter
                                             make-filterchain
                                             make-filtergraph]]
            [bioscoop.domain.validate :as validate]
            [bioscoop.error-handling :refer [last-errors]]
            [bioscoop.env :refer [make-env]]))

(defn- f [name] (make-filter name nil))
(defn- fl [name in out] (make-filter name nil in out))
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
  (testing "unmodeled dynamic filter is silent"
    (is (empty? (errors (graph (chain (f "channelsplit")))))))

  (testing "unknown filter is reported, not thrown"
    (let [errs (errors (graph (chain (f "not-a-filter"))))
          data (ex-data (first errs))]
      (is (= [:invalid-filter] (error-types errs)))
      (is (= :unknown-filter (:status data)))
      (is (= "not-a-filter" (:filter-name data)))
      (is (string? (:explanation data)))))

  (testing "unmodeled filter skips chain-shape validation silently"
    (is (empty? (errors (graph (chain (f "scale")
                                     (f "channelsplit"))))))))

(deftest chain-shape
  (testing "last filter must have one input"
    (let [errs (errors (graph (chain (f "scale") (f "overlay"))))
          data (ex-data (first errs))]
      (is (= [:chain-multipad] (error-types errs)))
      (is (= "overlay" (:filter-name data)))
      (is (= 1 (:filter-index data)))
      (is (= 2 (:inputs data)))
      (is (str/includes? (:explanation data) "must have exactly one input"))))

  (testing "first filter must have one output"
    (let [errs (errors (graph (chain (f "split") (f "scale"))))
          data (ex-data (first errs))]
      (is (= [:chain-multipad] (error-types errs)))
      (is (= "split" (:filter-name data)))
      (is (= 0 (:filter-index data)))
      (is (= 2 (:outputs data)))
      (is (str/includes? (:explanation data) "must have exactly one output"))))

  (testing "interior filters must be 1-in/1-out"
    (let [errs (errors (graph (chain (f "scale") (f "split") (f "scale"))))
          data (ex-data (first errs))]
      (is (= [:chain-multipad] (error-types errs)))
      (is (= "split" (:filter-name data)))
      (is (= 1 (:filter-index data)))
      (is (str/includes? (:explanation data) "one input and one output"))))

  (testing "both boundary violations are reported"
    (let [errs (errors (graph (chain (f "split") (f "hstack"))))]
      (is (= 2 (count errs)))
      (is (= #{"split" "hstack"}
             (set (map (comp :filter-name ex-data) errs)))))))

(deftest label-counts
  (testing "zero labels and exact boundary labels are accepted"
    (is (empty? (errors (graph (chain (f "scale"))))))
    (is (empty? (errors (graph (chain (fl "crop" ["in"] ["out"]))))))
    (is (empty? (errors (graph (chain (fl "overlay" ["a" "b"] ["out"]))))))
    (is (empty? (errors (graph (chain (fl "split" ["in"] ["a" "b"]))))))
    (is (empty? (errors (graph (chain (fl "color" [] ["out"])))))))

  (testing "partial or excess input labels"
    (let [errs (errors (graph (chain (fl "crop" ["in" "off"] ["out"]))))
          data (ex-data (first errs))]
      (is (= [:padded-graph-label-count] (error-types errs)))
      (is (= :input (:side data)))
      (is (= 0 (:filter-index data)))
      (is (= 2 (:label-count data)))
      (is (= 1 (:pad-count data)))
      (is (= ["in" "off"] (:labels data))))
    (is (= [:padded-graph-label-count]
           (error-types (errors (graph (chain (fl "overlay" ["in"] ["out"]))))))))

  (testing "partial or excess output labels"
    (let [errs (errors (graph (chain (fl "split" ["in"] ["a"]))))
          data (ex-data (first errs))]
      (is (= [:padded-graph-label-count] (error-types errs)))
      (is (= :output (:side data)))
      (is (= 0 (:filter-index data)))
      (is (= 1 (:label-count data)))
      (is (= 2 (:pad-count data))))
    (is (= [:padded-graph-label-count]
           (error-types (errors (graph (chain (fl "crop" ["in"] ["a" "b"]))))))))

  (testing "labels on zero-pad boundaries"
    (is (= [:padded-graph-label-count]
           (error-types (errors (graph (chain (fl "color" ["in"] ["out"])))))))
    (is (= [:padded-graph-label-count]
           (error-types (errors (graph (chain (fl "nullsink" ["in"] ["out"])))))))))

(deftest label-placement
  (testing "a single filter may label both boundaries"
    (is (empty? (errors (graph (chain (fl "overlay" ["a" "b"] ["out"])))))))

  (testing "first filter output labels are internal"
    (let [errs (errors (graph (chain (fl "scale" ["in"] ["mid"])
                                      (fl "crop" ["mid"] ["out"]))))]
      (is (some #(and (= :padded-graph-label-placement (:error-type (ex-data %)))
                      (= :output (:side (ex-data %)))
                      (= 0 (:filter-index (ex-data %))))
                errs))))

  (testing "last filter input labels are internal"
    (let [errs (errors (graph (chain (fl "scale" ["in"] [])
                                      (fl "crop" ["mid"] ["out"]))))]
      (is (some #(and (= :padded-graph-label-placement (:error-type (ex-data %)))
                      (= :input (:side (ex-data %)))
                      (= 1 (:filter-index (ex-data %))))
                errs))))

  (testing "interior filter labels are rejected"
    (let [errs (errors (graph (chain (fl "scale" ["in"] [])
                                      (fl "eq" ["mid"] ["mid2"])
                                      (fl "crop" [] ["out"]))))]
      (is (= 2 (count (filter #(= :padded-graph-label-placement
                                  (:error-type (ex-data %))) errs))))))

  (testing "labels exactly at the boundaries are allowed"
    (is (empty? (errors (graph (chain (fl "scale" ["in"] [])
                                      (fl "crop" [] ["out"]))))))))

(deftest label-count-end-to-end
  (testing "excess input labels on the first filter"
    (dsl/compile-dsl "[[\"in\"][\"off\"] (crop \"220\") [\"out\"]]")
    (is (some #(= :padded-graph-label-count (:error-type (ex-data %))) @last-errors)))

  (testing "partial labels on a multi-input filter"
    (dsl/compile-dsl "[[\"in\"] (overlay) [\"out\"]]")
    (is (some #(= :padded-graph-label-count (:error-type (ex-data %))) @last-errors)))

  (testing "exact labels are accepted"
    (dsl/compile-dsl "[[\"in\"][\"off\"] (overlay) [\"out\"]]")
    (is (empty? @last-errors)))

  (testing "exact split outputs are accepted"
    (dsl/compile-dsl "[[\"in\"] (split) [\"a\"][\"b\"]]")
    (is (empty? @last-errors)))

  (testing "partial split outputs are rejected"
    (dsl/compile-dsl "[[\"in\"] (split) [\"a\"]]")
    (is (some #(= :padded-graph-label-count (:error-type (ex-data %))) @last-errors))))

(deftest label-placement-end-to-end
  (testing "labels from a flattened labeled graph become internal"
    (let [labeled (dsl/compile-dsl "[[\"mid\"] (scale 1920 1080) [\"out\"]]")
          _       (bioscoop (chain (crop {:out_w "100"}) labeled))]
      (is (some #(= :padded-graph-label-placement (:error-type (ex-data %)))
                @last-errors)))))

(deftest label-wiring
  (testing "a label defined by two output pads is rejected"
    (let [errs (errors (graph (chain (fl "scale" [] ["x"]))
                              (chain (fl "scale" [] ["x"]))))
          data (ex-data (first errs))]
      (is (= [:padded-graph-label-duplicate] (error-types errs)))
      (is (= "x" (:label data)))
      (is (= [0 1] (mapv :chain-index (:definitions data))))))

  (testing "a label defined twice by one filter's pads is rejected"
    (let [errs (errors (graph (chain (fl "split" ["in"] ["x" "x"]))))
          data (ex-data (first errs))]
      (is (= [:padded-graph-label-duplicate] (error-types errs)))
      (is (= [0 1] (mapv :pad-index (:definitions data))))))

  (testing "a produced label consumed by two chains is rejected"
    (let [errs (errors (graph (chain (fl "split" [] ["x" "y"]))
                              (chain (fl "hflip" ["x"] ["a"]))
                              (chain (fl "vflip" ["x"] ["b"]))))
          data (ex-data (first errs))]
      (is (= [:padded-graph-label-fan-out] (error-types errs)))
      (is (= "x" (:label data)))
      (is (= {:chain-index 0 :filter-index 0 :filter-name "split"
              :pad-index   0 :media       :video}
             (:definition data)))
      (is (= [1 2] (mapv :chain-index (:consumers data))))))

  (testing "a produced label filling two pads of one filter is rejected"
    (is (= [:padded-graph-label-fan-out]
           (error-types (errors (graph (chain (fl "split" [] ["x" "y"]))
                                       (chain (fl "overlay" ["x" "x"] ["out"]))))))))

  (testing "source labels may be consumed any number of times"
    (is (empty? (errors (graph (chain (fl "scale" ["0:v"] ["a"]))
                              (chain (fl "crop" ["0:v"] ["b"]))))))
    (is (empty? (errors (graph (chain (fl "overlay" ["0:v" "0:v"] ["out"])))))))

  (testing "split outputs fan out legitimately"
    (is (empty? (errors (graph (chain (fl "split" ["0:v"] ["x" "y"]))
                              (chain (fl "hflip" ["x"] ["a"]))
                              (chain (fl "vflip" ["y"] ["b"])))))))

  (testing "a produced label with no consumer is a graph output"
    (is (empty? (errors (graph (chain (fl "split" [] ["x" "y"]))
                              (chain (fl "hflip" ["x"] ["a"])))))))

  (testing "an unresolved chain suppresses the wiring check"
    (is (empty? (errors (graph (chain (fl "channelsplit" [] ["x"]))
                              (chain (fl "hflip" ["x"] ["a"]))
                              (chain (fl "vflip" ["x"] ["b"]))))))))

(deftest label-wiring-end-to-end
  (testing "reusing a produced label is rejected"
    (dsl/compile-dsl "(compose [[\"0:v\"] (scale 1920 1080) [\"x\"]]
                              [[\"x\"] (hflip) [\"a\"]]
                              [[\"x\"] (vflip) [\"b\"]])")
    (is (some #(= :padded-graph-label-fan-out (:error-type (ex-data %))) @last-errors)))

  (testing "duplicate produced labels are rejected"
    (dsl/compile-dsl "(compose [[\"0:v\"] (scale 1920 1080) [\"x\"]]
                              [[\"0:v\"] (scale 960 540) [\"x\"]])")
    (is (some #(= :padded-graph-label-duplicate (:error-type (ex-data %))) @last-errors)))

  (testing "sharing a source label is accepted"
    (dsl/compile-dsl "(compose [[\"0:v\"] (scale 1920 1080) [\"a\"]]
                              [[\"0:v\"] (crop \"100\" \"100\" \"0\" \"0\") [\"b\"]])")
    (is (empty? @last-errors)))

  (testing "split fan-out is accepted"
    (dsl/compile-dsl "(compose [[\"0:v\"] (split) [\"x\"][\"y\"]]
                              [[\"x\"] (hflip) [\"a\"]]
                              [[\"y\"] (vflip) [\"b\"]])")
    (is (empty? @last-errors))))

(deftest label-media
  (testing "a video label consumed by an audio pad is rejected"
    (let [errs (errors (graph (chain (fl "scale" [] ["x"]))
                              (chain (fl "volume" ["x"] ["out"]))))
          data (ex-data (first errs))]
      (is (= [:padded-graph-label-media] (error-types errs)))
      (is (= "x" (:label data)))
      (is (= "scale" (:filter-name (:producer data))))
      (is (= :video (:media (:producer data))))
      (is (= "volume" (:filter-name (:consumer data))))
      (is (= :audio (:media (:consumer data))))))

  (testing "an audio label consumed by a video pad is rejected"
    (let [errs (errors (graph (chain (fl "volume" [] ["x"]))
                              (chain (fl "scale" ["x"] ["out"]))))
          data (ex-data (first errs))]
      (is (= [:padded-graph-label-media] (error-types errs)))
      (is (= :audio (:media (:producer data))))
      (is (= :video (:media (:consumer data))))))

  (testing "same-media links are accepted"
    (is (empty? (errors (graph (chain (fl "scale" [] ["x"]))
                              (chain (fl "hflip" ["x"] ["out"]))))))
    (is (empty? (errors (graph (chain (fl "volume" [] ["x"]))
                              (chain (fl "anull" ["x"] ["out"])))))))

  (testing "a fan-out with one wrong consumer reports both errors"
    (let [errs (errors (graph (chain (fl "split" [] ["x" "y"]))
                              (chain (fl "hflip" ["x"] ["a"]))
                              (chain (fl "volume" ["x"] ["b"]))))
          media (some #(when (= :padded-graph-label-media (:error-type (ex-data %))) %)
                      errs)]
      (is (= [:padded-graph-label-fan-out :padded-graph-label-media]
             (error-types errs)))
      (is (= "volume" (:filter-name (:consumer (ex-data media)))))))

  (testing "duplicate definitions suppress the media comparison"
    (is (= [:padded-graph-label-duplicate]
           (error-types (errors (graph (chain (fl "volume" [] ["x"]))
                                       (chain (fl "scale" [] ["x"]))
                                       (chain (fl "scale" ["x"] ["out"]))))))))

  (testing "an unresolved chain suppresses the media check"
    (is (empty? (errors (graph (chain (fl "channelsplit" [] ["x"]))
                              (chain (fl "volume" ["x"] ["out"]))))))))

(deftest label-media-end-to-end
  (testing "video into an audio filter is rejected"
    (dsl/compile-dsl "(compose [[\"0:v\"] (scale 1920 1080) [\"x\"]]
                              [[\"x\"] (volume) [\"out\"]])")
    (is (some #(= :padded-graph-label-media (:error-type (ex-data %))) @last-errors)))

  (testing "audio into a video filter is rejected"
    (dsl/compile-dsl "(compose [[\"0:a\"] (volume) [\"x\"]]
                              [[\"x\"] (scale 1920 1080) [\"out\"]])")
    (is (some #(= :padded-graph-label-media (:error-type (ex-data %))) @last-errors)))

  (testing "same-media links are accepted"
    (dsl/compile-dsl "(compose [[\"0:a\"] (volume) [\"x\"]]
                              [[\"x\"] (atempo) [\"out\"]])")
    (is (empty? @last-errors))
    (dsl/compile-dsl "(compose [[\"0:v\"] (scale 1920 1080) [\"x\"]]
                              [[\"x\"] (hflip) [\"out\"]])")
    (is (empty? @last-errors))))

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
