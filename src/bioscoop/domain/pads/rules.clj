(ns bioscoop.domain.pads.rules
  "This namespace adds the hand-written rules for option-dependent pads")

;;; Dynamic rules
;;
;; Defaults are FFmpeg's, from `ffmpeg -h filter=<name>`.
;; (AVOption extraction will replace these later.)

;; helpers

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

(defn- pad
  "One pad map. `name` defaults to \"default\".

  The :pre check restricts :media to the AVMediaType values a filter pad
  can have."
  ([media] (pad media "default"))
  ([media name]
   {:pre [(contains? #{:video :audio :data :subtitle :attachment :unknown} media)]}
   {:name name :media media}))

(defn- repeat-pads
  "N pads with the same name/media."
  ([n media] (repeat-pads n media "default"))
  ([n media name]
   (mapv (fn [_] (pad media name)) (range n))))


;;;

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

(def rules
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
