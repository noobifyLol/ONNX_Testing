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

update 12/20/26: camera now runs at 1280x720 and ocr evens out the light first, see "circling + pointing found nothing". still needs a try w/ a real page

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

fix:
- voice_helper.ps1 gets the default mic's name from windows. if it looks virtual (oculus, virtual, vb-audio, cable output, voicemeeter, steam streaming) it records the best real mic itself w/ the winmm waveIn api (laptop mic arrays first) and hands that sound to the recognizer as a stream (`SetInputToAudioStream`, 16 kHz 16-bit mono). a real default mic is used like before
- windows sends no level events for a stream, so the helper works out the loudness itself and the "Voice: listening ||||" bars still move. the sidebar shows which mic it uses
- `POINTLEARN_MIC` env var to force one: "default" or part of a mic name
- if windows still says NoSignal: sidebar says the mic sends no sound, and the app says once "The microphone is not picking up any sound. Use the space bar to start and end instead."
- settings > voice > "Windows sound settings" opens windows' page for picking the mic
- start/end dont depend on voice anymore (next entry)

tested 12/20/26: the helper picks the right mic:
```
{"type":"status","message":"windows' default mic \"Headset Microphone (Oculus Virtual Audio Device)\" looks virtual, listening to \"Microphone Array (Intel® Smart\" instead"}
```
sound arrives now (TooSoft / TooNoisy instead of NoSignal, level 0 in silence, 9-16 for room noise). tried having the laptop say "start", "end", "help" out loud into its own mic: came back as "Or" + junk and the level stayed ~0 while it talked. laptop mic arrays cancel the laptop's own speaker sound (echo cancelling, so callers dont hear themselves), so that test cant check recognition. **still needs a real voice**

---

## 12/20/26 - start/end only worked by voice (FIXED)

what happened: w/ voice not working there was no way to choose when it starts and stops, only Select + the 3 s timer

fix: big colored button at the top of the sidebar: green "Start (space bar)" -> orange "Get ready... 3" -> red "End (space bar)" -> gray "Reading...". **the space bar does the same from anywhere on the camera tab** (not while typing a word), so you dont have to find the button. Esc = cancel, R = repeat, H = help. button, space and "start" all wait for End (max 20 s); only the fist gesture still uses the drawing timer. old Select + Retry buttons are gone. holding space down counts as 1 press

tested: ran the real window off screen w/ the fake camera and pressed Start / End thru the same code the button + space bar use (screenshots below). 36 unit tests pass. space bar itself not pressed on the laptop yet

while drawing, then after End (fake camera, the green box = the word it read):

![Start/End button while drawing](images/2026-12-20-start-end-button-drawing.png)

![after End, word read](images/2026-12-20-start-end-button-result.png)

---

## 12/20/26 - circling + pointing found nothing (FIXED in code, needs a laptop try)

what happened: all 5 tries counted as circles w/ huge boxes (up to 471x312 of a 640x480 frame). 4 empty, 1 junk word

why, 3 things:
1. **pointing never kicked in.** pointing was "whole trail under 60x60 px". the trail starts at "go", so moving your hand to the page was part of it: the trail was always big = "circle" = a box around everything your finger did, w/ the hand + lots of not-text in it
2. **letters too small.** made fake webcam pictures of printed text (tilted, blurry, noisy, jpeg like the stream) at different sizes and ran them thru tesseract: letters 6 px tall or less = 0 words, 8 px = about half, 10+ px = almost all. at 640x480 normal print is right around there. the webcam does 1280x720 at 30 fps (checked: 30 fps, 4 ms to encode a frame), the app just asked for 640x480
3. **uneven light.** backlit room, one side of the page darker

fix:
- what you did is worked out from the trail when you press End. **pointed** = where your finger rested for the last 0.5 s. **circled** = the trail really closes a loop (comes back near where it started and goes around something, not a there-and-back line), and only that loop is the box. **no hand seen at all = reads everything the camera sees** instead of an error
- pointing reads a strip above the fingertip, sized as part of the frame (22% of the width each side, 22% of the height above). nothing there = reads the whole picture and takes the word closest to the fingertip. a circle w/ nothing inside = whole picture, the words near the circle
- camera 1280x720 (vision_tracker/app.py default), jpeg quality 80
- ocr evens out the light half way before reading, also tries the sparse mode if the first try is weak, and puts the words back in reading order. on 40 fake webcam pictures (560 words):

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
not tried w/ a real page + hand yet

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
