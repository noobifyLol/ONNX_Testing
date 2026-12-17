# Point & Learn

Point at a word on camera and the app reads it and tells you what it means.

Point & Learn is a Java Swing desktop app. A small Python helper watches your webcam
with two pretrained hand models (run with ONNX Runtime) and tells the Java app where your
index fingertip is. You circle a word with your finger, the app reads the word with
Tesseract OCR, looks it up in the Free Dictionary API, and you can save it to an
encrypted vocab notebook.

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
```

## Setup (Windows)

You need **Java 21** and **Python 3.10+**. Gradle is included (`gradlew`).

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

1. Hold a page (book, sign, worksheet) up to the camera.
2. Click **Select**, or hands-free: **make a fist, then open your hand**.
3. A **3-2-1** countdown appears. When it ends you have **3 seconds** to circle or
   underline the word with your index fingertip (a yellow trail follows your finger).
4. The app crops the box around your trail and reads it.
   - One word: it is looked up right away.
   - Several words: they show up as buttons; click the one you want.
5. **Save to notebook** stores the word, its definition and today's date.
   **Retry** starts a new selection.

Tabs:

- **Camera**: live video with the hand skeleton, countdown, trail and selection box. The
  sidebar shows the word, part of speech, definition, a preview of what was read, a
  "type a word" box, and recent words (click one to see it again).
- **Vocab notebook**: table of saved words. **Delete** removes the selected rows,
  **Export to CSV** writes a spreadsheet copy (not encrypted).
- **Settings**: change the notebook password (re-encrypts the file), countdown length,
  drawing time, gesture on/off, and restart the camera helper.

Your notebook lives at `%USERPROFILE%\.pointandlearn\notebook.dat`, encrypted with your
password. If you forget the password, the words can't be recovered. Choose **Start a new
notebook** and the old file is kept as `notebook.dat.bak`.

**Tips:** good light, text big and flat, circle *around* the word without covering it.
The preview is not mirrored, because mirrored text can't be read by OCR.

## How the parts fit

| Class | Job |
|---|---|
| `Main` | Look and feel, password prompt, opens the window |
| `PythonBridge` | Starts `app.py` with `ProcessBuilder`, reads JSON lines on a background thread with Gson, decodes frames, smooths the fingertip with a queue |
| `PointResult` | One frame's pointer: `x`, `y`, `holding` (+ knuckle and the 21 landmarks for drawing, finger counting for the gesture) |
| `AppWindow` | The three tabs, buttons, background workers for OCR and lookups |
| `CameraPanel` | Graphics2D drawing: video, hand skeleton, countdown, trail, bounding box |
| `SelectionController` | Countdown → drawing → box state machine, `ArrayList<Point>` trail, fist→open gesture |
| `TextReader` | Tess4J OCR: crop → grayscale → scale 2x → page segmentation mode 6 → remove junk |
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
dictionary JSON parsing and the smoothing queue.

## Project layout

```
build.gradle, settings.gradle, gradlew   Gradle build (Java 21)
src/main/java/pointandlearn/             the Java classes
src/test/java/pointandlearn/             unit tests
vision_tracker/app.py                    Python hand tracker
vision_tracker/requirements.txt
vision_tracker/models/                   ONNX models (downloaded, not committed)
tessdata/                                eng.traineddata (downloaded, not committed)
scripts/setup.ps1, download_assets.py    one-time setup
logs/pointandlearn.log                   app log (made when the app runs, not committed)
docs/PROBLEMS.md                         problems we ran into and how we fixed them
```

## Troubleshooting

| Message | Fix |
|---|---|
| "Couldn't start Python" | Install Python, or set `POINTLEARN_PYTHON` to your python.exe |
| "Could not open camera 0" | Close other apps using the webcam (Zoom, Teams, the Camera app), or try `--args="--camera 1"` |
| "Hand models not loaded - showing camera only" | Run `python scripts/download_assets.py` and check that `onnxruntime` is installed |
| "OCR data not found" | `tessdata/eng.traineddata` is missing: run `python scripts/download_assets.py` |
| "No text found" | More light, bring the text closer, circle a slightly bigger area |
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
