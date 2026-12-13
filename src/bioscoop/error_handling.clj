(ns bioscoop.error-handling
  (:require [clojure.spec.alpha :as s]
            [clojure.walk :refer [postwalk]]
            [clojure.tools.logging :as log]
            [bioscoop.domain.records :refer [make-filtergraph]]
            [bioscoop.config :refer [*debug-mode* *warn-verbose*]]))

(def errors {:not-a-filtergraph (fn [sym]
                                  (ex-info "Expression does not produce a filtergraph"
                                           {:value sym
                                            :value-type (type sym)
                                            :error-type :not-a-filtergraph
                                            :explanation "Every Bioscoop expression must produce a filter, chain, or graph"}))
             :reserved-word (fn [sym] (ex-info (str "Reserved word: " sym)
                                              {:symbol sym
                                               :error-type :reserved-word
                                               :explanation (str "Reserved word: '" sym "'\n"
                                                                 "This is the name of an existing ffmpeg filter and is reserved. Please use a different name")}))
             :clj-reserved-word  (fn [sym] (ex-info "Clojure name redefined"
                                                   {:symbol sym
                                                    :error-type :clj-reserved-word
                                                    :explanation (str "Reserved word: '" sym "'\n"
                                                                      "You are binding a clojure.core name in the let binding. Caution advised")}))
             :unresolved-function (fn [sym] (ex-info "Cannot resolve function" {:error-type :unresolved-function
                                                                                :explanation "Cannot resolve function"
                                                                                :symbol sym }))
             :not-implemented (fn [sym] (ex-info "Not implemented" {:error-type :not-implemented
                                                                   :explanation "This filter is not yet implemented."
                                                                   :symbol sym}))
             :invalid-parameter (fn [sym spec] (ex-info "Not a valid parameter" {:symbol sym
                                                                                :error-type :invalid-parameter
                                                                                :explanation (s/explain-str spec sym)
                                                                                :explanation-data (s/explain-data spec sym)}))
             :padded-graph-multiple-filterchains (fn [sym] (ex-info "Cannot label a multi-chain filtergraph"
                                                                   {:symbol sym
                                                                    :error-type :padded-graph-multiple-filterchains
                                                                    :explanation "Labels attach to exactly one filterchain; this expression produced multiple. Use compose to wire them, or label each chain separately."}))
             :padded-graph-empty-chain (fn [sym] (ex-info "Cannot label pads on an empty filterchain"
                                                         {:symbol sym
                                                          :error-type :padded-graph-empty-chain
                                                          :explanation "The expression inside this padded graph produced a filterchain with zero filters, so there's nothing to attach input/output pad labels to."}))
             :ambiguous-symbol (fn [sym] (ex-info (str "Ambiguous symbol reference: '" sym "'\n")
                                                 {:symbol sym
                                                  :error-type :ambiguous-symbol
                                                  :explanation "This symbol exists as both a local binding and a top-level definition. To resolve this ambiguity, please use a different name for either one of them."}))
             :chain-parallel-filtergraph (fn [sym] (ex-info "Cannot use a parallel filtergraph inside chain"
                                                           {:value       sym
                                                            :error-type  :chain-parallel-filtergraph
                                                            :explanation "chain requires linear filter sequences. A filtergraph with multiple chains represents parallel structure that cannot be flattened into a single chain. Use compose instead."}))
             :compose-unlabeled-chain (fn [graph] (ex-info "Compose requires boundary labels"
                                                          {:error-type :compose-unlabeled-chain
                                                           :chain-count (count (:chains graph))
                                                           :explanation "compose builds a parallel filtergraph. A multi-chain compose with no input or output labels has no defined connections between its chains. Use chain for sequential composition, or add input/output labels to wire each chain."}))
             :for-body-arity (fn [body] (ex-info "for expects exactly one body expression"
                                                {:value body
                                                 :body-count (count body)
                                                 :error-type :for-body-arity
                                                 :explanation "Bioscoop's for is aligned with Clojure and takes exactly one body expression."}))
             :arity-mismatch (fn [{:keys [fn expected got]}]
                               (ex-info "Arity mismatch" {:error-type :arity-mismatch
                                                          :explanation (str "Function expected " expected ", got " got "arguments")
                                                          :symbol fn}))
             :chain-multipad (fn [{:keys [chain-index filter-index filter-name inputs outputs explanation]}]
                               (ex-info (str "Invalid filterchain shape: " filter-name)
                                        {:error-type :chain-multipad
                                         :chain-index chain-index
                                         :filter-index filter-index
                                         :filter-name filter-name
                                         :inputs      inputs
                                         :outputs     outputs
                                         :explanation explanation}))
             :invalid-filter (fn [{:keys [filter-name status explanation]}]
                               (ex-info (str "Invalid filter: " filter-name)
                                        {:error-type :invalid-filter
                                         :filter-name filter-name
                                         :status      status
                                         :explanation explanation}))
             :padded-graph-label-count (fn [{:keys [chain-index filter-index filter-name side labels label-count pad-count explanation]}]
                                         (ex-info (str "Label count mismatch: " filter-name " " (name side))
                                                  {:error-type  :padded-graph-label-count
                                                   :chain-index  chain-index
                                                   :filter-index filter-index
                                                   :filter-name  filter-name
                                                   :side         side
                                                   :labels       labels
                                                   :label-count  label-count
                                                   :pad-count    pad-count
                                                   :explanation  explanation}))
             :padded-graph-label-placement (fn [{:keys [chain-index filter-index filter-name side labels explanation]}]
                                             (ex-info (str "Misplaced labels: " filter-name " " (name side))
                                                      {:error-type  :padded-graph-label-placement
                                                       :chain-index  chain-index
                                                       :filter-index filter-index
                                                       :filter-name  filter-name
                                                       :side         side
                                                       :labels       labels
                                                       :explanation  explanation}))
             :padded-graph-label-duplicate (fn [{:keys [label definitions explanation]}]
                                             (ex-info (str "Duplicate label: " label)
                                                      {:error-type  :padded-graph-label-duplicate
                                                       :label       label
                                                       :definitions definitions
                                                       :explanation explanation}))
             :padded-graph-label-fan-out   (fn [{:keys [label definition consumers explanation]}]
                                             (ex-info (str "Label consumed more than once: " label)
                                                      {:error-type  :padded-graph-label-fan-out
                                                       :label       label
                                                       :definition  definition
                                                       :consumers   consumers
                                                       :explanation explanation}))
             :padded-graph-label-media (fn [{:keys [label producer consumer explanation]}]
                                         (ex-info (str "Label media mismatch: " label)
                                                  {:error-type :padded-graph-label-media
                                                   :label       label
                                                   :producer    producer
                                                   :consumer    consumer
                                                   :explanation explanation}))})

(defn accumulate-error*
  ([env error]
   (accumulate-error* (make-filtergraph []) env error))
  ([return-val env error]
   (let [info (ex-data error)]
     (when-not (some #(= (ex-data %) info) @(:errors env))
       (log/warn (if *warn-verbose* info (:error-type info)))
       (swap! (:errors env) conj error)))
   return-val))

(defn accumulate-error
  ([env sym err-code]
   (accumulate-error* env ((err-code errors) sym)))
  ([return-val env sym err-code]
   (accumulate-error* return-val env ((err-code errors) sym)))
  ([return-val env sym spec err-code]
   (accumulate-error* return-val env ((err-code errors) sym spec))))

(defn error-processing [env]
  (when *debug-mode* (log/debug env))
  (case (count @(:errors env))    
    1 (ex-data (first @(:errors env)))
    (ex-data (first @(:errors env)))))

(defn collect-errors [env]
  (let [errors (atom [])]
    (postwalk (fn [node] (if (map? node)
                          (swap! errors conj @(:errors node))
                          node)) @env)
    @errors))

(def last-errors
  "Errors from the most recent compile-dsl call. Inspect at the REPL after a failed compilation."
  (atom []))
