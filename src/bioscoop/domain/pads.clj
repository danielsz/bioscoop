(ns bioscoop.domain.pads
  "Pad signatures derived from the generated libavfilter table.

   Facts live in resources/pads/avfilter-<major>.<minor>.edn.
   This namespace adds the hand-written rules for option-dependent pads.

   A resolved signature is

           {:filter-name \"overlay\"
            :inputs      [{:name \"main\"    :media :video} ;; input pad 0
                          {:name \"overlay\" :media :video}] ;; input pad 1
            :outputs     [{:name \"default\" :media :video}]} ;; output pad 0

   A known filter whose pads cannot be resolved is

           {:filter-name \"channelsplit\" :status :unmodeled-dynamic}

   An unknown filter throws ex-info: the generated table and the code
   disagree (stale table, version mismatch, or a rule/name bug)."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]))

;;; Table loading

(def ^:private table-resource
  "Classpath resource of the generated pad table."
  "pads/avfilter-12.8.edn")

(defn- load-table
  "Read and parse the EDN pad table at `resource`.

  Throws ex-info if the resource is not on the classpath."
  [resource]
  (if-let [r (io/resource resource)]
    (edn/read-string (slurp r))
    (throw (ex-info "Pad table not found on classpath"
                    {:resource resource}))))

(def ^:private table
  "The generated pad table, loaded once at namespace init."
  (load-table table-resource))

;;; Small helpers

(defn- pad
  "One pad map. `name` defaults to \"default\".

  The :pre check restricts :media to the AVMediaType values a filter pad
  can have."
  ([media] (pad media "default"))
  ([media name]
   {:pre [(contains? #{:video :audio :data :subtitle :attachment :unknown} media)]}
   {:name name :media media}))

(defn- opt
  "Read option `k` from `options`, a filter instance's argument map
  (the :args field of a Filter), e.g.
  {:bioscoop.domain.specs.split/outputs 5}.

  Keys are qualified by spec-aware-namespace-map, so compare on (name ak).
  Returns `default` when absent; a present 0 or false is preserved.

  (opt {:bioscoop.domain.specs.split/outputs 5} :outputs 2) ; => 5
  (opt nil :outputs 2)                                     ; => 2"
  [options k default]
  (let [kname (name k)]
    (if-let [[_ v] (first (filter (fn [[ak _]] (= (name ak) kname)) options))]
      v
      default)))

(defn- repeat-pads
  "N pads with the same name/media."
  ([n media] (repeat-pads n media "default"))
  ([n media name]
   (mapv (fn [_] (pad media name)) (range n))))

(defn- dynamic-inputs?
  "True when the table marks the filter as having option-dependent inputs."
  [entry]
  (contains? (:flags entry) :dynamic-inputs))

(defn- dynamic-outputs?
  "True when the table marks the filter as having option-dependent outputs."
  [entry]
  (contains? (:flags entry) :dynamic-outputs))

(defn- unmodeled?
  "True when a dynamic side has no static pads to fall back on."
  [entry]
  (or (and (dynamic-inputs? entry)  (empty? (:inputs entry)))
      (and (dynamic-outputs? entry) (empty? (:outputs entry)))))

;;; Dynamic rules
;;
;; Defaults are FFmpeg's, from `ffmpeg -h filter=<name>`.
;; (AVOption extraction will replace these later.)

(defn- split-rule
  "Rule for split/asplit: `outputs` pads of `media` (FFmpeg default 2)."
  [media]
  (fn [entry options]
    {:inputs  (:inputs entry)
     :outputs (repeat-pads (opt options :outputs 2) media)}))

(defn- select-rule
  "Rule for select/aselect: `outputs` pads of `media` (FFmpeg default 1)."
  [media]
  (fn [entry options]
    {:inputs  (:inputs entry)
     :outputs (repeat-pads (opt options :outputs 1) media)}))

(defn- stack-rule
  "Rule for hstack/vstack/xstack: `inputs` video pads (FFmpeg default 2)."
  [entry options]
  {:inputs  (repeat-pads (opt options :inputs 2) :video)
   :outputs (:outputs entry)})

(defn- concat-inputs
  "Input pads for concat: segment-major, video(s) then audio(s) per segment."
  [n v a]
  (vec (for [_ (range n)
             [media cnt] [[:video v] [:audio a]]
             _ (range cnt)]
         (pad media))))

(defn- concat-rule
  "Rule for concat: n segments of v video and a audio streams.

  Inputs are segment-major (video(s) then audio(s)); outputs are v video pads
  followed by a audio pads. FFmpeg defaults: n=2, v=1, a=0."
  [entry options]
  (let [n (opt options :n 2)
        v (opt options :v 1)
        a (opt options :a 0)]
    {:inputs  (concat-inputs n v a)
     :outputs (into (repeat-pads v :video)
                    (repeat-pads a :audio))}))

(defn- amix-rule
  "Rule for amix: `inputs` audio pads (FFmpeg default 2)."
  [entry options]
  {:inputs  (repeat-pads (opt options :inputs 2) :audio)
   :outputs (:outputs entry)})

(defn- afir-rule
  "Rule for afir: one main audio input plus `nbirs` IR inputs
  (FFmpeg default 1)."
  [entry options]
  {:inputs  (repeat-pads (inc (opt options :nbirs 1)) :audio)
   :outputs (:outputs entry)})

(def ^:private rules
  "Per-filter rules for option-dependent pad counts.

  A rule receives the table entry and the filter's argument map, and returns
  {:inputs [...] :outputs [...]}."
  {"split"   (split-rule :video)
   "asplit"  (split-rule :audio)
   "select"  (select-rule :video)
   "aselect" (select-rule :audio)
   "concat"  concat-rule
   "amix"    amix-rule
   "hstack"  stack-rule
   "vstack"  stack-rule
   "xstack"  stack-rule
   "afir"    afir-rule})

;;; Resolution

(defn signature
  "Resolve the pad signature of an FFmpeg filter instance.

  The optional keyword arguments may be given as key/value pairs or as a map:

      (signature \"scale\" nil :diagnostic? true)
      (signature \"scale\" nil {:diagnostic? true})

  With :diagnostic? true, resolved results also carry :resolved-by
  (:table or :dynamic-rule).

  A resolved result is

      {:filter-name ... :inputs [...] :outputs [...]}

  A known but unmodeled dynamic filter,

      {:filter-name ... :status :unmodeled-dynamic}

 An unknown filter returns

     {:filter-name ... :status :unknown-filter :table-resource ...}
  "
  [filter-name options & {:keys [diagnostic?]}]
  (let [entry (get (:filters table) filter-name)]
    (cond
      (nil? entry) {:filter-name    filter-name
                    :status         :unknown-filter
                    :table-resource table-resource
                    :explanation "Unknown filter"} ;; should be caught by bioscoop.resolve/resolve-function

      (rules filter-name)
      (cond-> (assoc ((rules filter-name) entry options)
                     :filter-name filter-name)
        diagnostic? (assoc :resolved-by :dynamic-rule))

      (unmodeled? entry)
      {:filter-name filter-name
       :status      :unmodeled-dynamic
       :explanation "Cannot validate filter: its pad count is option-dependent and unmodeled"}

      :else
      (cond-> {:filter-name filter-name
               :inputs      (:inputs entry)
               :outputs     (:outputs entry)}
        diagnostic? (assoc :resolved-by :table)))))
