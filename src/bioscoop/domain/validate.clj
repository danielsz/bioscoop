(ns bioscoop.domain.validate
  "Validate the compiled Bioscoop graph, accumulating errors in the compile
       environment.

       This is not an FFmpeg filtergraph linter: it checks that a chain is
       expressible without mid-chain labels or implicit input assignment.

       Unknown and unmodeled filters are diagnostics, not throws."
  (:require [bioscoop.domain.pads :as pads]
            [bioscoop.domain.records]
            [bioscoop.error-handling :refer [accumulate-error]])
  (:import [bioscoop.domain.records FilterGraph FilterChain]))


(defn- resolve-filter
  "Resolve `filter` to {:filter f :signature sig} or {:filter f :status ...}.
       Status maps retain their :explanation and :table-resource."
  [filter]
  (let [sig (pads/signature (:name filter) (:args filter))]
    (if (:status sig)
      (assoc sig :filter filter)
      {:filter filter :signature sig})))


;;; Chain shape

(defn- pad-counts [signature]
  [(count (:inputs signature)) (count (:outputs signature))])

(defn- check-chain
  "Check the first/last/interior shape of a fully resolved chain."
  [chain-index resolved env]
  (let [n (count resolved)]
    (when (> n 1)
      (let [first-entry (first resolved)
            last-entry  (last resolved)]

        (let [[ins outs] (pad-counts (:signature first-entry))]
          (when (not= 1 outs)
            (accumulate-error
             env
             {:chain-index chain-index
              :filter-name (:name (:filter first-entry))
              :inputs      ins
              :outputs     outs
              :explanation (str "filter at index " chain-index
                                " must have exactly one output; use compose to wire multiple outputs")}
             :chain-multipad)))
        (let [[ins outs] (pad-counts (:signature last-entry))]
          (when (not= 1 ins)
            (accumulate-error
             env
             {:chain-index chain-index
              :filter-name (:name (:filter last-entry))
              :inputs      ins
              :outputs     outs
              :explanation (str "filter at index " chain-index
                                " must have exactly one input; use compose to wire multiple inputs")}
             :chain-multipad)))

        (doseq [[i entry] (map-indexed vector resolved)
                :when (and (pos? i) (< i (dec n)))]
          (let [[ins outs] (pad-counts (:signature entry))]
            (when (or (not= 1 ins) (not= 1 outs))
              (accumulate-error
               env
               {:chain-index chain-index
                :filter-name (:name (:filter entry))
                :inputs      ins
                :outputs     outs
                :explanation (str "filter at index " chain-index
                                  " must have exactly one input and one output; use compose for multi-pad filters")}
               :chain-multipad))))))))


(defn- validate-chain [chain env chain-index]
  (let [resolved (mapv resolve-filter (:filters chain))]
    (doseq [{:keys [status filter explanation]} resolved :when status]
      (accumulate-error env
                        {:filter-name (:name filter)
                         :status      status
                         :explanation explanation} :invalid-filter))
    (when-not (some :status resolved)
      (check-chain chain-index resolved env))))

(defn validate
  "Accumulate validation errors in `env` and return `graph`.

       `env` is the compile environment produced by compile-dsl/run-ast. Errors
       land in (:errors env), alongside evaluator errors; run-ast copies the atom
       into last-errors after validation."
  [graph env]
  (when (instance? FilterGraph graph)
    (doseq [[chain-index chain] (map-indexed vector (:chains graph))
            :when (instance? FilterChain chain)]
      (validate-chain chain env chain-index)))
  graph)
