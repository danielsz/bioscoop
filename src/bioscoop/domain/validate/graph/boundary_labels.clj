(ns bioscoop.domain.validate.graph.boundary-labels
  "Labels belong to the boundary of a chain: absent, or one per boundary pad.

   Count rule (exact-if-any): at a chain boundary, zero labels or exactly one
   label per pad. Partial and excess label lists are rejected with
   :padded-graph-label-count. Applied only to the first filter's inputs and
   the last filter's outputs.

     Valid:   [a][b]overlay[out]        ; 2 labels, 2 input pads
     Invalid: [a]overlay[out]           ; 1 label, 2 input pads
     Invalid: [a][b][c]overlay[out]     ; 3 labels, 2 input pads
     Valid:   [in]split[x][y]           ; 2 labels, 2 output pads
     Invalid: [in]split[x]              ; 1 label, 2 output pads
     Invalid: [in]color[out]            ; color has no input pad

   Placement rule: labels are only for chain boundaries. Labels on internal
   chain sides (first filter's outputs, last filter's inputs) or on interior
   filters are rejected with :padded-graph-label-placement. Mid-chain labels
   are legal FFmpeg but not expressible as a Bioscoop chain, so the examples
   are in DSL form:

     Valid:   [[\"in\"] (chain (scale 1920 1080) (crop \"220\")) [\"out\"]]
     Invalid: (chain (scale 1920 1080) [[\"mid\"] (crop \"220\") [\"out\"]])
              ; mid lands on the last filter's input, which is internal
     Invalid: (chain [[\"in\"] (scale 1920 1080) [\"mid\"]] (crop \"220\"))
              ; mid lands on the first filter's output, which is internal

   A single-filter chain may label both boundaries; that is the only place
   the two boundary checks coincide.

     Valid:   [\"in\"] (crop \"220\") [\"out\"]"
  (:require [bioscoop.error-handling :refer [accumulate-error]]
            [bioscoop.domain.records :refer [get-input-labels get-output-labels]]))

;;; padded graphs

(defn- labels-of [entry side]
  (let [filter (:filter entry)]
    (case side
      :input  (get-input-labels filter)
      :output (get-output-labels filter))))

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

(defn check-boundary-labels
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
