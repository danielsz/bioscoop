(ns bioscoop.ffmpeg
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.lang ProcessBuilder ProcessBuilder$Redirect]))

(def ffmpeg-bin (System/getProperty "ffmpeg.bin" "/usr/bin/ffmpeg"))
(def ffplay-bin (System/getProperty "ffplay.bin" "/usr/bin/ffplay"))
(def ffprobe-bin (System/getProperty "ffprobe.bin" "/usr/bin/ffprobe"))

(defn- option-args [opts]
  (cond
    (nil? opts)        []
    (string? opts)     (->> (str/split (str/trim opts) #"\s+")
                          (remove str/blank?)
                          (into []))
    (sequential? opts) (mapv str opts)
    :else              (throw (ex-info "Invalid options" {:options opts}))))

(defn build-command
  "Build the FFmpeg argument vector without starting a process.

  Emits the fixed framing (binary, -y -nostdin -hide_banner), then
  :global-options once, :input-options before every input, -filter_complex,
  :output-options, and finally :out-filename. The output filename is the
  positional operand that :output-options apply to."

  [{:keys [global-options input-options filtergraph output-options out-filename]
    :or {out-filename "output.mp4"}}
   inputs]
  (let [global-args (option-args global-options)
        input-args (option-args input-options)
        output-args (option-args output-options)]
    (-> [ffmpeg-bin "-y" "-nostdin" "-hide_banner"]
       (into global-args)
       (into (mapcat (fn [input] (concat input-args ["-i" input])) inputs))
       (conj "-filter_complex" filtergraph)
       (into output-args)
       (conj out-filename))))

(defn with-inputs
  "Start an FFmpeg process with inputs and a filtergraph.

  Usage:
    (with-inputs {:filtergraph \"[0:v]scale=1280:-2[v]\"
                  :output-options [\"-map\" \"[v]\" \"-c:v\" \"libx264\" \"-crf\" \"18\"]}
      \"in.mp4\")

  Inputs are strings (paths or URLs), given as separate arguments or as
  sequences of strings. Other types, such as java.io.File, must be
  converted with `str` first.

  Options:
    :filtergraph    - FFmpeg filtergraph string, passed as -filter_complex
                      (required)
    :out-dir        - Working/output directory (default: java.io.tmpdir). Must
                      already exist; relative input paths resolve against it.
    :out-filename   - Output file, relative to :out-dir (default: \"output.mp4\")
    :global-options - Global options emitted once before the inputs, e.g.
                      \"-loglevel verbose\" or [\"-init_hw_device\" \"vulkan=vk:0\"
                      \"-filter_hw_device\" \"vk\"]. -init_hw_device must precede
                      -filter_hw_device. String or vector.
    :input-options  - Input options emitted before every input, so all inputs
                      share them, e.g. \"-ss 10\" or [\"-hwaccel\" \"cuda\"].
                      String or vector.
    :output-options - Output options emitted just before :out-filename, e.g.
                      [\"-map\" \"[out]\" \"-c:v\" \"libx264\" \"-crf\" \"18\"]. Includes
                      -map, codec/quality, -t, -movflags. String or vector;
                      ready-made encoder vectors are in `presets`.
    :verbose        - Print the full command (as a vector of arguments)
    :blocking       - Wait for ffmpeg to exit before returning

  Output files are overwritten (-y). stdout and stderr are merged into
  bioscoop.log inside :out-dir.

  Returns the java.lang.Process. Stop it with (.destroy p), (.isAlive
  p) to check if running, (.exitValue p) to inspect the outcome."

  [{:keys [out-dir verbose blocking]
    :or {out-dir (System/getProperty "java.io.tmpdir")
         verbose false
         blocking false}
    :as opts}
   & inputs]
  (let [inputs (reduce (fn [acc xs] (if (sequential? xs) (into acc xs) (conj acc xs))) [] inputs)
        cmd (build-command opts inputs)
        log (io/file (str out-dir "/bioscoop.log"))]
    (when verbose (println (pr-str cmd)))
    (let [pb (doto (ProcessBuilder. ^java.util.List cmd)
               (.redirectErrorStream true)
               (.redirectOutput (ProcessBuilder$Redirect/to log))
               (.directory (io/file out-dir)))
          process (.start pb)]
      (when blocking (.waitFor process))
      process)))

(def presets {:h264 ["-c:v" "libx264" "-preset" "slow" "-crf" "18" "-pix_fmt" "yuv420p"]
              :h265 ["-c:v" "libx265" "-tag:v" "hvc1" "-preset" "slow" "-crf" "18"]
              :av1 ["-c:v" "libsvtav1" "-preset" "5" "-crf" "18"]
              :progressive ["-movflags" "+faststart"]})

(comment
  ;; Scenario 1: Duck music with voice (audio only)
  (with-inputs
    {:filtergraph "[0:a][1:a]sidechaincompress=threshold=0.03:ratio=6:attack=100:release=800:makeup=3[bg];[bg][1:a]amix=inputs=2:duration=longest[out]"
     :output-options ["-map" "[out]"]}
    "music.mp3" "voice.mp3")
  
  ;; Scenario 2: Video with separate music and voice (duck music with voice)
  (with-inputs
    {:filtergraph "[1:a][2:a]sidechaincompress=threshold=0.03:ratio=6:attack=100:release=800:makeup=3[bg];[bg][2:a]amix=inputs=2:duration=longest[audio]"
     :output-options ["-map" "0:v" "-map" "[audio]"]}
    "video.mp4" "music.mp3" "voice.mp3")
  
  ;; Scenario 3: Mix video audio + music, then duck with voice
  (with-inputs
    {:filtergraph "[0:a][1:a]amix=inputs=2:duration=longest[music_mix];[music_mix][2:a]sidechaincompress=threshold=0.03:ratio=6:attack=100:release=800:makeup=3[bg];[bg][2:a]amix=inputs=2:duration=longest[audio]"
     :output-options ["-map" "0:v" "-map" "[audio]"]}
    "video.mp4" "music.mp3" "voice.mp3")
  
  ;; Simple mix example
  (with-inputs
    {:filtergraph "[0:a][1:a]amix[out]"
     :output-options ["-map" "[out]"]}
    "music.mp3" "voice.mp3")

  ;; Vulkan denoising with hardware frame upload/download
  (with-inputs
    {:filtergraph "[0:v]hwupload=derive_device=vulkan,nlmeans_vulkan=s=1.0,hwdownload,format=yuv420p[out]"
     :global-options ["-init_hw_device" "vulkan=vk:0" "-filter-hw-device" "vk"]
     :output-options (into ["-map" "[out]"] (:h264 presets))}
    "input.mp4")
  
  ;; Destroy process when done
  (let [proc (with-inputs {} "input1" "input2")]
    ;; ... do work ...
    (.destroy proc)))

(comment (defn- option-args [opts] ;; Matches a run of unquoted | "double-quoted" | 'single-quoted' fragments, then strips the quote chars
           (cond
             (nil? opts)        []
             (string? opts)     (->> (re-seq #"(?:[^\s\"']+|\"[^\"]*\"|'[^']*')+" opts)
                                   (map #(str/replace % #"[\"']" "")))
             (sequential? opts) (mapv str opts)
             :else (throw (ex-info "Invalid options" {:options opts})))))
