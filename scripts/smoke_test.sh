#!/usr/bin/env bash
# The smoke test from docs/KRD.md §9 and §10 and docs/REVAMP_SPEC.md §0.8.5 and §00.10.5, driven
# over adb and asserted from logcat. Points 0-2, 2d, 2e, 3-10, 13 (languages), then 12 (background
# rule) and 11 (leaving clears everything), which runs last.
# No taps and no speaking needed: commands go through the debug receiver (§8.5, §10.7) and the
# app answers with SMOKE markers (§8.4, §10.6). Exit code 0 only if every point passes.
#
# Points 1-7 run on any build. Points 8-10 depend on what is on the device and are skipped
# with a note when it is missing: 8 needs the NCERT pack, 9 needs a real model, 10 needs a
# model with audio input (and macOS `say` on the host to make the test clip).
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"
require_device

mkdir -p "$ARTIFACTS"
STAMP="$(date +%Y%m%d-%H%M%S)"
LOG="$ARTIFACTS/smoke-$STAMP.log"
FAILS=0
MARK=0

adb_ logcat -c
"$ADB" -s "$SERIAL" logcat -v time VaniGuru:D AndroidTtsEngine:D LiteRtLlmEngine:D AndroidOfflineSttEngine:D GemmaAudioSttEngine:D NcertPackStore:D AndroidRuntime:E '*:S' > "$LOG" 2>/dev/null &
LOGCAT_PID=$!
trap 'kill $LOGCAT_PID 2>/dev/null || true' EXIT

mark() { MARK="$(wc -l < "$LOG" | tr -d ' ')"; }
since_mark() { tail -n +"$((MARK + 1))" "$LOG"; }

# expect <description> <extended regex> [timeout seconds] — looks only at lines after mark().
expect() {
  local desc="$1" re="$2" timeout="${3:-25}" i
  for i in $(seq 1 $((timeout * 4))); do
    if since_mark | grep -Eq -- "$re"; then ok "$desc"; return 0; fi
    sleep 0.25
  done
  bad "$desc   (no line matching: $re)"
  FAILS=$((FAILS + 1))
  return 1
}

# Wait, without failing, for the app to settle in a resting state.
settle() {
  local timeout="${1:-30}" i
  for i in $(seq 1 $((timeout * 4))); do
    if since_mark | grep -E 'SMOKE state ' | tail -1 | grep -Eq -- '->(IDLE|FOLLOW_UP)$'; then return 0; fi
    sleep 0.25
  done
  return 0
}

UI="python3 -I $ROOT/tools/device/ui.py"
export VANIGURU_SERIAL="$SERIAL"
# tap <text or content description>: one tap through uiautomator; a miss counts as a failure.
tap() {
  if $UI tap "$1" >/dev/null 2>&1; then ok "tapped \"$1\""; else bad "nothing on screen labelled \"$1\""; FAILS=$((FAILS + 1)); fi
}
shot() { adb_ exec-out screencap -p > "$ARTIFACTS/smoke-$STAMP-$1.png" 2>/dev/null || true; }

say "Point 0 — every launch: start flow L → R → P (docs/REVAMP_SPEC.md §0.3, acceptance 1, 4, 5)"
if [ "${SMOKE_SKIP_ONBOARDING:-0}" = "1" ]; then
  note "skipped (SMOKE_SKIP_ONBOARDING=1)"
else
  # The mic step only shows when the permission is missing (S-9); revoking stops the process.
  adb_ shell pm revoke "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
  adb_ shell pm clear-permission-flags "$PKG" android.permission.RECORD_AUDIO user-set user-fixed >/dev/null 2>&1 || true
  mark
  adb_ shell am force-stop "$PKG"
  adb_ shell am start -n "$ACTIVITY" >/dev/null
  expect "cold start is a clean start"  'SMOKE session\.clear reason=cold_start turns=0' 20 || true
  expect "legacy learner data wiped"     'SMOKE legacy\.wipe learner_db=(deleted|absent) prefs_removed=[0-9]+' 20 || true
  expect "cold launch opens the start flow" 'SMOKE route name=Onboarding' 20 || true
  if since_mark | grep -q 'onb\.step name=splash'; then bad "a splash was shown"; FAILS=$((FAILS + 1)); else ok "no splash"; fi
  expect "TTS ready"                    'tts\.ready locale=' 30 || true
  # §00.6.1: the voice of all 14 languages is checked, the tour reads the first 4 tiles that have one.
  expect "voice checked for 14 languages" 'SMOKE lang\.voice lang=ASSAMESE installed=' 20 || true
  nvoice="$( (since_mark | grep -Eo 'lang\.voice lang=[A-Z]+' || true) | sort -u | wc -l | tr -d ' ')"
  if [ "$nvoice" -eq 14 ]; then ok "lang.voice logged for 14 languages"; else bad "lang.voice for $nvoice languages"; FAILS=$((FAILS + 1)); fi
  langs=0
  for _ in $(seq 1 48); do
    langs="$( (since_mark | grep -Eo 'onb\.prompt lang=[A-Z]+' || true) | sort -u | wc -l | tr -d ' ')"
    [ "$langs" -ge 3 ] && break
    sleep 0.25
  done
  if [ "$langs" -ge 3 ] && [ "$langs" -le 4 ]; then ok "guided tour spoke $langs of the first 4 tiles"; else bad "guided tour spoke $langs languages"; FAILS=$((FAILS + 1)); fi
  shot onboarding-language
  tiles=0
  screen="$($UI list 2>/dev/null || true)"
  for name in Hinglish हिंदी English বাংলা मराठी తెలుగు தமிழ் ગુજરાતી اردو ಕನ್ನಡ ଓଡ଼ିଆ മലയാളം ਪੰਜਾਬੀ অসমীয়া; do
    echo "$screen" | grep -q "$name" && tiles=$((tiles + 1))
  done
  # The grid scrolls at 360x640: count what is on screen, then scroll and count the rest.
  if [ "$tiles" -lt 14 ]; then
    adb_ shell input swipe 540 1600 540 600 300 >/dev/null 2>&1 || true
    sleep 1
    screen2="$($UI list 2>/dev/null || true)"
    tiles=0
    for name in Hinglish हिंदी English বাংলা मराठी తెలుగు தமிழ் ગુજરાતી اردو ಕನ್ನಡ ଓଡ଼ିଆ മലയാളം ਪੰਜਾਬੀ অসমীয়া; do
      { echo "$screen"; echo "$screen2"; } | grep -q "$name" && tiles=$((tiles + 1))
    done
    adb_ shell input swipe 540 600 540 1600 300 >/dev/null 2>&1 || true
    sleep 0.5
  fi
  if [ "$tiles" -eq 14 ]; then ok "L shows 14 language tiles"; else bad "L shows $tiles of 14 language tiles"; FAILS=$((FAILS + 1)); fi
  # S-1: nothing from Main before the session starts.
  if $UI list 2>/dev/null | grep -q "Mic button"; then bad "Main's mic is visible during the start flow"; FAILS=$((FAILS + 1)); else ok "no Main control before the session"; fi
  mark
  tap "Hinglish"
  expect "language chosen"              'SMOKE onb\.step name=language value=HINGLISH' 10 || true
  expect "advanced to role"             'SMOKE tts\.lang=HINGLISH' 5 || true
  sleep 2
  shot onboarding-role
  if $UI list 2>/dev/null | grep -q "Teacher"; then ok "role tiles read Student/Teacher"; else bad "no Teacher tile"; FAILS=$((FAILS + 1)); fi
  if $UI list 2>/dev/null | grep -Eiq "vidyarthi|shikshak"; then bad "a Hindi role word is on screen"; FAILS=$((FAILS + 1)); fi
  tap "Student"
  expect "role chosen"                  'SMOKE onb\.step name=role value=STUDENT' 10 || true
  if since_mark | grep -q 'onb\.step name=class'; then bad "a class step was shown"; FAILS=$((FAILS + 1)); else ok "no class step"; fi
  sleep 1.5
  # P shows only because the mic was revoked above.
  if $UI list 2>/dev/null | grep -q "Abhi nahi"; then
    shot onboarding-mic
    tap "Abhi nahi"
  else
    note "mic step not shown (the mic is granted or the dialog can no longer appear)"
  fi
  expect "session started"              'SMOKE session\.start lang=HINGLISH role=STUDENT mic=(skipped|granted|denied) kind=start source=ui' 20 || true
  expect "Main entered"                 'SMOKE route name=Main' 10 || true
  expect "entry greeting"               'SMOKE greeting\.spoken kind=first' 20 || true
  # §00.7: any tap stops the intro at once (a chip tap here, through the debug receiver).
  sleep 1
  dbg inject "Yeh formula samjhao"
  expect "the intro stops for the next question" 'SMOKE greeting\.skipped at_ms=[0-9]+' 10 || true
  expect "greeting spoken in full"      'answer\.text text="Namaste! Main VaniGuru hoon, aapka offline AI tutor\.' 60 || true
  greet_line="$(since_mark | grep -m1 -Eo 'answer\.text text="Namaste![^"]*"' || true)"
  # §00.7: the fuller intro, at least 45 words, says offline and NCERT.
  words="$(echo "$greet_line" | sed 's/answer\.text text="//' | wc -w | tr -d ' ')"
  if [ "$words" -ge 45 ] && echo "$greet_line" | grep -q "offline" && echo "$greet_line" | grep -q "NCERT"; then
    ok "the intro has $words words and says offline and NCERT"
  else
    bad "the intro is too short or misses offline/NCERT ($words words)"; FAILS=$((FAILS + 1))
  fi
  # The intro names the classes VaniGuru covers ("Class 6 se 12"), never the learner's own class.
  if echo "$greet_line" | grep -Eiq 'nishaan|tota|mehmaan|aapki class|your class'; then
    bad "the greeting names an avatar or a class: $greet_line"; FAILS=$((FAILS + 1))
  else
    ok "the greeting names neither an avatar nor a class"
  fi
  sleep 3
  shot onboarding-main
  # Back to the demo state: the microphone granted, as flash_demo.sh installs it.
  adb_ shell pm grant "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
fi

say "Point 1 — cold greeting, offline (a cold launch plus a debug session start, §0.8.5)"
airplane="$(adb_ shell settings get global airplane_mode_on | tr -d '\r')"
if [ "$airplane" = "1" ]; then
  ok "Airplane Mode is on"
elif [[ "$SERIAL" == emulator-* ]]; then
  bad "Airplane Mode is OFF (run scripts/flash_demo.sh)"; FAILS=$((FAILS + 1))
else
  # The owner's phone: Airplane Mode is only read, never changed (docs/REVAMP_SPEC.md §0.8.5).
  note "Airplane Mode is off on $SERIAL (reported, not enforced on a real phone)"
fi
mark
adb_ shell am force-stop "$PKG"
adb_ shell am start -n "$ACTIVITY" >/dev/null
expect "app ready"                      'SMOKE app\.ready engine=(LiteRT-LM|Offline RAG)' 60 || true
expect "TTS engine initialised"         'tts\.ready locale=' 30 || true
dbg session "lang=HINGLISH role=STUDENT"
expect "debug session started"          'SMOKE session\.start lang=HINGLISH role=STUDENT mic=[a-z]+ kind=start source=debug' 20 || true
expect "greeting spoken"                'SMOKE greeting\.spoken kind=first' 30 || true
ENGINE="$(grep -m1 -Eo 'engine=(LiteRT-LM|Offline RAG)' "$LOG" || true)"
GENERATIVE=0; [ "$ENGINE" = "engine=LiteRT-LM" ] && GENERATIVE=1
# The pack opens during start-up; give its marker a moment, then remember whether it is there.
for _ in $(seq 1 40); do grep -Eq 'SMOKE knowledge\.(ready|absent)' "$LOG" && break; sleep 0.25; done
PACK=0; grep -Eq 'SMOKE knowledge\.ready chunks=[1-9]' "$LOG" && PACK=1
note "engine: ${ENGINE#engine=}   NCERT pack: $([ "$PACK" = 1 ] && grep -m1 -Eo 'knowledge\.ready chunks=[0-9]+' "$LOG" | cut -d= -f2 || echo absent) chunks"
settle 25

say "Point 2 — Ohm's Law doubt, answered without a question (§00.3)"
mark
dbg inject "Class 9 Science, Ohm's law samjhao."
expect "transcript accepted"            'SMOKE heard text=' || true
expect "routed to DOUBT / ohms_law"     'SMOKE intent=DOUBT topic=ohms_law' || true
expect "explanation streamed"           'SMOKE llm\.end tokens=[1-9]' 120 || true
expect "back to IDLE, nothing asked"    'SMOKE state SPEAKING->IDLE' 60 || true
if since_mark | grep -Eq 'SMOKE (socratic\.|followup\.asked)'; then bad "a check question was asked"; FAILS=$((FAILS + 1)); else ok "no socratic.* / followup.asked"; fi
if [ "$GENERATIVE" = 1 ]; then
  ans="$(since_mark | grep -m1 -Eo 'answer\.text text="[^"]*"' || true)"
  if echo "$ans" | grep -Eq '[?؟]"'; then bad "the answer ends with a question: $ans"; FAILS=$((FAILS + 1)); else ok "the answer does not end with a question"; fi
fi
settle 40

say "Point 2d — the session chain: a follow-up continues Ohm's law, an unrelated question does not (§0.6, acceptance 10, 12)"
mark
dbg new_session
expect "fresh session"                  'SMOKE session\.start lang=HINGLISH role=STUDENT .*kind=new source=debug' 20 || true
settle 20
mark
dbg inject "Class 9 Science, Ohm's law samjhao."
expect "Ohm's law starts the thread"    'SMOKE intent=DOUBT topic=ohms_law' 60 || true
expect "answered, nothing asked back"   'SMOKE state SPEAKING->IDLE' 120 || true
settle 60
mark
dbg inject "Iski unit kya hai?"
expect "a follow-up of the Ohm thread"  'SMOKE chain\.relation kind=follow_up thread="Ohm' 60 || true
if [ "$GENERATIVE" = 1 ]; then
  expect "the prompt carries the chain"  'SMOKE chain\.context turns=[1-9] chars=[1-9]' 60 || true
  expect "the answer names the ohm"     'answer\.text text="[^"]*([Oo]hm|ओम|Ω)' 120 || true
fi
settle 120
mark
dbg inject "Aur isko kaise naapte hain?"
expect "a second follow-up"             'SMOKE chain\.relation kind=follow_up thread="Ohm' 60 || true
settle 120
sleep 2
shot chain
mark
dbg inject "Bharat ki rajdhani kya hai?"
expect "an unrelated question is a new topic" 'SMOKE chain\.relation kind=new_topic' 60 || true
if [ "$GENERATIVE" = 1 ]; then
  expect "no chain in its prompt"       'SMOKE chain\.context turns=0 chars=0' 60 || true
  if expect "answered"                  'answer\.text text=' 120; then
    ans="$(since_mark | grep -m1 -Eo 'answer\.text text="[^"]*"' || true)"
    if echo "$ans" | grep -Eiq 'delhi|dilli|दिल्ली'; then ok "names Delhi"; else bad "no Delhi: $ans"; FAILS=$((FAILS + 1)); fi
    if echo "$ans" | grep -Eiq 'ohm|resistance'; then bad "Ohm's law leaked: $ans"; FAILS=$((FAILS + 1)); else ok "nothing of Ohm's law leaked"; fi
  fi
fi
settle 120

say "Point 2e — Naya session clears the conversation and keeps the choices (§0.4, acceptance 9)"
mark
dbg new_session
expect "the chain is cleared"           'SMOKE session\.clear reason=new_session turns=[1-9]' 20 || true
expect "language and role kept"         'SMOKE session\.start lang=HINGLISH role=STUDENT .*kind=new' 20 || true
settle 20
mark
dbg inject "Iski unit kya hai?"
expect "a follow-up now has nothing to follow" 'SMOKE chain\.relation kind=none' 60 || true
settle 120

say "Point 3 — barge-in under 100 ms"
mark
dbg inject "Class 9 Science, Ohm's law samjhao."
expect "speaking started"               'SMOKE state [A-Z_]+->SPEAKING' 120 || true
sleep 1
dbg mic
if expect "barge-in fired"              'SMOKE bargein elapsedMs=[0-9]+' ; then
  ms="$(since_mark | grep -Eo 'bargein elapsedMs=[0-9]+' | head -1 | cut -d= -f2)"
  if [ "$ms" -lt 100 ]; then ok "barge-in took ${ms} ms (< 100 ms)"; else bad "barge-in took ${ms} ms (>= 100 ms)"; FAILS=$((FAILS + 1)); fi
fi
expect "tts.stop() called"              'AndroidTtsEngine.*tts\.stop' || true
expect "now LISTENING"                  'SMOKE state [A-Z_]+->LISTENING' || true
mark
dbg mic                                  # tap again: stop listening; nothing was said
settle 20

say "Point 4 — Dheere Bolo and Dobara Bolo"
mark
dbg slow
expect "speed set to 0.85x"             'SMOKE tts\.speed rate=0\.85' || true
dbg repeat
expect "last response replayed"         'SMOKE repeat\.last chars=[1-9]' || true
expect "queued at 0.85x"                'tts\.enqueue chars=[0-9]+ rate=0\.85' || true
mark
dbg slow
expect "speed back to 1.0x"             'SMOKE tts\.speed rate=1\.0' || true

if [ "$PACK" = 1 ]; then
say "Point 5 — the viva intake: name, class, subject, chapter, then the viva with the name (§00.4)"
mark
dbg new_session
settle 20
mark
dbg inject "Viva lo"
expect "intake asks the name"           'SMOKE viva\.intake step=name source=ask' 30 || true
shot intake-name
mark
dbg inject "Mera naam Riya hai"
expect "name taken by voice"            'SMOKE viva\.intake\.answer step=name via=voice ok=true' 20 || true
expect "intake asks the class"          'SMOKE viva\.intake step=class' 20 || true
sleep 2; shot intake-class
mark
dbg inject "Class 10"
expect "intake asks the subject"        'SMOKE viva\.intake step=subject' 20 || true
sleep 2; shot intake-subject
mark
dbg viva_pick "subject:Science"
expect "intake asks the chapter"        'SMOKE viva\.intake step=chapter' 20 || true
sleep 2; shot intake-chapter
mark
dbg inject "Electricity"
expect "chapter fixed"                  'SMOKE viva\.chapter grade=10 subject="Science" .*chapter=11' 20 || true
TOTAL=3
if [ "$PACK" = 1 ] && expect "NCERT items read (V-10: n>=20)" 'SMOKE viva\.items chapter=10\|Science\|Science\|11 n=(2[0-9]|[3-9][0-9]) usable=(2[0-9]|[3-9][0-9])' 30; then
  # docs/VIVA_SPEC.md §5.1 and PM ruling V-10: 6 items, at least 3 types, no match/fill/TF.
  expect "viva set of 6 with 3 types"   'SMOKE viva\.set n=6 types=mcq:[0-9],short:[0-9],long:[0-9]' 20 || true
  if since_mark | grep -E 'SMOKE viva\.set' | grep -Eq 'match:|fill:|tf:'; then bad "match, fill or TF in the Electricity set"; FAILS=$((FAILS + 1)); fi
  if since_mark | grep -q 'SMOKE viva\.generated'; then bad "the model wrote viva questions"; FAILS=$((FAILS + 1)); else ok "no model-written questions"; fi
  expect "item 1 asked from the pack"   'SMOKE viva\.item k=1/6 type=mcq id=[0-9]+ src=(exemplar|exercise|intext)' 20 || true
  TOTAL=6
elif [ "$GENERATIVE" = 1 ]; then
  if expect "questions written"         'SMOKE viva\.generated n=[3-5] ' 180; then
    TOTAL="$(since_mark | grep -m1 -Eo 'viva\.generated n=[0-9]+' | cut -d= -f2)"
  fi
fi
for n in $(seq 1 "$TOTAL"); do
  expect "question $n asked"            "SMOKE viva\.question n=$n" 120 || true
  expect "waiting for answer $n"        'SMOKE state [A-Z_]+->(FOLLOW_UP|LISTENING)' 120 || true
  [ "$n" = 1 ] && { sleep 2; shot viva-question; }
  mark
  dbg inject "Pata nahi"
  expect "answer $n evaluated"          "SMOKE viva\.eval n=$n correct=(true|false)" 60 || true
done
expect "score said with the name"       'SMOKE viva\.score score=[0-6] total=[3-6] named=true' 90 || true
settle 60
sleep 1; shot viva-score
if grep -E 'Riya' "$LOG" | grep -q .; then
  bad "the name reached a log line"; grep -E 'Riya' "$LOG" | head -3; FAILS=$((FAILS + 1))
else
  ok "the name is in no log line (heard text included, V-11)"
fi

say "Point 5e — guided lesson: Electricity, authored Hinglish parts, a doubt, resume (LESSON_SPEC, V-1, V-10)"
if [ "$PACK" = 1 ]; then
  mark
  dbg new_session
  settle 20
  mark
  dbg inject "Class 10 Science Electricity padhao"
  expect "lesson resolved from the words" 'SMOKE lesson\.request source=voice resolved=full' 30 || true
  expect "lesson plan has 9 parts (V-10)" 'SMOKE lesson\.plan chapter=10\|Science\|Science\|11 n=9 groups=[0-9]+ source=pack script=pre' 30 || true
  expect "part 1 from the authored script" 'SMOKE lesson\.segment k=1 n=9 src=pre' 30 || true
  sleep 3; shot lesson-part
  # Cut the part short: the mic tap is a barge-in; then a doubt, then resume.
  mark
  dbg mic
  expect "barge-in remembers the sentence" 'SMOKE lesson\.bargein k=1 sentence=[0-9]+' 10 || true
  dbg mic
  settle 20
  mark
  dbg inject "Electric current ki SI unit kya hai?"
  expect "doubt answered in the lesson"  'SMOKE lesson\.doubt k=1 scope=(chapter|other|none)' 150 || true
  settle 120
  mark
  dbg inject "aage"
  expect "resumed where it stopped"      'SMOKE lesson\.resume k=1 sentence=[0-9]+' 20 || true
  expect "part 1 resumed"                'SMOKE lesson\.segment k=1 n=9 src=pre words=[0-9]+ from=[0-9]+' 20 || true
  expect "gap from aage to audio"        'SMOKE lesson\.gap k=1 ms=[0-9]+' 20 || true
  expect "checkpoint after the part"     'SMOKE state [A-Z_]+->FOLLOW_UP' 240 || true
  mark
  dbg lesson_action CONTINUE
  expect "part 2 starts"                 'SMOKE lesson\.segment k=2 n=9 src=pre' 20 || true
  expect "gap to part 2"                 'SMOKE lesson\.gap k=2 ms=[0-9]+' 20 || true
  if since_mark | grep -q 'SMOKE llm\.prompt kind=lesson'; then bad "an authored part called the model"; FAILS=$((FAILS + 1)); else ok "authored parts need no model"; fi
  mark
  dbg lesson_action END
  expect "lesson ends on request"        'SMOKE lesson\.end reason=user covered=[0-9]+/9' 20 || true
  settle 30
else
  note "skipped: no NCERT pack on the device"
fi

say "Point 5b — after Ohm's law the chapter is offered after the name"
mark
dbg new_session
settle 20
mark
dbg inject "Ohm's law kya hai?"
expect "Ohm's law answered"             'SMOKE state SPEAKING->IDLE' 120 || true
settle 60
mark
dbg inject "Quiz lo"
expect "intake asks the name"           'SMOKE viva\.intake step=name' 30 || true
mark
dbg inject "Aman"
expect "chapter offered from the session" 'SMOKE viva\.intake step=chapter source=session' 20 || true
mark
dbg inject "Haan"
expect "offer accepted"                 'SMOKE viva\.chapter grade=10 subject="Science"' 20 || true
settle 120
mark
dbg viva_cancel
settle 20

say "Point 5c — a real question leaves the intake"
mark
dbg new_session
settle 20
mark
dbg inject "Viva lo"
expect "intake started"                 'SMOKE viva\.intake step=name' 30 || true
sleep 1
dbg viva_pick "name:skip"
expect "class step"                     'SMOKE viva\.intake step=class' 20 || true
dbg viva_pick "class:10"
expect "subject step"                   'SMOKE viva\.intake step=subject' 20 || true
dbg viva_pick "subject:Science"
expect "at the chapter step"            'SMOKE viva\.intake step=chapter' 30 || true
mark
dbg inject "Bharat ki rajdhani kya hai?"
expect "intake left for a new question" 'SMOKE viva\.cancel reason=new_question' 20 || true
expect "and the question answered"      'SMOKE intent=(GENERAL|DOUBT) topic=' 30 || true
settle 60

say "Point 5d — New session forgets the name"
mark
dbg new_session
settle 20
mark
dbg inject "Viva lo"
expect "the name is asked again"        'SMOKE viva\.intake step=name' 30 || true
dbg viva_cancel
settle 20
else
say "Point 5 — curated viva with a spoken score (no pack: no chapter list)"
mark
dbg viva
expect "viva started"                   'SMOKE viva\.start topic=' || true
for n in 1 2 3; do
  expect "question $n asked"            "SMOKE viva\.question n=$n" 60 || true
  mark
  dbg inject "Mera jawab number $n"
  expect "answer $n evaluated"          "SMOKE viva\.eval n=$n correct=(true|false)" || true
done
expect "final score announced"          'SMOKE viva\.score score=[0-3] total=3' 60 || true
settle 30
fi

say "Point 6 — Teacher mode, Photosynthesis kitchen analogy"
mark
dbg mode TEACHER
dbg inject "Photosynthesis ko gaon ke example se kaise samjhau?"
expect "routed to TEACHER_PREP"         'SMOKE intent=TEACHER_PREP topic=photosynthesis' || true
expect "analogy spoken"                 'SMOKE teacher\.analogy topic=photosynthesis' 60 || true
sleep 2
dbg mode STUDENT

say "Point 7 — friendly fallbacks, zero crashes"
mark
dbg noise
expect "noise / silence prompt"         'SMOKE fallback kind=NOISE' || true
settle 20
mark
dbg inject "Aaj ka cricket score kya hai?"
if [ "$GENERATIVE" = 1 ]; then
  # With a real model this is a general question: the model answers, and must say it is offline.
  # Live information is never guessed: a fixed offline line (docs/KRD.md §11.2).
  expect "live-info question recognised" 'SMOKE intent=GENERAL topic=none' || true
  expect "said plainly it is offline"   'SMOKE fallback kind=LIVE' 30 || true
else
  expect "out-of-syllabus declined"     'SMOKE fallback kind=OUT_OF_SYLLABUS' || true
fi
settle 40
mark
dbg inject "Yeh formula samjhao"
expect "vague query clarified"          'SMOKE fallback kind=VAGUE' || true
settle 20

say "Point 8 — answer from the NCERT pack (a topic outside the 12 curated ones)"
if [ "$PACK" = 1 ]; then
  mark
  dbg mode STUDENT
  dbg inject "${VANIGURU_NCERT_QUESTION:-Class 9 Science, sound wave ki frequency aur pitch ka kya rishta hai?}"
  expect "passages retrieved"           'SMOKE rag\.search hits=[1-9][0-9]* top="NCERT' 30 || true
  expect "routed to NCERT answer"       'SMOKE intent=DOUBT topic=ncert' || true
  if [ "$GENERATIVE" = 1 ]; then
    expect "model answered from passages" 'SMOKE llm\.end tokens=[1-9]' 120 || true
  else
    expect "extractive answer spoken"   'SMOKE rag\.extract chars=[1-9]' 30 || true
  fi
  settle 60
else
  note "skipped: no NCERT pack on the device (scripts/build_pack.sh, then scripts/flash_demo.sh)"
fi

say "Point 8b — speed changes (docs/VOICE_PLAN.md A1, A2, A6): first chunk, preface reuse, memory marker"
if [ "$GENERATIVE" = 1 ]; then
  mark
  dbg flags
  expect "speed flags on (A2 killed on the S9+, see SPEED_REPORT)" 'SMOKE flags a1=1 a2=0 a3=1 a6=1 a7=1' 10 || true
  mark
  dbg inject "Class 10 Science, electric power kise kehte hain aur iski unit kya hai?"
  expect "first chunk released early"   'SMOKE tts\.first_chunk words=([6-9]|1[0-2]) reason=(clause|cap|sentence)' 120 || true
  expect "prompt size logged"           'SMOKE llm\.prompt kind=grounded chars=[0-9]+ ' 30 || true
  settle 120
  mark
  dbg mem
  expect "memory marker"                'SMOKE mem\.pss kb=[0-9]+ ' 10 || true
else
  note "skipped: no model on the device"
fi

say "Point 9 — general question answered by the model"
if [ "$GENERATIVE" = 1 ]; then
  mark
  dbg inject "Bharat ki rajdhani kya hai?"
  expect "routed to GENERAL"            'SMOKE (intent=GENERAL topic=none|intent=DOUBT topic=ncert)' 30 || true
  expect "model answered"               'SMOKE llm\.end tokens=[1-9]' 120 || true
  settle 60
else
  note "skipped: no model on the device (see docs/DEMO_RUNBOOK.md, Phase 1)"
fi

say "Point 10 — speech recognised by the model's audio encoder"
if [ "$GENERATIVE" = 1 ] && command -v /usr/bin/say >/dev/null 2>&1 && command -v afconvert >/dev/null 2>&1; then
  CLIP="$ARTIFACTS/smoke-question.wav"
  /usr/bin/say -v "${VANIGURU_SAY_VOICE:-Lekha}" -o "$ARTIFACTS/smoke-question.aiff" "Bharat ki rajdhani kya hai" 2>/dev/null \
    || /usr/bin/say -o "$ARTIFACTS/smoke-question.aiff" "What is the capital of India"
  afconvert -f WAVE -d LEI16@16000 -c 1 "$ARTIFACTS/smoke-question.aiff" "$CLIP"
  adb_ push "$CLIP" /data/local/tmp/vaniguru_q.wav >/dev/null
  adb_ shell "cat /data/local/tmp/vaniguru_q.wav | run-as $PKG sh -c 'mkdir -p files/debug && cat > files/debug/q.wav'"
  adb_ shell rm -f /data/local/tmp/vaniguru_q.wav
  mark
  dbg transcribe "/data/user/0/$PKG/files/debug/q.wav"
  if expect "clip transcribed"          'SMOKE stt\.transcript(\.failed| text="[^"]+")' 120; then
    if since_mark | grep -q 'stt\.transcript\.failed'; then
      bad "transcription failed: $(since_mark | grep -m1 -Eo 'stt\.transcript\.failed.*')"; FAILS=$((FAILS + 1))
    else
      note "heard: $(since_mark | grep -m1 -Eo 'stt\.transcript text="[^"]+"' | cut -d'"' -f2)"
      expect "transcript answered"      'SMOKE llm\.end tokens=[1-9]' 120 || true
    fi
  fi
  settle 60
else
  note "skipped: needs a model on the device and macOS say/afconvert on the host"
fi

say "Point 13 — more Indian languages (§00.6)"
for code in BENGALI URDU; do
  mark
  dbg lang "$code"
  expect "$code selected"               "SMOKE lang\.selected lang=$code tts=[a-zA-Z-]+ stt=(sherpa|android|gemma)" 20 || true
  settle 20
  if [ "$GENERATIVE" = 1 ] && [[ "$SERIAL" == emulator-* ]]; then
    mark
    if [ "$code" = BENGALI ]; then dbg inject "ভারতের রাজধানী কী?"; else dbg inject "بھارت کا دارالحکومت کیا ہے؟"; fi
    if expect "$code answered"          'answer\.text text="' 180; then
      ans="$(since_mark | grep -m1 -Eo 'answer\.text text="[^"]*"' || true)"
      if [ "$code" = BENGALI ]; then re='[ঀ-৿]'; else re='[؀-ۿ]'; fi
      if echo "$ans" | python3 -I -c "import re,sys; t=sys.stdin.read(); sys.exit(0 if re.search('$re', t) else 1)"; then ok "$code answer in its script"; else bad "$code answer not in its script: $ans"; FAILS=$((FAILS + 1)); fi
    fi
    settle 120
  else
    note "$code answer script check runs on the emulator with a model only"
  fi
done
mark
dbg lang HINGLISH
settle 20

say "Point 12 — the background rule: a short switch keeps the session, a long one clears it (§0.4, acceptance 7)"
mark
dbg bg_timeout 5000
expect "timeout shortened (debug)"      'SMOKE session\.bg_timeout ms=5000' 10 || true
dbg session "lang=HINGLISH role=STUDENT"
expect "session started"                'SMOKE session\.start .*source=debug' 20 || true
settle 20
mark
dbg inject "Class 9 Science, Ohm's law samjhao."
expect "one question answered"          'SMOKE intent=DOUBT topic=ohms_law' 60 || true
settle 120
mark
adb_ shell input keyevent KEYCODE_HOME
sleep 2
adb_ shell am start -n "$ACTIVITY" >/dev/null
sleep 2
if since_mark | grep -q 'SMOKE session\.clear'; then bad "a 2 s switch cleared the session"; FAILS=$((FAILS + 1)); else ok "a 2 s switch keeps the session"; fi
dbg chain
expect "the chain is intact"            'SMOKE chain\.dump turns=1 ' 10 || true
mark
adb_ shell input keyevent KEYCODE_HOME
sleep 7
adb_ shell am start -n "$ACTIVITY" >/dev/null
expect "7 s away clears it"             'SMOKE session\.clear reason=background turns=[0-9]+ away_s=[0-9]+' 10 || true
expect "back on the start flow"         'SMOKE route name=Onboarding' 10 || true
dbg bg_timeout default
sleep 1

say "Point 11 — leaving clears everything (§0.4, §0.5, acceptance 5, 6)"
mark
dbg session "lang=HINGLISH role=STUDENT"
expect "session started"                'SMOKE session\.start .*source=debug' 20 || true
settle 20
mark
dbg inject "Class 9 Science, Ohm's law samjhao."
expect "one question answered"          'SMOKE intent=DOUBT topic=ohms_law' 60 || true
settle 120
mark
adb_ shell input keyevent KEYCODE_BACK
sleep 0.5
adb_ shell input keyevent KEYCODE_BACK
expect "first back shows the hint"      'SMOKE session\.back_hint' 10 || true
expect "second back ends the session"   'SMOKE session\.clear reason=back turns=[1-9]' 10 || true
sleep 2
if adb_ shell dumpsys activity activities 2>/dev/null | grep -q "$PKG/.MainActivity"; then
  bad "the activity is still there after leaving"; FAILS=$((FAILS + 1))
else
  ok "the app closed and left Recents"
fi
mark
adb_ shell am start -n "$ACTIVITY" >/dev/null
expect "relaunch opens the start flow"  'SMOKE route name=Onboarding' 15 || true
sleep 10
if since_mark | grep -q 'SMOKE route name=Main'; then bad "the relaunch went to Main"; FAILS=$((FAILS + 1)); else ok "no Main without the start flow"; fi
shot relaunch-onboarding
dbs="$(adb_ shell "run-as $PKG ls databases" 2>/dev/null | tr -d '\r' || true)"
if echo "$dbs" | grep -q 'learner\.db'; then bad "learner.db is on the phone: $dbs"; FAILS=$((FAILS + 1)); else ok "no learner.db ($(echo $dbs | tr '\n' ' '))"; fi
prefs="$(adb_ shell "run-as $PKG cat shared_prefs/vaniguru_prefs.xml" 2>/dev/null | tr -d '\r' || true)"
others="$(echo "$prefs" | grep -Eo 'name="[^"]+"' | grep -v 'name="mic_asked"' || true)"
if [ -n "$others" ]; then bad "prefs hold more than mic_asked: $others"; FAILS=$((FAILS + 1)); else ok "prefs hold nothing but mic_asked"; fi
mark
dbg session "lang=HINGLISH role=STUDENT"
expect "a new session"                  'SMOKE session\.start .*source=debug' 20 || true
settle 20
mark
dbg inject "Iski unit kya hai?"
expect "nothing of the last session"    'SMOKE chain\.relation kind=none' 60 || true
settle 120

# Only our own process counts: Google Play Services crashes by itself on a fresh emulator in
# Airplane Mode, and that is not VaniGuru's failure.
if grep -Eq "AndroidRuntime.*Process: ${PKG//./\\.}[, ]" "$LOG"; then
  bad "VaniGuru crashed"; grep -E -B1 -A14 "Process: ${PKG//./\\.}[, ]" "$LOG" | head -40; FAILS=$((FAILS + 1))
else
  ok "no crash from $PKG in logcat"
fi
OWN_TAGS="VaniGuru|AndroidTtsEngine|LiteRtLlmEngine|AndroidOfflineSttEngine|GemmaAudioSttEngine|NcertPackStore"
if grep -Eq " E/($OWN_TAGS)" "$LOG"; then
  bad "VaniGuru logged errors"; grep -E " E/($OWN_TAGS)" "$LOG" | head -10; FAILS=$((FAILS + 1))
else
  ok "no error-level lines from VaniGuru's own tags"
fi
if [ -n "$(adb_ shell pidof "$PKG" | tr -d '\r')" ]; then ok "process still alive"; else bad "process died"; FAILS=$((FAILS + 1)); fi

adb_ exec-out screencap -p > "$ARTIFACTS/screen-$STAMP.png" 2>/dev/null || true

echo
if [ "$FAILS" -eq 0 ]; then
  say "SMOKE TEST PASSED (${ENGINE:-engine unknown}, pack $([ "$PACK" = 1 ] && echo present || echo absent)). Log: ${LOG#$ROOT/}"
else
  say "SMOKE TEST FAILED — $FAILS check(s) failed. Log: ${LOG#$ROOT/}"
  exit 1
fi
