# How the program was fixed

This document explains the main fixes in Point & Learn and where each fix is
implemented. The detailed investigation history is in [PROBLEMS.md](PROBLEMS.md).

## 1. User-controlled countdown

Previously, the selection countdown always used a fixed value. The fix keeps the
countdown logic in `SelectionController`, but exposes its duration through the
Settings tab in `AppWindow`.

1. `countdownSpinner` lets the user choose between 1 and 60 seconds.
2. `applySettings()` calls `selection.setCountdownSeconds(...)`.
3. The value is written to `settings.properties`, so it is remembered after the
   program closes.
4. `loadSettings()` restores the saved value when the program starts.
5. The Start button displays the selected duration, for example `Start (5 s
   countdown)`.
6. When a selection starts, `SelectionController.start()` records the current
   time. Its Swing timer compares the elapsed time with the selected duration,
   updates the number shown on screen, and then changes from `COUNTDOWN` to
   `DRAWING`.

The default is still 3 seconds, but it is no longer hard-coded as the only
choice. Change it at **Settings > Countdown before pointing (seconds)** before
starting a selection.

## 2. Selection can end when the user is ready

The selection state machine is:

```text
IDLE -> COUNTDOWN -> DRAWING -> (HAND_AWAY) -> PROCESSING -> IDLE
```

The Start button, Space key, voice command `start`, and the fist/open-hand
gesture can begin a selection. The Start button, Space key, or voice command
`end` can finish drawing immediately. A 20-second safety limit prevents a
selection from running forever if the user never sends `end`.

### Ending without a free hand (12/27/26)

In the sixth laptop test one hand held the page and the other drew, so no hand was
left to press End, and reaching for it added a stray line to the drawing.
`SelectionController.whyDone()` now ends the drawing by itself when:

| Reason | Rule |
|---|---|
| circle closed | the best loop is closed and at least 12% of the frame wide; ends 0.7 s later |
| finger held still | the fingertip stayed within 4% of the frame width for 1.5 s (a ring fills up around it). 3 s if it was already there at "go" and never moved, since that may be the hand holding the object |
| hand went away | no drawing hand for 1.5 s, and a circle, a rest or a real stroke was drawn (otherwise 5 s) |
| no hand seen | no drawing hand in the first 8 s: read the whole picture |

For a circle the state becomes `HAND_AWAY` while the hand is still visible: the app
says "Got it. Hand away." and copies the camera frame once the hand has been gone for
0.5 s, or after 3 s. Of the frames from the last 0.4 s it keeps the sharpest one
(largest differences between neighboring pixels inside the box), because a page held
in the hand shakes. **Settings > Stop drawing by itself** turns the automatic ending
off.

## 3. Pointing, circling, and no-hand selections

At the end of drawing, `SelectionController` classifies the trail:

- A finger that stays still for about half a second is treated as pointing. The
  app reads the strip above the fingertip.
- A trail that closes around an area with enough size and enclosed area is treated
  as circling. The app reads the box inside the loop.
- If no hand was detected, the whole camera frame is sent to OCR instead of
  failing immediately.

Trail points and their timestamps are stored so the classifier can distinguish a
real closed loop from a line that merely moves away and comes back.

Why this was needed: the old rule called any trail bigger than 60 x 60 px a circle.
The trail starts at "go", so moving the hand to the page was always part of it. In
the third laptop test all five selections became huge "circles" (up to 471 x 312 of
a 640 x 480 frame) and four of them read nothing.

The exact rules in `SelectionController.classify()`:

1. No trail points at all: read the whole frame.
2. Look at every piece of the trail and keep the loop that encloses the most. A piece
   is a loop only if it comes back within 6% of the frame width of its start (or
   35% of the loop's own size for big loops), is at least 4% of the frame wide and
   tall, is at least 1.3 x (width + height) long, and encloses at least 30% of its
   bounding box (shoelace formula). A circle encloses about 79%; a line that goes
   out and comes back encloses almost nothing, so it is not a loop. A circle that is
   most of the way around counts at half weight, and a gap lowers the score. Until
   12/27/26 the *last* loop won, which was often the hand leaving the page.
3. Find the resting point: every point from the last 0.5 s that lies within 4% of
   the frame width of the final fingertip. If the finger was still moving, there
   is none.
4. A loop is **circled**: the box is that loop plus 10 px. The exception is a finger
   that then rested outside the loop for at least 1 s until the end. Anything else is
   **pointed**: a strip 22% of the frame width on each side of the fingertip, 22% of
   the frame height above it and 3% below it. If the hand left without ever resting,
   everything it moved over is the box.

For a circle, `AppWindow.readSelection()` reads an area about 35% wider and 15% taller
on each side, so words at the edge are not cut in half. `TextReader.circledWords()`
then keeps the words whose center is inside the circle's box or that are at least 40%
covered. When three or more lines are touched, it keeps those lines whole if at least
30% of the line is covered. The green box then shrinks or grows to the words that were
read.

If OCR finds nothing in the box, `AppWindow.readSelection()` reads the whole frame
as a backup. A pointed selection keeps the word closest to the fingertip; a circled
one keeps the words whose centers fall inside the circle's box grown by half its
size on every side. In the fourth laptop test this backup is what found the text:
the circle's own crop read nothing, the whole frame read 19 words. The words that
were read get a green box on the camera picture.

## 4. More reliable OCR

### Handwriting: a second reader (12/23/26)

Two videos from the classroom showed handwritten words being misread: "CAT" stayed on
"an", and "Free" came out as "Fre". Finger tracking and circling were fine. The cause was
Tesseract, which is trained on printed text.

These frames are from those videos, so they show the app **before** this fix. In both, the
"What the camera read" preview holds the right word, but the text that came out is wrong:

![CAT circled, but the app says "No words found there" and still shows "an"](images/2026-12-23-cat-not-read.jpg)

![Free circled, but the app read "Fre" and found no definition](images/2026-12-23-free-read-as-fre.jpg)

The main reader is now `vision_tracker/ocr.py`, which runs PaddleOCR's PP-OCRv6 models
through the RapidOCR package on ONNX Runtime, the same engine as the hand tracker.
`OcrBridge` starts it as its own process, so the camera does not freeze while it reads.
It reads each crop three ways (as it is, with the light evened out, and with our own
search for rows of ink) and the three answers vote.

Words read correctly by the old and new readers, on the same pictures, through the Java code:

| Pictures | Tesseract (before) | New reader |
|---|---|---|
| "CAT" from the videos, held straight | 6 of 8 | 8 of 8 |
| "CAT" from the videos, tilted | 0 of 8 | 7 of 8 (the miss is badly blurred) |
| "Free" from the videos | 0 of 8 | 5 of 8 (the misses say "tree") |
| Generated handwriting, not used for tuning | 19 of 30 | 30 of 30 |
| Generated print, not used for tuning | 111 of 118 | 112 of 118 |
| Small print in a whole 1280 x 720 frame, not used for tuning | 233 of 235 | 235 of 235 |

A read took about 0.05 to 0.3 s on the development PC. The laptop has not been timed.

Limits of this test: the video crops were cut out of a phone video of the laptop screen,
with the app's yellow trail and green word box painted out. The box ran along the stem of
the F in "Free", which may be why some frames read "tree". The generated handwriting uses
handwriting fonts, which are neater than most people's writing. Joined-up cursive was not
tested.

If `rapidocr` is not installed, the app falls back to Tesseract and says so in the status
line.

### Tesseract, now the backup reader

`TextReader` prepares the selected image before Tesseract reads it:

- convert it to grayscale;
- enlarge it to make small letters easier to recognize;
- even out uneven lighting and shadows;
- try the normal block layout first and a sparse-text layout when the first
  result is weak;
- remove low-confidence junk and sort words into reading order.

For a pointed selection, the word closest to the fingertip is chosen. For a
circled or whole-frame selection, the recognized words are returned in reading
order.

The details:

- **Camera resolution.** On generated webcam-style pictures of printed text,
  Tesseract read nothing when letters were 6 px tall or less, about half at 8 px,
  and almost everything at 10 px or more. At 640 x 480 normal print sits right at
  that edge. The laptop webcam does 1280 x 720 at 30 fps, so `vision_tracker/app.py`
  now defaults to 1280 x 720 (JPEG quality 80).
- **Enlarging.** 2x, or 1.5x for a picture wider than 800 px.
- **Lighting.** The image is split into 24 x 24 px cells and each cell is averaged.
  Each cell then takes the brightest of its neighbors, and then the darkest of
  those, which fills in the dark letters so they are not mistaken for shadow. The
  cells are blended back up into an image of just the lighting, and each pixel
  becomes `pixel * 235 / sqrt(lighting * 235)`. The square root evens the light out
  half way. This is computed on raw pixel values, because Java's own scaling of a
  gray image changes its values.
- **Contrast.** The darkest 1% becomes black and the brightest 1% white.
- **Layouts.** Page mode 6 (a block of text) first. If it finds fewer than 3 words
  or their average confidence is under 75%, mode 11 (sparse text) is tried too and
  the better result is kept.
- **Junk.** Words under 55% confidence (75% for one- and two-letter words) are
  dropped.

How strongly to even out the light was measured on 40 generated pictures holding
560 words:

| Cleanup before OCR | Right words | Junk words | Time |
|---|---|---|---|
| Gray + 2x (before) | 241 | 39 | 0.2 s |
| + light evened out all the way | 184 | 101 | 2.0 s |
| + light evened out half way (now) | 280 | 33 | 0.3 s |

## 5. Voice and accessibility controls

`VoiceBridge` runs the PowerShell helper as a separate process. The helper uses
Windows speech recognition and reports recognized commands, microphone status,
and microphone level as JSON. Java sends speech text back to the helper with
commands such as `SAY`, `HUSH`, and `RATE`.

**The microphone fix.** In the third laptop test the helper reported
`mic signal: NoSignal` every 10 seconds for 12 minutes and recognized nothing.
Windows' default recording device was "Headset Microphone (Oculus Virtual Audio
Device)", a virtual microphone installed by the Oculus / Meta Quest app that sends
silence when no headset is connected. `System.Speech` can only open the default
microphone by itself, so it was listening to a dead device. `voice_helper.ps1` now
chooses the microphone:

1. It asks Windows' Core Audio API (`IMMDeviceEnumerator`) for the default
   microphone's name.
2. If the name looks virtual (Oculus, "virtual", VB-Audio, "cable output",
   Voicemeeter, Steam Streaming), it lists all recording devices with the `waveIn`
   API and scores them: "array" in the name 3 points (laptop built-in microphones),
   "mic" 2, anything else 1. Otherwise it uses the default as before.
3. It records the chosen microphone itself at 16 kHz, 16-bit mono, in 100 ms
   buffers that a background thread puts in a queue.
4. It gives the recognizer a stream (`PlvMicStream`) whose `Read()` waits for the
   next buffer, through `SetInputToAudioStream`, so recognition runs live on the
   real microphone.
5. It computes loudness from the samples, because Windows sends no level events
   for a stream, so the sidebar's microphone bars still move.

The sidebar shows which microphone is used. If the microphone still sends no
sound, the app says so once and suggests the space bar. `POINTLEARN_MIC` forces a
microphone (`default` or part of its name), and Settings has a button that opens
Windows' sound settings. In the fourth laptop test the helper picked
"Microphone Array (Intel Smart Sound Technology)" by itself and sound came in.

`VoiceCommands` converts recognized text into safe app actions. It ignores long
sentences that only happen to contain a command, maps common recognition errors
such as `and` to `end`, and supports `start`, `end`, `cancel`, `repeat`, and
`help`.

The app also provides keyboard alternatives so the main workflow does not
depend on speech recognition:

- Space starts or ends a selection.
- Escape cancels or stops speech.
- R repeats the last narration.
- H reads the help message.

The Start button, Space and the voice commands all call the same method,
`AppWindow.startOrEnd()`, so they behave the same. Space is caught by a
`KeyEventDispatcher`, which sees keys before any button does, so it works no matter
which control has focus. It only acts on the Camera tab when no text box is being
typed in, and a held key counts as one press.

After End the app only says the text it read: the pointed word, the circled words
in reading order, or everything in view (at most 80 words). Saving and numbered
word choices were taken out of the spoken flow at the user's request. The meaning
is still shown on screen, and is read aloud only if **Settings > Also read the
meaning of a pointed word** is on (off by default).

**Hearing the user over itself (12/27/26).** The countdown words were queued. Each took
about 1.3 s to say but only 1 s to count, so "go" came one to two seconds late, and
Java ignored everything heard while the app was talking, including a clear "end"
(0.91). Two changes fixed this:

1. The helper's new command `NOW <text>` cancels the current speech and says the text
   at once. Measured, each countdown word now starts about 0.15 s after it is sent.
2. Each `heard` message carries `said`, the words the app spoke in the last 2 s
   (from the synthesizer's `SpeakProgress` event). While the app talks,
   `VoiceCommands.parseWhileTalking()` accepts a command only from the command grammar,
   with at least 0.8 confidence, and only if the app did not just say a similar word.

## 6. Python camera-process reliability

### Following the hand that draws (12/27/26)

The palm model scored the hand holding the page about 0.8 and the drawing hand only
0.35 to 0.55. The old tracker needed 0.6 and used only the best hit, so it often
followed the holding hand. `HandTracker` in `app.py` now:

1. accepts palms from 0.35 and follows up to three hands at once;
2. searches the whole picture and its left and right parts in turn, so a hand close
   to the camera is still found;
3. scores each hand with `pointing_finger()`: a drawing hand has a straight index (or
   middle) finger that reaches out of the palm, a holding hand has curled fingers;
4. lets a hand draw only after it has pointed for several frames. A hand wrapped around
   a can also has a straight index finger, so the ring and little finger must be curled in
   (`curled_fingers()`), or the hand must be moving;
5. stays with that hand until it clearly stops pointing, unless it sits still while
   another hand points and moves. Then the other hand takes over (`pick()`).

Each frame message has `"drawing": true` or `false`, and `"hand"`, the number of the hand
that draws. Only a drawing hand adds to the trail. When the number changes,
`SelectionController` drops the trail of the previous hand. The holding hand is shown as a thin gray skeleton. On the frames of the user's
recording, frames where the holding hand drew went from 83 of 135 to 0.

The first version of this slowed the camera to 11 frames per second in a live test, because
the search ran on every frame and ONNX Runtime kept 5.5 of the laptop's 8 cores busy. The
search now runs on a background thread (`look()` starts it, `add_found()` picks up the
result), and each model gets two threads that do not spin while waiting. With half the
cores busy, the recorded frames went from 13 to 30 frames per second.

### Process handling

`PythonBridge` starts `vision_tracker/app.py` and reads its JSON output on a
background thread. A second thread drains stderr so diagnostic output cannot fill
the process pipe and freeze the camera.

The Python helper watches Java's standard input. When Java closes or crashes,
the input stream ends and Python exits, releasing the webcam. When the user
restarts the helper, each reader thread is tied to its own process so an old
process cannot report that the newly started process stopped.

## 7. Missing resources and camera errors

The setup scripts install the Python packages and download the ONNX models and
Tesseract language data that are too large or unsuitable for normal source
control. Missing models, missing OCR data, camera failures, and helper failures
are reported in the UI and log instead of producing an unexplained crash.

`--fake` supplies a simulated camera stream, allowing the Java UI and selection
logic to be tested without a webcam or ONNX models.

## 8. Settings, notebook, and background work

Settings are stored in a properties file under the app data directory. Notebook
operations remain encrypted, and CSV export is explicitly documented as
unencrypted.

OCR and dictionary lookups run on worker threads so the Swing UI remains
responsive. Results are sent back to the Swing event thread before updating
labels, buttons, or camera highlights.

## 9. Verification

The Java tests cover the selection state machine, countdown transition, trail
classification, pointing geometry, OCR cleanup, voice command parsing, notebook
encryption, and other core behavior. Run them from the project directory with:

```powershell
.\gradlew.bat test
```

On the laptop (12/27/26) all 52 tests pass, including the handwriting test that needs
`rapidocr`. The user's screen recording was also played
through the real `app.py` and the real window, pressing only Start: both drawings ended
by themselves and their boxes were on the page. The Tesseract backup could not read the
small worksheet text. `rapidocr` is installed on the laptop now. From the recording
it gets only about 20 of the page's 131 words right, because the recording is smaller and
compressed. On four generated pages with the same letter size it read 37 to 51% of the
words at the recording's quality and 96 to 98% at the quality the app gets from the camera.
In a live test the same day it read "DEER PARK" from a bottle and "CLOROX DISINFECTING
WIPES" from a label at 99 to 100% confidence, but got most of the label's small print wrong. The
dictionary service currently answers HTTP 403 (a bot check), so meanings do not load.

Earlier results: all 39 tests of 12/23/26 passed on the development PC with `rapidocr` available. The three added on
12/23/26 cover the reader's answers, falling back when it is missing, and reading a
hand-drawn "CAT" (skipped when `rapidocr` is not installed). The whole window was also run off screen with `--fake` (a
simulated camera), pressing Start and End through the same code the button and
Space use: it read "serendipity" at 96% confidence and said it. On 12/23/26 the same run
read it at 100% with the new reader, and at 96% with the Tesseract backup.

On the laptop (12/20/26, fourth test) the app picked the real microphone, a
circled selection was read through the whole-frame backup, and the words were
read aloud. Still open: OCR misspells some words it reads out ("magniude",
"thai"), and a spoken "start" has not yet appeared in a log (a spoken "done" ended a drawing on
12/27/26).

