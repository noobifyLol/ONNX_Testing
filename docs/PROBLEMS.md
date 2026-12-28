# Vision_project error log

Error : (Pre 12/10/26) None

---

## 12/10/26 - scalar conversion bug in the repo we imported

the hand tracking code we cloned (PINTO0309 hand-gesture-recognition-using-onnx) crashed as soon as a hand showed up:

```
rotation_matrix = cv2.getRotationMatrix2D(image_center, int(angle), 1)

TypeError: only 0-dimensional arrays can be converted to Python scalars
```

why: `angle` comes out of a numpy slice so its an array w/ 1 value (shape (1,)) not a number. old numpy let int() do that, numpy 1.25 deprecated it and newer numpy 2 just errors. we have numpy 2.5 + opencv 5 so it broke. repo was fine when it was written

fix in the repo:
```python
angle_value = float(np.asarray(angle).reshape(-1)[0])   # or angle.item()
rotation_matrix = cv2.getRotationMatrix2D(
    (float(image_center[0]), float(image_center[1])), angle_value, 1.0)
```
pinning numpy<2 works too but just hides it

fix in our app: wrote our own tracker (vision_tracker/app.py). uses .tolist() on model output so everything is plain floats, and does rotate + crop + resize in 1 warpAffine so getRotationMatrix2D isnt even called

lesson: if it worked for the author but not us check library versions first

---

## 12/17/26 - models + packages missing

`import onnxruntime` -> ModuleNotFoundError, no tesseract, no .onnx files, no eng.traineddata anywhere

why: big files arent in git, onnxruntime isnt in normal python

fix:
- scripts/setup.ps1 makes vision_tracker/.venv + installs requirements
- scripts/download_assets.py grabs both models + eng.traineddata
- tess4j has the tesseract dlls inside the jar so only need the traineddata file
- no models = helper still shows camera + sends an error msg, doesnt crash
- --fake mode needs none of it

---

## 12/17/26 - og crop code only works w/ landscape webcam

the reference code pads the frame to a square by only adding rows on top + bottom. portrait camera (like phone as webcam) would break

fix: our PalmDetector pads whichever side is shorter + uses pad_x and pad_y when converting back

---

## 12/17/26 - python could keep webcam locked after java closes

nothing stopped the python process if java crashed or got stopped from the ide, so it keeps the cam open and next launch gets "Could not open camera 0"

fix:
- app.py has a thread reading stdin, java dies -> stdin closes -> python exits right away
- PythonBridge.close() closes stdin, waits 1.5s, destroy(), then destroyForcibly()

tested: python stopped in 7ms after close

---

## 12/17/26 - python could freeze if stderr isnt read

child process stderr pipe is small. if java never reads it python blocks on print() once its full and video just freezes, no error

fix: 2nd thread in PythonBridge reads stderr + prints it as `[python] ...`. debug stuff only goes to stderr so it never mixes w/ the json

---

## 12/17/26 - restart vision helper made new helper look dead

found in code review. restart closes old process + starts new one, old reader thread sees its stream end, checks `running` (true again bc new process) and says "Vision helper stopped" about the new one

fix: each reader thread gets its own Process and only reports if `p == process`. made `process` volatile

---

## 12/17/26 - gesture setting kept turning off

found in code review. loading settings sets spinners 1 by 1, each one fires applySettings() which saves while gesture checkbox is still default (off). next launch gesture is off

fix: `loadingSettings` flag, dont save while loading

---

## 12/17/26 - fixed header in notebook would leak password

first plan was put "POINT&LEARN NOTEBOOK v1" at the start and check it after decrypting. but vigenere key = cipher - plain, so anyone knowing the header gets the first 23 chars of the password = usually the whole thing

fix: only plain marker is PLNB1 outside the encrypted part. inside, last line = sha256 of the contents. hash matches = right pw. cant know the hash w/o knowing the contents. still a class cipher tho

---

## 12/17/26 - mirrored camera = ocr cant read

webcam apps usually mirror the preview but mirrored text is backwards and tesseract cant read it

decided: never mirror. preview, finger coords and ocr crop all same image. feels like a document camera (move right -> goes left on screen). in README tips

---

## 12/17/26 - tesseract throws Error not Exception when data missing

no eng.traineddata -> tess4j native code can do `java.lang.Error: Invalid memory access`. catch (Exception e) doesnt catch Error so the ocr thread just dies

fix: TextReader checks for eng.traineddata first (./tessdata, TESSDATA_PREFIX, install folders) + gives a clear msg if missing. also catches Error around doOCR() and turns it into TesseractException

---

## 12/17/26 - checked real model inputs/outputs

app.py was written before downloading models so it was based on PINTO's code. loaded both in onnxruntime 1.32.0:

```
palm_detection_full_inf_post_192x192.onnx
  in  input [1, 3, 192, 192]
  out pdscore_boxx_boxy_boxsize_kp0x_kp0y_kp2x_kp2y [N, 8]
hand_landmark_sparse_Nx3x224x224.onnx
  in  input [N, 3, 224, 224]
  out xyz_x21 [N, 63]
  out hand_score [N, 1]
  out lefthand_0_or_righthand_1 [N, 1]
```

matches what app.py expects. both run ~8-11ms/frame on cpu, say no hand on text page / black frame / portrait noise frame (also tests the portrait padding fix)

ocr same day: tess4j worked w/ just tessdata/eng.traineddata. got "serendipity" from 1 word crop in 181ms, all 6 words from full page, nothing from blank corner

---

## 12/17/26 - no webcam on build pc (FIXED 12/18/26)

live test died before tracking:

```
AttributeError: 'NoneType' object has no attribute 'read'
```

open_camera() returned None. tried cam 0-2 w/ dshow, msmf, default, all failed. windows shows no camera devices, only thing that printed was the nvidia virtual cam:

```
[VCAMDS] NvMxnCltShmConsumer Failed to update num apps DLL loaded
```

camera privacy was already Allow so not permissions

why: this pc has no webcam

status: open. app handles it ("Could not open camera 0" in sidebar) no crash. need to test on laptop w/ `.\gradlew run` (or `--args="--camera 1"`) and check skeleton lines up w/ real hand. if it breaks bring back logs/pointandlearn.log

update 12/18/26: fixed, tested on laptop (HP Wide Vision HD Camera = camera 0). helper started, camera + both hand models loaded, tracking drew selection boxes from the fingertip:

```
2026-12-18 18:16:22.455 INFO  [python-stdout] [helper] Camera and hand models ready
2026-12-18 18:16:34.091 INFO  [AWT-EventQueue-0] selection box 212,156 79x76
```

the problems from that test are their own entries below (12/18/26)

---

## 12/17/26 - errors only showed in the terminal

testing on the laptop means no claude there, and errors only went to the sidebar + console so theyd be gone once the window closes

fix: added AppLog. writes to logs/pointandlearn.log w/ time + level + thread:
- every error the user sees (setStatus) 
- python stderr incl tracebacks, helper start cmd + exit code
- ocr/save/notebook exceptions w/ full stack trace
- uncaught exceptions anywhere (default handler)
- what got selected, read, looked up so we can see what happened before the error

never logs passwords. over 1mb -> moved to .old. settings tab has open log folder button

tested: unit test checks lines + stack trace end up in the file

---

## 12/18/26 - laptop build: release version 21 not supported

what happened: `.\gradlew run` on the laptop failed at compileJava

error:
```
Execution failed for task ':compileJava'.
> Java compilation initialization error
    error: release version 21 not supported
```

why: laptop has jdk-17 and jdk-21. gradle compiles with whatever java started gradle, and in that terminal it was 17. `options.release = 21` only says what to target, it doesnt pick the jdk

fix: java toolchain in build.gradle (`languageVersion = JavaLanguageVersion.of(21)`) so gradle finds jdk 21 by itself for compile, test and run. foojay resolver plugin in settings.gradle downloads jdk 21 if a pc doesnt have one

tested: JAVA_HOME = jdk-17 -> compileJava + test pass, `gradlew run` log says `java 21.0.11`

---

## 12/18/26 - app doesnt work for visually impaired users (MOSTLY FIXED 12/20/26)

what happened: first real camera test on the laptop. camera + tracking work but the way you use the app doesnt fit the people its for. imagine you cant see the screen:

- **no voice control.** want to say "start" to start the countdown and "end" when done circling the word. right now the countdown only starts from the Select button or the fist -> open hand gesture, and drawing always stops after a fixed 3 s timer, so the user doesnt choose when it starts or ends
- **nothing is read out loud.** the words ocr found, the countdown, the definition and every error message only show on screen
- **looking up words doesnt work for them.** if ocr finds more than 1 word they show up as buttons and you have to click the right one. a blind user cant see or click them so the lookup never happens. 1 word gets looked up by itself but the definition is still only on screen

error: no crash, its missing features. checked the code: theres no speech recognition, text to speech, mic or audio code anywhere in src/ or vision_tracker/app.py

why: app was built for someone who can see the preview. SelectionController is IDLE -> COUNTDOWN -> DRAWING -> PROCESSING, started by button/gesture, DRAWING ends on `drawingSeconds` (3). AppWindow.handleWords() shows buttons when words.size() > 1 and only looks up by itself when its exactly 1

log: the lookup only ran after the "BIG" button got clicked (20 s after ocr). the api works, you just cant reach it without seeing the screen. also the first meaning shown for "big" was a noun:
```
2026-12-18 18:18:22.226 INFO  [AWT-EventQueue-0] ocr words: [BIG, WORDS, oa, Osh]
2026-12-18 18:18:42.204 INFO  [lookup] looked up "big" -> big (noun)
```

fix: not done yet. ideas:
- listen for "start" / "end" (offline speech like vosk in the python helper so its not sending audio online, or windows speech recognition). "start" -> countdown, "end" -> stop DRAWING and crop, instead of the 3 s timer
- read out loud with text to speech (windows SAPI / System.Speech, or pyttsx3 in python): countdown numbers or beeps, "reading", the word, the definition, errors like "no text found"
- several words: read them out 1 by 1 and let the user say the one they want (or "next"/"yes"), or pick the word closest to the fingertip by itself
- spoken commands for the rest too: "save", "again", "repeat"

tested: not yet

update 12/20/26, built:
- **voice commands.** new `voice/voice_helper.ps1` uses the speech built into windows (System.Speech: Microsoft Speech Recognizer 8.0 + the David/Zira voices). offline, nothing to download. `VoiceBridge.java` starts it like PythonBridge starts app.py (json lines out, commands in). words: start, end (or done / finish), one-nine, save, repeat, cancel, help
- **"start" / "end".** "start" -> 3 2 1 countdown (said out loud) -> "go" -> point or circle -> "end" crops + reads it right away. with voice on, drawing waits for "end" instead of the 3 s timer (max 20 s in case "end" never gets heard)
- **read out loud.** countdown, "reading", the word + part of speech + definition + example, every error message, the welcome + "help". "repeat" says the last thing again
- **looking up w/o the screen.** more than 1 word -> read out numbered ("1, big. 2, words.") and you say the number. buttons got the same numbers. pointing (see the 12/20 drawing entry) picks the word by your finger by itself, so no choosing at all
- **settings tab > voice:** voice commands on/off, read out loud on/off, ignore other talking on/off, speaking speed. all on by default bc someone who cant see the screen cant find the setting
- sidebar shows "Voice: listening ||||" (mic level) + the last word it heard, so a sighted helper can see if the mic works

tested 12/20/26 (no human voice yet, see the "end" heard as "and" entry): recognizer tested w/ wav files the windows voices spoke, run thru the real VoiceBridge + VoiceCommands. live: mic + speakers open, helper quits in 31 ms when java closes. 28 unit tests pass

still open: test w/ a real voice on the laptop mic. it cant hear you while its talking (on purpose so it doesnt hear itself), so wait for it to finish

update 12/20/26 (3rd test): voice heard nothing bc windows' default mic was a vr headset's virtual one (fixed, see below). start/end now also work w/ a big button + the space bar, and the app only reads out the text (no saving, no numbers)

---

## 12/18/26 - ocr found no text 3 times in a row (PARTLY FIXED 12/20/26)

what happened: circled words 3 times, ocr came back empty every time

error: `No text found in that area. Hold the text closer, with good light, and try again.`

why (best guess, not proven): the boxes were tiny, about 80x80 px out of a 640x480 frame. at 640x480 a normal printed word is only a few pixels tall, too small/blurry for tesseract even after the 2x scale. finger or hand inside the box can cover letters too. the 4th try worked when the box was bigger (129x227) and the text was BIG WORDS

log:
```
2026-12-18 18:16:34.091 INFO  [AWT-EventQueue-0] selection box 212,156 79x76
2026-12-18 18:16:34.995 INFO  [AWT-EventQueue-0] ocr words: []
2026-12-18 18:16:46.541 INFO  [AWT-EventQueue-0] selection box 236,117 75x109
2026-12-18 18:16:46.653 INFO  [AWT-EventQueue-0] ocr words: []
2026-12-18 18:16:54.845 INFO  [AWT-EventQueue-0] selection box 154,95 196x125
2026-12-18 18:16:54.937 INFO  [AWT-EventQueue-0] ocr words: []
```

fix: not done yet. ideas: run the camera at 1280x720 (`--args="--width 1280 --height 720"`, try it first), more padding than 10 px around the trail, wait for the hand to leave before cropping. for blind users circling exactly is hard anyway, so reading the word right above the fingertip might work better

tested: not yet

update 12/20/26: camera now runs at 1280x720 and ocr evens out the light first, see "circling + pointing found nothing". worked w/ a real page on the laptop (4th test)

---

## 12/18/26 - ocr picks up junk words (FIXED 12/20/26)

what happened: page said BIG WORDS, ocr also gave "oa" and "Osh"

error: `ocr words: [BIG, WORDS, oa, Osh]`

why: TextReader.clean() keeps any 2+ letter word, so smudges, edges or a finger that tesseract reads as letters turn into "words". with voice this gets worse bc the user would have to hear the junk read out too

fix: not done yet. ideas: use tesseract's word confidence and drop low ones, or drop words the dictionary doesnt know

tested: not yet

update 12/20/26: fixed w/ tesseract's confidence, see "ocr junk words + only found text in 1 of the 2 ways"

---

## 12/18/26 - "no hand was seen while drawing" (CHANGED 12/20/26)

what happened: 1 try had no trail at all

error: `No hand was seen while drawing. Keep your hand in view and point with one finger.`

why (guess): hand was out of frame or the tracker lost it during the 3 s, and theres no warning until the time is up. someone who cant see the preview cant tell the hand is out of view

log:
```
2026-12-18 18:17:25.499 WARN  [AWT-EventQueue-0] No hand was seen while drawing. Keep your hand in view and point with one finger.
```

fix: not done yet. ideas: beep/say "hand found" / "hand lost" while drawing, dont start the drawing timer until a hand is seen

tested: not yet

update 12/20/26: beeps for hand found / lost, and no hand at all now reads everything the camera sees instead of this error (see "circling + pointing found nothing")

---

## 12/18/26 - test run started on java 17, not through gradle

what happened: the test at 18:15 says java 17.0.16 in the log. `.\gradlew run` gives java 21.0.11 (the 18:05 line) after the toolchain fix, so the 18:15 copy was started some other way, probably the IDE run button (theres an IDE `bin/` output folder). it still ran ok

log:
```
2026-12-18 18:05:34.719 INFO  [main] ---- app start. java 21.0.11, Windows 11, ...
2026-12-18 18:15:56.535 INFO  [main] ---- app start. java 17.0.16, Windows 11, ...
```

why: the toolchain fix only covers gradle. the IDE uses its own JDK setting (17 on the laptop)

also: the 18:05 gradle copy was still open at the password box while the 18:15 copy ran (no "notebook open" line for it). 2 copies at once both write to the same log, and if both got past the password they would both try to use the webcam. check theres only 1 window open before testing

fix: test with `.\gradlew run`, or set the IDE's java to jdk-21

tested: n/a

---

## 12/20/26 - 2nd laptop test: logo "Miami" not read, nothing read out, box hard to draw, hand missed

what happened: tested on the laptop again. circled the "Miami" logo on a hoodie. the app read nothing, nothing was said out loud, drawing a circle around a word is hard, and sometimes the hand model doesnt see the hand

screenshot (saved as [docs/images/2026-12-20-miami-logo-not-read.png](images/2026-12-20-miami-logo-not-read.png)):

![Miami logo circled but not read](images/2026-12-20-miami-logo-not-read.png)

the yellow trail went around the logo fine and the green box covered it. the "what the camera read" preview shows the crop: the logo + part of the hand + lots of hoodie. room is backlit (bright window on the right)

log (4 tries, 3 empty, 1 junk, 1 no hand):
```
2026-12-20 11:46:31.316 INFO  [main] ---- app start. java 17.0.16, Windows 11, ...
2026-12-20 11:46:59.431 INFO  [AWT-EventQueue-0] selection box 218,272 290x146
2026-12-20 11:47:00.062 INFO  [AWT-EventQueue-0] ocr words: []
2026-12-20 11:47:09.791 INFO  [AWT-EventQueue-0] selection box 429,308 61x53
2026-12-20 11:47:09.886 INFO  [AWT-EventQueue-0] ocr words: []
2026-12-20 11:47:22.204 INFO  [AWT-EventQueue-0] selection box 400,274 125x118
2026-12-20 11:47:22.348 INFO  [AWT-EventQueue-0] ocr words: []
2026-12-20 11:47:33.234 INFO  [AWT-EventQueue-0] selection box 296,286 180x165
2026-12-20 11:47:33.427 INFO  [AWT-EventQueue-0] ocr words: [FT, ins]
2026-12-20 11:49:56.186 WARN  [AWT-EventQueue-0] No hand was seen while drawing. Keep your hand in view and point with one finger.
```

the 4 problems are split into the entries below

---

## 12/20/26 - cursive logo ("Miami") cant be read (OPEN, limit of tesseract)

(12/23/26: theres a better reader now, see the handwriting entry. not tried on this logo)

error: `No text found in that area.` / junk words (`FT`, `ins`)

why: tesseract is trained on printed text. "Miami" is a cursive script logo, white on a dark patch, small (~70x25 px in the real 640x480 frame). tested on the screenshot itself w/ a scratch program, 12 settings each (page seg mode 6 / 11 / 7, 2x / 3x bigger, normal / inverted colors):

| image | best result |
|---|---|
| green box as on screen (290x265) | `2` or `(2)`, no letters |
| green box at real size (180x165) | `(\|`, `qe)`, `(2)` |
| just the logo patch (140x90) | `oe)` at 31% confidence |
| printed "Serendipity is a happy accident" | all 5 words, 82-97% |
| tiny printed "The quick brown fox jumps" | all 5 words |
| white on black "BIG WORDS" | both words, 95% |

so its the lettering, not the circle or the light. printed text (books, worksheets, signs w/ normal fonts) works

fix: cant really fix w/ tesseract. did: the "no words" message now says "printed text works best, logos and handwriting are hard to read" (and says it out loud), and junk like `FT` `ins` gets dropped by confidence (next entry). idea for later: a scene text ocr model (like PaddleOCR / RapidOCR, runs on onnxruntime which the python helper already has), those are trained on photos of signs + logos. even those struggle w/ cursive tho

tested: scratch program above. `ocrReadsPrintedWordWithBoxes` unit test checks printed text still works after the changes

---

## 12/20/26 - ocr junk words + only found text in 1 of the 2 ways (FIXED)

what happened: junk words came back again (`FT`, `ins` on 12/20, `oa`, `Osh` on 12/18). w/ voice they would get read out too

why: TextReader kept any 2+ letter word no matter how unsure tesseract was. also only tried page seg mode 6 (1 block of text), which misses words scattered in a busy camera picture

fix: TextReader now uses tess4j `getWords()` which gives each word's confidence + box
- drop words under 55% confidence, 1-2 letter words need 75%
- if mode 6 finds nothing, try mode 11 (sparse text)
- the boxes are used to pick the word by your finger when pointing

tested: `lowConfidenceJunkIsDropped` (BIG 96 + WORDS 96 kept, oa 40 + Osh 45 dropped), `ocrReadsPrintedWordWithBoxes` reads "happy serendipity" w/ the right boxes

---

## 12/20/26 - drawing a box around a word is hard (FIXED)

what happened: circling a word w/ your fingertip in the air is hard to do neatly, and for someone who cant see the screen its basically impossible

why: the only way to select was a trail around the word. a small trail = "That selection was too small" error

fix: **pointing.** if your finger barely moves while selecting (trail under 60x60 px), it counts as pointing: the app reads a 300x125 px strip just above your fingertip (the word is above your finger, so your hand isnt in the crop), then picks the word closest to the fingertip by itself (words under the finger count double, bc people point just under a word). circling still works like before. so now: say "start", point just under the word, say "end"

tested: `pointingBoxIsAboveTheFingertipAndClamped`, `fingertipIsAverageOfLastPoints`, `pointedWordIsTheOneJustAboveTheFinger`. needs a real try on the laptop

update 12/20/26 (3rd test): pointing never kicked in bc moving the hand into place made the trail big. changed how pointing + circling are found, see "circling + pointing found nothing"

---

## 12/20/26 - hand model sometimes doesnt see the hand (PARTLY FIXED)

what happened: "No hand was seen while drawing" again on 12/20, and the tracker loses the hand at times. you only find out after the time is up, and if you cant see the screen you never know why

why (guess): backlit room (bright window behind) makes the hand dark, and the palm detector only takes hands over 60% sure. hand at the edge or turned sideways also gets missed

fix: **beeps.** during the countdown and drawing a high rising beep = camera found your hand, low falling beep = lost it (after 0.6 s gone so 1 missed frame doesnt beep). beeps not words so they dont block voice commands. "help" explains them. didnt change the hand model itself

idea for later: brighten dark frames before palm detection, or lower the palm threshold a bit (test for false hands)

tested: `beepsAreSixteenBitMono`. needs a real try

---

## 12/20/26 - windows speech hears a lone "end" as "and" (FIXED)

what happened: tested the recognizer w/o a human: had the windows voices say the commands into a wav file and fed it to the helper (`-InputWav`). most words came back right (88-99% sure) but "end" came back as `And` (David voice) or `N` (Zira voice)

why: the helper runs 2 grammars: the command words, and dictation (anything). dictation is there so sentences dont set off commands. but a short word like "end" said alone sounds like "and" to dictation. w/o dictation every command is heard but sentences cause fake commands:

| said | commands only | commands + dictation |
|---|---|---|
| end | end 0.95 | And 0.73 (dictation) |
| hello | **help 0.91** (wrong) | hello (ignored) |
| I want to start the movie tonight | **one, start, nine** (wrong) | whole sentence (ignored) |
| save it for the end of class | **save, end** (wrong) | whole sentence (ignored) |

changing the dictation weight or grammar priority didnt change anything

fix: keep dictation, but if the WHOLE thing dictation heard is "and" / "an" / "n" it counts as "end" (same for "2" -> two, "to" -> two, "for" -> four...). "done" also works as end. setting "ignore other talking" turns dictation off for quiet rooms

tested: wav results thru VoiceBridge + VoiceCommands, all David commands right, all sentences ignored. unit tests `voiceCommandsFromDictationOnlyWhenWholeUtterance`. Zira's recorded voice still loses "start" + "two", real voices are different so needs a real try

---

## 12/20/26 - voice helper took 6 s to quit

what happened: closing the app had to kill the voice helper after waiting 1.5 s

why: the helper saw stdin close in 4 ms, but windows speech took ~6 s to clean up (cancel listening, dispose, exit)

fix: when stdin closes the helper flushes its output and ends its own process. the os lets go of the mic + speakers anyway

tested: closed in 31 ms (was 1514 ms)

---

## 12/20/26 - "Unable to establish loopback connection" running gradle from claude's shell

what happened: `gradlew` failed right away when claude ran it in its own sandboxed shell: `java.io.IOException: Unable to establish loopback connection`

why: gradle talks to its daemon over a local socket and that sandbox blocks sockets. not a bug in the project, `gradlew` works in a normal terminal

fix: ran gradle in a normal terminal tab instead

update 12/20/26: java's HttpClient (the dictionary) cant start in that sandbox either, so the off-screen window test runs in a terminal tab too

---

## 12/20/26 - 3rd laptop test: saying start/end did nothing, circling found no words

what happened: ran the app w/ voice on (from the editor, java 17). said "start" and "end", nothing happened. used the Select button + 3 s timer instead: circled 5 times, 4 found nothing, 1 found "Fee" and then the lookup failed. feedback after: "make working ui for start and end because the saying start and end doesn't work and then circle and pointing is hard to detect anything", and "saving the is not part of the function the function is you point at something and then it reads it out that's it"

log (NoSignal came every ~10 s from 12:16 until the app closed at 12:28, 70+ times, 0 words heard):
```
2026-12-20 12:16:37.314 INFO  [voice-stdout] [voice] ready. listening true, recognizer Microsoft Speech Recognizer 8.0 for Windows (English - US), voice Microsoft David Desktop
2026-12-20 12:16:39.434 INFO  [voice-stdout] [voice] mic signal: NoSignal
2026-12-20 12:24:51.675 INFO  [AWT-EventQueue-0] selection box 28,128 256x351 (circled)
2026-12-20 12:24:52.543 INFO  [AWT-EventQueue-0] ocr words: []
2026-12-20 12:25:17.308 INFO  [AWT-EventQueue-0] selection box 191,21 363x358 (circled)
2026-12-20 12:25:17.757 INFO  [AWT-EventQueue-0] ocr words: []
2026-12-20 12:25:45.763 INFO  [AWT-EventQueue-0] selection box 148,241 275x92 (circled)
2026-12-20 12:25:45.934 INFO  [AWT-EventQueue-0] ocr words: []
2026-12-20 12:26:31.232 INFO  [AWT-EventQueue-0] selection box 145,128 471x312 (circled)
2026-12-20 12:26:31.718 INFO  [AWT-EventQueue-0] ocr words: [Fee(64)]
2026-12-20 12:26:31.853 WARN  [AWT-EventQueue-0] Network problem: Connection reset
2026-12-20 12:27:20.037 INFO  [AWT-EventQueue-0] selection box 237,46 354x387 (circled)
2026-12-20 12:27:20.673 INFO  [AWT-EventQueue-0] ocr words: []
```

split into the entries below

---

## 12/20/26 - voice heard nothing: windows' default mic was a vr headset's (FIXED)

what happened: "mic signal: NoSignal" every 10 s for 12 min, not 1 word recognized

error: `[voice] mic signal: NoSignal`

why: asked windows for its default recording device: `Headset Microphone (Oculus Virtual Audio Device)`, the virtual mic the Oculus / Meta Quest app adds. it sends silence when no headset is on. System.Speech can only listen to windows' default mic (`SetInputToDefaultAudioDevice`), so it listened to a dead one. the real mic is `Microphone Array (Intel® Smart Sound Technology for Digital Microphones)`. the app only logged the problem, it never told the user

fix: the voice helper (voice/voice_helper.ps1) now picks the mic itself instead of trusting windows' default. how it works, step by step:
1. **ask windows which mic is the default.** the helper uses windows' Core Audio api (`IMMDeviceEnumerator.GetDefaultAudioEndpoint`, the same list the sound settings page shows) and reads the device's name
2. **check if the name looks fake.** names w/ oculus, virtual, vb-audio, cable output, voicemeeter or steam streaming are virtual devices made by other apps. a normal name = use windows' default mic like before
3. **find a real mic.** the old windows recording api (winmm `waveIn`) lists every recording device. each one gets points: "array" in the name 3 (laptop built-in mics are "Microphone Array"), "mic" 2, anything else 1, virtual ones are skipped. highest wins
4. **record it ourselves.** the helper opens that mic at 16 kHz, 16-bit, mono (what the speech recognizer wants) w/ 8 buffers of 100 ms. a background thread takes each full buffer and puts it in a queue
5. **feed it to the recognizer as a stream.** System.Speech can only open the default mic by itself, but it can also listen to a "stream" (normally a sound file). `PlvMicStream` is a stream whose Read() waits for the next buffer from the queue, so the recognizer listens to the real mic live (`SetInputToAudioStream`)
6. **mic bars.** windows sends no level events for a stream, so the helper works out the loudness from the samples itself (RMS -> decibels -> 0 to 100) and the "Voice: listening ||||" bars still move. the sidebar shows which mic it uses

also:
- `POINTLEARN_MIC` env var to force one: "default" or part of a mic name
- if windows still says NoSignal: sidebar says the mic sends no sound, and the app says once "The microphone is not picking up any sound. Use the space bar to start and end instead."
- settings > voice > "Windows sound settings" opens windows' page for picking the mic
- start/end dont depend on voice anymore (next entry)

tested 12/20/26: the helper picks the right mic:
```
{"type":"status","message":"windows' default mic \"Headset Microphone (Oculus Virtual Audio Device)\" looks virtual, listening to \"Microphone Array (Intel® Smart\" instead"}
```
sound arrives now (TooSoft / TooNoisy instead of NoSignal, level 0 in silence, 9-16 for room noise). tried having the laptop say "start", "end", "help" out loud into its own mic: came back as "Or" + junk and the level stayed ~0 while it talked. laptop mic arrays cancel the laptop's own speaker sound (echo cancelling, so callers dont hear themselves), so that test cant check recognition. **still needs a real voice**

tested on the laptop 12/20/26 (4th test, see that entry): picked the Intel mic by itself, no more NoSignal, and it heard sound (it even picked up bits of its own voice, which it ignores on purpose). start/end were done w/ the space bar / button in that run, so a spoken "start" still isnt in a log

---

## 12/20/26 - start/end only worked by voice (FIXED)

what happened: w/ voice not working there was no way to choose when it starts and stops, only Select + the 3 s timer

fix: big colored button at the top of the sidebar: green "Start (space bar)" -> orange "Get ready... 3" -> red "End (space bar)" -> gray "Reading...". **the space bar does the same from anywhere on the camera tab** (not while typing a word), so you dont have to find the button. Esc = cancel, R = repeat, H = help. button, space and "start" all wait for End (max 20 s); only the fist gesture still uses the drawing timer. old Select + Retry buttons are gone. holding space down counts as 1 press

how it works:
- the button, the space bar and the voice words "start" / "end" all call the same method (`startOrEnd()` in AppWindow): idle -> start the countdown, drawing -> finish now. so all 3 do exactly the same thing
- the space bar is caught by a `KeyEventDispatcher`, which sees every key before any button or box does. thats why it works no matter what has focus (a normal key listener only works on the thing you clicked last, which a blind user cant know). it only acts when the window is in front, the Camera tab is open, you're not typing in a text box and no ctrl/alt is held
- windows repeats a held key ~30 times a second, so a `keyDown` flag ignores repeats until the key is let go (otherwise holding space would start + end + start...)
- the button's text + color come from the selection state every time the screen repaints, so it always shows what space will do next
- update 12/20/26: the countdown length is now a setting (settings > "Countdown before pointing", 1-60 s, saved), and the idle button shows it: "Start (3 s countdown)". see [FIXES.md](FIXES.md) part 1

tested: ran the real window off screen w/ the fake camera and pressed Start / End thru the same code the button + space bar use (screenshots below). 36 unit tests pass. used on the laptop 12/20/26 (4th test): started + ended a selection and it read the text out loud

while drawing, then after End (fake camera, the green box = the word it read):

![Start/End button while drawing](images/2026-12-20-start-end-button-drawing.png)

![after End, word read](images/2026-12-20-start-end-button-result.png)

---

## 12/20/26 - circling + pointing found nothing (FIXED, worked on the laptop 12/20/26)

what happened: all 5 tries counted as circles w/ huge boxes (up to 471x312 of a 640x480 frame). 4 empty, 1 junk word

why, 3 things:
1. **pointing never kicked in.** pointing was "whole trail under 60x60 px". the trail starts at "go", so moving your hand to the page was part of it: the trail was always big = "circle" = a box around everything your finger did, w/ the hand + lots of not-text in it
2. **letters too small.** made fake webcam pictures of printed text (tilted, blurry, noisy, jpeg like the stream) at different sizes and ran them thru tesseract: letters 6 px tall or less = 0 words, 8 px = about half, 10+ px = almost all. at 640x480 normal print is right around there. the webcam does 1280x720 at 30 fps (checked: 30 fps, 4 ms to encode a frame), the app just asked for 640x480
3. **uneven light.** backlit room, one side of the page darker

fix, part 1: **work out what you meant from the END of the trail, not the whole thing.** every fingertip position is saved w/ its time. when you press End, SelectionController.classify() looks at the trail like this:
1. **no positions at all** (camera never saw your hand) -> read everything the camera sees, instead of the old "no hand was seen" error
2. **look for a closed loop**, starting from the end of the trail and going back. a piece of the trail counts as a circle only if all of these are true:
   - it comes back close to where it started: within 6% of the frame width, or 35% of the loop's own size for big loops (nobody closes a circle perfectly)
   - it is at least 4% of the frame wide and tall (not just a wiggle)
   - the path is at least 1.3x (width + height) long. a circle is about 1.57x
   - it really goes AROUND something: the area inside the path (shoelace formula) is at least 30% of its box. a circle fills about 79%. a there-and-back line (overshoot + come back) is long enough but has ~0 area, so it isnt a circle
3. **find where the finger rested**: all positions from the last 0.5 s within 4% of the frame width of the final fingertip. if the finger was still moving there is no resting point
4. **decide:** loop found (and the finger didnt then rest somewhere outside it) = **circled**, the box is just that loop + 10 px. otherwise = **pointed** at the resting point (or the average of the last 5 positions)

so moving your hand into place no longer matters: only the loop, or where the finger stopped, is used

fix, part 2: **what gets read**
- pointed: a strip above the fingertip, sized as part of the frame so it works at any camera size: 22% of the width each side, 22% of the height above, 3% below (the word is above the finger, so most of the hand stays out). then the word closest to the fingertip
- circled: the loop's box, all words in reading order
- nothing found there: read the whole picture as a backup. pointed = the word closest to the fingertip, circled = the words whose middle is inside the circle's box made half as big again on every side
- the word(s) it read get a green box on the camera picture

fix, part 3: **bigger letters.** camera runs at 1280x720 now (vision_tracker/app.py default), jpeg quality 80. same webcam, it just asked for 640x480 before

fix, part 4: **clean up the picture before ocr** (TextReader.preprocess):
1. gray, then 2x bigger (1.5x if the crop is over 800 px wide, the whole picture)
2. even out the light: average the brightness in 24x24 px cells. dark letters would pull a cell's average down, so each cell takes the brightest of its neighbors, then the darkest of those (fills in the letters, keeps real shadows). blend the cells back up smoothly = a picture of just the lighting. then every pixel = pixel x 235 / sqrt(lighting x 235). dividing by the lighting all the way would make every part of the page the same white; the square root does it half way, which tested best (table)
3. stretch the contrast: the darkest 1% -> black, brightest 1% -> white
4. tesseract in mode 6 (one block of text). if that finds under 3 words or they average under 75% sure, also try mode 11 (scattered text, like signs) and keep the better one
5. drop words under 55% sure (75% for 1-2 letter words), then sort them into lines top to bottom, left to right, so it reads like a person would

on 40 fake webcam pictures (560 words):

| cleanup before ocr | right words | junk words | time |
|---|---|---|---|
| gray + 2x (before) | 241 | 39 | 0.2 s |
| + contrast stretch | 238 | 42 | 0.2 s |
| + sharpen | 239 | 64 | 0.6 s |
| + black / white | 207 | 57 | 0.5 s |
| + light evened out all the way | 184 | 101 | 2.0 s |
| **+ light evened out half way (now)** | **280** | **33** | **0.3 s** |

- the word(s) it read get a green box on the camera picture

tested: unit tests `pointingIsWhereTheFingerRested`, `circleIsAClosedLoop`, `overshootAndComeBackIsNotACircle`, `circledThenPointedSomewhereElseIsPointing`, `noHandReadsTheWholePicture`, `wordsComeOutLineByLine`, `lightIsEvenedOutHalfWay`, `ocrReadsTextWithAShadowAcrossIt` (real tesseract). fake camera run of the whole app:
```
2026-12-20 12:56:26.803 INFO  [AWT-EventQueue-0] selection circled, box 418,136 443x127 of 1280x720
2026-12-20 12:56:27.028 INFO  [ocr] ocr words: [serendipity(96)]
2026-12-20 12:56:27.029 INFO  [AWT-EventQueue-0] read out: "serendipity"
```
laptop 12/20/26 (4th test): worked, see that entry

---

## 12/20/26 - bug: java scaling a gray picture changes its values

what happened: while building the light fix, a blank page w/ a shadow came out 245 on one side and 66 on the other. the shadow didnt go away

why: the blurry background copy was made w/ `getScaledInstance` + `drawImage` on a TYPE_BYTE_GRAY picture. java treats that gray as linear light and converts it, so 240..140 came out 247..198. the copy didnt match the picture, so dividing by it didnt cancel the shadow. (that buggy version evened the light out part way by accident, which is why it still helped)

fix: average the cells + blend them back up w/ my own code on the raw pixel values. then measured how far to even it out (table above): all the way made ocr worse (the dark desk + dense text turn white and noisy), half way is best

tested: `lightIsEvenedOutHalfWay`

---

## 12/20/26 - saving + numbered choices taken out, it just reads it out

what happened: feedback: saving isnt part of what the app is for, "you point at something and then it reads it out that's it"

fix: after End the app reads the text out loud and thats it: pointed = the word, circled = everything inside in reading order, no hand = everything in view (max 80 words). no more "say save to keep it" or "say the number of the word". voice words are now just start, end (done, finish), repeat, cancel, help (fewer words = heard better). the meaning still shows on screen (needs internet) but is only read out if settings > voice > "Also read the meaning of a pointed word" is on (off by default). a failed lookup isnt read out either (the "Fee" -> "Network problem: Connection reset" from the test used to be read out as an error). Save to notebook is still a button on screen

tested: `narrationReadsTheTextAndNothingElse`, `vocabularyIsJustTheCommands`, `voiceCommandsFromCommandGrammar`

---

## 12/20/26 - 4th laptop test: it works

what happened: ran the new version on the laptop (from the editor, java 17). picked the real mic by itself, circled text on a page w/ the space bar / button, and it read the words out loud. "now it works"

log:
```
2026-12-20 14:26:47.645 INFO  [voice-stdout] [voice] windows' default mic "Headset Microphone (Oculus Virtual Audio Device)" looks virtual, listening to "Microphone Array (Intel® Smart" instead
2026-12-20 14:26:47.654 INFO  [voice-stdout] [voice] ready. listening true, recognizer Microsoft Speech Recognizer 8.0 for Windows (English - US), voice Microsoft David Desktop, mic Microphone Array (Intel® Smart
2026-12-20 14:26:48.176 INFO  [python-stdout] [helper] Camera and hand models ready
2026-12-20 14:26:50.284 INFO  [voice-stdout] heard "Below where" 0.05 dictation - ignored, app was talking
2026-12-20 14:26:52.651 INFO  [voice-stdout] [voice] mic signal: TooSoft
2026-12-20 14:27:11.976 INFO  [AWT-EventQueue-0] selection circled, box 587,469 340x185 of 1280x720
2026-12-20 14:27:12.715 INFO  [ocr] ocr words: []
2026-12-20 14:27:14.344 INFO  [ocr] whole picture: [Pop(69), When(90), the(89), car(93), stop(66), it(87), has(95), an(90), of(93), magniude(55), vow(64), Wine(75), that(82), Wie(68), force(95), equation(88), thai(87), relaics(78), and(84)]
2026-12-20 14:27:14.360 INFO  [AWT-EventQueue-0] read out: "Pop of magniude Wie force equation thai relaics and"
```

what each fix did here:
- **mic:** picked the Intel laptop mic over the Oculus one by itself. "TooSoft" instead of "NoSignal" = sound is coming in now. the "heard ... ignored" lines are the mic catching bits of the app's own voice while it talked, which it ignores on purpose
- **circle:** counted as a circle w/ a box of just the loop (340x185, was up to 471x312 of a smaller frame before)
- **backup read:** the circle's own crop read nothing, so it read the whole picture (19 words at 1280x720, before it found 0-1) and kept the words around the circle
- **read out loud:** said the words, nothing else (no "say save")

still open:
- ocr spelled some words wrong ("magniude", "Wie", "thai", "relaics"), they get read out like that. idea: skip or fix words the dictionary doesnt know
- why the circle's own crop found nothing when the whole picture found words there isnt known (guess: the circle cut through the lines and the finger was in the crop). the backup covers it for now
- a spoken "start" / "end" isnt in this log (start/end were by key or button), so voice commands w/ a real voice still need 1 more try

---

## 12/23/26 - handwriting gets read wrong (CAT -> "an", Free -> "Fre")

what happened: 5th laptop test, filmed w/ a phone. wrote CAT and Free on paper w/ a marker and circled them. the circle was right, the crop was right, the words were wrong: CAT stayed on "an" (then "No words found there"), Free came out "Fre" and the dictionary had no "fre"

error: `Couldn't get the meaning: No definition found for "fre".`

screenshots (cut out of the phone videos, straightened + brightened a bit so you can read them). this is the OLD reader:

circling CAT, the trail is fine:

![finger circling CAT, yellow trail on the screen](images/2026-12-23-circling-cat.jpg)

both CAT tries found nothing (this is the 2nd one). the small preview on the right clearly says CAT, and "an" is left over from an earlier try:

![CAT circled but no words found](images/2026-12-23-cat-not-read.jpg)

Free -> "Fre". the green word box stops before the last e:

![Free read as Fre](images/2026-12-23-free-read-as-fre.jpg)

why: tesseract is made for printed text. thin crooked marker letters on dim paper = it reads nothing or junk. cut the crops out of the videos and ran them thru it: 6 of 24 right

fix: new reader `vision_tracker/ocr.py` (rapidocr, PP-OCRv6 models, runs on onnxruntime like the hand models). it tries the crop 3 ways (as is / light evened out / my own search for rows of ink) and they vote, bc each one messes up different pictures. java talks to it w/ `OcrBridge`. tesseract is still there as backup if its not installed

| | tesseract | new |
|---|---|---|
| the 24 crops from the videos | 6 | 20 |
| fake handwriting (30 words, not tuned on) | 19 | 30 |
| fake print (118 words, not tuned on) | 111 | 112 |

**do this on the laptop** or it keeps using the old reader:
```
vision_tracker\.venv\Scripts\python.exe -m pip install -r vision_tracker\requirements.txt
```

tested: `readsHandwritingLikeTheClassroomVideo`, `ocrAnswerBecomesWordBoxes`, `noOcrHelperMeansNullSoTesseractIsUsed`. fake camera run of the whole app w/ and w/o rapidocr, read "serendipity" both times

still open:
- not tried on the laptop w/ the real camera yet
- 3 of 8 "Free" crops read "tree". the green word box from the app was drawn right on the F in the video so cant tell if its the reader or the box
- super blurry pictures still fail (1 of the CATs). hold it still
- joined up cursive not tested

---

## 12/23/26 - bug: new reader worked on the 1st picture then crashed on the 2nd

error: `AttributeError: 'TextRecOutput' object has no attribute 'boxes'`

why: rapidocr remembers settings from the last call. 1 of my 3 tries says `use_det=False` (just read, dont search), and after that searching stayed off for every picture

fix: say `use_det=True` every time. also if 1 line comes back empty it gives no word boxes at all, so then `ocr.py` splits the line into words itself

tested: `readsHandwritingLikeTheClassroomVideo` reads 2 pictures in a row

---

## 12/27/26 - follows the hand that HOLDS the page, not the one that draws

what happened: 6th laptop test, screen recording. held a worksheet up w/ 1 hand and drew w/ the other. as soon as the drawing hand left (to click End) the dot jumped to the hand holding the page and kept drawing w/ that one

old version, 10 s into the video. the drawing hand is gone, the dot sits on the holding hand (face covered on purpose):

![dot on the hand that holds the page](images/2026-12-27-tracks-holding-hand.jpg)

why:
- the palm model likes the holding hand better: score ~0.8, the drawing hand only 0.35-0.55. the limit was 0.6 and only the best one got used, so the drawing hand never had a chance
- nothing checked if a hand is pointing at all
- 2nd try: hand super close to the camera, it followed the wrong finger

fix (`HandTracker` in `app.py`): follows up to 3 hands and picks the one w/ a straight finger sticking out (`pointing_finger`). holding hand = curled fingers = never draws, its skeleton is thin + gray now. sends `"drawing": true/false` to java, only `true` makes the trail

tested on the video frames (marked where the fingertip really is, 15 fps):

| | old | new |
|---|---|---|
| 1st try (124 frames): right / near / wrong / not seen | 90 / 7 / 12 / 5 | 90 / 7 / **0** / 17 |
| hand gone, holding hand drew (135 frames) | 83 | **0** |
| 2nd try, super close: right / near / wrong / not seen | 4 / 4 / 17 / 21 | 20 / 1 / 13 / 12 |
| hand gone again, false hand (144 frames) | 141 | **0** |
| 30 starts from nothing, right finger found | 13 | 24 |

(checked again after the 11 fps fix below: 85 / 4 / 0 / 25, 0, 20 / 0 / 13 / 13, 0, 23)

test: `holdingHandDoesntDraw`

still open: 2nd try is only half fixed. when the hand is so close that the wrist is out of the picture it still loses the finger. keep the drawing hand a bit further away

---

## 12/27/26 - start and end are hard to use

what happened: 1 hand holds the page, the other one draws, so theres no hand left for End. leaving to click it also ruined the drawing. saying "end" got ignored

log: `heard "end" 0.91 commands - ignored, app was talking` (5 times "start"/"end" like that)

why:
- End needed a click, key or voice every time
- "3, 2, 1, go" got queued up. every number takes 1.3 s to say but only 1 s to count, so "go" came 1-2 s late, and the app doesnt listen while it talks
- the error message took 9 s to read out, deaf that whole time

fix:
- it ends by itself: circle closed, or finger held still 1.5 s (a green ring fills up around the fingertip), or the hand went away. Settings > "Stop drawing by itself" turns it off. space / "end" still work
- after a circle: 3 quick beeps + "Got it. Hand away.", waits till the hand is gone (max 3 s) and then takes the picture, the sharpest one of the last 0.4 s
- `NOW <text>` in `voice_helper.ps1` cuts off whatever its saying. measured: numbers come 0.15 s after they should
- "start"/"end" work while its talking if its sure (0.8+) and it didnt just say a similar word itself (`parseWhileTalking`)
- shorter welcome + errors out loud, the long text is on the screen

nobody pressed End here, it noticed the circle (new version playing the same video, face covered):

![Got it! Take your hand away](images/2026-12-27-hand-away.jpg)

tested: `stopsByItselfWhenTheFingerIsHeldStill`, `circleWaitsForTheHandToGoAway`, `commandsWorkWhileTheAppTalks`. gave the voice helper a wav w/ "end" and "start" while it was talking: heard both (0.86, 0.88), before that they got thrown away

live (7th test): saying "done" (0.71) ended a drawing. still open: nobody said "start" to it yet

---

## 12/27/26 - box doesnt cover the text / finds nothing

what happened: 1st try the box was a flat strip over the ceiling (`282,218 502x91`), nothing read. 2nd try it was way too big (`171,73 876x439`) and read "rom from are pour You ard of are be rol"

why:
- it took the LAST loop in the trail. the last one was the hand leaving, not the circle
- the box cut words in half at the edges
- the finger was still in front of the text

fix:
- `findLoop` takes the loop w/ the most inside. an almost closed circle counts too
- reads a bit more than the box, then keeps the words that are mostly inside (`circledWords`). 3+ lines circled = reads the whole lines
- the green box snaps to the words it really read

tested: played the same video thru the real window + real `app.py`, only pressed Start:

| | old box | new box |
|---|---|---|
| 1st try | ceiling | on the page, ended by itself after 8.5 s |
| 2nd try | half the picture | left half of the page (finger got lost, see above) |

tests: `circleWinsOverTheHandLeaving`, `almostClosedCircleCounts`, `trailFromTheVideoCoversThePage` (the real trail from the video), `circledWordsArentCutOff`

---

## 12/27/26 - bugs I made while fixing that

- a finished circle didnt count as finished. why: a circle w/ a piece missing got a better score than the full one bc its box is smaller. fix: a gap costs points. test: `circleWaitsForTheHandToGoAway`
- stopped after a tiny squiggle and read "ang". why: camera lost the hand for 1 s right after go = "hand went away". fix: only counts if something was really drawn, otherwise it waits 5 s. test: `losingTheHandForAMomentDoesntEndIt`
- ended the moment the hand came back ("finger held still"). why: the 2 s the camera didnt see the hand counted as holding still. the test above only caught it sometimes (13 of 18 runs went wrong). fix: resting stops counting at a gap over 0.6 s, now 18 of 18 right. test: `timeWithoutAHandIsntHoldingStill`
- status text on the right was cut off. why: swing makes html px 1.3x bigger. fix: 230 instead of 300

---

## 12/27/26 - worksheet text doesnt get read right (new reader installed now)

what happened: box is right now, but the words arent. 1st try: nothing. 2nd try: "tar the"

log: `Better text reader not installed, run: pip install -r vision_tracker/requirements.txt (No module named 'rapidocr')`

why: the new reader from 12/23 was never installed on the laptop, so its still tesseract. letters on the worksheet are only ~10 px tall and tesseract cant do that

fix: installed it on the laptop (rapidocr 3.10.1 + the 14 packages it needs)

tested on the worksheet, sharpest pictures from the video: finds the right lines but most words come out almost right ("For exampie", "ratevan and imporani"), only ~20 of 131 words really right

why its still bad there: the video itself. screen recording made the picture 0.8x as big and squeezed it, letters are only ~7 px. so I made fake pages w/ the same letter size (4 pages, uneven light, noise, a bit tilted):

| same page, new reader | right words | junk |
|---|---|---|
| as bad as the video | 37-51% | 28-43% |
| how the app gets it from the camera | 96-98% | 1-2% |

so live it should work. making the picture bigger first only helped on the bad ones, so I left that alone. the webcam cant do more than 1280x720 (asked for 1920x1080, got 1280x720)

still open: the worksheet itself not tried live w/ the new reader yet

---

## 12/27/26 - 7th laptop test, new reader works live (bottle + wipes)

what happened: real camera, real hands. big words get read right and out loud. 7 tries:

| try | how it ended | read |
|---|---|---|
| water bottle, circled | by itself (hand went away) | DEER PARK ERCAR OPRING WATER |
| water bottle, circled | by itself (hand went away) | DEER PARK |
| no hand seen | by itself after 8 s | nothing |
| no hand seen | by itself after 8 s | nothing |
| clorox wipes, circled | End pressed after ~5 s | CLOROX DISINFECTING WIPES + 10 small words, mostly wrong |
| clorox wipes, whole picture | End pressed after ~2 s | CLOROX DISINFECTING WIPES |
| pointed at the top edge | said "done" | nothing |

screenshot (face covered). the label says "Kills Cold & Flu Viruses", "Kills bacteria"...:

![CLOROX DISINFECTING WIPES read right, small print wrong](images/2026-12-27-clorox-live.jpg)

log:
```
ocr words: [CLOROX(100), DISINFECTING(100), WIPES(99), Coie(74), Flu(82), Viruses(63), barteria(76), juss(78), uncond(76), apa(87), thar(90), can(91), caust(74)]
heard "done" 0.71 commands -> END
bad json from helper, skipped: ... Unterminated string
```

(the bad json is only from closing the window in the middle of a picture, harmless)

still open:
- small print on round things comes out wrong. big words are 99-100 sure, the wrong ones mostly 74-91
- 2 tries didnt see the hand at all
- nobody said "start", all starts were by key or button. "end" (0.86) was heard too but no drawing was running then ("Say start first")
- reading took 1-6 s. part of that was my own tests running on the laptop at the same time

---

## 12/27/26 - only 11 fps (my new hand tracking)

what happened: screenshot from the 7th test says 11 fps, it was ~31 before. drawing gets jumpy

why:
- looking for hands ran on every frame while no finger was drawing, and the picture waited for it
- onnxruntime takes all cores and keeps them spinning while it waits: 5.5 of 8 cores. so when the reader or the voice needs the cpu too, everything gets slow

fix (`vision_tracker/app.py`): the hand search runs in the background, and the models get 2 threads that dont spin

measured w/ the video frames, camera speed is 30:

| | before | now |
|---|---|---|
| hand in the picture but not drawing | 18 fps, 5.5 cores | 30 fps, 1.3 cores |
| same, 4 of 8 cores busy w/ something else | 13 fps | 30 fps |
| drawing, 4 of 8 cores busy | 17 fps | 30 fps |
| real webcam, nobody in front | 29 fps | 30 fps |

it finds the hand about as well as before: right finger in the super close try 43% before, 46% now (4 runs each)

2 things went wrong on the way: checking a found hand only on the newest picture lost fast hands, and checking it on both let a bad fit draw too soon (18 wrong frames). now it checks both but counts it once

live (8th test): 19 fps in the screenshot, better than 11 but not 30. measured after it, laptop on battery: cpu runs at about half speed and drawing gets ~16 fps, old and new version the same. plug it in for the smooth version

---

## 12/27/26 - 8th laptop test, stuck on the hand that holds the can

what happened: the hand around the can counts as the drawing hand (yellow dot) and stays it, the other hand cant draw any more. it circled/pointed at the ceiling and read "Jnur" (face covered):

![the hand on the can is the drawing hand](images/2026-12-27-stuck-on-can-hand.jpg)

log:
```
drawing done: finger held still
selection pointed, box 210,7 564x180 of 1280x720
whole picture: [Jnur(61), mocha(100), milk(100), shake(100)]
```
5 of the 10 tries ended w/ "finger held still"

why (all 3 my code):
- a hand flat around a can has a straight index finger that reaches out, so it scored 0.67 = pointing. but then ALL fingers are straight. ring finger reach: 0.3 palm lengths when pointing, 1.0-1.3 on the can
- the 1st hand that points kept the job as long as it looked like pointing, no matter what the other one did
- a hand that holds something is still, so after 1.5 s it was "finger held still" and over, before the other hand even got there

fix:
- to start drawing the ring + pinky finger have to be curled in, or the hand has to move (`curled_fingers` in `app.py`)
- if the drawing hand sits still and another one points and moves, that one takes over (`pick`)
- every hand has a number now (`"hand"` in the json). new number = java throws away the line from the old hand. same number if it only lost the hand for a moment
- finger there since before "go" and never moved: has to rest 3 s instead of 1.5 s, so the other hand has time

tested:

| | before | now |
|---|---|---|
| can hand alone, 14 variations of the picture, 336 frames: it draws | 47 | 8 |
| made up hands: 1 sits still, the other comes in and draws 110 frames | 0 | 100 |
| 1st try of the 12/27 video: right / near / wrong / not seen | 85 / 4 / 0 / 25 | same |
| 2nd try, super close, real speed on battery, 4 runs: right finger | 39% | 31% |

whole app w/ the can picture as camera: no hand draws, after 8 s it reads everything: "uinu mocha milltshake mL" (mocha is right, nurri is sideways). test: `otherHandTakesOverFromTheOneHoldingTheCan`

went wrong on the way: checking the curled fingers all the time broke off good lines (14 wrong frames in the 1st try), and w/o the "or it moves" part the super close hand was almost never found (10%)

still open:
- not tried live yet w/ 2 real hands
- super close hand is still bad, now it came out as pointed instead of a circle
- if you rest your finger on a word and then bring in another hand that points + moves, that one takes over

---

## 12/27/26 - OPEN: no meanings, dictionary says 403

error: `Dictionary server error (HTTP 403).`

why: dictionaryapi.dev put a "are you human" check (cloudflare) in front of the api, programs cant get thru. same w/ curl, so its not our code

fix: none yet. reading out loud doesnt need it. if it stays like that we need another dictionary

---

## template

```
## MM/DD/YY - title

what happened:
error:
why:
fix:
tested:
log: (paste the lines from logs/pointandlearn.log)
```
