(ns bioscoop.domain.validate.graph.label-wiring
  "Cross-chain label wiring.

   A label is produced by at most one output pad, and a produced label feeds
   at most one filter input. A produced label with no consumer is a graph
   output. Labels with no producer are source inputs and may feed any number
   of chains.

     Valid:               [0:v]scale=32:32[x];[x]hflip[out]
     Invalid (fan-out):   [0:v]scale=32:32[x];[x]hflip[a];[x]vflip[b]
     Valid (split):       [0:v]split=2[x][y];[x]hflip[a];[y]vflip[b]
     Graph output:        [0:v]scale=32:32[out]
     Invalid (duplicate): [0:v]scale=32:32[x];[0:v]scale=16:16[x];[x]hflip[out]"
  (:require [bioscoop.error-handling :refer [accumulate-error]]))

(defn- add-sites [acc kind labels site]
  (reduce (fn [acc [pad-index label]]
            (update-in acc [kind label] (fnil conj [])
                       (assoc site :pad-index pad-index)))
          acc
          (map-indexed vector labels)))

(defn- collect-label-sites
  "Boundary labels only: first-filter inputs and last-filter outputs."
  [graph]
  (reduce
   (fn [acc [chain-index chain]]
     (let [filters (:filters chain)
           n       (count filters)
           first-f (first filters)
           last-f  (last filters)]
       (cond-> acc
         first-f (add-sites :consumers (:input-labels first-f)
                            {:chain-index chain-index :filter-index 0
                             :filter-name (:name first-f)})
         (pos? n) (add-sites :producers (:output-labels last-f)
                             {:chain-index chain-index :filter-index (dec n)
                              :filter-name (:name last-f)}))))
   {:producers {} :consumers {}}
   (map-indexed vector (:chains graph))))

(defn check-label-wiring
  "Reject labels with more than one producer, and produced labels with more
   than one consumer. Labels with no producer are source inputs and may be
   consumed any number of times."
  [graph env]
  (let [{:keys [producers consumers]} (collect-label-sites graph)]
    (doseq [[label definitions] (sort-by key producers)]
      (let [uses (get consumers label)]
        (if (> (count definitions) 1)
          (accumulate-error
           env
           {:label       label
            :definitions definitions
            :explanation (str "label [" label "] is defined by "
                              (count definitions)
                              " output pads; a label must have exactly one producer")}
           :padded-graph-label-duplicate)
          (when (> (count uses) 1)
            (accumulate-error
             env
             {:label       label
              :definition  (first definitions)
              :consumers   uses
              :explanation (str "label [" label "] is consumed by "
                                (count uses)
                                " input pads but produced once; insert split (or asplit) to fan out")}
             :padded-graph-label-fan-out)))))))
