(ns bioscoop.domain.validate.chain.shape
  "A filterchain is only expressible without implicit wiring if it is linear.

   Single filter: unrestricted, because there is no implicit link between
   filters to wire.

     Valid:   (chain (overlay))
     Valid:   (chain (split))
     Valid:   (chain (color))

   Two or more filters: the first filter must have exactly one output, the
   last exactly one input, and every interior filter exactly one input and
   one output. Otherwise :chain-multipad is reported, with :chain-index,
   :filter-index, :filter-name, :inputs, :outputs, and an :explanation
   suggesting compose.

     Valid:   (chain (overlay) (scale 1920 1080))
              ; multi-input first is fine; only its output count matters
     Valid:   (chain (overlay) (split))
              ; multi-pad ends are fine as long as each side is one link
     Valid:   (chain (overlay) (scale 1920 1080) (crop \"220\"))

     Invalid: (chain (split) (scale 1920 1080))
              ; first filter has 2 outputs
     Invalid: (chain (scale 1920 1080) (overlay))
              ; last filter has 2 inputs
     Invalid: (chain (scale 1920 1080) (hstack) (crop \"220\"))
              ; interior filter has 2 inputs
     Invalid: (chain (scale 1920 1080) (split) (crop \"220\"))
              ; interior filter has 2 outputs"
  (:require [bioscoop.error-handling :refer [accumulate-error]]))

;;; Chain shape

(defn- pad-counts [signature]
  [(count (:inputs signature)) (count (:outputs signature))])

(defn check-shape
  "Check the first/last/interior shape of a fully resolved chain."
  [chain-index resolved env]
  (let [n (count resolved)
        last-index (dec n)]
    (when (> n 1)
      (let [first-entry (first resolved)
            last-entry  (last resolved)]

        (let [[ins outs] (pad-counts (:signature first-entry))]
          (when (not= 1 outs)
            (accumulate-error
             env
             {:chain-index chain-index
              :filter-index 0
              :filter-name (:name (:filter first-entry))
              :inputs      ins
              :outputs     outs
              :explanation "filter at index 0 must have exactly one output; use compose to wire multiple outputs"}
             :chain-multipad)))
        (let [[ins outs] (pad-counts (:signature last-entry))]
          (when (not= 1 ins)
            (accumulate-error
             env
             {:chain-index chain-index
              :filter-index last-index
              :filter-name (:name (:filter last-entry))
              :inputs      ins
              :outputs     outs
              :explanation (str "filter at index " last-index
                                     " must have exactly one input; use compose to wire multiple inputs")}
             :chain-multipad)))

        (doseq [[i entry] (map-indexed vector resolved)
                :when (and (pos? i) (< i last-index))]
          (let [[ins outs] (pad-counts (:signature entry))]
            (when (or (not= 1 ins) (not= 1 outs))
              (accumulate-error
               env
               {:chain-index chain-index
                :filter-index i
                :filter-name (:name (:filter entry))
                :inputs      ins
                :outputs     outs
                :explanation (str "filter at index " i
                                       " must have exactly one input and one output; use compose for multi-pad filters")}
               :chain-multipad))))))))
