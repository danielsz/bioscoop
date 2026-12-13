# avoption-extractor

Build-time tool that extracts FFmpeg filter AVOption metadata into an EDN
table. The table is consumed by Bioscoop's filter-parameter validation.

It iterates `libavfilter`'s filters and enumerates each filter's private
`AVClass` options through `av_opt_next`. Per `libavutil/opt.h`,
`av_opt_next` accepts a double pointer to an `AVClass`, so no filter
instance has to be allocated.

## Requirements

- Jolt (tested with 0.8.33)
- FFmpeg shared libraries `libavfilter` and `libavutil`
  (tested with libavfilter 12.8.100 / libavutil 61)

## Generate

From this directory:

```sh
jolt run -m avoption-extract.core -- ../../resources/extracted/avfilter-12.8-avoptions.edn
```

The default output path is derived from the loaded libavfilter version, so

```sh
jolt run -m avoption-extract.core
```

writes `../../resources/extracted/avfilter-<major>.<minor>-avoptions.edn`.

## Test

```sh
jolt -e "(require 'avoption-extract.core-test) (clojure.test/run-tests 'avoption-extract.core-test)"
```

## Output

```clojure
{:avutil-version         61
 :avutil-version-string  "61.x.y"
 :avfilter-version       12
 :avfilter-version-string "12.8.100"
 :ffmpeg-version         "n9.1"
 :filter-count           567
 :option-count           3828
 :filters
 {"scale"
  {"w"     {:type :string :help "Output video width"
            :flags #{:video :filtering :runtime}}
   "eval"  {:type :int :help "specify when to evaluate expressions"
            :default 0 :min 0 :max 1
            :flags #{:video :filtering} :unit "eval"}}
  "hflip" {}}}
```

- `:filters` is keyed by filter name.
- Option maps are keyed by the FFmpeg option name (strings).
- A filter with no AVOptions is present with an empty map.
- `AV_OPT_TYPE_CONST` entries are named values, not settable options, and are
  skipped. A parent option keeps its `:unit`; the constants in that unit are
  not recorded in this table.
- `:type` is a keyword from `enum AVOptionType`.
- `:flags` is a set of `AV_OPT_FLAG_*` keywords.
- `:default`, `:min`, and `:max` are emitted when meaningful; integral values
  are rendered as longs, fractional or unbounded values as doubles.
- Rational defaults are numbers; `VIDEO_RATE` defaults are the FFmpeg rate
  strings (`"25"`, `"30000/1001"`). NaN/unset defaults are omitted.
- `:array?` marks options with the `AV_OPT_TYPE_FLAG_ARRAY` bit.

## Licensing

The extractor code is part of Bioscoop (MIT). Jolt is EPL-1.0. The generated
table contains factual filter-option metadata from the installed FFmpeg build
(libavfilter is LGPL/GPL depending on its configuration); it is committed as
data and is not linked into the Bioscoop library.
