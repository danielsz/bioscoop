# pads-extractor

Build-time tool that extracts FFmpeg `libavfilter` pad metadata into an EDN
table consumed by Bioscoop's pad-aware validation (see `resources/extracted/`).

It calls `av_filter_iterate` and the public pad accessors directly through
Jolt's FFI — no C shim.

## Requirements

- Jolt (tested with 0.8.33)
- FFmpeg shared libraries `libavfilter` and `libavutil`
  (tested with libavfilter 12.8.100 / libavutil 61)

## Generate

From this directory:

```sh
jolt run -m pads-extract.core -- ../../resources/extracted/avfilter-12.8-pads.edn
```

The default output path is derived from the loaded libavfilter version, so

```sh
jolt run -m pads-extract.core
```

writes `../../resources/extracted/avfilter-<major>.<minor>-pads.edn`.

## Test

```sh
jolt -e "(require 'pads-extract.core-test) (clojure.test/run-tests 'pads-extract.core-test)"
```

## Output

```clojure
{:avfilter-version        788580
 :avfilter-version-string "12.8.100"
 :ffmpeg-version          "n9.1"
 :filter-count            567
 :filters
 {"scale" {:description "Scale the input video size and/or convert the image format."
           :flags #{:dynamic-inputs}
           :inputs  [{:name "default" :media :video}]
           :outputs [{:name "default" :media :video}]}
  "split" {:description "Split the input video into multiple outputs."
           :flags #{:dynamic-outputs :metadata-only}
           :inputs  [{:name "default" :media :video}]
           :outputs []}}}
```

Only the *static* pads are recorded. `AVFILTER_FLAG_DYNAMIC_INPUTS` and
`AVFILTER_FLAG_DYNAMIC_OUTPUTS` are surfaced as `:dynamic-inputs` and
`:dynamic-outputs`; the option-dependent counts are modelled in
`bioscoop.domain.pads`, not here.

## Licensing

The extractor code is part of Bioscoop (MIT). Jolt is EPL-1.0. The generated
table contains factual filter/pad metadata from the installed FFmpeg build
(libavfilter is LGPL/GPL depending on its configuration); it is committed as
data and is not linked into the Bioscoop library.
