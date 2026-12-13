(ns avoption-extract.core
  "Extract FFmpeg filter AVOption metadata into an EDN table.

   Run from tools/avoption-extractor:

       jolt run -m avoption-extract.core -- ../../resources/extracted/avfilter-12.8-avoptions.edn

   The libavfilter/libavutil shared libraries are declared in deps.edn."
  (:require [clojure.java.io :as io]
            [clojure.pprint :as pp]
            [jolt.ffi :as ffi]))

;;; C functions

(ffi/defcfn iterate-filters  "av_filter_iterate" [:pointer] :pointer)
(ffi/defcfn opt-next         "av_opt_next"       [:pointer :pointer] :pointer)
(ffi/defcfn avfilter-version "avfilter_version"  [] :uint)
(ffi/defcfn avutil-version   "avutil_version"    [] :uint)
(ffi/defcfn av-version-info  "av_version_info"   [] :string)

;;; C layouts (LP64)

(def ^:private avfilter-layout
  (ffi/layout [:struct [[:name        :pointer]
                        [:description :pointer]
                        [:inputs      :pointer]
                        [:outputs     :pointer]
                        [:priv-class  :pointer]
                        [:flags       :int]]]))

(def ^:private avoption-layout
  (ffi/layout [:struct [[:name        :pointer]
                        [:help        :pointer]
                        [:offset      :int]
                        [:type        :int]
                        [:default-val :int64]
                        [:min         :double]
                        [:max         :double]
                        [:flags       :int]
                        [:unit        :pointer]]]))

(defn- filter-field [f k type]
  (ffi/read f type (ffi/field-offset avfilter-layout k)))

(defn- option-field [o k type]
  (ffi/read o type (ffi/field-offset avoption-layout k)))

(defn- ptr->str [p]
  (when-not (ffi/null? p)
    (ffi/ptr->string p)))

;;; Enum and flag decoding

(def ^:private type-map
  {1  :flags
   2  :int
   3  :int64
   4  :double
   5  :float
   6  :string
   7  :rational
   8  :binary
   9  :dict
   10 :uint64
   11 :const
   12 :image-size
   13 :pixel-format
   14 :sample-format
   15 :video-rate
   16 :duration
   17 :color
   18 :bool
   19 :channel-layout
   20 :uint})

(def ^:private array-bit (bit-shift-left 1 16))

(def ^:private flag-bits
  [[1      :encoding]
   [2      :decoding]
   [8      :audio]
   [16     :video]
   [32     :subtitle]
   [64     :export]
   [128    :readonly]
   [256    :bitstream-filter]
   [32768  :runtime]
   [65536  :filtering]
   [131072 :deprecated]
   [262144 :child-consts]])

(defn- option-type [o]
  (let [t (option-field o :type :int)]
    [(get type-map (bit-and t 0xffff) :unknown)
     (pos? (bit-and t array-bit))]))

(defn- option-flags [o]
  (let [n (option-field o :flags :int)]
    (into (sorted-set)
          (keep (fn [[bit kw]]
                  (when (pos? (bit-and n bit)) kw)))
          flag-bits)))

(def ^:private numeric-types
  #{:flags :int :int64 :double :float :uint64 :duration :bool
    :pixel-format :sample-format :uint})

(defn- clean-number
  "Render integral doubles as longs; keep fractional or out-of-range doubles
   as doubles (min/max uses DBL_MAX for unbounded values)."
  [d]
  (if (and (<= -9.0E18 d) (<= d 9.0E18)
           (== d (double (long d))))
    (long d)
    d))

(defn- option-default [o base array?]
  (when-not array?
    (let [off (ffi/field-offset avoption-layout :default-val)]
      (cond
        (= base :string)
        (ptr->str (ffi/read o :pointer off))

        (contains? #{:int :bool :flags :uint :pixel-format :sample-format
                     :int64 :uint64 :duration}
                   base)
        (ffi/read o :int64 off)

        (contains? #{:double :float} base)
        (let [d (ffi/read o :double off)]
          (when-not (not= d d)        ; omit NaN defaults
            (clean-number d)))

        (= base :rational)
        ;; RATIONAL defaults are doubles; NaN means "unset/measured".
        (let [d (ffi/read o :double off)]
          (when-not (not= d d)
            (clean-number d)))

        (= base :video-rate)
        ;; VIDEO_RATE defaults are stored as rate strings ("25", "30000/1001").
        (ptr->str (ffi/read o :pointer off))

        :else nil))))

(defn- option-entry [o]
  (let [[base array?] (option-type o)
        help          (ptr->str (option-field o :help :pointer))
        unit          (ptr->str (option-field o :unit :pointer))
        default       (option-default o base array?)]
    (when-not (= base :const)
      (cond-> {:type  base
               :help  (or help "")
               :flags (option-flags o)}
        (not (nil? default)) (assoc :default default)
        (contains? numeric-types base) (assoc :min (clean-number (option-field o :min :double))
                                              :max (clean-number (option-field o :max :double)))
        (not (nil? unit)) (assoc :unit unit)
        array? (assoc :array? true)))))

;;; Extraction

(defn- class-options
  "Enumerate AVOptions for an AVClass, passing a double pointer as required by
   av_opt_next."
  [cls]
  (if (ffi/null? cls)
    (sorted-map)
    (ffi/with-out [cell :pointer]
      (ffi/write cell :pointer cls)
      (loop [prev ffi/null
             out  (sorted-map)]
        (let [o (opt-next cell prev)]
          (if (ffi/null? o)
            out
            (let [name  (ptr->str (option-field o :name :pointer))
                  entry (option-entry o)]
              (recur o (if entry (assoc out name entry) out)))))))))

(defn extract
  "Return {filter-name {option-name {:type ... :help ... :flags ...}}}."
  []
  (ffi/with-out [opaque :pointer]
    (ffi/write opaque :pointer ffi/null)
    (loop [f   (iterate-filters opaque)
           out (sorted-map)]
      (if (ffi/null? f)
        out
        (recur (iterate-filters opaque)
               (assoc out
                      (ptr->str (filter-field f :name :pointer))
                      (class-options (filter-field f :priv-class :pointer))))))))

(defn- version-parts [v]
  [(bit-shift-right v 16)
   (bit-and (bit-shift-right v 8) 0xff)
   (bit-and v 0xff)])

(defn table []
  (let [filters             (extract)
        avf                 (avfilter-version)
        avu                 (avutil-version)
        [amaj amin amic]    (version-parts avu)
        [fmaj fmin fmic]    (version-parts avf)]
    {:avutil-version         avu
     :avutil-version-string  (str amaj "." amin "." amic)
     :avfilter-version       avf
     :avfilter-version-string (str fmaj "." fmin "." fmic)
     :ffmpeg-version         (av-version-info)
     :filter-count           (count filters)
     :option-count           (reduce + 0 (map count (vals filters)))
     :filters                filters}))

(defn -main [& [out]]
  (let [data              (table)
        [major minor _]   (version-parts (:avfilter-version data))
        out               (or out (str "../../resources/extracted/avfilter-"
                                       major "." minor "-avoptions.edn"))
        file              (io/file out)]
    (io/make-parents file)
    (spit file (with-out-str (pp/pprint data)))
    (println "wrote" out
             "(" (:filter-count data) "filters,"
             (:option-count data) "options)")))
