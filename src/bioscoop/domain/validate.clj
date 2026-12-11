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


(defn- labels-of [entry side]
  (get (:filter entry)
       (case side :input :input-labels :output :output-labels)))

(defn- pad-count [entry side]
  (count (get (:signature entry)
              (case side :input :inputs :output :outputs))))

(defn- check-boundary-count
       [chain-index entry filter-index side env]
       (let [labels (labels-of entry side)
             pads   (pad-count entry side)]
         (when (and (seq labels) (not= (count labels) pads))
           (accumulate-error
            env
            {:chain-index  chain-index
             :filter-index filter-index
             :filter-name  (:name (:filter entry))
             :side         side
             :labels       labels
             :label-count  (count labels)
             :pad-count    pads
             :explanation  (str "filter at index " filter-index " has "
                                (count labels) " " (name side) " label(s) but "
                                pads " " (name side) " pad(s); label all pads or none")}
            :padded-graph-label-count))))


(defn- check-placement
  [chain-index entry filter-index side env]
  (let [labels (labels-of entry side)]
    (when (seq labels)
      (accumulate-error
       env
       {:chain-index  chain-index
        :filter-index filter-index
        :filter-name  (:name (:filter entry))
        :side         side
        :labels       labels
        :explanation  (str "filter at index " filter-index " has " (name side) " labels but is not at the chain boundary; labels are only valid on the first filter's inputs and the last filter's outputs.")}
       :padded-graph-label-placement))))

(defn- check-labels
  "Exact-if-any boundary label counts and label placement."
  [chain-index resolved-chain env]
  (let [n (count resolved-chain)]
    (when (pos? n)
      (let [first-entry (first resolved-chain)
            last-entry  (last resolved-chain)]

        (check-boundary-count chain-index first-entry 0 :input env)
        (check-boundary-count chain-index last-entry (dec n) :output env)

        (when (> n 1)
          ;; Internal sides of the boundary filters.
          (check-placement chain-index first-entry 0 :output env)
          (check-placement chain-index last-entry (dec n) :input env)

          ;; Interior filters may not carry labels at all.
          (doseq [[i entry] (map-indexed vector resolved-chain)
                  :when (and (pos? i) (< i (dec n)))]
            (check-placement chain-index entry i :input env)
            (check-placement chain-index entry i :output env)))))))

(defn- validate-chain [chain env chain-index]
  (let [resolved-chain (mapv resolve-filter (:filters chain))]
    (doseq [{:keys [status filter explanation]} resolved-chain
            :when (= status :unknown-filter)]
      (accumulate-error env
                        {:filter-name (:name filter)
                         :status      status
                         :explanation explanation} :invalid-filter))
    (when-not (some :status resolved-chain)
      (check-chain chain-index resolved-chain env)
      (check-labels chain-index resolved-chain env))))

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
