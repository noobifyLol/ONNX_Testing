# Point & Learn

Point at something on camera and the app reads it out loud.

Point & Learn is a Java Swing desktop app made so it also works for people who are blind
or have low vision. A small Python helper watches your webcam with two pretrained hand
models (run with ONNX Runtime) and tells the Java app where your index fingertip is. You
press the **space bar** (or the big **Start** button, or say **"start"**), hold your finger
just under a word or circle some text, and the app notices when you're done. It reads the
text, printed or clearly handwritten, and says it out loud. The meaning (Free Dictionary
API) shows on screen, and words can be kept in an encrypted vocab notebook. Voice uses
the speech built into Windows, so it works offline.

```
 webcam ─▶ vision_tracker/app.py (Python, no window)
             palm detection ─▶ hand landmarks (ONNX Runtime)
             prints 1 JSON line per frame: fingertip, knuckle, hand found, JPEG frame
                    │  stdout
                    ▼
           PythonBridge (Java, background thread, Gson) ─▶ PointResult (x, y, holding)
                    │
   SelectionController: 3-2-1 countdown ─▶ finger trail until End
                        ─▶ pointed / circled / no hand ─▶ crop
                    │
   OcrBridge ─▶ vision_tracker/ocr.py (RapidOCR): 3 tries at the crop ─▶ vote ─▶ words in order
     (not installed? TextReader does it with Tesseract, printed text only)
                    │
   DictionaryClient (HttpClient + Gson + HashMap cache) ─▶ definition
                    │
   VocabNotebook (ArrayList ─▶ extended Vigenère cipher ─▶ notebook.dat)

 space bar / Start button ─▶ start, end
 microphone ─▶ voice/voice_helper.ps1 (Windows speech, offline) ─▶ VoiceBridge
                 "start" "end" "repeat" ...            ◀─ SAY <text> (read out loud)
```

## Setup (Windows)

You need **Java 21** and **Python 3.10+**. Gradle is included (`gradlew`). If you
also have an older Java (like 17), that's fine: Gradle finds Java 21 by itself (and
downloads it if it's missing). Start the app with `.\gradlew run`, not your editor's Run
button, which may use the older Java.

Voice needs nothing extra: it uses the English (United States) speech recognizer and
voices that come with Windows.

1. One-time setup: makes a Python virtual environment, installs `numpy`,
   `opencv-python-headless`, `onnxruntime` and `rapidocr` (the text reader, its models come
   inside the package), and downloads the hand models and the
   English OCR data:

   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\setup.ps1
   ```

   It downloads three files that are not in this repo:

   | File | Goes to | From |
   |---|---|---|
   | `palm_detection_full_inf_post_192x192.onnx` | `vision_tracker/models/` | PINTO0309/hand-gesture-recognition-using-onnx |
   | `hand_landmark_sparse_Nx3x224x224.onnx` | `vision_tracker/models/` | PINTO0309/hand-gesture-recognition-using-onnx |
   | `eng.traineddata` | `tessdata/` | tesseract-ocr/tessdata_fast |

   You can also do it by hand: `pip install -r vision_tracker/requirements.txt`, then
   `python scripts/download_assets.py`.

2. Run the app:

   ```powershell
   .\gradlew run
   ```

   The first time, it asks you to choose a notebook password.

**Updating from an older copy?** The text reader is a new package, so run this once on each
computer (without it the app still works, but handwriting comes out wrong):

```powershell
vision_tracker\.venv\Scripts\python.exe -m pip install -r vision_tracker\requirements.txt
```

### Options

Anything after `--args` is passed to the Python helper:

```powershell
.\gradlew run --args="--camera 1"
```

```powershell
.\gradlew run --args="--width 640 --height 480"
```

The camera runs at 1280x720 by default: OCR needs letters about 8 pixels tall or more,
and at 640x480 normal print is too small.

```powershell
.\gradlew run --args="--fake"
```

`--fake` streams a made-up page of text with a fake fingertip circling the word
"serendipity". It needs no webcam, no models and no onnxruntime, so it is the quickest
way to try the whole app or work on the Java side.

The app picks Python in this order: the `POINTLEARN_PYTHON` environment variable,
`vision_tracker/.venv`, then `python` on the PATH.

The voice helper listens to Windows' default microphone, unless that one looks virtual
(for example the Oculus / Meta Quest app's "Headset Microphone"), then it uses the
laptop's own mic. To pick one yourself, set `POINTLEARN_MIC` to `default` or to part of
the microphone's name before starting the app.

## Using it

The app talks you through it. When it starts it says "Point and Learn is ready".

1. Hold a page (book, sign, worksheet) up to the camera. You can hold it in one hand and
   point with the other: the app follows the hand with the stretched-out finger.
2. Press the **space bar** (anywhere on the Camera tab), click the big green **Start**
   button, or say **"start"**. Making a fist and then opening your hand works too.
3. The app counts **"3, 2, 1, go"** out loud. A **high beep** means the camera sees your
   hand, a **low beep** means it lost it.
4. After "go", **point just under a word** with your index fingertip and hold still (a
   green ring fills up around it), or **circle** some text. A yellow trail follows your
   finger.
5. It **stops by itself** when the ring is full, the circle is closed or your hand is
   gone. After a circle it says **"Got it. Hand away."** and waits until your hand no longer
   covers the text. To stop sooner, press the **space bar** again or say **"end"**.
6. It reads the text out loud, and the words it read get a green box on the picture:
   - **Pointed** (your finger rested at the end): the word just above your fingertip.
   - **Circled** (your trail closed a loop): everything inside, in reading order.
   - **No hand seen**: everything the camera can read.

| The countdown | Circling a word |
|---|---|
| ![The app counting down, with "Get ready... 2" on the button](docs/images/2026-12-23-countdown.jpg) | ![A finger circling the word CAT, with a yellow trail around it on the laptop screen](docs/images/2026-12-23-circling-cat.jpg) |

Both pictures are from a phone video of the app running on the laptop (12/23/26).

That's the whole job. Press **R** (or say "repeat") to hear it again. The meaning shows
on screen; turn on Settings > "Also read the meaning of a pointed word" to hear it too.
**Save to notebook** keeps a word with today's date.

Turn off Settings > "Stop drawing by itself" if you'd rather always press End. Drawing
then stops after 20 seconds at the latest. When the fist gesture starts it, drawing stops
after 3 seconds (Settings > Drawing time).

### Keys and voice commands

| Key | Say | What happens |
|---|---|---|
| Space | start | 3-2-1 countdown, then point at a word or circle text |
| Space | end (or done, finish) | stop and read it out now |
| R | repeat | say the last thing again |
| Esc | cancel | stop the selection, or stop talking |
| H | help | hear how it works |

Keys work anywhere on the Camera tab except while you're typing a word. While the app is
talking it only listens to a clear command word, and not to one it just said itself. The
sidebar shows "Voice: listening (microphone name) |||" with your microphone
level and the last command it heard. If the microphone sends no sound, the app says so
and you can keep using the space bar.

Tabs:

- **Camera**: live video with the hand skeleton, countdown, trail and selection box. The
  sidebar shows the word, part of speech, definition, a preview of what was read, a
  "type a word" box, and recent words (click one to see it again).
- **Vocab notebook**: table of saved words. **Delete** removes the selected rows,
  **Export to CSV** writes a spreadsheet copy (not encrypted).
- **Settings**: change the notebook password (re-encrypts the file), countdown length,
  drawing time after a gesture start, gesture on/off, restart the camera helper, and
  **Voice**: voice commands on/off, read out loud on/off, also read the meaning (off by
  default), "ignore other talking" on/off, speaking speed, and a button that opens
  Windows' sound settings to pick the microphone. Voice is on by default, because
  someone who can't see the screen can't find the setting.

The countdown defaults to 3 seconds. Change **Settings > Countdown before pointing** to
any value from 1 to 60 seconds; the selected value is saved and shown on the Start button.

Your notebook lives at `%USERPROFILE%\.pointandlearn\notebook.dat`, encrypted with your
password. If you forget the password, the words can't be recovered. Choose **Start a new
notebook** and the old file is kept as `notebook.dat.bak`.

**Tips:** good light, text big and flat, point just *under* the word so your finger
doesn't cover it, and hold still until the ring is full. Keep the drawing hand far enough
away that the camera sees your whole hand. Print and clear, separate handwritten
letters both work; joined-up cursive and fancy logos are still hard. Write with a dark
marker, since thin or faint strokes are easy to lose. The preview is not mirrored, because
mirrored text can't be read by OCR.

## How the parts fit

For a code-level explanation of the problems and fixes, see
[How the program was fixed](docs/FIXES.md). The issue-by-issue investigation log
is in [docs/PROBLEMS.md](docs/PROBLEMS.md).

| Class | Job |
|---|---|
| `Main` | Look and feel, password prompt, opens the window |
| `PythonBridge` | Starts `app.py` with `ProcessBuilder`, reads JSON lines on a background thread with Gson, decodes frames, smooths the fingertip with a queue |
| `VoiceBridge` | Starts `voice/voice_helper.ps1` the same way, reads what it heard (and which mic, mic problems), sends it text to say |
| `VoiceCommands` | The command words, and turning what Windows heard into a command (with a confidence check) |
| `Narration` | What the app says out loud: welcome, help, the text that was read, meanings |
| `Sounds` | High / low beeps when the camera finds or loses your hand |
| `PointResult` | One frame's pointer: `x`, `y`, `holding` (+ knuckle and the 21 landmarks for drawing, finger counting for the gesture) |
| `AppWindow` | The three tabs, the big Start/End button and keys (space, Esc, R, H), background workers for OCR and lookups, what gets read out |
| `CameraPanel` | Graphics2D drawing: video, hand skeleton, countdown, trail, bounding box |
| `SelectionController` | Countdown → drawing → box state machine, `ArrayList<Point>` trail with times, pointed (finger rested) vs circled (closed loop) vs no hand (whole picture), waits for End, hand found/lost, fist→open gesture |
| `OcrBridge` | Starts `vision_tracker/ocr.py` in its own process, sends it the crop as one JSON line, gets the words, boxes and confidence back |
| `TextReader` | Cleans up the words for both readers, and is the backup reader. Tess4J OCR: crop → grayscale → scale 2x → even out the light → words with confidence and boxes (mode 6, mode 11 if weak) → drop junk → reading order → word nearest the fingertip |
| `DictionaryClient` | `HttpClient` + Gson for `api.dictionaryapi.dev`, `HashMap<String, String>` cache, friendly errors |
| `VocabEntry` | One saved word (word, definition, date) |
| `VocabNotebook` | `ArrayList<VocabEntry>`, encrypted file save/load, CSV export |
| `Cipher` | Caesar cipher from class, extended to a 256-symbol Vigenère cipher |
| `AppLog` | Writes errors, crashes and Python's error output to `logs/pointandlearn.log` |

### How it decides what you meant

Every fingertip position of the drawing hand is saved with its time. When the drawing ends,
`SelectionController.classify()` looks for:

1. **No positions at all** (the camera never saw your hand): read the whole picture.
2. **A closed loop**: of all loops in the trail, the one with the most inside, so the way
   there and the way out don't count. It must come back near its
   start (within 6% of the frame width, or 35% of the loop's size), be at least 4% of
   the frame wide and tall, run at least 1.3 × (width + height), and enclose at least
   30% of its box (shoelace formula). The last check is why overshooting a word and
   coming back is not a circle.
3. **A resting point**: every position from the last 0.5 s within 4% of the frame width
   of the final fingertip.
4. Loop found, and the finger didn't then rest somewhere outside it: **circled**, the box
   is just that loop + 10 px. Words that are mostly inside count, and three or more circled
   lines are read whole. Otherwise **pointed**: a strip above the resting fingertip
   (22% of the frame width each side, 22% of its height above, 3% below), then the word
   closest to the fingertip.

If nothing is read there, the whole picture is read as a backup: the word closest to the
fingertip, or the words around the circle.

### Reading the text

`vision_tracker/ocr.py` reads the crop three ways, because each one fails on different
pictures:

1. **raw**: the model finds the lines and reads them in the picture as it is.
2. **flat**: the same after dividing by the background light, so paper is white and ink is
   dark, shrunk to 736 px (the model misses thin marker letters when they're huge).
3. **ink**: our own code finds the rows of dark strokes and the model only reads them.

Then they vote. Answers with the same letters count together ("C AT" = "CAT"), weighted by
length and confidence. Java drops leftovers under 55% confidence (75% for 1-2 letters).

If `rapidocr` isn't installed or stops, `TextReader` uses Tesseract: gray, 2x bigger, light
evened out half way, contrast stretched, page mode 6 then 11. It's fine for print but
mostly can't read handwriting.

The camera runs at 1280x720 because Tesseract reads almost nothing when letters are 6 px
tall or less. [docs/FIXES.md](docs/FIXES.md) explains every fix, and
[docs/PROBLEMS.md](docs/PROBLEMS.md) has the tests and log lines behind them.

### The JSON line protocol

Every frame, `vision_tracker/app.py` prints one line:

```json
{"type":"frame","hand_found":true,"drawing":true,"hand":3,"tip":[412.3,198.0],"knuckle":[398.1,260.4],
 "landmarks":[[x,y], ... 21 points],"width":640,"height":480,"fps":29.1,
 "frame":"<base64 JPEG>"}
```

`tip` is landmark 8 (index fingertip) and `knuckle` is landmark 5 (index knuckle), both
in frame pixels. When no hand is found these are `null`. `drawing` is false for a hand
that doesn't point, like the one holding the page. `hand` is the number of the hand that
draws, a new number means another hand took over (0 = none). Problems arrive as
`{"type":"error","message":"..."}` and are shown in the app. Debug output goes to stderr,
which Java prints to the console.

The helper runs the palm detector to find hands, then the landmark model on a rotated
224×224 crop of each (up to three). On the next frame it tracks each hand from its previous
landmarks (MediaPipe-style) and picks the one with a straight finger reaching out of the
palm. It keeps running the palm detector until it has a drawing hand. It exits by
itself when the Java app closes its stdin, so it can't keep the webcam locked.

### The voice helper

`voice/voice_helper.ps1` runs in Windows PowerShell and uses `System.Speech`. It listens
for the command words plus a dictation grammar. Dictation catches everything else, so a
sentence like "let's start the movie" comes back as the whole sentence and is ignored.
A lone "end" often comes back from dictation as "and"; `VoiceCommands` maps that back
to "end".

`System.Speech` can only open Windows' default microphone by itself. If that one looks
virtual (Oculus, "virtual", VB-Audio, Voicemeeter...), the helper records the real mic
with the Windows `waveIn` API and hands the sound to the recognizer as a stream
(`-Mic auto`, the default; `-Mic default` or `-Mic <part of a name>` to choose).

It prints one JSON line per event:

```json
{"type":"ready","listening":true,"speaking":true,"recognizer":"Microsoft Speech Recognizer 8.0 for Windows (English - US)","voice":"Microsoft David Desktop","mic":"Microphone Array (Intel® Smart"}
{"type":"heard","text":"start","confidence":0.93,"grammar":"commands","while_speaking":false,"said":""}
{"type":"level","value":37}
{"type":"signal","problem":"NoSignal"}
```

and reads one command per line: `SAY <text>`, `NOW <text>` (cuts off what it's saying),
`HUSH`, `RATE <-10..10>`, `LISTEN ON`, `LISTEN OFF`. `while_speaking` is true for anything
heard while it was talking (or 0.8 s after), and `said` is what it said in the last 2 s.
Java then only accepts a confident command that doesn't sound like those words. Like `app.py`, it quits as soon as Java closes its
stdin. To test it without a microphone, give it a WAV file:

```powershell
powershell -ExecutionPolicy Bypass -File voice\voice_helper.ps1 -Words "start,end" -InputWav test.wav
```

### Encryption

The Caesar cipher shifts every letter by the same amount. `Cipher` extends it twice:

- **Vigenère:** the shift changes every character, taken from the password
  (`shift[i] = password[i % length]`).
- **Extended alphabet:** it works on all 256 byte values instead of 26 letters, so
  spaces, punctuation, newlines and accented letters are encrypted too and come back
  exactly.

```
encrypt: c[i] = (p[i] + k[i mod m]) mod 256
decrypt: p[i] = (c[i] - k[i mod m]) mod 256
```

The file ends with a SHA-256 of the contents, so a wrong password is detected instead of
loading garbage. This is a classroom cipher; real apps should use AES.

## Course requirements

| Requirement | Where |
|---|---|
| File I/O | `VocabNotebook` (encrypted save/load, CSV export), settings in `AppWindow`, reading the helper's output stream in `PythonBridge` |
| Data structures | `ArrayList<Point>` trail (`SelectionController`), `ArrayList<VocabEntry>` (`VocabNotebook`), `HashMap<String, String>` cache (`DictionaryClient`), `ArrayDeque` smoothing queue (`PythonBridge`), `LinkedHashSet` de-duplication (`TextReader`) |
| API | Free Dictionary API with `java.net.http.HttpClient` + Gson |
| Graphics | `CameraPanel` (Graphics2D) |
| Extended string encryption | `Cipher` (Caesar → extended Vigenère) |

## Tests

```powershell
.\gradlew test
```

The unit tests cover the cipher, notebook save/load/wrong password/password change, CSV
quoting, bounding box padding and clamping, finger counting, OCR text cleaning,
dictionary JSON parsing, the smoothing queue, voice commands (including "and" → end and
ignoring sentences), the voice helper's JSON, what gets read out loud, the pointing
strip, telling pointing from circling (and a there-and-back line from a circle), no hand
→ whole picture, picking the word by the fingertip, dropping low-confidence junk, reading
order, evening out the light, real OCR on printed text, also with a shadow across it
(skipped if `tessdata` isn't downloaded), and reading a hand-drawn "CAT" on dim paper
(skipped if `rapidocr` isn't installed).

## Project layout

```
build.gradle, settings.gradle, gradlew   Gradle build (Java 21)
src/main/java/pointandlearn/             the Java classes
src/test/java/pointandlearn/             unit tests
vision_tracker/app.py                    Python hand tracker
vision_tracker/ocr.py                    Python text reader (print + handwriting)
voice/voice_helper.ps1                   voice commands + read out loud (Windows speech)
vision_tracker/requirements.txt
vision_tracker/models/                   ONNX models (downloaded, not committed)
tessdata/                                eng.traineddata (downloaded, not committed)
scripts/setup.ps1, download_assets.py    one-time setup
logs/pointandlearn.log                   app log (made when the app runs, not committed)
docs/PROBLEMS.md                         problems we ran into and how we fixed them
docs/FIXES.md                            how each fix works, in one place
docs/images/                             screenshots from testing
```

## Troubleshooting

| Message | Fix |
|---|---|
| "Couldn't start Python" | Install Python, or set `POINTLEARN_PYTHON` to your python.exe |
| "Could not open camera 0" | Close other apps using the webcam (Zoom, Teams, the Camera app), or try `--args="--camera 1"` |
| "Hand models not loaded - showing camera only" | Run `python scripts/download_assets.py` and check that `onnxruntime` is installed |
| "Better text reader not installed" or "(basic reader, ...)" | Run `vision_tracker\.venv\Scripts\python.exe -m pip install -r vision_tracker\requirements.txt`, then restart the app |
| "OCR data (eng.traineddata) not found" | The new reader isn't running and the backup has no data: do the row above, or run `python scripts/download_assets.py` |
| "No words found there" | More light, bring the text closer. Print or clear handwriting works; joined-up cursive and logos are hard |
| It read the wrong word, or a lot of words | Hold your finger still under the word until the green ring is full, so it counts as pointing. If your hand wasn't seen, it reads the whole picture |
| "Voice commands don't work: no English speech recognizer" | Settings > Time & language > Speech: add English (United States) speech |
| "Voice: the microphone sends no sound" | Use the space bar. To fix voice: Settings > **Windows sound settings**, pick the laptop microphone as the input, or set `POINTLEARN_MIC` to part of its name |
| "Voice: listening" but it never hears you | Check the mic name in the sidebar and that its bars move when you talk. Privacy > Microphone: turn on "Let desktop apps access your microphone". In a quiet room, turn off Settings > "Ignore other talking" |
| It ignores what you say | While it's talking it only takes a clear "start", "end", "cancel", "repeat" or "help". Say just that word |
| It stops before you're done | Turn off Settings > "Stop drawing by itself" and press the space bar when you're done |
| The yellow dot loses your finger | Move your hand a bit away from the camera so it sees the whole hand, and stretch out your index finger |
| "Dictionary server error (HTTP 403)" | The free dictionary site is blocking programs right now. Reading out loud still works |
| No beeps | Read out loud is off in Settings, or there's no sound device |
| `release version 21 not supported` | You're on an older Gradle setup; pull the latest `build.gradle`/`settings.gradle` (Java toolchain) and run `.\gradlew run` |
| "No internet connection" | The dictionary needs internet. Words already looked up this session still work (cached) |

### Log file

Everything that goes wrong is also written to **`logs/pointandlearn.log`** in the project
folder: every error shown in the app, Python's error output and crashes (with the full
stack trace), plus what was selected, read and looked up. Settings → **Open log folder**
opens it. When the file passes 1 MB the old one is kept as `pointandlearn.log.old`.
Passwords are never logged. If something breaks on another computer, bring this file back.

See [docs/PROBLEMS.md](docs/PROBLEMS.md) for the bugs we hit while building this.

## Credits

- **Hand models and reference code:** [PINTO0309/hand-gesture-recognition-using-onnx](https://github.com/PINTO0309/hand-gesture-recognition-using-onnx)
  by Katsuya Hyodo (PINTO0309), which provides `palm_detection_full_inf_post_192x192.onnx`
  and `hand_landmark_sparse_Nx3x224x224.onnx`. These are ONNX conversions of Google
  **MediaPipe**'s pretrained palm detection and hand landmark models. PINTO0309's repo is
  based on Kazuhito00's *hand-gesture-recognition-using-mediapipe*. Our
  `vision_tracker/app.py` is a new, smaller tracker written for this project, but its
  pre/post-processing (palm box → rotated hand crop → landmarks) follows PINTO0309's code
  and MediaPipe's design. The model files are not stored in this repo; see their
  repository for license terms.
- **OCR:** [RapidOCR](https://github.com/RapidAI/RapidOCR) (Apache 2.0) with PaddleOCR's PP-OCRv6
  models. Backup: [Tesseract](https://github.com/tesseract-ocr/tesseract) through
  [Tess4J](https://github.com/nguyenq/tess4j); English data from `tesseract-ocr/tessdata_fast`.
- **Dictionary:** [Free Dictionary API](https://dictionaryapi.dev/).
- **JSON:** [Gson](https://github.com/google/gson).
- **Inference:** [ONNX Runtime](https://onnxruntime.ai/), [OpenCV](https://opencv.org/), NumPy.
