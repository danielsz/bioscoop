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


(defn check-label-wiring
  "Reject labels with more than one producer, and produced labels with more
   than one consumer. Labels with no producer are source inputs and may be
   consumed any number of times."
  [sites env]
  (let [{:keys [producers consumers]} sites]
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
