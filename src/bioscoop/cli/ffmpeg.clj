(ns bioscoop.cli.ffmpeg
  "Same job as ffmpeg.args, minus clojure.tools.cli.

  Worth trying because of what the tools.cli version actually used the
  dependency FOR. Segmenting argv into global/input/output blocks, peeling
  a :stream_specifier off a flag, and knowing whether a given flag consumes
  a value were always hand-written - no CLI library has a notion of
  FFmpeg's `{[opts] -i url}...` grammar. What tools.cli contributed on top
  of that was: pairing a flag with its value, running a :parse-fn/:validate,
  and accumulating repeats into a vector. Each of those is a couple of
  lines of Clojure once you already have a resolved (option, specifier,
  value) triple in hand - which the hand-written walk produces regardless.

  Using tools.cli anyway meant rewriting every token to a synthetic
  double-dash spelling (its short-opt grammar is one character only, and
  FFmpeg's flags mostly aren't), generating a fresh spec table per segment
  so the rewritten names had somewhere to land, and splitting occurrences
  into two parallel code paths - one batched through parse-opts, one
  resolved by hand - purely because specifier'd options like -c:v can't be
  expressed as a static spec. None of that machinery is about FFmpeg; all
  of it is about satisfying tools.cli's shape. Here, every occurrence
  (specifier'd or not) is resolved the same way, in one pass, and the
  :options/:specified split becomes a plain reduce afterward instead of two
  different parsing mechanisms.

  Same public surface and return shape as ffmpeg.args: parse-args,
  parse-bitrate, group-specified. See that namespace's docstring for the
  full grammar writeup and the return shape - it's unchanged here."
  (:require [clojure.pprint :as pprint]
            [clojure.string :as str]))

;; ---------------------------------------------------------------------------
;; Value coercion helpers, used as :parse-fn entries in the tables below.

(defn- parse-int-value [s]
  (or (parse-long (str/trim s))
      (throw (ex-info (str "not an integer: " (pr-str s)) {:value s}))))

(defn- parse-decimal-value [s]
  (or (parse-double (str/trim s))
      (throw (ex-info (str "not a number: " (pr-str s)) {:value s}))))

(defn parse-bitrate
  "Coerces an FFmpeg-style bitrate/size value (\"192k\", \"6M\", \"1200000\")
  into a plain integer. k/K=1e3, m/M=1e6, g/G=1e9, with an optional
  trailing `i` for the binary variant (x1,024 etc), matching FFmpeg's own
  -b/-minrate/-maxrate/-bufsize syntax."
  [s]
  (let [[_ num suffix] (re-matches #"(?i)([0-9]+(?:\.[0-9]+)?)([kmg]i?)?" (str/trim s))]
    (when-not num
      (throw (ex-info (str "not a recognizable bitrate/size: " (pr-str s)) {:value s})))
    (let [n    (Double/parseDouble num)
          mult (when suffix
                 (case (str/lower-case suffix)
                   "k" 1e3, "ki" (* 1024.0 1)
                   "m" 1e6, "mi" (* 1024.0 1024)
                   "g" 1e9, "gi" (* 1024.0 1024 1024)))]
      (long (if mult (* n mult) n)))))

;; ---------------------------------------------------------------------------
;; Option tables - identical to ffmpeg.args. Never depended on tools.cli;
;; they're just data.

(def global-option-table
  {"y"                      {:id :overwrite?              :arg? false :desc "overwrite output files without asking"}
   "n"                      {:id :never-overwrite?         :arg? false :desc "never overwrite output files"}
   "stats"                  {:id :print-stats?             :arg? false :desc "print progress stats (default)"}
   "nostats"                {:id :no-stats?                :arg? false :desc "disable progress stats"}
   "hide_banner"            {:id :hide-banner?             :arg? false :desc "suppress the version/config banner"}
   "loglevel"               {:id :log-level                :arg? true  :desc "set logging level"}
   "v"                      {:id :log-level                :arg? true  :desc "alias for -loglevel"}
   "report"                 {:id :report?                  :arg? false :desc "dump a report file for this run"}
   "benchmark"              {:id :benchmark?               :arg? false :desc "print encoding benchmark info"}
   "benchmark_all"          {:id :benchmark-all?           :arg? false :desc "print benchmark info for each stage"}
   "progress"               {:id :progress-url             :arg? true  :desc "send progress info to this url"}
   "nostdin"                {:id :no-stdin?                :arg? false :desc "disable interaction on stdin"}
   "xerror"                 {:id :exit-on-error?           :arg? false :desc "exit on error"}
   "max_error_rate"         {:id :max-error-rate           :arg? true  :parse-fn parse-decimal-value :desc "max decode error rate before failing"}
   "filter_complex"         {:id :filter-complex           :arg? true  :desc "complex filtergraph"}
   "lavfi"                  {:id :filter-complex           :arg? true  :desc "alias for -filter_complex"}
   "filter_complex_threads" {:id :filter-complex-threads   :arg? true  :parse-fn parse-int-value :desc "threads for -filter_complex"}
   "filter_threads"         {:id :filter-threads           :arg? true  :parse-fn parse-int-value :desc "threads for simple per-stream filtering"}
   "cpuflags"               {:id :cpu-flags                :arg? true  :desc "override detected CPU flags"}
   "init_hw_device"         {:id :init-hw-device           :arg? true  :repeatable? true :desc "initialize a hardware device"}
   "filter_hw_device"       {:id :filter-hw-device         :arg? true  :desc "hardware device used by filters"}})

(def file-option-table
  {"f"                    {:id :format               :arg? true  :desc "container format"}
   "c"                    {:id :codec                :arg? true  :desc "codec (usually stream-specified, e.g. -c:v)"}
   "codec"                {:id :codec                :arg? true  :desc "alias for -c"}
   "b"                    {:id :bitrate              :arg? true  :parse-fn parse-bitrate :desc "bitrate (usually stream-specified, e.g. -b:v)"}
   "minrate"              {:id :min-bitrate          :arg? true  :parse-fn parse-bitrate :desc "minimum bitrate"}
   "maxrate"              {:id :max-bitrate          :arg? true  :parse-fn parse-bitrate :desc "maximum bitrate"}
   "bufsize"              {:id :buffer-size          :arg? true  :parse-fn parse-bitrate :desc "rate control buffer size"}
   "filter"               {:id :filter               :arg? true  :desc "per-stream filter (usually stream-specified, e.g. -filter:v)"}
   "vf"                   {:id :video-filter         :arg? true  :desc "shorthand for -filter:v"}
   "af"                   {:id :audio-filter         :arg? true  :desc "shorthand for -filter:a"}
   "disposition"          {:id :disposition          :arg? true  :desc "stream disposition flags"}
   "tag"                  {:id :tag                  :arg? true  :desc "codec tag/fourcc"}
   "profile"              {:id :profile              :arg? true  :desc "codec profile"}
   "level"                {:id :level                :arg? true  :desc "codec level"}
   "preset"               {:id :preset               :arg? true  :desc "encoder preset"}
   "bsf"                  {:id :bitstream-filter     :arg? true  :desc "bitstream filter(s)"}
   "frames"               {:id :frame-count          :arg? true  :parse-fn parse-int-value :desc "stop after this many frames"}
   "ss"                   {:id :seek                 :arg? true  :desc "seek position"}
   "to"                   {:id :seek-to              :arg? true  :desc "stop position (absolute)"}
   "t"                    {:id :duration             :arg? true  :desc "duration limit"}
   "itsoffset"            {:id :timestamp-offset     :arg? true  :desc "input timestamp offset"}
   "re"                   {:id :read-realtime?       :arg? false :desc "read input at native frame rate"}
   "stream_loop"          {:id :stream-loop          :arg? true  :parse-fn parse-int-value :desc "loop the input this many times (-1 = forever)"}
   "r"                    {:id :frame-rate           :arg? true  :desc "frame rate"}
   "s"                    {:id :frame-size           :arg? true  :desc "frame size, e.g. 1280x720"}
   "ar"                   {:id :audio-rate           :arg? true  :parse-fn parse-int-value :desc "audio sample rate"}
   "ac"                   {:id :audio-channels       :arg? true  :parse-fn parse-int-value :desc "number of audio channels"}
   "pix_fmt"              {:id :pixel-format         :arg? true  :desc "pixel format"}
   "aspect"               {:id :aspect-ratio         :arg? true  :desc "display aspect ratio"}
   "vn"                   {:id :no-video?            :arg? false :desc "drop all video streams"}
   "an"                   {:id :no-audio?            :arg? false :desc "drop all audio streams"}
   "sn"                   {:id :no-subtitle?         :arg? false :desc "drop all subtitle streams"}
   "dn"                   {:id :no-data?             :arg? false :desc "drop all data streams"}
   "shortest"             {:id :shortest?            :arg? false :desc "stop when the shortest input stream ends"}
   "vsync"                {:id :video-sync           :arg? true  :desc "video sync method (deprecated, see -fps_mode)"}
   "fps_mode"             {:id :fps-mode             :arg? true  :desc "video sync method"}
   "async"                {:id :audio-sync           :arg? true  :desc "audio sync method"}
   "map"                  {:id :map                  :arg? true  :repeatable? true :desc "select an input stream for this output"}
   "map_metadata"         {:id :map-metadata         :arg? true  :desc "copy metadata from this input/stream"}
   "map_chapters"         {:id :map-chapters         :arg? true  :parse-fn parse-int-value :desc "copy chapters from this input"}
   "metadata"             {:id :metadata             :arg? true  :repeatable? true :desc "set a metadata key=value (usually stream-specified)"}
   "movflags"             {:id :mov-flags            :arg? true  :desc "MOV/MP4 muxer flags"}
   "fflags"               {:id :format-flags         :arg? true  :desc "format flags"}
   "threads"              {:id :threads              :arg? true  :parse-fn parse-int-value :desc "decoding/encoding threads"}
   "crf"                  {:id :crf                  :arg? true  :parse-fn parse-decimal-value :desc "constant rate factor"}
   "qscale"               {:id :quality-scale        :arg? true  :parse-fn parse-decimal-value :desc "quantizer scale"}
   "q"                    {:id :quality-scale        :arg? true  :parse-fn parse-decimal-value :desc "alias for -qscale"}
   "g"                    {:id :gop-size             :arg? true  :parse-fn parse-int-value :desc "GOP size"}
   "bf"                   {:id :b-frames             :arg? true  :parse-fn parse-int-value :desc "max consecutive B-frames"}
   "max_muxing_queue_size" {:id :max-muxing-queue-size :arg? true  :parse-fn parse-int-value :desc "max packets buffered before muxing"}
   "copyts"               {:id :copy-timestamps?     :arg? false :desc "don't shift input timestamps"}
   "start_at_zero"        {:id :start-at-zero?       :arg? false :desc "shift timestamps to start at 0 (with -copyts)"}
   "ignore_unknown"       {:id :ignore-unknown?      :arg? false :desc "ignore unknown stream types instead of failing"}})

;; ---------------------------------------------------------------------------
;; Tokenizing a single flag - unchanged from ffmpeg.args; never touched tools.cli.

(def ^:private flag-re #"-([^:\s]+)(?::(.+))?")

(defn- resolve-entry [base]
  (or (get global-option-table base)
      (get file-option-table base)
      {:id (keyword base) :arg? true}))

(defn- option-scope [base]
  (if (contains? global-option-table base) :global :file))

(defn- boundary? [tok]
  (or (not (str/starts-with? tok "-")) (= tok "-")))

(defn- consume-flag [[tok & more]]
  (let [[_ base specifier] (re-matches flag-re tok)
        entry              (resolve-entry base)]
    (cond
      (not (:arg? entry))
      [{:base base :specifier specifier :entry entry :raw-flag tok :value nil} more]

      (seq more)
      (let [[value & rest-more] more]
        [{:base base :specifier specifier :entry entry :raw-flag tok :value value} rest-more])

      :else
      [{:base base :specifier specifier :entry entry :raw-flag tok :value nil
        :error (str "missing value for " tok)} nil])))

;; ---------------------------------------------------------------------------
;; Resolving occurrences. This is the part that shrinks: one function
;; replaces occurrence->spec-entry + rewrite-token + run-through-tools-cli +
;; resolve-specified from the tools.cli version, because there's no longer a
;; reason to treat specifier'd and non-specifier'd options differently until
;; the very last step (deciding where each value lands in the result map).

(defn- resolve-occurrence
  [{:keys [entry specifier raw-flag value]}]
  (let [{:keys [id arg? parse-fn validate repeatable?]} entry
        value (if arg? value true)]  ; a present boolean flag means true, not nil
    (try
      (let [coerced (if (and value parse-fn) (parse-fn value) value)]
        (if (and validate (not ((first validate) coerced)))
          {:option id :specifier specifier :value value :repeatable? repeatable?
           :error (str raw-flag ": " (second validate))}
          {:option id :specifier specifier :value coerced :repeatable? repeatable?}))
      (catch Exception e
        {:option id :specifier specifier :value value :repeatable? repeatable?
         :error (str raw-flag ": " (.getMessage e))}))))

(defn- occurrences->result
  ([occurrences] (occurrences->result occurrences nil))
  ([occurrences url]
   (let [missing-value (filter :error occurrences)   ; consume-flag already flagged these
         resolved      (map resolve-occurrence (remove :error occurrences))
         errored       (filter :error resolved)
         good          (remove :error resolved)
         specified     (filter :specifier good)
         plain         (remove :specifier good)
         options       (reduce (fn [m {:keys [option value repeatable?]}]
                                  (if repeatable?
                                    (update m option (fnil conj []) value)
                                    (assoc m option value)))
                                {} plain)]
     (cond-> {:options options
              :specified (mapv #(dissoc % :repeatable?) specified)
              :errors (vec (concat (map :error missing-value) (map :error errored)))}
       url (assoc :url url)))))

;; ---------------------------------------------------------------------------
;; Top-level walk - byte-for-byte the same algorithm as ffmpeg.args, since it
;; was already dependency-free: global options are pulled out by name
;; regardless of position, and -i / a bare url each flush the pending
;; file-scoped options into a new input or output entry.

(defn parse-args
  "See ffmpeg.args/parse-args - identical contract and return shape."
  [args]
  (loop [tokens     (seq args)
         pending    []
         global-occ []
         inputs     []
         outputs    []
         errors     []]
    (cond
      (empty? tokens)
      (let [global (occurrences->result global-occ)]
        {:global  global
         :inputs  inputs
         :outputs outputs
         :errors  (vec (concat errors (:errors global)
                                (mapcat :errors inputs) (mapcat :errors outputs)
                                (when (seq pending)
                                  [(str "trailing option(s) with no following input/output file: "
                                        (str/join " " (map :raw-flag pending)))])))})

      (= (first tokens) "-i")
      (if-let [url (second tokens)]
        (recur (drop 2 tokens) [] global-occ
               (conj inputs (occurrences->result pending url)) outputs errors)
        (recur (rest tokens) pending global-occ inputs outputs
               (conj errors "-i given with no following input url")))

      (boundary? (first tokens))
      (recur (rest tokens) [] global-occ inputs
             (conj outputs (occurrences->result pending (first tokens))) errors)

      :else
      (let [[occ rest-tokens] (consume-flag tokens)]
        (if (= (option-scope (:base occ)) :global)
          (recur rest-tokens pending (conj global-occ occ) inputs outputs errors)
          (recur rest-tokens (conj pending occ) global-occ inputs outputs errors))))))

;; ---------------------------------------------------------------------------
;; Convenience helpers.

(defn group-specified
  "See ffmpeg.args/group-specified - identical contract."
  [specified]
  (reduce (fn [acc {:keys [option specifier value]}] (assoc-in acc [option specifier] value))
          {} specified))

(defn global-usage
  "A plain-text summary of the recognized global options. tools.cli's
  :summary always renders a \"-x, --y\" two-column layout, which doesn't
  suit options that only ever have one, single-dash spelling - so this is
  arguably a better fit for FFmpeg's flags than what the dependency gave us,
  not just a replacement for it."
  []
  (str/join "\n"
            (for [[base {:keys [arg? desc]}] (sort-by key global-option-table)]
              (format "  -%-24s %s" (if arg? (str base " VALUE") base) (or desc "")))))

(defn -main [& args]
  (let [result (parse-args (vec args))]
    (pprint/pprint result)
    (when (seq (:errors result))
      (binding [*out* *err*]
        (println)
        (println "Errors:")
        (doseq [e (:errors result)] (println " -" e))))))
