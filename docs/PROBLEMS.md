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

## 12/17/26 - no webcam on build pc (OPEN)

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
