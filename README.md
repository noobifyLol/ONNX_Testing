# Point & Learn

Point at a word on camera and the app reads it and tells you what it means, out loud.

Point & Learn is a Java Swing desktop app made so it also works for people who are blind
or have low vision. A small Python helper watches your webcam with two pretrained hand
models (run with ONNX Runtime) and tells the Java app where your index fingertip is. You
say **"start"**, point just under a word (or circle it) and say **"end"**. The app reads
the word with Tesseract OCR, looks it up in the Free Dictionary API, reads the meaning out
loud, and you can say **"save"** to keep it in an encrypted vocab notebook. Voice uses the
speech built into Windows, so it works offline.

```
 webcam ─▶ vision_tracker/app.py (Python, no window)
             palm detection ─▶ hand landmarks (ONNX Runtime)
             prints 1 JSON line per frame: fingertip, knuckle, hand found, JPEG frame
                    │  stdout
                    ▼
           PythonBridge (Java, background thread, Gson) ─▶ PointResult (x, y, holding)
                    │
   SelectionController: 3-2-1 countdown ─▶ 3 s finger trail ─▶ bounding box
                    │
   TextReader (Tess4J): crop ─▶ grayscale ─▶ 2x ─▶ OCR (PSM 6) ─▶ clean words
                    │
   DictionaryClient (HttpClient + Gson + HashMap cache) ─▶ definition
                    │
   VocabNotebook (ArrayList ─▶ extended Vigenère cipher ─▶ notebook.dat)

 microphone ─▶ voice/voice_helper.ps1 (Windows speech, offline) ─▶ VoiceBridge
                 "start" "end" "two" "save" ...        ◀─ SAY <text> (read out loud)
```

## Setup (Windows)

You need **Java 21** and **Python 3.10+**. Gradle is included (`gradlew`). If you
also have an older Java (like 17), that's fine: Gradle finds Java 21 by itself (and
downloads it if it's missing). Start the app with `.\gradlew run`, not your editor's Run
button, which may use the older Java.

Voice needs nothing extra: it uses the English (United States) speech recognizer and
voices that come with Windows.

1. One-time setup: makes a Python virtual environment, installs `numpy`,
   `opencv-python-headless` and `onnxruntime`, and downloads the hand models and the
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

### Options

Anything after `--args` is passed to the Python helper:

```powershell
.\gradlew run --args="--camera 1"
```

```powershell
.\gradlew run --args="--fake"
```

`--fake` streams a made-up page of text with a fake fingertip circling the word
"serendipity". It needs no webcam, no models and no onnxruntime, so it is the quickest
way to try the whole app or work on the Java side.

The app picks Python in this order: the `POINTLEARN_PYTHON` environment variable,
`vision_tracker/.venv`, then `python` on the PATH.

## Using it

The app talks you through it. When it starts it says "Point and Learn is ready".

1. Hold a page (book, sign, worksheet) up to the camera.
2. Say **"start"**. You can also click **Select**, or **make a fist, then open your hand**.
3. The app counts **"3, 2, 1, go"** out loud. A **high beep** means the camera sees your
   hand, a **low beep** means it lost it.
4. After "go", **point just under the word** with your index fingertip, or circle it.
   A yellow trail follows your finger.
5. Say **"end"** (or "done"). The app says "reading".
   - **Pointing** (finger stayed still): it reads the strip just above your fingertip
     and picks the word closest to your finger.
   - **Circling**: it reads the box around your trail. One word is looked up right
     away. Several words are read out with numbers ("1, big. 2, words."); say the
     number, or click the numbered button.
6. It reads the word, its part of speech, the meaning and an example. Say **"save"** to
   store it in your notebook with today's date, **"repeat"** to hear it again, or
   **"start"** for the next word.

Without voice commands (turned off, or no microphone), drawing stops by itself after
3 seconds (Settings > Drawing time).

### Voice commands

| Say | What happens |
|---|---|
| start | 3-2-1 countdown, then point at or circle a word |
| end (or done, finish) | stop pointing and read the word now |
| one ... nine | pick that word when several were found |
| save | save the word to your notebook |
| repeat | say the last thing again |
| cancel | stop the selection |
| help | hear all the commands |

The app can't hear you while it's talking (so it doesn't hear itself say "start"); wait
until it finishes. The sidebar shows "Voice: listening |||" with your microphone level
and the last command it heard.

Tabs:

- **Camera**: live video with the hand skeleton, countdown, trail and selection box. The
  sidebar shows the word, part of speech, definition, a preview of what was read, a
  "type a word" box, and recent words (click one to see it again).
- **Vocab notebook**: table of saved words. **Delete** removes the selected rows,
  **Export to CSV** writes a spreadsheet copy (not encrypted).
- **Settings**: change the notebook password (re-encrypts the file), countdown length,
  drawing time, gesture on/off, restart the camera helper, and **Voice**: voice
  commands on/off, read out loud on/off, "ignore other talking" on/off, and speaking
  speed. Voice is on by default, because someone who can't see the screen can't find
  the setting.

Your notebook lives at `%USERPROFILE%\.pointandlearn\notebook.dat`, encrypted with your
password. If you forget the password, the words can't be recovered. Choose **Start a new
notebook** and the old file is kept as `notebook.dat.bak`.

**Tips:** good light, text big and flat, point just *under* the word so your finger
doesn't cover it. Printed text works best; fancy or cursive lettering (like a logo on a
shirt) and handwriting usually can't be read. The preview is not mirrored, because
mirrored text can't be read by OCR.

## How the parts fit

| Class | Job |
|---|---|
| `Main` | Look and feel, password prompt, opens the window |
| `PythonBridge` | Starts `app.py` with `ProcessBuilder`, reads JSON lines on a background thread with Gson, decodes frames, smooths the fingertip with a queue |
| `VoiceBridge` | Starts `voice/voice_helper.ps1` the same way, reads what it heard, sends it text to say |
| `VoiceCommands` | The command words, and turning what Windows heard into a command (with a confidence check) |
| `Narration` | What the app says out loud: welcome, help, numbered choices, definitions |
| `Sounds` | High / low beeps when the camera finds or loses your hand |
| `PointResult` | One frame's pointer: `x`, `y`, `holding` (+ knuckle and the 21 landmarks for drawing, finger counting for the gesture) |
| `AppWindow` | The three tabs, buttons, background workers for OCR and lookups |
| `CameraPanel` | Graphics2D drawing: video, hand skeleton, countdown, trail, bounding box |
| `SelectionController` | Countdown → drawing → box state machine, `ArrayList<Point>` trail, pointing vs circling, waits for "end", hand found/lost, fist→open gesture |
| `TextReader` | Tess4J OCR: crop → grayscale → scale 2x → words with confidence and boxes (mode 6, then 11) → drop junk → word nearest the fingertip |
| `DictionaryClient` | `HttpClient` + Gson for `api.dictionaryapi.dev`, `HashMap<String, String>` cache, friendly errors |
| `VocabEntry` | One saved word (word, definition, date) |
| `VocabNotebook` | `ArrayList<VocabEntry>`, encrypted file save/load, CSV export |
| `Cipher` | Caesar cipher from class, extended to a 256-symbol Vigenère cipher |
| `AppLog` | Writes errors, crashes and Python's error output to `logs/pointandlearn.log` |

### The JSON line protocol

Every frame, `vision_tracker/app.py` prints one line:

```json
{"type":"frame","hand_found":true,"tip":[412.3,198.0],"knuckle":[398.1,260.4],
 "landmarks":[[x,y], ... 21 points],"width":640,"height":480,"fps":29.1,
 "frame":"<base64 JPEG>"}
```

`tip` is landmark 8 (index fingertip) and `knuckle` is landmark 5 (index knuckle), both
in frame pixels. When no hand is found these are `null`. Problems arrive as
`{"type":"error","message":"..."}` and are shown in the app. Debug output goes to stderr,
which Java prints to the console.

The helper runs the palm detector to find a hand, then the landmark model on a rotated
224×224 crop. On the next frame it tracks the hand from the previous landmarks
(MediaPipe-style) and only re-runs the palm detector when it loses the hand. It exits by
itself when the Java app closes its stdin, so it can't keep the webcam locked.

### The voice helper

`voice/voice_helper.ps1` runs in Windows PowerShell and uses `System.Speech`. It listens
for the command words plus a dictation grammar. Dictation catches everything else, so a
sentence like "let's start the movie" comes back as the whole sentence and is ignored.
A lone "end" often comes back from dictation as "and"; `VoiceCommands` maps that back
to "end".

It prints one JSON line per event:

```json
{"type":"ready","listening":true,"speaking":true,"recognizer":"Microsoft Speech Recognizer 8.0 for Windows (English - US)","voice":"Microsoft David Desktop"}
{"type":"heard","text":"start","confidence":0.93,"grammar":"commands","while_speaking":false}
{"type":"level","value":37}
```

and reads one command per line: `SAY <text>`, `HUSH`, `RATE <-10..10>`, `LISTEN ON`,
`LISTEN OFF`. `while_speaking` is true for anything heard while it was talking (or
0.8 s after); Java ignores those. Like `app.py`, it quits as soon as Java closes its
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
strip, picking the word by the fingertip, dropping low-confidence junk, and real OCR on
printed text (skipped if `tessdata` isn't downloaded).

## Project layout

```
build.gradle, settings.gradle, gradlew   Gradle build (Java 21)
src/main/java/pointandlearn/             the Java classes
src/test/java/pointandlearn/             unit tests
vision_tracker/app.py                    Python hand tracker
voice/voice_helper.ps1                   voice commands + read out loud (Windows speech)
vision_tracker/requirements.txt
vision_tracker/models/                   ONNX models (downloaded, not committed)
tessdata/                                eng.traineddata (downloaded, not committed)
scripts/setup.ps1, download_assets.py    one-time setup
logs/pointandlearn.log                   app log (made when the app runs, not committed)
docs/PROBLEMS.md                         problems we ran into and how we fixed them
docs/images/                             screenshots from testing
```

## Troubleshooting

| Message | Fix |
|---|---|
| "Couldn't start Python" | Install Python, or set `POINTLEARN_PYTHON` to your python.exe |
| "Could not open camera 0" | Close other apps using the webcam (Zoom, Teams, the Camera app), or try `--args="--camera 1"` |
| "Hand models not loaded - showing camera only" | Run `python scripts/download_assets.py` and check that `onnxruntime` is installed |
| "OCR data not found" | `tessdata/eng.traineddata` is missing: run `python scripts/download_assets.py` |
| "No words found there" | More light, bring the text closer. Printed text works best: logos, cursive and handwriting usually can't be read |
| "Voice commands don't work: no English speech recognizer" | Settings > Time & language > Speech: add English (United States) speech |
| "Voice: listening" but it never hears you | Windows Sound settings: make the laptop microphone the **default** input (virtual devices like a VR headset's can take over). Privacy > Microphone: turn on "Let desktop apps access your microphone". In a quiet room, turn off Settings > "Ignore other talking" |
| It ignores what you say | It doesn't listen while it's talking. Wait until it finishes, then speak |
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
- **OCR:** [Tesseract](https://github.com/tesseract-ocr/tesseract) through
  [Tess4J](https://github.com/nguyenq/tess4j); English data from `tesseract-ocr/tessdata_fast`.
- **Dictionary:** [Free Dictionary API](https://dictionaryapi.dev/).
- **JSON:** [Gson](https://github.com/google/gson).
- **Inference:** [ONNX Runtime](https://onnxruntime.ai/), [OpenCV](https://opencv.org/), NumPy.
