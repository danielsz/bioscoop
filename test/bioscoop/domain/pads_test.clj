(ns bioscoop.domain.pads-test
  (:require [clojure.test :refer [deftest testing is]]
            [bioscoop.domain.pads :as pads]
            [bioscoop.domain.pads.rules :as rules]))

;;; Static signatures (from the generated table)

(deftest static-signatures
  (testing "scale resolves from the table despite :dynamic-inputs"
    (is (= {:filter-name "scale"
            :inputs      [{:name "default" :media :video}]
            :outputs     [{:name "default" :media :video}]}
           (pads/signature "scale" nil))))

  (testing "overlay keeps its named pads"
    (is (= {:filter-name "overlay"
            :inputs      [{:name "main"    :media :video}
                          {:name "overlay" :media :video}]
            :outputs     [{:name "default" :media :video}]}
           (pads/signature "overlay" {}))))

  (testing "sources and sinks"
    (is (= [] (:inputs  (pads/signature "color" nil))))
    (is (= [] (:outputs (pads/signature "nullsink" nil)))))

  (testing "audio filter pads are audio"
    (is (= [{:name "default" :media :audio}]
           (:inputs (pads/signature "volume" nil))))
    (is (= [{:name "default" :media :audio}]
           (:outputs (pads/signature "volume" nil))))))

;;; Dynamic rules

(deftest split-family
  (testing "split defaults to 2 video outputs"
    (is (= [{:name "default" :media :video}
            {:name "default" :media :video}]
           (:outputs (pads/signature "split" nil)))))

  (testing "split honours :outputs"
    (is (= 5 (count (:outputs (pads/signature "split" {:outputs 5}))))))

  (testing "split accepts spec-namespaced keys"
    (is (= 5 (count (:outputs (pads/signature
                               "split"
                               {:bioscoop.domain.specs.split/outputs 5}))))))

  (testing "asplit defaults to 2 audio outputs"
    (let [s (pads/signature "asplit" nil)]
      (is (= 2 (count (:outputs s))))
      (is (= [:audio :audio] (mapv :media (:outputs s)))))))

(deftest select-family
  (testing "select defaults to 1 video output"
    (is (= [{:name "default" :media :video}]
           (:outputs (pads/signature "select" nil))))
    (is (= 3 (count (:outputs (pads/signature "select" {:outputs 3}))))))

  (testing "aselect defaults to 1 audio output"
    (let [s (pads/signature "aselect" nil)]
      (is (= 1 (count (:outputs s))))
      (is (= [:audio] (mapv :media (:outputs s)))))))

(deftest concat-rule
  (testing "defaults: n=2, v=1, a=0"
    (let [s (pads/signature "concat" nil)]
      (is (= [{:name "default" :media :video}
              {:name "default" :media :video}]
             (:inputs s)))
      (is (= [{:name "default" :media :video}]
             (:outputs s)))))

  (testing "inputs are segment-major: video(s) then audio(s)"
    (let [s (pads/signature "concat" {:n 3 :v 1 :a 1})]
      (is (= [:video :audio :video :audio :video :audio]
             (mapv :media (:inputs s))))
      (is (= [:video :audio] (mapv :media (:outputs s))))))

  (testing "multiple video streams group before audio per segment"
    (let [s (pads/signature "concat" {:n 2 :v 2 :a 1})]
      (is (= [:video :video :audio :video :video :audio]
             (mapv :media (:inputs s))))
      (is (= [:video :video :audio] (mapv :media (:outputs s))))))

  (testing "a present 0 is not replaced by the default"
    (let [s (pads/signature "concat" {:v 0 :a 1})]
      (is (= [:audio :audio] (mapv :media (:inputs s))))
      (is (= [:audio] (mapv :media (:outputs s))))))

  (testing "spec-namespaced options are honoured, including 0"
    (let [s (pads/signature "concat" {:bioscoop.domain.specs.concat/n 2
                                      :bioscoop.domain.specs.concat/v 0
                                      :bioscoop.domain.specs.concat/a 1})]
      (is (= [:audio :audio] (mapv :media (:inputs s))))
      (is (= [:audio] (mapv :media (:outputs s)))))))

(deftest amix-and-stacks
  (testing "amix defaults to 2 audio inputs"
    (let [s (pads/signature "amix" nil)]
      (is (= 2 (count (:inputs s))))
      (is (= [:audio :audio] (mapv :media (:inputs s))))))

  (testing "amix honours :inputs"
    (is (= 4 (count (:inputs (pads/signature "amix" {:inputs 4}))))))

  (testing "stacks default to 2 video inputs"
    (doseq [filter-name ["hstack" "vstack" "xstack"]]
      (let [s (pads/signature filter-name nil)]
        (is (= 2 (count (:inputs s))) filter-name)
        (is (= [:video :video] (mapv :media (:inputs s))) filter-name))))

  (testing "stacks honour :inputs"
    (is (= 3 (count (:inputs (pads/signature "xstack" {:inputs 3})))))))

;;; Unmodeled and unknown filters

(deftest unmodeled
  (testing "channelsplit has dynamic outputs and no rule"
    (let [sig (pads/signature "channelsplit" nil)]
      (is (= :unmodeled-dynamic (:status sig)))
      (is (= "channelsplit" (:filter-name sig)))
      (is (string? (:explanation sig)))))

  (testing "extractplanes has dynamic outputs and no rule"
    (is (= :unmodeled-dynamic (:status (pads/signature "extractplanes" nil))))))

(deftest unknown-filter
  (testing "signature returns an unknown-filter status"
    (let [sig (pads/signature "not-a-filter" nil)]
      (is (= :unknown-filter (:status sig)))
      (is (= "not-a-filter" (:filter-name sig)))
      (is (= "extracted/avfilter-12.8-pads.edn" (:table-resource sig)))
      (is (string? (:explanation sig)))))

  (testing "diagnostic form preserves the status"
    (is (= :unknown-filter
           (:status (pads/signature "not-a-filter" nil :diagnostic? true))))))

;;; Diagnostics

(deftest diagnostic
  (testing "off by default"
    (is (nil? (:resolved-by (pads/signature "scale" nil))))
    (is (nil? (:resolved-by (pads/signature "split" nil))))
    (is (nil? (:resolved-by (pads/signature "scale" nil :diagnostic? false)))))

  (testing "key/value form"
    (is (= :table
           (:resolved-by (pads/signature "scale" nil :diagnostic? true))))
    (is (= :dynamic-rule
           (:resolved-by (pads/signature "split" nil :diagnostic? true)))))

  (testing "map form"
    (is (= :table
           (:resolved-by (pads/signature "scale" nil {:diagnostic? true}))))
    (is (= :dynamic-rule
           (:resolved-by (pads/signature "split" nil {:diagnostic? true})))))

  (testing "resolved results still carry pads"
    (is (= 2 (count (:outputs (pads/signature "split" nil :diagnostic? true)))))
    (is (= 2 (count (:inputs  (pads/signature "overlay" nil {:diagnostic? true}))))))

  (testing "unmodeled results have no :resolved-by"
    (let [sig (pads/signature "channelsplit" nil :diagnostic? true)]
      (is (= :unmodeled-dynamic (:status sig)))
      (is (nil? (:resolved-by sig)))))

  (testing "unknown returns a status"
    (is (= :unknown-filter
           (:status (pads/signature "not-a-filter" nil :diagnostic? true))))))

;;; Internal guard

(deftest pad-media-guard
  (testing "invalid media fails the :pre assertion"
    (is (thrown? AssertionError (#'rules/pad :bogus)))))
