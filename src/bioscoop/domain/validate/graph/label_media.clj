(ns bioscoop.domain.validate.graph.label-media
  (:require [bioscoop.error-handling :refer [accumulate-error]]))

(defn- known? [media] (and media (not= :unknown media)))

(defn check-label-media
  [sites env]
  (let [{:keys [producers consumers]} sites]
    (doseq [[label definitions] (sort-by key producers)
            :when (= 1 (count definitions))
            :let  [producer (first definitions)]
            :when (known? (:media producer))
            consumer (get consumers label)
            :when (known? (:media consumer))
            :when (not= (:media producer) (:media consumer))]
      (accumulate-error
       env
       {:label       label
        :producer    producer
        :consumer    consumer
        :explanation (str "label [" label "] is produced by a "
                          (name (:media producer)) " pad but consumed by a "
                          (name (:media consumer)) " pad")}
       :padded-graph-label-media))))
