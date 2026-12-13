(ns bioscoop.domain.pads
  "The foundation: knowing how many pads every FFmpeg filter has.

   Pad signatures are derived from the generated libavfilter table.

   Facts live in resources/extracted/avfilter-<major>.<minor>-pads.edn.
   Option-dependent pad counts are modelled by hand-written rules in
   bioscoop.domain.pads.rules.

   A resolved signature is

           {:filter-name \"overlay\"
            :inputs      [{:name \"main\"    :media :video} ;; input pad 0
                          {:name \"overlay\" :media :video}] ;; input pad 1
            :outputs     [{:name \"default\" :media :video}]} ;; output pad 0

   A known filter whose pads cannot be resolved is

           {:filter-name \"channelsplit\" :status :unmodeled-dynamic}

   An unknown filter returns an :unknown-filter status."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [bioscoop.domain.pads.rules :refer [rules]]))

;;; Table loading

(def ^:private table-resource
  "Classpath resource of the generated pad table."
  "extracted/avfilter-12.8-pads.edn")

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
