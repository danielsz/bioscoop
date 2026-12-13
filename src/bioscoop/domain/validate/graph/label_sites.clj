(ns bioscoop.domain.validate.graph.label-sites
  "The label graph: boundary labels paired with their pad media.

   Producers are labels on the last filter's outputs; consumers are labels on
   the first filter's inputs. Each site is

            {:chain-index :filter-index :filter-name :pad-index :media}

   Labels only exist at those boundaries; interior labels are reported by
    boundary-labels and never reach this pass.")

(defn- add-sites
  [acc kind labels pads site]
  (reduce (fn [acc [pad-index label]]
            (let [pad (get pads pad-index)]
              (update-in acc [kind label] (fnil conj [])
                         (assoc site
                                :pad-index pad-index
                                :media     (:media pad)))))
          acc
          (map-indexed vector labels)))

(defn collect
  "Collect boundary label sites from `resolved`, a vector aligned with the
   graph's chains. Each element is either nil (a non-FilterChain) or a vector
   of resolved entries {:filter f :signature sig}.

    Returns

            {:producers {label [site ...]}
             :consumers {label [site ...]}}"
  [resolved]
  (reduce
   (fn [acc [chain-index entries]]
     (let [n           (count entries)
           first-entry (first entries)
           last-entry  (last entries)]
       (cond-> acc
         (seq entries)
         (add-sites :consumers
                    (:input-labels (:filter first-entry))
                    (:inputs (:signature first-entry))
                    {:chain-index chain-index
                     :filter-index 0
                     :filter-name  (:name (:filter first-entry))})

         (seq entries)
         (add-sites :producers
                    (:output-labels (:filter last-entry))
                    (:outputs (:signature last-entry))
                    {:chain-index chain-index
                     :filter-index (dec n)
                     :filter-name  (:name (:filter last-entry))}))))
   {:producers {} :consumers {}}
   (map-indexed vector resolved)))
