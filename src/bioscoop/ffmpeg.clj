(ns bioscoop.ffmpeg
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.lang ProcessBuilder ProcessBuilder$Redirect]))

(def ffmpeg-bin (System/getProperty "ffmpeg.bin" "/usr/bin/ffmpeg"))
(def ffplay-bin (System/getProperty "ffplay.bin" "/usr/bin/ffplay"))
(def ffprobe-bin (System/getProperty "ffprobe.bin" "/usr/bin/ffprobe"))

(defn- device-list [device]
  (cond
    (nil? device) []
    (sequential? device) device
    :else [device]))

(defn- encoding-args [opts]
  (cond
    (nil? opts)        []
    (string? opts)     (->> (str/trim opts)
                            (#(str/split % #"\s+"))
                            (remove str/blank?))
    (sequential? opts) (mapv str opts)
    :else              (throw (ex-info "Invalid :encoding-options" {:encoding-options opts}))))

(defn build-command
  "Build the FFmpeg argument vector without starting a process.

  Emits the fixed framing (binary, -y -nostdin -hide_banner), then global
  hardware-device options before the inputs (-init_hw_device preceding
  -filter_hw_device), followed by the inputs, -filter_complex, :maps, and
  finally :encoding-options immediately before the output filename."
  [{:keys [filtergraph maps out-filename
           init-hw-device filter-hw-device encoding-options]
    :or {out-filename "output.mp4"}}
   inputs]
  (-> [ffmpeg-bin "-y" "-nostdin" "-hide_banner"]
     (into (mapcat (fn [device]
                     ["-init_hw_device" (str device)])
                   (device-list init-hw-device)))
     (into (when filter-hw-device ["-filter_hw_device" (str filter-hw-device)]))
     (into (interleave (repeat "-i") inputs))
     (conj "-filter_complex" filtergraph)
     (into maps)
     (into (encoding-args encoding-options))
     (conj out-filename)))

(defn with-inputs
  "Start an FFmpeg process with inputs and a filtergraph.

  Usage:
    (with-inputs {:filtergraph \"[0:v]scale=1280:-2[v]\"
                  :maps [\"-map\" \"[v]\"]
                  :encoding-options \"-preset slow -t 10\"}
      \"in.mp4\")

  Inputs are strings (paths or URLs), given as separate arguments or as
  sequences of strings. Other types, such as java.io.File, must be
  converted with `str` first.

  Options:
    :filtergraph  - FFmpeg filtergraph string, passed as -filter_complex
                    (required)
    :maps         - Vector of -map arguments, e.g. [\"-map\" \"[v]\" \"-map\" \"0:a\"]
    :out-dir      - Working and output directory (default: java.io.tmpdir).
                    Must already exist. Relative input paths are resolved
                    against it, not against the JVM's working directory.
    :out-filename - Output file, relative to :out-dir (default: \"output.mp4\")
    :encoding-options - Output/encoding options, inserted verbatim just before
                        the output filename. Accepts either a string, split on
                        whitespace (no quoting), e.g. \"-crf 25 -preset slow\", or
                        a vector of strings, e.g. [\"-c:v\" \"libx264\" \"-preset\"
                        \"slow\" \"-crf\" \"18\" \"-pix_fmt\" \"yuv420p\"]. This is
                        where codec, quality, and output options belong: -c:v,
                        -crf, -g, -t, -movflags, etc. Ready-made vectors are
                        available in `presets`, e.g. (:h264 presets).
    :init-hw-device - Global hardware device declaration, passed as
                      -init_hw_device. Accepts a string or a collection of
                      strings, allowing multiple initialized devices.
    :filter-hw-device - Name of the global filter hardware device, passed as
                        -filter_hw_device. It must name a device created by
                        :init-hw-device. FFmpeg allows only one global filter
                        device.
    :verbose      - Print the full command (as a vector of arguments)
    :blocking     - Wait for ffmpeg to exit before returning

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
     :maps ["-map" "[out]"]}
    "music.mp3" "voice.mp3")
  
  ;; Scenario 2: Video with separate music and voice (duck music with voice)
  (with-inputs
    {:filtergraph "[1:a][2:a]sidechaincompress=threshold=0.03:ratio=6:attack=100:release=800:makeup=3[bg];[bg][2:a]amix=inputs=2:duration=longest[audio]"
     :maps ["-map" "0:v" "-map" "[audio]"]}
    "video.mp4" "music.mp3" "voice.mp3")
  
  ;; Scenario 3: Mix video audio + music, then duck with voice
  (with-inputs
    {:filtergraph "[0:a][1:a]amix=inputs=2:duration=longest[music_mix];[music_mix][2:a]sidechaincompress=threshold=0.03:ratio=6:attack=100:release=800:makeup=3[bg];[bg][2:a]amix=inputs=2:duration=longest[audio]"
     :maps ["-map" "0:v" "-map" "[audio]"]}
    "video.mp4" "music.mp3" "voice.mp3")
  
  ;; Simple mix example
  (with-inputs
    {:filtergraph "[0:a][1:a]amix[out]"
     :maps ["-map" "[out]"]}
    "music.mp3" "voice.mp3")

  ;; Vulkan denoising with hardware frame upload/download
  (with-inputs
    {:filtergraph "[0:v]hwupload=derive_device=vulkan,nlmeans_vulkan=s=1.0,hwdownload,format=yuv420p[out]"
     :maps ["-map" "[out]"]
     :init-hw-device "vulkan=vk:0"
     :filter-hw-device "vk"
     :encoding-options (:h264 presets)}
    "input.mp4")
  
  ;; Destroy process when done
  (let [proc (with-inputs {} "input1" "input2")]
    ;; ... do work ...
    (.destroy proc)))

(comment (defn- encoding-args [opts] ;; Matches a run of unquoted | "double-quoted" | 'single-quoted' fragments, then strips the quote chars
           (cond
             (nil? opts)        []
             (string? opts)     (->> (re-seq #"(?:[^\s\"']+|\"[^\"]*\"|'[^']*')+" opts)
                                   (map #(str/replace % #"[\"']" "")))
             (sequential? opts) (mapv str opts)
             :else (throw (ex-info "Invalid :encoding-options" {:encoding-options opts})))))
