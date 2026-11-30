# VaniGuru

An offline AI voice tutor for Android. A student in classes 6–12 asks a doubt aloud, in their own
language, and hears a short answer grounded in the NCERT textbooks. Everything runs on the phone:
no internet, no SIM, no login.

![VaniGuru app walkthrough: 13 screens](docs/screenshots/vaniguru-overview.png)

## Why VaniGuru: the problem and who it is for

Students in low-connectivity areas, often first-generation learners, have no one to ask when they
are stuck on a Maths or Science chapter. Cloud AI tutors need steady data, a good phone and typed
English. VaniGuru puts the tutor on the phone itself, speaks the student's language, and answers
from the textbook the student already has.

The national picture, as quoted in the owner's pitch deck (30 Nov 2026) with the source it names
for each figure. These figures were not re-checked for this repository.

| What is in the way | Figure | Source named in the deck |
|---|---|---|
| Too few teachers | 1,00,843 single-teacher schools | UDISE+ 2025–26 |
| Little teacher training | 31% of teachers received training in the past year | PARAKH 2024 |
| Maths falls away in secondary school | Grade 9 Maths competency at 36–37% | PARAKH 2024 |
| Students leave before Class 12 | Secondary retention of 51.9% | UDISE+ 2025–26 |
| Schools are offline | 32.6% of schools lack internet; 30.1% lack computers | UDISE+ 2025–26 |
| Phones are shared | 27% of 14-year-olds own a phone | ASER 2024 |

**Who it is for**

1. **Students in classes 6–12**, studying from a physical textbook at home. Many speak Hinglish,
   Hindi or Tamil fluently but find it hard to type English terms or equations on a small screen.
   They ask aloud, hear a short answer with an everyday example, ask follow-ups, and practise
   with an oral viva.
2. **Teachers in single-teacher and multi-grade schools**, who teach chapters outside their own
   subject without a colleague to ask or reliable school internet. Before class they ask how to
   explain a topic and get an explanation, a village-life analogy and two questions for the class.

**Why voice.** Speaking needs no typing and little reading, keeps eyes and hands on the notebook,
and works on a small or worn screen. The deck cites ASER 2024: 27.6% of Std III government-school
students read at grade level.

**Why on the phone only.** No data cost and no dependence on signal, and children's voices never
leave the device. The app is meant for older 4 GB Android phones; it was tested on a 2018
Galaxy S9+.

## Quick start

**Prebuilt APK:** Download [vaniguru-debug.apk](https://github.com/RahulSoni0/vaniguru/releases/download/v0.1.0-demo/vaniguru-debug.apk) from the [v0.1.0-demo release](https://github.com/RahulSoni0/vaniguru/releases/tag/v0.1.0-demo) (146 MB, no network permission). The APK does not bundle the Gemma model, NCERT pack, or speech models — push those to the phone once with `./setup.sh` (see [SETUP.md](SETUP.md)).

VaniGuru is an Android app, so the main path is: build it and put it on a phone.

**One command (macOS or Linux, with JDK 17 and the Android SDK installed):**

```bash
./setup.sh
```

It checks the JDK, the Android SDK and adb, then:

- **with one phone connected over USB** (Android 10+, USB debugging on): builds the app, installs
  it, downloads the Gemma model the first time (2.6 GB), pushes the model, the NCERT pack and the
  speech models to the phone, and launches the app;
- **with no phone connected**: builds the debug APK and tells you where it is.

The NCERT pack is built on your own machine with `./setup.sh rag` (about 2 hours of downloads from
NCERT, once). `./setup.sh all` does the pack, the phone and the evals in order. Everything else
is in [SETUP.md](SETUP.md).

**Android Studio.** The repository is a normal Gradle project. Open the folder in Android Studio,
let it sync, and run the `app` configuration on a device. Android Studio installs the app only;
use `./setup.sh` once to push the model, the NCERT pack and the speech models.

**Optional: build in Docker (untested).** `docker compose up --build` builds the APK and runs the
unit tests in a container. It is not required and has not been run; see
[Optional: build in Docker](#optional-build-in-docker-untested).

## What it does

- **Fully offline.** The app declares no network permission, and the install script refuses an
  APK that has one.
- **Doubt-solving by voice.** Ask aloud or tap a starter chip. The answer is about 40–80 words,
  uses an everyday Indian example, and shows the NCERT chapter it came from.
- **Follow-ups.** One conversation per session, so "Iski unit kya hai?" stays on Ohm's law.
- **Teacher mode.** A classroom-ready explanation with a village-life analogy and two questions
  to ask the class.
- **Viva practice.** Name → class → subject → chapter (tap or voice) → questions → score. The
  name stays in memory only.
- **Honest when offline.** News, scores, weather and dates get a fixed "I'm offline" line, not a
  made-up answer.
- **Private by design.** Guest only: no profiles, nothing saved. The session clears on New
  session, two backs, swipe-away, or 5 minutes in the background.
- **Languages.** The start screen lists 14. Released builds: Hinglish, Hindi, English, Tamil,
  Marathi, Urdu, Kannada, Punjabi. Debug builds only, because they failed the eval gate: Bengali,
  Telugu, Gujarati, Odia, Malayalam, Assamese.
- **Simple maths without the model.** A built-in calculator handles sums.
- **Stop, Repeat, Slow.** A tap stops the voice; Repeat and Slow (0.85x) buttons replay it.

## Screenshots

Captured on a Galaxy S9+ (2018), offline, on 30 Nov 2026.

| | | | |
|:-:|:-:|:-:|:-:|
| <img src="docs/screenshots/vaniguru-01.png" width="200" alt="Language grid"> | <img src="docs/screenshots/vaniguru-02.png" width="200" alt="Student or Teacher"> | <img src="docs/screenshots/vaniguru-03.png" width="200" alt="Answer about Ohm's law in Hinglish"> | <img src="docs/screenshots/vaniguru-04.png" width="200" alt="Answer in Hindi"> |
| **1. Pick a language.** 14 Indian languages, each in its own script | **2. Student or Teacher.** One tap, no login | **3. A doubt answered from NCERT.** Short, with the chapter as source | **4. Hindi.** Full answers in Devanagari |
| <img src="docs/screenshots/vaniguru-05.png" width="200" alt="Answer in Bengali"> | <img src="docs/screenshots/vaniguru-06.png" width="200" alt="Answer in English"> | <img src="docs/screenshots/vaniguru-07.png" width="200" alt="Teacher mode"> | <img src="docs/screenshots/vaniguru-08.png" width="200" alt="Viva chapter list"> |
| **5. Bengali.** Debug builds only for now | **6. English.** Same tutor, same textbooks | **7. Teacher mode.** A village-life analogy ready for class | **8. Viva on any chapter.** Class, subject and chapter by tap or voice |
| <img src="docs/screenshots/vaniguru-09.png" width="200" alt="Viva question"> | <img src="docs/screenshots/vaniguru-10.png" width="200" alt="Viva feedback"> | <img src="docs/screenshots/vaniguru-11.png" width="200" alt="Viva score"> | <img src="docs/screenshots/vaniguru-12.png" width="200" alt="Offline honesty"> |
| **9. Questions from NCERT exercises.** With the answer when you miss one | **10. Graded as you speak.** "Aadha sahi" names the point you missed | **11. Score and answer key.** Every question with the right answer | **12. Honest when offline.** No made-up news, scores or weather |
| <img src="docs/screenshots/vaniguru-13.png" width="200" alt="Settings"> | | | |
| **13. Settings.** Mode, language, voice or text, slow speech | | | |

Frames 9–11 show the viva drawing its questions from NCERT's own exercises and Exemplar answers.
[docs/demo/SOLUTION_OVERVIEW.md](docs/demo/SOLUTION_OVERVIEW.md) still lists that version as in
progress, so treat those three frames as work in progress. It also needs the extra pack tables
described in [SETUP.md](SETUP.md#4-ncert-pack-rag).

## How it works: the voice loop

```mermaid
flowchart LR
    MIC([Mic]) --> STT
    subgraph PHONE["On the phone, no network"]
        STT["1. Speech to text<br/>Sherpa-ONNX 2.0.3<br/>Silero VAD + IndicConformer"]
        ROUTE["2. Understand<br/>intent router<br/>follow-up chain"]
        RAG["3. Find in NCERT<br/>SQLite FTS4 + BM25<br/>1,024 chapters"]
        LLM["4. Write the answer<br/>Gemma 4 E2B<br/>LiteRT-LM 0.19.1"]
        TTS["5. Speak<br/>Android TTS<br/>offline voices"]
        STT --> ROUTE
        ROUTE -->|textbook doubt| RAG
        RAG -->|one passage| LLM
        ROUTE -->|small talk, general question| LLM
        ROUTE -->|sums, live info, vague request| FIXED["Calculator or fixed line<br/>no model"]
        LLM --> TTS
        FIXED --> TTS
    end
    TTS --> SPK([Speaker])
```

1. **Speech to text.** Silero VAD finds the speech; AI4Bharat IndicConformer (int8, one model per
   language) turns Hindi/Hinglish and Tamil into text. English uses the Gemma model's audio input.
   Other languages use the Android offline recogniser where one is installed.
2. **Understand.** An intent router separates textbook doubts, small talk, simple maths,
   live-information questions, vague requests, viva and teacher requests.
3. **Find in NCERT.** A SQLite FTS4 database of 123 books, 1,024 chapters and 37,999 passages,
   ranked with BM25. A glossary maps Hinglish and Hindi terms to textbook words. When nothing
   matches well, the model answers from general knowledge and the answer is tagged that way.
4. **Write the answer.** Gemma 4 E2B on the phone's GPU, with short instructions plus one NCERT
   passage (the prompt stays under about 500 tokens).
5. **Speak.** Android text-to-speech with offline voices, sentence by sentence. A tap stops it.

**Tech stack:** Kotlin 2.3.20, Jetpack Compose (BOM 2025.07.00), Room 2.7.1, AGP 8.13.2, minSdk 29,
targetSdk 35; LiteRT-LM 0.19.1; Sherpa-ONNX 2.0.3. More detail:
[docs/demo/SOLUTION_OVERVIEW.md](docs/demo/SOLUTION_OVERVIEW.md).

## Requirements

**Phone**

- Android 10 or newer (API 29+), arm64. An x86_64 emulator also works.
- About 4 GB RAM and about 4 GB free storage.
- Tested on a Galaxy S9+ (2018) and a 4 GB emulator.

**Computer:** JDK 17, the Android SDK (platform 35, build-tools, platform-tools), Python 3.10+
and `curl`. macOS is the tested host; the speech-recognition eval needs macOS `say`.
`./setup.sh check` reports what is missing. Docker is optional.

## Models and data: where they come from

None of these are in the repository. They live in `~/vaniguru-models` on your computer
(`VANIGURU_MODELS` changes the folder) and are pushed to the phone's private app storage.

| Asset | Size | Source | How you get it | Licence |
|---|---|---|---|---|
| Gemma 4 E2B (`gemma-4-E2B-it.litertlm`) | 2.59 GB | Hugging Face, `litert-community/gemma-4-E2B-it-litert-lm` | `./setup.sh` downloads it when the folder has no `.litertlm` | The model card lists Apache-2.0 and no access gate (checked 30 Nov 2026). Read the card and Google's Gemma terms before you redistribute the weights |
| NCERT pack (`ncert/ncert_pack.db`) | 61 MB | NCERT's public textbook PDFs at ncert.nic.in | `./setup.sh rag` downloads each chapter, keeps its text, deletes the PDF and builds the pack | NCERT textbooks are NCERT's copyright. See the note below |
| Speech models (Silero VAD, IndicConformer Hindi and Tamil) | about 276 MB on the phone | k2-fsa and community conversions on Hugging Face | Downloaded by hand: [SETUP.md](SETUP.md#speech-models) | MIT, per [docs/SHERPA_NOTES.md](docs/SHERPA_NOTES.md) |
| Sherpa-ONNX 2.0.3 Android library (`app/libs/sherpa-onnx-2.0.3.aar`) | 52.4 MB | k2-fsa GitHub release | In this repository; `scripts/fetch_sherpa.sh` verifies its SHA-256 and downloads it again if missing | Apache-2.0 |
| TTS voices | — | Google text-to-speech on the phone | Installed in the phone's settings | Platform |

**NCERT content.** This repository holds no NCERT PDFs, no extracted textbook text and no built
pack. Each user downloads the books from NCERT's own site with `tools/ncert/`. Redistributing
NCERT text, in a pack or inside an app, needs NCERT's permission; this project has not recorded
one. A few small hand-written files do quote or closely follow single textbook sentences
(`tools/viva/authored/`, `tools/lesson/authored/`, the curated topics in the app, and the test
prompts); the owner should review them against NCERT's terms before a public release.

**PyMuPDF.** The pack builder uses PyMuPDF 1.26.7 on your computer to read PDFs. It is licensed
AGPL-3.0 or commercial. It is a build tool only and is not part of the app.

## Measured results (28 Nov 2026)

From [docs/demo/SOLUTION_OVERVIEW.md](docs/demo/SOLUTION_OVERVIEW.md) §6. The source files are
the project's own test reports; they sit in the developer's `artifacts/` folder, which is not in
this repository.

| Measure | Value | Source |
|---|---|---|
| Answer quality | Mean 0.968; 39/46 fully passed; 45/45 no trailing question; 46/46 no crash | `artifacts/eval-20261128-191807.md` |
| Retrieval | Top 3: 33/33, 6 ms median | `retrieval-eval.md` |
| Speech recognition | CER 3.4%, about 0.7–1 s | `stt-eval-20261128-193523.md` |
| Viva grounding | 30/30 questions grounded in the chapter | `viva-eval-20261128-191924.json` |
| Emulator speed | First token 0.9 s, first audio 2.0 s | eval report |
| Galaxy S9+ speed | First token 3.0 s (was 6.65 s); first word heard 8.3–10 s | `first-word-<device-serial>-*.json` |

The speech clips are synthetic voices, so the speech number is an upper bound, not a classroom
result.

## Roadmap

**Specified and partly built** (from [docs/demo/SOLUTION_OVERVIEW.md](docs/demo/SOLUTION_OVERVIEW.md) §9):

- **Viva from NCERT's own exercises and the official Exemplar answer books**, with key-point
  grading and MCQ, match, fill-in-the-blank and true/false questions as printed. The data is
  built: 832 items and 1,984 cached answers. Specs: [docs/VIVA_SPEC.md](docs/VIVA_SPEC.md),
  [docs/DATA_REPORT.md](docs/DATA_REPORT.md).
- **Guided chapter lessons** with checkpoints. Lesson plans exist for all 1,024 chapters.
  Spec: [docs/LESSON_SPEC.md](docs/LESSON_SPEC.md).
- **Speed:** start speaking at the first phrase, speak the book's sentence first, ready-made
  answers for common questions, faster end-of-speech detection. Plan: [docs/VOICE_PLAN.md](docs/VOICE_PLAN.md).
- **Light, minimal UI.** Spec: [docs/UI_SPEC.md](docs/UI_SPEC.md).

**Launch plan.** This is the owner's plan from the pitch deck. None of it has happened yet, and
the targets are goals, not results.

| Phase | When | Scope | What must be true to move on |
|---|---|---|---|
| 1. Pre-pilot hardening | Months 1–2 | Engineering, native linguists, educators, legal review | First word under 4 s on the S9+; the NCERT-exercise viva and guided lessons shipped; teacher, native-speaker and DPDP child-privacy reviews done |
| 2. Controlled school pilot | Months 3–5 | 500 recycled 4 GB phones in 10–15 rural government schools, through NGO and CSR partners | A/B comparison in classes 6–10 Maths and Science; offline durability, teacher use and zero stored personal data confirmed |
| 3. District rollout | Months 6–12 | 10,000 students, 50+ government schools and 300 teachers, with a State Education Department | Refurbishment hubs and USB or local Wi-Fi cloning in place; state-board packs and more voices added |

Year-1 targets in the plan: 60% or more of students completing 4+ voice sessions a week; a 15–20%
lift in unit-test scores in Maths and Science against control classrooms; 3+ teacher lesson preps
a week; a 5–8 percentage point drop in Class 9–10 absenteeism and mid-year dropouts.

**What the plan depends on:** a supply of refurbished 4 GB phones with healthy batteries; about
3 GB of assets provisioned once per phone over USB (`scripts/vaniguru.sh up` or `clone`); offline
voice packs installed for each language; and the teacher, native-speaker and DPDP reviews.

## Known limits

- The first spoken word is slow on old phones: 8–10 s on the S9+.
- General-knowledge facts outside NCERT are unreliable; some answers were wrong in the eval.
- Viva questions written by the model can be vague.
- 10 of the 14 languages need a voice install on the phone. Their on-screen text is
  machine-written and awaits native review.
- No teacher, native-speaker or DPDP privacy review yet. All are needed before a pilot with children.
- No model is fine-tuned. "Training" in this repository means the eval-driven learning loop and a
  dataset export for a possible future fine-tune.
- The optional Docker build is untested.

## Repository layout

| Path | What |
|---|---|
| `app/` | The Android app (Kotlin, Jetpack Compose). `engine/` has STT, LLM and TTS; `domain/` has the voice loop, prompts, intent router and viva; `ui/` has the screens |
| `scripts/` | `vaniguru.sh` (single entry point) and its helpers: install, emulator, pack build, evals, smoke test |
| `tools/ncert/` | Fetch NCERT PDFs, extract text, build the FTS4 pack |
| `tools/eval/` | Answer, speech, viva and timing evals; the learning curve |
| `tools/viva/`, `tools/lesson/` | Data build for the NCERT-exercise viva and guided lessons |
| `tools/train/` | Training-dataset export |
| `docs/` | KRD, specs, reports; `docs/demo/` has the overview, demo scripts and the pitch deck |
| `setup.sh` | One command: check, build, install, push the assets |
| `Dockerfile`, `docker-compose.yml`, `docker/` | Optional container build (untested) |

## Optional: build in Docker (untested)

Docker is not needed for an Android project; this is an extra for anyone who wants a build without
installing the JDK and the Android SDK. An Android app cannot run inside Docker, so the container
only builds and tests.

**Status: the Docker image has not been built or run.** The machine this package was prepared on
has no Docker. What was run instead, on 30 Nov 2026, is the container's own entry script
(`docker/entrypoint.sh build`) directly on macOS with JDK 17.0.17 and the same SDK packages the
image installs. Result: APK built, no network permission, **997 unit tests, 0 failed, 1 skipped**.
The download links and checksums in the `Dockerfile` were checked the same day.

```bash
docker compose up --build
```

1. Checks the Sherpa-ONNX AAR against its pinned SHA-256.
2. Builds the debug APK (`./gradlew assembleDebug`).
3. Checks that the APK declares no `INTERNET` or `ACCESS_NETWORK_STATE` permission.
4. Copies the APK to `./out/vaniguru-debug.apk`.
5. Runs the unit tests (`./gradlew testDebugUnitTest`) and writes the totals to `./out/unit-tests.txt`.
6. Prints the next step: install on a phone from the host.

Optional services (`rag`, `retrieval-eval`, `dataset`, `tools-test`) and the limits are in
[SETUP.md](SETUP.md#9-optional-build-in-docker-untested). The image is `linux/amd64`; on
Apple-silicon Macs turn on Rosetta in Docker Desktop.

## Documentation

- [SETUP.md](SETUP.md): step-by-step setup, evals, troubleshooting
- [docs/demo/SOLUTION_OVERVIEW.md](docs/demo/SOLUTION_OVERVIEW.md): what it is and how it works
- [docs/LEARNING_AND_TRAINING.md](docs/LEARNING_AND_TRAINING.md): device setup, RAG build, the learning loop, dataset export
- [docs/demo/YOUTUBE_SCRIPT.md](docs/demo/YOUTUBE_SCRIPT.md): the 3-minute demo script
- [docs/KRD.md](docs/KRD.md): the technical requirements document

## Licence

Licence: to be added by the owner.
