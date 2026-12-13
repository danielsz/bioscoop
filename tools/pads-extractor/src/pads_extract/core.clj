(ns pads-extract.core
  "Extract FFmpeg libavfilter pad metadata into an EDN table.

  Run from tools/pads-extractor:

      jolt run -m pads-extract.core -- ../../resources/extracted/avfilter-12.8-pads.edn

  The libavfilter/libavutil shared libraries are declared in deps.edn."
  (:require [clojure.java.io :as io]
            [clojure.pprint :as pp]
            [jolt.ffi :as ffi]))

;;; C functions

(ffi/defcfn iterate-filters  "av_filter_iterate"         [:pointer] :pointer)
(ffi/defcfn pad-count        "avfilter_filter_pad_count" [:pointer :int] :uint)
(ffi/defcfn pad-name         "avfilter_pad_get_name"     [:pointer :int] :string)
(ffi/defcfn pad-type         "avfilter_pad_get_type"     [:pointer :int] :int)
(ffi/defcfn avfilter-version "avfilter_version"          [] :uint)
(ffi/defcfn av-version-info  "av_version_info"           [] :string)

;;; AVFilter layout (LP64)

(def ^:private avfilter-layout
  (ffi/layout [:struct [[:name        :pointer]
                        [:description :pointer]
                        [:inputs      :pointer]
                        [:outputs     :pointer]
                        [:priv-class  :pointer]
                        [:flags       :int]]]))

(defn- field
  "Read field `k` of the AVFilter at pointer `f` as `type`."
  [f k type]
  (ffi/read f type (ffi/field-offset avfilter-layout k)))

;;; Decoding

(def ^:private media-types
  {-1 :unknown 0 :video 1 :audio 2 :data 3 :subtitle 4 :attachment})

(def ^:private flag-bits
  [[1      :dynamic-inputs]
   [2      :dynamic-outputs]
   [4      :slice-threads]
   [8      :metadata-only]
   [65536  :support-timeline-generic]
   [131072 :support-timeline-internal]])

(defn- filter-flags [f]
  (let [n (field f :flags :int)]
    (into (sorted-set)
          (keep (fn [[bit kw]] (when (pos? (bit-and n bit)) kw)) flag-bits))))

(defn- media [type]
  (get media-types type :unknown))

(defn- pads [f output?]
  (let [base (field f (if output? :outputs :inputs) :pointer)
        n    (pad-count f (if output? 1 0))]
    (mapv (fn [i]
            {:name  (or (pad-name base i) "")
             :media (media (pad-type base i))})
          (range n))))

(defn- filter-entry [f]
  (let [desc (field f :description :pointer)]
    {:description (when-not (ffi/null? desc) (ffi/ptr->string desc))
     :flags       (filter-flags f)
     :inputs      (pads f false)
     :outputs     (pads f true)}))

;;; Extraction

(defn extract
  "Return {filter-name {:description ... :flags ... :inputs ... :outputs ...}}."
  []
  (ffi/with-out [opaque :pointer]
    (ffi/write opaque :pointer ffi/null)
    (loop [f (iterate-filters opaque), out (sorted-map)]
      (if (ffi/null? f)
        out
        (recur (iterate-filters opaque)
               (assoc out (ffi/ptr->string (field f :name :pointer))
                      (filter-entry f)))))))

(defn- version-parts [v]
  [(bit-shift-right v 16)
   (bit-and (bit-shift-right v 8) 0xff)
   (bit-and v 0xff)])

(defn table []
  (let [filters            (extract)
        v                  (avfilter-version)
        [major minor micro] (version-parts v)]
    {:avfilter-version        v
     :avfilter-version-string (str major "." minor "." micro)
     :ffmpeg-version          (av-version-info)
     :filter-count            (count filters)
     :filters                 filters}))

(defn -main [& [out]]
  (let [data                (table)
        [major minor _]     (version-parts (:avfilter-version data))
        out                 (or out (str "../../resources/extracted/avfilter-"
                                          major "." minor "-pads.edn"))
        file                (io/file out)]
    (io/make-parents file)
    (spit file (with-out-str (pp/pprint data)))
    (println "wrote" out "(" (:filter-count data) "filters)")))
