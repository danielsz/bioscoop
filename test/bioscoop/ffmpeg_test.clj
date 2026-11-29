(ns bioscoop.ffmpeg-test
  (:require [clojure.test :refer [deftest is testing]]
            [bioscoop.ffmpeg :as ffmpeg]))

(deftest build-command-without-options
  (testing "fixed framing, input, filtergraph, and output filename"
    (is (= [ffmpeg/ffmpeg-bin "-y" "-nostdin" "-hide_banner"
            "-i" "in.mp4"
            "-filter_complex" "scale=1280:-2[v]"
            "output.mp4"]
           (ffmpeg/build-command
            {:filtergraph "scale=1280:-2[v]"}
            ["in.mp4"])))))

(deftest build-command-with-global-options
  (testing "global options are emitted once before the inputs"
    (is (= [ffmpeg/ffmpeg-bin "-y" "-nostdin" "-hide_banner"
            "-init_hw_device" "vulkan=vk:0"
            "-filter_hw_device" "vk"
            "-i" "in.mp4"
            "-filter_complex" "hwupload=derive_device=vulkan[out]"
            "-map" "[out]"
            "-c:v" "libx264" "-preset" "slow" "-crf" "18" "-pix_fmt" "yuv420p" "-g" "12"
            "output.mp4"]
           (ffmpeg/build-command
            {:filtergraph "hwupload=derive_device=vulkan[out]"
             :global-options ["-init_hw_device" "vulkan=vk:0" "-filter_hw_device" "vk"]
             :output-options ["-map" "[out]" "-c:v" "libx264" "-preset" "slow" "-crf" "18" "-pix_fmt" "yuv420p" "-g" "12"]}
            ["in.mp4"]))))

  (testing "a string is split and multiple init devices preserve order"
    (is (= [ffmpeg/ffmpeg-bin "-y" "-nostdin" "-hide_banner"
            "-init_hw_device" "vaapi=va:/dev/dri/renderD128"
            "-init_hw_device" "qsv=hw@va"
            "-filter_hw_device" "hw"
            "-i" "in.mp4"
            "-filter_complex" "null"
            "output.mp4"]
           (ffmpeg/build-command
            {:filtergraph "null"
             :global-options "-init_hw_device vaapi=va:/dev/dri/renderD128 -init_hw_device qsv=hw@va -filter_hw_device hw"}
            ["in.mp4"])))))

(deftest build-command-with-input-options
  (testing "input options are repeated before every input"
    (is (= [ffmpeg/ffmpeg-bin "-y" "-nostdin" "-hide_banner"
            "-ss" "10" "-i" "a.mp4"
            "-ss" "10" "-i" "b.mp4"
            "-filter_complex" "null"
            "output.mp4"]
           (ffmpeg/build-command
            {:filtergraph "null"
             :input-options "-ss 10"}
            ["a.mp4" "b.mp4"])))))

(deftest build-command-with-output-options
  (testing "a string is whitespace-split and placed before the output filename"
    (is (= [ffmpeg/ffmpeg-bin "-y" "-nostdin" "-hide_banner"
            "-i" "a.mp4"
            "-i" "b.mp4"
            "-filter_complex" "hstack=inputs=2[out]"
            "-map" "[out]"
            "-t" "2" "-crf" "25"
            "output.mp4"]
           (ffmpeg/build-command
            {:filtergraph "hstack=inputs=2[out]"
             :output-options "-map [out] -t 2 -crf 25"}
            ["a.mp4" "b.mp4"]))))

  (testing "a vector is used verbatim"
    (is (= [ffmpeg/ffmpeg-bin "-y" "-nostdin" "-hide_banner"
            "-i" "input.mp4"
            "-filter_complex" "null"
            "-c:v" "libx264" "-preset" "slow" "-crf" "18" "-pix_fmt" "yuv420p"
            "output.mp4"]
           (ffmpeg/build-command
            {:filtergraph "null"
             :output-options ["-c:v" "libx264" "-preset" "slow" "-crf" "18" "-pix_fmt" "yuv420p"]}
            ["input.mp4"])))))

(deftest build-command-with-invalid-options
  (testing "non-string, non-sequential options throw"
    (is (thrown? clojure.lang.ExceptionInfo
                 (ffmpeg/build-command
                  {:filtergraph "null" :global-options 42}
                  ["in.mp4"])))
    (is (thrown? clojure.lang.ExceptionInfo
                 (ffmpeg/build-command
                  {:filtergraph "null" :input-options 42}
                  ["in.mp4"])))
    (is (thrown? clojure.lang.ExceptionInfo
                 (ffmpeg/build-command
                  {:filtergraph "null" :output-options 42}
                  ["in.mp4"])))))

(deftest build-command-with-presets
  (testing "preset vectors can be passed to :output-options"
    (is (= [ffmpeg/ffmpeg-bin "-y" "-nostdin" "-hide_banner"
            "-i" "input.mp4"
            "-filter_complex" "null"
            "-map" "[out]"
            "-c:v" "libx264" "-preset" "slow" "-crf" "18" "-pix_fmt" "yuv420p"
            "output.mp4"]
           (ffmpeg/build-command
            {:filtergraph "null"
             :output-options (into ["-map" "[out]"] (:h264 ffmpeg/presets))}
            ["input.mp4"])))))

(deftest build-command-with-all-option-regions
  (testing "global, input, and output options land in their regions"
    (is (= [ffmpeg/ffmpeg-bin "-y" "-nostdin" "-hide_banner"
            "-loglevel" "verbose"
            "-ss" "5" "-i" "in.mp4"
            "-filter_complex" "null"
            "-map" "[out]" "-crf" "23"
            "output.mp4"]
           (ffmpeg/build-command
            {:filtergraph "null"
             :global-options "-loglevel verbose"
             :input-options ["-ss" "5"]
             :output-options ["-map" "[out]" "-crf" "23"]}
            ["in.mp4"])))))
