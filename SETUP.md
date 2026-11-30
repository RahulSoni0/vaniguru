# VaniGuru setup guide

Everything here runs through two scripts: `./setup.sh` (the one-command wrapper) and
`scripts/vaniguru.sh` (the script that does the work). Run either with `help` to see its commands.

Contents: [1. Prerequisites](#1-prerequisites) · [2. One command](#2-one-command) ·
[3. Device setup in detail](#3-device-setup-in-detail) · [4. NCERT pack (RAG)](#4-ncert-pack-rag) ·
[5. Evals](#5-evals) · [6. Learning curve](#6-learning-curve) ·
[7. Dataset export ("training")](#7-dataset-export-training) ·
[8. Clone a working setup to another phone](#8-clone-a-working-setup-to-another-phone) ·
[9. Optional: build in Docker (untested)](#9-optional-build-in-docker-untested) ·
[10. Troubleshooting](#10-troubleshooting)

**What was checked when this guide was written (30 Nov 2026).** Every command below exists in the
repository and was read against the script it calls. Run on the packaging machine, from a clean
copy of this repository: the build and unit tests, `./setup.sh` with no phone, `./setup.sh check`,
`./setup.sh dataset`, `scripts/eval_retrieval.sh`, and the Python tests of `tools/ncert` and
`tools/viva`. Not run for this guide: anything that talks to a phone or emulator, the NCERT
download, and Docker. Those sections describe what the scripts do, from their code and from the
project's earlier runs in `docs/`.

---

## 1. Prerequisites

**Computer** (macOS is the tested host; Linux should work for everything except the speech eval):

| Need | Why | Check |
|---|---|---|
| JDK 17 or newer | Gradle build | `java -version` |
| Android SDK with platform 35, build-tools and platform-tools | Build, `adb`, `aapt2` | Android Studio → SDK Manager |
| Python 3.10 or newer | NCERT pack, evals, dataset export | `python3 --version` |
| `curl`, `shasum` | Downloads and checksum checks | Present on macOS and most Linux systems |
| About 6 GB free disk (12 GB if you also want the emulator) | Model 2.6 GB, build outputs, pack | |

The scripts look for the SDK in `$ANDROID_HOME`, then `$ANDROID_SDK_ROOT`, then
`~/Library/Android/sdk` (the macOS default). On Linux set it yourself:

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
```

Then let the script tell you what is missing. It only looks at what is installed; it does not
touch any device.

```bash
./setup.sh check
```

**Phone:** Android 10 or newer, arm64 (all recent phones), about 4 GB RAM, about 4 GB free
storage, USB debugging on. The script checks the CPU type, the Android version and the free
space before it installs. An x86_64 emulator also works.

**Folder for models and data:** `~/vaniguru-models`. Change it with `VANIGURU_MODELS=/some/folder`.
Nothing in it is ever committed to the repository.

---

## 2. One command

```bash
./setup.sh
```

1. Checks the JDK, the Android SDK, adb and the other tools. Stops with a list if something is missing.
2. Looks for USB phones.
   - **One phone connected:** runs `scripts/vaniguru.sh up` for it: downloads the Gemma model if
     you have none, builds the APK, proves it has no network permission, installs it, pushes the
     model, the NCERT pack and the speech models into the app's private storage, and launches
     the app.
   - **No phone connected:** verifies the Sherpa-ONNX AAR, builds the debug APK and prints its
     path (`app/build/outputs/apk/debug/app-debug.apk`).
   - **Several phones:** asks you to pick one with `./setup.sh --serial <serial>`.

Other forms:

```bash
./setup.sh --serial <serial>       # a specific device
./setup.sh --fresh                 # open on the language screen, microphone not yet granted
./setup.sh build                   # APK + unit tests, no device
./setup.sh all                     # NCERT pack (if you have none) → phone → evals
./setup.sh all --skip-rag --skip-evals
```

`./setup.sh all` runs `scripts/vaniguru.sh rag` when there is no pack (about 2 hours, section 4),
then `scripts/vaniguru.sh up`, then `scripts/vaniguru.sh learn` (section 5).

**Android Studio.** This is a normal Gradle project: File → Open → the repository folder, wait
for the sync, then Run `app`. The Sherpa-ONNX library the build needs is already in
`app/libs/`. Android Studio installs only the app; the model, the NCERT pack and the speech
models still come from `./setup.sh`.

**Without the assets** the app still installs and opens. It runs without the Gemma model (the
status pill reads RAG) and without NCERT sources until they are pushed.

---

## 3. Device setup in detail

```bash
scripts/vaniguru.sh up                       # build → assets → install → launch
scripts/vaniguru.sh up --serial auto         # the one USB phone connected
scripts/vaniguru.sh up --serial <serial>     # a specific device
scripts/vaniguru.sh up --backend cpu         # force the model backend: cpu, gpu or auto
scripts/vaniguru.sh setup --serial <serial>  # from zero: preflight, build, unit tests, install, smoke test, evals, launch
scripts/vaniguru.sh devices                  # what is connected
scripts/vaniguru.sh doctor                   # preflight (also checks the emulator)
```

**Which device.** With `--serial` you choose. With no `--serial`, `scripts/vaniguru.sh` uses the
USB phone if exactly one is connected; otherwise it creates and starts its own emulator,
`VaniGuru_4GB` on `emulator-5580`. It never picks another emulator.

**On a real phone** the script does not switch on Airplane Mode and does not change the volume,
unless you pass `--airplane`. The app has no internet permission either way.

### The Gemma model

`up` and `setup` download it when `~/vaniguru-models` has no `.litertlm` file: `gemma-4-E2B-it.litertlm`,
2.6 GB, from the Hugging Face repository `litert-community/gemma-4-E2B-it-litert-lm`. The download
resumes if interrupted. The model card lists Apache-2.0 and needs no login (checked 30 Nov 2026).

To try another model file, give its path to the install script:

```bash
VANIGURU_SERIAL=<serial> KEEP_NETWORK=1 VANIGURU_MODEL=~/vaniguru-models/candidates/<file> scripts/flash_demo.sh
```

`KEEP_NETWORK=1` stops `flash_demo.sh` from switching Airplane Mode on. `scripts/vaniguru.sh`
sets it for you on real phones; when you call `flash_demo.sh` directly on a phone, set it yourself.

### Speech models

No script downloads these. Without them the app falls back to the Gemma model's audio input or
Android's own recogniser. To add them, download three sets of files into this layout (the
install script pushes whatever it finds there):

```
~/vaniguru-models/sherpa/
├── vad/silero_vad.onnx
└── asr/
    ├── indicconformer-hi-ctc-int8/   model.int8.onnx  tokens.txt     (Hindi and Hinglish)
    └── indicconformer-ta-ctc-int8/   model.int8.onnx  tokens.txt     (Tamil)
```

```bash
M=~/vaniguru-models/sherpa
mkdir -p $M/vad $M/asr/indicconformer-hi-ctc-int8 $M/asr/indicconformer-ta-ctc-int8
curl -L --fail -o $M/vad/silero_vad.onnx \
  https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx
for f in model.int8.onnx tokens.txt; do
  curl -L --fail -o $M/asr/indicconformer-hi-ctc-int8/$f \
    https://huggingface.co/daxpatel235/sherpa-onnx-indicconformer-hi-ctc-int8/resolve/main/$f
  curl -L --fail -o $M/asr/indicconformer-ta-ctc-int8/$f \
    https://huggingface.co/csndhanasekar/sherpa-onnx-indicconformer-ta-int8/resolve/main/$f
done
```

Sizes: the VAD is 0.6 MB and each language model is about 137.5 MB. The folder name must contain
the language code between hyphens (`-hi-`, `-ta-`); that is how the app tells the languages apart.
Sources, checksums and licences (MIT) are in [docs/SHERPA_NOTES.md](docs/SHERPA_NOTES.md) §2–§4.
These links answered on 30 Nov 2026 with the file sizes the notes record; the files were not
downloaded again for this guide.

### Voices (text to speech)

The app speaks with the phone's own TTS engine. Install the offline voices once, on the phone:
Settings → Text-to-speech → Google → Install voice data → Hindi (India), Tamil (India) and
English (India). Until then the phone uses its default voice.

### Emulator instead of a phone

```bash
scripts/vaniguru.sh emulator start     # create (once) and boot VaniGuru_4GB on emulator-5580
scripts/vaniguru.sh emulator stop
```

It needs a Google APIs system image (API 29 or newer) installed through Android Studio's SDK
Manager. The emulator runs the model on the CPU.

---

## 4. NCERT pack (RAG)

The pack is a SQLite full-text database of the NCERT class 6–12 textbooks. It is built on your
computer from NCERT's public PDFs. It is not in this repository, and you should not redistribute
it without NCERT's permission.

```bash
scripts/vaniguru.sh rag              # reuse extracted text if present, rebuild the pack, run the retrieval eval
scripts/vaniguru.sh rag --refetch    # download everything again first (about 2 hours)
```

`./setup.sh rag` is the same command.

| Stage | Tool | Output |
|---|---|---|
| Catalogue | `tools/ncert/ncert_catalog.py` | `tools/ncert/catalog.json` (already in the repository; delete it to fetch NCERT's index again) |
| Download and extract | `tools/ncert/ncert_ingest.py` | `~/vaniguru-models/ncert/text/<code>/<code><NN>.json`. Each PDF is deleted once its text is out. Resumable |
| Clean, chunk, index | `tools/ncert/ncert_build_pack.py` | `~/vaniguru-models/ncert/ncert_pack.db` |
| Check | `scripts/eval_retrieval.sh` | Retrieval eval; report in `app/build/reports/retrieval-eval.md` |
| Ship | `scripts/vaniguru.sh up` | Pushes the pack to the phone |

The first run creates a Python environment in `tools/.venv` with the one pinned dependency
(`tools/ncert/requirements.txt`: `pymupdf==1.26.7`). The download fetches about 10 GB of PDFs one
chapter at a time and keeps only the text, a few tens of MB.

Useful variations of the underlying script:

```bash
SKIP_INGEST=1 scripts/build_pack.sh      # no network: rebuild from the text already extracted
INGEST_WORKERS=2 scripts/build_pack.sh   # fewer parallel downloads (default 3; keep it small)
```

**Gaps are NCERT's own.** Some chapters sit behind its firewall, some books are not at the
standard location and some chapters are withdrawn. The project's pack has 123 books and 1,024
chapters out of 1,353 catalogued. To add a blocked chapter, download its PDF in a browser into
`~/vaniguru-models/ncert/pdf/<code>/` and run `scripts/vaniguru.sh rag` again.

**Tests for the pack builder** (synthetic chapters, no NCERT text, no network; needs `tools/.venv`,
which the first pack build creates):

```bash
tools/.venv/bin/python -m unittest discover -s tools/ncert -p 'test_*.py'
```

**Extra tables for the NCERT-exercise viva and guided lessons (optional, advanced).** These are
added to an existing pack by the tools in `tools/viva/` and `tools/lesson/`. They also need the
NCERT Exemplar PDFs in `~/vaniguru-models/ncert/exemplar/en/`, which no script downloads. The
order of commands is in [docs/DATA_REPORT.md](docs/DATA_REPORT.md) ("Rebuild, in order"); the
design is in [docs/VIVA_SPEC.md](docs/VIVA_SPEC.md) and [docs/LESSON_SPEC.md](docs/LESSON_SPEC.md).
This path was built on macOS only and was not re-run for this guide.

---

## 5. Evals

| Eval | Where it runs | Command | Gate |
|---|---|---|---|
| Retrieval | Computer | `scripts/eval_retrieval.sh` | hit@3 ≥ 80%, empty-when-expected ≥ 85% |
| Speech recognition | Device, clips made on a Mac | `python3 -I tools/eval/run_stt_eval.py --serial <serial> --max-cer 0.15` | Mean character error rate |
| Answers | Device | `python3 -I tools/eval/run_device_eval.py --serial <serial> --min-score 0.9` | Mean score per question |
| Viva | Device, pack on the computer | `python3 -I tools/eval/run_viva_eval.py --serial <serial>` | 5 of 6 chapters; 80% of pairs grounded |
| First-word timing | Device | `python3 -I tools/eval/measure_first_word.py --serial <serial>` | Report only |
| Smoke test | Device | `VANIGURU_SERIAL=<serial> scripts/smoke_test.sh` | Every point passes |

All three gated evals in one go, then everything including the build and the smoke test:

```bash
scripts/eval_all.sh                        # retrieval, then speech and answers on the device
SKIP_DEVICE=1 scripts/eval_all.sh          # retrieval only: seconds, no device
scripts/vaniguru.sh verify --serial <serial>   # unit tests + install + smoke test + all eval gates
```

`scripts/eval_all.sh` uses the `VaniGuru_4GB` emulator unless `VANIGURU_SERIAL` is set.

Notes:

- **Retrieval** runs the app's own retrieval code as a unit test against the real pack, on the
  computer. Pass another pack as an argument: `scripts/eval_retrieval.sh /path/to/pack.db`.
- **Speech** makes its test clips with the macOS `say` and `afconvert` commands, so it needs a Mac.
  The clips are synthetic voices; the result is an upper bound, not a classroom number.
- **Answers** asks the app every question in `tools/eval/questions.jsonl` through the debug
  receiver and scores correctness, grounding, script, no trailing question and crashes. One
  question: add `--only <id>`.
- **Viva** needs a debug build and a model on the device, and reads the pack from
  `~/vaniguru-models/ncert/ncert_pack.db` (or `--pack PATH`).
- The speech and answer evals set the media volume to 0 **on emulators only**. They never change a
  real phone's volume.
- Reports land in `artifacts/` (not in the repository) and `app/build/reports/`.

**Unit tests** (no device):

```bash
./gradlew assembleDebug testDebugUnitTest
```

On the packaging machine, 30 Nov 2026: 997 tests in 86 classes, 0 failed, 1 skipped.

---

## 6. Learning curve

```bash
scripts/vaniguru.sh learn --serial <serial>     # all evals → history → learning curve → next work list
```

`./setup.sh evals` is the same command. It runs `scripts/eval_all.sh`, then
`tools/eval/learning_curve.py`, which:

- appends each run to `tools/eval/history.jsonl` (one line per run);
- writes `artifacts/learning-curve.html`: one chart per eval over time, with the gate line;
- writes `artifacts/next-work.md`: what the latest runs got wrong.

To redraw the charts from results you already have, without running any eval:

```bash
python3 -I tools/eval/learning_curve.py
```

The loop the project follows: measure, record, read the work list, fix one thing (glossary or
threshold, prompt, curated text, speech clip), and keep the change only if `scripts/eval_all.sh`
still passes. More in [docs/LEARNING_AND_TRAINING.md](docs/LEARNING_AND_TRAINING.md) §3.

---

## 7. Dataset export ("training")

**No model is trained or fine-tuned anywhere in this repository, and the app ships the stock
Gemma 4 E2B model.** "Training" here means two things: the eval-driven learning loop in section 6,
and this export of data that a future fine-tune could start from.

```bash
scripts/vaniguru.sh dataset        # → ~/vaniguru-models/train/{sft.jsonl,to_label.jsonl,README.md}
```

`./setup.sh dataset` is the same command.

- `sft.jsonl`: chat-format pairs from the curated topics in the app, plus every model answer that
  passed the device eval (`artifacts/eval-*.json`).
- `to_label.jsonl`: every question the eval failed, with the model's answer and the failed checks,
  for a person to write the right answer.

From a fresh copy of the repository, with no device evals run yet, the export gives 24 curated
pairs, 0 verified answers and 0 questions to label. What a real fine-tune would need is in
[docs/LEARNING_AND_TRAINING.md](docs/LEARNING_AND_TRAINING.md) §4.

---

## 8. Clone a working setup to another phone

```bash
scripts/vaniguru.sh clone --from emulator-5580 --to <serial>
scripts/vaniguru.sh clone --from emulator-5580 --to <serial> --with-voices
scripts/vaniguru.sh clone --from emulator-5580 --to <serial> --keep-network
```

It copies, and checks by md5 on the target:

1. the installed APK itself, pulled from the source device;
2. the microphone permission state;
3. all app data: the model, the pack, the speech models and settings;
4. Airplane Mode and media volume, copied from the source. Pass `--keep-network` to leave the
   target's Airplane Mode alone.

Both devices must be online, and the app must be a debug build. The target needs room for the
data plus about 2.7 GB while the largest file passes through.

TTS voices are the one thing adb cannot copy. `--with-voices` starts the Hindi, Tamil and English
(India) downloads through the phone's settings screen and waits up to 6 minutes; in the
project's own test the downloads started but did not finish in that time. The dependable way is
to install the voices by hand (section 3, Voices).

---

## 9. Optional: build in Docker (untested)

Docker is not needed. It is here for anyone who wants to build the APK and run the unit tests
without installing the JDK and the Android SDK.

**The image has not been built or run:** the packaging machine has no Docker. The container's
entry script, `docker/entrypoint.sh build`, was run directly on macOS on 30 Nov 2026 and passed
(APK built, no network permission, 997 unit tests, 0 failed, 1 skipped). The download links and
SHA-256 checksums in the `Dockerfile` were checked the same day. Expect to fix small things the
first time you build the image.

```bash
docker compose up --build              # build the image, build the APK, run the unit tests, copy the APK to ./out
docker compose run --rm vaniguru       # the same; the exit code is the build and test result
```

Results: `./out/vaniguru-debug.apk`, `./out/vaniguru-debug.apk.sha256`, `./out/unit-tests.txt`.
Then install from the host: `adb install -r -g out/vaniguru-debug.apk`, or run `./setup.sh` for
the full setup.

| Command | What it does | Needs |
|---|---|---|
| `docker compose run --rm rag` | `scripts/vaniguru.sh rag` in the container: NCERT pack into your models folder, then the retrieval eval | Network access to ncert.nic.in; about 2 hours |
| `docker compose run --rm rag rag --refetch` | The same, downloading everything again | |
| `docker compose run --rm retrieval-eval` | `scripts/eval_retrieval.sh` against the pack you have; report copied to `./out/retrieval-eval.md` | `~/vaniguru-models/ncert/ncert_pack.db` |
| `docker compose run --rm dataset` | `scripts/vaniguru.sh dataset`; output in `~/vaniguru-models/train` | Nothing; results in `./artifacts` are included if present |
| `docker compose run --rm tools-test` | Python tests of `tools/ncert` and `tools/viva` | Nothing |

Things to know:

- **Building the image accepts the Android SDK licence agreements** (`sdkmanager --licenses`).
  Read them first: <https://developer.android.com/studio/terms>.
- The image is `linux/amd64`, because Google ships the Linux Android build tools for x86_64 only.
  On Apple-silicon Macs it runs under emulation: turn on Rosetta in Docker Desktop and expect a
  slow first build.
- Give Docker about 8 GB of memory; the Gradle build is configured for a 4 GB heap.
- The models folder is `~/vaniguru-models` on the host. Set `VANIGURU_MODELS` to change it, and
  set it explicitly on Windows.
- After you change the source, rebuild the image: `docker compose build`.
- **What Docker cannot do:** install on a phone, push the model, run the smoke test or the
  on-device evals. On macOS and Windows a container has no access to USB devices, so install the
  APK from `./out` with adb on the host. On Linux a container given USB access
  (`--privileged -v /dev/bus/usb:/dev/bus/usb`) could in principle run
  `scripts/vaniguru.sh up --serial auto` against a phone, and one given `/dev/kvm` could run an
  emulator if a system image were added to the image. Neither is set up or tested here.

---

## 10. Troubleshooting

| Symptom | Cause and fix |
|---|---|
| Devices drop mid-run; "adb server version doesn't match this client" | Two adb versions are installed (for example Homebrew's and the SDK's) and each restarts the other's server. The scripts always use the SDK's adb. Use the same one yourself (`$ANDROID_HOME/platform-tools/adb`), or remove the other |
| "No device at …" | The phone is not authorised or not connected. Turn on USB debugging, accept the prompt on the phone, then `scripts/vaniguru.sh devices` |
| "more than one device" from a bare `adb` command | Another emulator or phone is connected. Always pass `-s <serial>`; the scripts do |
| Downloads fail inside the emulator (TTS voices) | The emulator's DNS relay cannot use some host resolvers. Restart it with an explicit DNS: `scripts/vaniguru.sh emulator stop`, then `VANIGURU_DNS=192.168.0.1,8.8.8.8 scripts/avd_start.sh` |
| The app answers on screen but there is no sound; a banner says "Awaaz band hai — volume badhaiye" / "Sound is off — turn the volume up" | Media volume is 0. Raise it with the volume keys. On an emulator this is expected after the speech or answer eval, which mute it |
| The voice is English when you chose Hindi or Tamil, or there is no voice | The offline voice is not installed: Settings → Text-to-speech → Google → Install voice data |
| The status pill reads RAG | The app is running without the Gemma model. Check that `~/vaniguru-models` has a `.litertlm` file (`./setup.sh check`), then run `./setup.sh` again. If the model was pushed and the pill still reads RAG, `adb -s <serial> logcat -s LiteRtLlmEngine:D` shows why it failed to load |
| Answers show no NCERT source | No pack on the device. Build it (`./setup.sh rag`) and run `./setup.sh` again |
| "Only N MB free" from the install script | The phone needs about 3 GB for the assets, plus 2.6 GB briefly while the model is copied |
| "CPU … is not supported" | The on-device model needs arm64-v8a or x86_64 |
| "No google_apis … system image" from the emulator script | Install a Google APIs system image (API 29+) in Android Studio → SDK Manager → SDK Platforms → Show Package Details |
| `Checksum mismatch, removed.` from `scripts/fetch_sherpa.sh` | The Sherpa-ONNX AAR is damaged. Run `scripts/fetch_sherpa.sh` again to download it |
| First word takes 8–10 s on an old phone | Expected today on a 2018 Galaxy S9+; see [docs/VOICE_PLAN.md](docs/VOICE_PLAN.md). `--backend cpu` is much slower, not faster |
| The first answer after launch is slower | The model is still loading. Ask one warm-up question |
| Chapters missing from the pack | NCERT's server refused them. See "Gaps are NCERT's own" in section 4 |
