(ns bioscoop.dsl
  (:require [instaparse.core :as insta]
            [clojure.string :as str]
            [bioscoop.domain.records :refer [make-filtergraph make-filterchain compose-filtergraphs with-input-labels with-output-labels ->Lambda]]
            [bioscoop.domain.validate :refer [validate]]
            [bioscoop.parse :refer [dsl-parser]]
            [bioscoop.env :refer [make-env env-put]]
            [bioscoop.resolve :refer [resolve-function reserved-word-type resolve-symbol reserved-word?]]
            [bioscoop.error-handling :refer [accumulate-error last-errors]]
            [bioscoop.trace :refer [trace>]]
            [bioscoop.dsl-helpers :as helper :refer [promote-to-filtergraph promote-to-filterchain]])
  (:import [bioscoop.domain.records Lambda]))

(declare transform-ast compile-dsl)

(defmulti transform-ast* (fn [node env] (first node)))

(defmethod transform-ast* :program [[_ & expressions] env]
  (let [defgraph-exprs (filter #(= :graph-definition (first %)) expressions)
        defn-exprs (filter #(= :function-definition (first %)) expressions)
        regular-exprs (remove #(contains? #{:graph-definition :function-definition} (first %)) expressions)
        compute-graphs (fn [env name body]
                         (if (reserved-word? name)
                           (do (accumulate-error env name :reserved-word)
                               env)
                           (env-put env name body)))
        env (reduce (fn [acc-env [_ [_ name-str] & body]]
                      (compute-graphs acc-env name-str (transform-ast (into [:program] body) acc-env))) env defgraph-exprs)
        compute-fn (fn [env name lambda]
                     (if (reserved-word? name)
                       (do (accumulate-error env name :reserved-word) env)
                       (env-put env name lambda)))
        env (reduce (fn [acc-env [_ [_ name-str] params-node & body]]
                      (compute-fn acc-env name-str
                                  (->Lambda (mapv second (rest params-node)) body acc-env name-str)))
                    env defn-exprs)]
    (->> regular-exprs
         (mapv #(transform-ast % env))
         (mapv #(promote-to-filtergraph % env))
         (apply compose-filtergraphs))))


(defmethod transform-ast* :compose [[_ & content] env]
  (let [children (->> (rest content)
                    (mapv #(transform-ast % env))
                    (mapv #(promote-to-filtergraph % env)))]
    (-> (apply compose-filtergraphs children)
       (helper/validate-compose env))))


(defmethod transform-ast* :padded-graph [[_ & body] env]
  (let [{:keys [input expr output]} (helper/padded-graph-partition body)
        filtergraph (-> (transform-ast expr env)
                        (promote-to-filtergraph env))
        f (fn [filters]
            (make-filtergraph
             [(make-filterchain
               (-> filters
                   (update 0 with-input-labels
                           (vec (mapcat (fn [node]
                                          (let [v (transform-ast node env)]
                                            (if (sequential? v) v [v])))
                                        input)))
                   (update (dec (count filters)) with-output-labels
                           (vec (mapcat (fn [node]
                                          (let [v (transform-ast node env)]
                                            (if (sequential? v) v [v])))
                                        output)))))]))]
    (cond
      (empty? (:chains filtergraph)) filtergraph
      (= 1 (count (:chains filtergraph))) (let [filters (:filters (first (:chains filtergraph)))]
                                            (if (seq filters)
                                              (f filters)
                                              (accumulate-error env filtergraph :padded-graph-empty-chain)))
      :else (accumulate-error env filtergraph :padded-graph-multiple-filterchains))))

(defmethod transform-ast* :let-binding [[_ & content] env]
  (let [bindings (take-while #(= :binding (first %)) content)
        body (drop (count bindings) content)
        new-env (reduce (fn [acc-env [_ [_ sym-name] expr]]
                          (when-let [reserved-type (reserved-word-type sym-name)]
                            (case reserved-type
                              :clojure-core (accumulate-error acc-env sym-name :clj-reserved-word)
                              :built-in (accumulate-error acc-env sym-name :reserved-word)
                              nil))
                          (env-put acc-env sym-name (transform-ast expr acc-env)))
                        (make-env env)
                        bindings)
        transformed-body (mapv #(transform-ast % new-env) body)]
    (last transformed-body)))

(defmethod transform-ast* :binding [[_ sym expr] env]
  [(transform-ast sym env) (transform-ast expr env)])

(defmethod transform-ast* :lambda [[_ params-node & body] env]
  (->Lambda (mapv second (rest params-node)) body env nil))

(defn- apply-lambda [{:keys [params body closure-env fn-name] :as lambda} args env]
  (if (not= (count params) (count args))
    (accumulate-error env {:fn fn-name :expected (count params) :got (count args)} :arity-mismatch)
    (let [call-env (as-> closure-env e
                     (if fn-name (env-put e fn-name lambda) e)
                     (reduce (fn [e [p v]] (env-put e p v)) e (zipmap params args)))]
      (transform-ast (into [:program] body) call-env))))

(defn- apply-resolved
  [op args env]
  (cond
    (instance? Lambda op)
    (apply-lambda op args env)

    (fn? op)
    (apply op args)

    :else
    (let [resolved (resolve-function op env)]
      (if (seq args) (resolved args env) (resolved nil env)))))

(defmethod transform-ast* :list [[_ op & args] env]
  (let [transformed-op (transform-ast op env)
        transformed-args (mapv #(transform-ast % env) args)]
    (case transformed-op
      "chain" (make-filterchain (vec (mapcat #(promote-to-filterchain % env) transformed-args)))
      "if" (if (first transformed-args) (second transformed-args) (nth transformed-args 2 nil))
      "when" (if (first transformed-args) (second transformed-args) (make-filtergraph []))
      "dispatch" (let [[op args-val] transformed-args
                       call-args (if (seq args-val) [args-val] [])]
                   (apply-resolved op call-args env))
      "eval" (if (every? string? transformed-args)
               (compile-dsl (apply str transformed-args) (make-env env))
               (make-filtergraph []))
      (apply-resolved transformed-op transformed-args env))))

(defmethod transform-ast* :map [[_ kw v :as m] env]
  (let [xs (map #(transform-ast % env) (rest m))]
    (into {} (map vec (partition 2 xs)))))

(defmethod transform-ast* :for-binding [[_ [_ sym-name] range-node & body] env]
  (let [xs (transform-ast range-node env)]
    (when (not= (count body) 1) (accumulate-error env body :for-body-arity))
    (vec (for [x xs
               :let [loop-env (env-put env sym-name x)]]
           (transform-ast (first body) loop-env)))))

(defmethod transform-ast* :symbol [[_ sym] env]
  (resolve-symbol sym env))

(defmethod transform-ast* :keyword [[_ kw] env]
  (keyword kw))

(defmethod transform-ast* :string [[_ s] env]
  s)

(defmethod transform-ast* :label [[_ content] env]
  (if (string? content)
    content
    (transform-ast content env)))

(defmethod transform-ast* :number [[_ n] env]
  (if (str/includes? n ".")
    (Double/parseDouble n)
    (Long/parseLong n)))

(defmethod transform-ast* :boolean [[_ b] env]
  (parse-boolean b))


(defn transform-ast [node env]
  (trace> node env (transform-ast* node env)))

(defn run-ast [program-ast env]
  (let [result (transform-ast program-ast env)]
    (validate result env)
    (reset! last-errors @(:errors env))
    result))

(defn compile-dsl
  ([dsl-code]
   (compile-dsl dsl-code (make-env)))
  ([dsl-code env]
   (let [ast (dsl-parser dsl-code)]
     (if (insta/failure? ast)
       (throw (ex-info "Parse error" {:error ast}))
       (run-ast ast env)))))

