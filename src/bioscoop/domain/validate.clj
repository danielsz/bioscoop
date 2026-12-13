(ns bioscoop.domain.validate
  "Validate the compiled Bioscoop graph, accumulating errors in the compile
   environment.

   This is not an FFmpeg filtergraph linter: it checks chain shape, boundary
   label placement, and cross-chain label wiring.

   Unknown and unmodeled filters are diagnostics, not throws."
  (:require [bioscoop.domain.pads :as pads]
            [bioscoop.error-handling :refer [accumulate-error]]
            [bioscoop.domain.validate.chain.shape :refer [check-shape]]
            [bioscoop.domain.validate.graph.label-sites :as label-sites]
            [bioscoop.domain.validate.graph.boundary-labels :refer [check-boundary-labels]]
            [bioscoop.domain.validate.graph.label-wiring :refer [check-label-wiring]]
            [bioscoop.domain.validate.graph.label-media :refer [check-label-media]])
  (:import [bioscoop.domain.records FilterGraph FilterChain]))

(defn- resolve-filter
  "Resolve `filter` to {:filter f :signature sig} or {:filter f :status ...}.
       Status maps retain their :explanation and :table-resource."
  [filter]
  (let [sig (pads/signature (:name filter) (:args filter))]
    (if (:status sig)
      (assoc sig :filter filter)
      {:filter filter :signature sig})))


(defn- validate-chain
  [chain-index resolved env]
  (doseq [{:keys [status filter explanation]} resolved
          :when (= status :unknown-filter)]
    (accumulate-error env
                      {:filter-name (:name filter)
                       :status      status
                       :explanation explanation} :invalid-filter))
  (when-not (some :status resolved)
    (check-shape chain-index resolved env)
    (check-boundary-labels chain-index resolved env)))


(defn validate
  "Accumulate validation errors in `env` and return `graph`.

   `env` is the compile environment produced by compile-dsl/run-ast. Errors
   land in (:errors env), alongside evaluator errors; run-ast copies the atom
   into last-errors after validation."
  [graph env]
  (when (instance? FilterGraph graph)
    (let [resolved (mapv (fn [chain]
                           (when (instance? FilterChain chain)
                             (mapv resolve-filter (:filters chain))))
                         (:chains graph))]
      (doseq [[chain-index chain] (map-indexed vector resolved)
              :when chain]
        (validate-chain chain-index chain env))
      (when (not-any? #(some :status %) (remove nil? resolved))
        (let [sites (label-sites/collect resolved)]
          (check-label-wiring sites env)
          (check-label-media sites env)))))
  graph)



