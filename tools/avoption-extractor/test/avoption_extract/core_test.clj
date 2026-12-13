(ns avoption-extract.core-test
  (:require [clojure.test :refer [deftest testing is]]
            [avoption-extract.core :as core]))

(def table (delay (core/table)))

(deftest table-shape
  (let [t @table]
    (testing "counts are consistent"
      (is (= (count (:filters t)) (:filter-count t)))
      (is (= (reduce + 0 (map count (vals (:filters t))))
             (:option-count t))))

    (testing "filters are keyed by name, including those without options"
      (is (contains? (:filters t) "scale"))
      (is (contains? (:filters t) "hflip"))
      (is (map? (get (:filters t) "hflip"))))

    (testing "options are keyed by name and well formed"
      (is (every? (fn [[filter-name options]]
                    (and (string? filter-name)
                         (every? (fn [[option-name option]]
                                   (and (string? option-name)
                                        (keyword? (:type option))
                                        (string? (:help option))
                                        (set? (:flags option))))
                                 options)))
                  (:filters t))))))

(deftest known-filters
  (let [scale      (get (:filters @table) "scale")
        crop       (get (:filters @table) "crop")
        all-options (mapcat vals (vals (:filters @table)))]
    (testing "scale exposes string and integer options"
      (is (= :string (get-in scale ["w" :type])))
      (is (= :string (get-in scale ["h" :type])))
      (is (= :int (get-in scale ["eval" :type])))
      (is (= 0 (get-in scale ["eval" :min])))
      (is (= 1 (get-in scale ["eval" :max]))))

    (testing "crop exposes expression and boolean options"
      (is (= :string (get-in crop ["w" :type])))
      (is (= :bool (get-in crop ["keep_aspect" :type]))))

    (testing "constants are not emitted"
      (is (not-any? #(= :const (:type %)) all-options)))

    (testing "video-rate defaults are rate strings"
      (is (every? #(or (nil? (:default %)) (string? (:default %)))
                  (filter #(= :video-rate (:type %)) all-options))))

    (testing "NaN defaults are omitted"
      (is (not-any? #(and (double? (:default %))
                          (not= (:default %) (:default %)))
                    all-options)))))
