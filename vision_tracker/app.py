"""
point & learn vision helper, runs in bg no window
prints 1 json line per frame to stdout, java reads it (PythonBridge.java)

    {"type": "frame", "hand_found": true,
     "drawing": true,        # false = a hand, but it isnt pointing (holding the page, fist)
     "tip": [x, y],          # fingertip, px (landmark 8, sometimes 12)
     "knuckle": [x, y],      # landmark 5 knuckle, px
     "landmarks": [[x, y], ...],  # all 21 for skeleton
     "width": 1280, "height": 720, "fps": 28.5,
     "frame": "<base64 jpg>"}

status/errors = {"type": "status" | "error", "message": "..."}
debug stuff goes to stderr so json doesnt get messed up

models from PINTO0309/hand-gesture-recognition-using-onnx (see README)
    models/palm_detection_full_inf_post_192x192.onnx
    models/hand_landmark_sparse_Nx3x224x224.onnx

python app.py --fake = fake page + fake finger, no cam/models needed
"""

import argparse
import base64
import json
import math
import os
import sys
import threading
import time
from collections import deque
from concurrent.futures import ThreadPoolExecutor

import cv2
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_MODEL_DIR = os.path.join(HERE, "models")
PALM_MODEL = "palm_detection_full_inf_post_192x192.onnx"
LANDMARK_MODEL = "hand_landmark_sparse_Nx3x224x224.onnx"

INDEX_TIP = 8
INDEX_KNUCKLE = 5
MIDDLE_KNUCKLE = 9

# 12/27 video: 1 hand holds the page, the other one draws. the palm model likes the holding hand more
# (0.8 vs 0.4), so now we look at every hand it finds and pick the one thats pointing
PALM_SCORE = 0.35       # low on purpose, the landmark model checks them after
NEW_HAND_SCORE = 0.6    # landmark score to start following a hand
START_DRAWING = 0.5     # pointing score to become the drawing hand
STOP_DRAWING = 0.2      # and to stop being it (lower = doesnt flicker)
CURLED = 0.7            # ring + pinky reach this far (in palm lengths) = curled in, thats pointing
STRETCHED = 1.0         # this far = the whole hand is flat on something, like a can (12/27)
STILL = 0.03            # fingertip moved less than this in the last 12 frames (parts of the picture width)
MOVING = 0.05           # and more than this = moving
SURE_FRAMES = 3         # has to look like pointing this many frames first
SURE_FRAMES_SMALL = 7   # small ones need more proof (often just fingertips on the page edge)
SMALL_HAND = 0.25       # parts of the picture width
MIN_HAND = 0.15         # smaller = not a hand near the camera (it saw one in the ceiling fan)
MAX_MISSES = 4          # blurry frames in a row before we give up on a hand
MAX_HANDS = 3
LOOK_EVERY = 6          # frames between looking for a better fit when the drawing hand is fine


# --------------------------------------------------------------------------- #
# Output helpers
# --------------------------------------------------------------------------- #
_out_lock = threading.Lock()


def emit(obj):
    """1 json obj = 1 line, flush right away"""
    line = json.dumps(obj, separators=(",", ":"))
    with _out_lock:
        sys.stdout.write(line + "\n")
        sys.stdout.flush()


def log(msg):
    print("[vision] " + str(msg), file=sys.stderr, flush=True)


def normalize_radians(angle):
    """wrap to -pi..pi"""
    return angle - 2.0 * math.pi * math.floor((angle + math.pi) / (2.0 * math.pi))


def watch_parent():
    """quit when stdin closes (java quit or crashed)
    otherwise this keeps running + webcam stays locked"""
    try:
        while sys.stdin.readline():
            pass
    except Exception:
        pass
    os._exit(0)


# --------------------------------------------------------------------------- #
# Models
# --------------------------------------------------------------------------- #
def make_session(path):
    import onnxruntime as ort  # import here so --fake works w/o it

    opts = ort.SessionOptions()
    opts.log_severity_level = 3
    # default = all cores, and they keep spinning while they wait. took 6 of 8 cores on the laptop and was
    # not faster, the camera went down to 11 fps (12/27). this way its 1.4 cores
    opts.intra_op_num_threads = 2
    opts.add_session_config_entry("session.intra_op.allow_spinning", "0")
    return ort.InferenceSession(path, sess_options=opts, providers=["CPUExecutionProvider"])


def _dim(value, fallback):
    return value if isinstance(value, int) and value > 0 else fallback


class PalmDetector:
    """palm model. rows = score, box x y size, kp0 x y, kp2 x y (0-1 of padded square)
    kp0 wrist, kp2 middle knuckle, used for rotation"""

    def __init__(self, path, score_threshold=PALM_SCORE):
        self.session = make_session(path)
        inp = self.session.get_inputs()[0]
        self.input_name = inp.name
        self.in_h = _dim(inp.shape[2], 192)
        self.in_w = _dim(inp.shape[3], 192)
        self.score_threshold = score_threshold

    def detect(self, frame):
        """(score, cx, cy, size, rotation) in frame px"""
        h, w = frame.shape[:2]
        side = max(h, w)
        pad_x = (side - w) // 2
        pad_y = (side - h) // 2
        square = np.zeros((side, side, 3), dtype=np.uint8)
        square[pad_y:pad_y + h, pad_x:pad_x + w] = frame

        blob = cv2.resize(square, (self.in_w, self.in_h))
        blob = cv2.cvtColor(blob, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
        blob = np.ascontiguousarray(blob.transpose(2, 0, 1)[np.newaxis])

        out = np.asarray(self.session.run(None, {self.input_name: blob})[0], dtype=np.float32)
        if out.size == 0:
            return []
        rows = out.reshape(-1, out.shape[-1])[:, -8:]

        regions = []
        for row in rows:
            # tolist = plain floats. numpy array into int() is what broke og repo on numpy 2 (PROBLEMS.md)
            score, bx, by, bsize, k0x, k0y, k2x, k2y = row.tolist()
            if score < self.score_threshold or bsize <= 0:
                continue
            rotation = normalize_radians(0.5 * math.pi - math.atan2(-(k2y - k0y), k2x - k0x))
            cx = bx + 0.5 * bsize * math.sin(rotation)
            cy = by - 0.5 * bsize * math.cos(rotation)
            regions.append((
                score,
                cx * side - pad_x,
                cy * side - pad_y,
                2.9 * bsize * side,
                rotation,
            ))
        regions.sort(key=lambda r: -r[0])
        return regions


class HandLandmarker:
    """landmark model, 21 pts for 1 hand crop"""

    def __init__(self, path, score_threshold=0.5):
        self.session = make_session(path)
        inp = self.session.get_inputs()[0]
        self.input_name = inp.name
        self.size = _dim(inp.shape[3], 224)
        self.output_names = [o.name for o in self.session.get_outputs()]
        self.score_threshold = score_threshold

    def crop_transform(self, cx, cy, size, rotation):
        """matrix crop px -> frame px"""
        k = size / self.size
        c, s = math.cos(rotation), math.sin(rotation)
        a = np.array([[k * c, -k * s], [k * s, k * c]], dtype=np.float64)
        b = np.array([cx, cy], dtype=np.float64) - a @ np.array([self.size / 2.0, self.size / 2.0])
        return a, b

    def run(self, frame, cx, cy, size, rotation):
        """(21x2 pts in frame px, score) or None"""
        a, b = self.crop_transform(cx, cy, size, rotation)
        m = np.hstack([a, b[:, None]]).astype(np.float32)
        # 1 warpAffine = rotate + crop + resize all at once
        crop = cv2.warpAffine(
            frame, m, (self.size, self.size),
            flags=cv2.INTER_LINEAR | cv2.WARP_INVERSE_MAP,
            borderMode=cv2.BORDER_CONSTANT, borderValue=(0, 0, 0),
        )
        blob = cv2.cvtColor(crop, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
        blob = np.ascontiguousarray(blob.transpose(2, 0, 1)[np.newaxis])
        outputs = self.session.run(None, {self.input_name: blob})

        landmarks, score = self._unpack(outputs)
        if landmarks is None or score < self.score_threshold:
            return None
        pts = landmarks.reshape(-1, 3)[:21, :2].astype(np.float64)
        if np.abs(pts).max() <= 2.0:  # if model gives 0-1 not 0-224
            pts = pts * self.size
        return pts @ a.T + b, score

    def _unpack(self, outputs):
        landmarks = None
        small = []
        score = None
        for name, arr in zip(self.output_names, outputs):
            arr = np.asarray(arr, dtype=np.float32)
            if arr.size >= 63 and landmarks is None:
                landmarks = arr.reshape(-1)[:63]
            elif arr.size >= 1:
                value = float(arr.reshape(-1)[0])
                if "score" in name.lower():
                    score = value
                else:
                    small.append(value)
        if score is None:
            score = small[0] if small else 1.0
        if score < 0.0 or score > 1.0:  # logit -> prob
            score = 1.0 / (1.0 + math.exp(-score))
        return landmarks, score


def region_from_landmarks(pts):
    """next frame box from these landmarks (mediapipe style)
    so palm model doesnt have to run every frame"""
    idx = [0, 1, 2, 3, 5, 6, 9, 10, 13, 14, 17, 18]
    p = pts[idx]
    rotation = normalize_radians(
        0.5 * math.pi - math.atan2(-(pts[9, 1] - pts[0, 1]), pts[9, 0] - pts[0, 0]))
    c, s = math.cos(rotation), math.sin(rotation)
    center = (p.min(axis=0) + p.max(axis=0)) / 2.0
    d = p - center
    rx = d[:, 0] * c + d[:, 1] * s          # rotate by -rot
    ry = -d[:, 0] * s + d[:, 1] * c
    w = float(rx.max() - rx.min())
    h = float(ry.max() - ry.min())
    mx = float(rx.max() + rx.min()) / 2.0
    my = float(ry.max() + ry.min()) / 2.0
    my -= 0.1 * h                            # shift toward fingers
    cx = float(center[0]) + c * mx - s * my  # rotate back
    cy = float(center[1]) + s * mx + c * my
    return cx, cy, max(w, h) * 2.0, rotation


def pointing_finger(pts, score=1.0):
    """does this hand look like its pointing / drawing? gives (0-1, landmark number of that fingertip)
    a finger thats straight + reaches out of the palm = yes
    fingers holding a page are bent or half hidden behind it = about 0
    its the index finger, but the model mixes up index + middle on the back of a hand,
    so if the index one is bent and the middle one points, take that one"""
    def dist(i, j):
        return float(np.linalg.norm(pts[i] - pts[j]))

    palm = max(dist(9, 0), 1.0)
    middle = pts[[0, 5, 9, 13, 17]].mean(axis=0)

    def points(knuckle):
        tip = knuckle + 3
        bones = sum(dist(i, i + 1) for i in range(knuckle, tip))
        straight = dist(knuckle, tip) / max(bones, 1.0)
        reach = float(np.linalg.norm(pts[tip] - middle)) / palm
        return (min(max((straight - 0.75) / 0.2, 0.0), 1.0)
                * min(max((reach - 0.7) / 0.5, 0.0), 1.0) * score)

    index = points(INDEX_KNUCKLE)
    other = points(MIDDLE_KNUCKLE)
    if index < STOP_DRAWING and other >= START_DRAWING:
        return other, MIDDLE_KNUCKLE + 3
    return index, INDEX_TIP


def curled_fingers(pts):
    """are ring + pinky curled in? 1 = yes, 0 = stretched out. a hand around a can has a straight index
    finger too, but then its all of them (12/27). only checked to start drawing: in the middle of it the
    model is often wrong about these 2 (close hand, blurry) and the line would break off"""
    palm = max(float(np.linalg.norm(pts[9] - pts[0])), 1.0)
    middle = pts[[0, 5, 9, 13, 17]].mean(axis=0)
    reach = max(float(np.linalg.norm(pts[tip] - middle)) for tip in (16, 20)) / palm
    return min(max((STRETCHED - reach) / (STRETCHED - CURLED), 0.0), 1.0)


class Hand:
    """1 hand we follow from frame to frame"""
    count = 0

    def __init__(self, pts, score):
        Hand.count += 1
        self.id = Hand.count
        self.tips = deque(maxlen=12)
        self.pointing = 0.0  # average of the last few frames, 1 weird frame doesnt matter
        self.frames = 0
        self.misses = 0
        self.update(pts, score)

    def update(self, pts, score):
        self.pts = pts
        self.score = score
        self.region = region_from_landmarks(pts)
        self.size = self.region[2]
        self.now, self.finger = pointing_finger(pts, score)
        self.tip = pts[self.finger]
        self.tips.append(self.tip)
        curled = curled_fingers(pts)
        self.pointing = self.now if self.frames == 0 else 0.7 * self.pointing + 0.3 * self.now
        self.curled = curled if self.frames == 0 else 0.7 * self.curled + 0.3 * curled
        self.frames += 1
        self.misses = 0

    def moved(self):
        """how far the fingertip went in the last frames, px"""
        return float(np.ptp(np.array(self.tips), axis=0).max())

    def same_place(self, cx, cy, size):
        return math.hypot(self.region[0] - cx, self.region[1] - cy) < 0.3 * min(self.size, size)

    def same_hand(self, other):
        """boxes on top of each other, or both have the same fingertip"""
        tips = float(np.linalg.norm(self.tip - other.tip))
        return (self.same_place(*other.region[:3])
                or (tips < 0.15 * max(self.size, other.size) and min(self.now, other.now) > STOP_DRAWING))


class HandTracker:
    """follows the hand that draws. the hand that holds the page is found too but only as "not drawing" """

    def __init__(self, model_dir):
        self.palm = PalmDetector(os.path.join(model_dir, PALM_MODEL))
        self.landmarker = HandLandmarker(os.path.join(model_dir, LANDMARK_MODEL))
        self.background = ThreadPoolExecutor(1)
        self.reset()

    def reset(self):
        self.hands = []
        self.drawer = None  # the hand that draws
        self.last = None    # the one that drew before, so we know if its still the same
        self.looks = 0
        self.since_look = 0
        self.search = None  # palm search running in the background, its picture, where the part starts

    def process(self, frame):
        """(21x2 pts, fingertip that draws or None). no hand at all = (None, None)"""
        width = frame.shape[1]
        self.hands = [h for h in self.hands if self.follow(frame, h)]
        self.drop_doubles()
        if self.search is not None and self.search[0].done():
            self.add_found(frame)
        self.pick(width)
        self.since_look += 1
        d = self.drawer
        # looking around is slow (~25 ms, following a hand is ~8), so its in the background, and only
        # now and then while the drawing hand is fine
        fine = d is not None and d.misses == 0 and d.now >= START_DRAWING
        if self.search is None and (not fine or self.since_look >= LOOK_EVERY):
            self.look(frame)

        d = self.drawer
        if d is not None and d.misses == 0 and d.now >= STOP_DRAWING:
            return d.pts, d.tip
        seen = [h for h in self.hands if h.misses == 0]
        if seen:
            return max(seen, key=lambda h: h.size).pts, None
        return None, None

    def follow(self, frame, hand):
        """find the hand again near where it was. False = its gone"""
        cx, cy, size, rotation = hand.region
        result = (self.landmarker.run(frame, cx, cy, size, rotation)
                  or self.landmarker.run(frame, cx, cy, 1.4 * size, rotation))  # moved fast or box too tight
        if result is None:
            hand.misses += 1
            return hand.misses <= MAX_MISSES
        hand.update(*result)
        return hand.size >= MIN_HAND * frame.shape[1]

    def look(self, frame):
        """start searching for new hands. whole picture, left part, whole, right part...
        in a cut out part the hand is bigger for the model, it finds the drawing hand way better there"""
        h, w = frame.shape[:2]
        x0 = 0
        part = frame
        if self.looks % 2 == 1 and w > h:
            x0 = 0 if self.looks % 4 == 1 else w - h
            part = frame[:, x0:x0 + h]
        self.looks += 1
        self.since_look = 0
        self.search = (self.background.submit(self.palm.detect, part), frame, x0)

    def add_found(self, frame):
        """the search is done (1-2 frames later), check what it found"""
        w = frame.shape[1]
        found, searched, x0 = self.search
        self.search = None
        for _score, cx, cy, size, rotation in found.result()[:MAX_HANDS]:
            cx += x0
            if any(k.same_place(cx, cy, size) and k.misses == 0 for k in self.hands):
                continue
            # on the picture it searched, a fast hand isnt there any more in the new one
            result = self.landmarker.run(searched, cx, cy, size, rotation)
            if result is None or result[1] < NEW_HAND_SCORE:
                continue
            new = Hand(*result)
            if not self.follow(frame, new) or new.misses or new.size < MIN_HAND * w:
                continue
            new.frames = 1  # 2 pictures but found only once, or a bad fit gets to draw too soon
            lost = next((k for k in self.hands if k.misses and k.same_hand(new)), None)
            if lost is not None:
                lost.update(new.pts, new.score)  # just the one we lost a moment ago
                continue
            self.hands.append(new)
            self.take_over(new, w)
        self.drop_doubles()
        # too many = keep the ones that point the most
        self.hands.sort(key=lambda k: (k is not self.drawer, -k.pointing))
        del self.hands[MAX_HANDS:]

    def take_over(self, new, width):
        """new find is really the drawing hand again: we just lost it there, or it only had the finger"""
        d = self.drawer
        if d is None or new.now < START_DRAWING:
            return
        jump = float(np.linalg.norm(new.tip - d.tip))
        found_again = d.misses > 0 and jump < 0.2 * width and new.size > 0.5 * d.size
        better_fit = d.same_hand(new) and new.size > 1.3 * d.size
        if found_again or better_fit:
            self.hands.remove(d)
            new.id = d.id
            self.drawer = self.last = new

    def drop_doubles(self):
        """2 boxes ended up on the same hand = keep 1"""
        keep = []
        for hand in sorted(self.hands, key=lambda k: (k is not self.drawer, k.misses, -k.pointing)):
            if not any(k.same_hand(hand) for k in keep):
                keep.append(hand)
        self.hands = keep
        if self.drawer not in keep:
            self.drawer = None

    def pick(self, width):
        d = self.drawer
        # a hand that moves can start w/o curled fingers, the one holding something sits still
        ready = [k for k in self.hands if k.pointing >= START_DRAWING and k.misses == 0
                 and (k.curled >= 0.5 or k.moved() > MOVING * width)
                 and k.frames >= (SURE_FRAMES if k.size > SMALL_HAND * width else SURE_FRAMES_SMALL)]
        if d is not None and d.pointing >= STOP_DRAWING:
            # stay on the same hand. but if it just sits there (holds something) and another one
            # points and moves, that one draws. it used to be stuck on the holding hand (12/27)
            ready = [k for k in ready if k is not d and d.moved() < STILL * width and k.moved() > MOVING * width]
            if not ready:
                return
        self.drawer = new = max(ready, key=lambda k: k.pointing * k.size) if ready else None
        if new is None:
            return
        last = self.last
        if last is not None and last not in self.hands and np.linalg.norm(new.tip - last.tip) < 0.4 * width:
            new.id = last.id  # lost it for a moment, still the same hand. java keeps the line it drew
        self.last = new


# --------------------------------------------------------------------------- #
# Frame sources
# --------------------------------------------------------------------------- #
def open_camera(index, width, height):
    backends = [cv2.CAP_DSHOW, cv2.CAP_ANY] if os.name == "nt" else [cv2.CAP_ANY]
    for backend in backends:
        cap = cv2.VideoCapture(index, backend)
        if cap.isOpened():
            cap.set(cv2.CAP_PROP_FRAME_WIDTH, width)
            cap.set(cv2.CAP_PROP_FRAME_HEIGHT, height)
            return cap
        cap.release()
    return None


class FakeSource:
    """fake page w/ fake finger circling a word"""

    WORDS = [("Point and learn", 1.4, 90), ("serendipity", 2.2, 230), ("ephemeral words", 1.4, 360)]

    def __init__(self, width, height):
        self.w, self.h = width, height
        self.start = time.time()
        page = np.full((height, width, 3), 235, dtype=np.uint8)
        for text, scale, y in self.WORDS:
            (tw, _), _ = cv2.getTextSize(text, cv2.FONT_HERSHEY_DUPLEX, scale, 3)
            cv2.putText(page, text, ((width - tw) // 2, y), cv2.FONT_HERSHEY_DUPLEX,
                        scale, (20, 20, 20), 3, cv2.LINE_AA)
        self.page = page
        (tw, th), _ = cv2.getTextSize("serendipity", cv2.FONT_HERSHEY_DUPLEX, 2.2, 3)
        self.target = (width / 2.0, 230 - th / 2.0, tw / 2.0 + 25, th / 2.0 + 25)

    def read(self):
        time.sleep(1 / 30)
        return True, self.page.copy()

    def landmarks(self):
        t = time.time() - self.start
        cx, cy, rx, ry = self.target
        tip = np.array([cx + rx * math.cos(t * 2.2), cy + ry * math.sin(t * 2.2)])
        # dumb fake hand under the tip
        base = tip + np.array([0.0, 150.0])
        pts = np.zeros((21, 2))
        pts[0] = base + [0, 60]
        for f, dx in enumerate([-55, -20, 5, 28, 50]):
            knuckle = base + [dx, -10 if f else 20]
            length = 115 if f == 1 else 45
            for j in range(4):
                pts[1 + f * 4 + j] = knuckle + [0 if f else -12 * j, -length * (j / 3.0)]
        pts[INDEX_KNUCKLE] = base + [-20, -10]
        pts[INDEX_TIP] = tip
        pts[6] = pts[5] + (tip - pts[5]) / 3
        pts[7] = pts[5] + (tip - pts[5]) * 2 / 3
        return pts

    def release(self):
        pass


# --------------------------------------------------------------------------- #
# Main loop
# --------------------------------------------------------------------------- #
def build_message(frame, landmarks, tip, fps, quality, hand=0):
    """tip = fingertip thats drawing, None = no hand or not a drawing one. hand = number of that hand"""
    h, w = frame.shape[:2]
    ok, jpeg = cv2.imencode(".jpg", frame, [int(cv2.IMWRITE_JPEG_QUALITY), quality])
    msg = {
        "type": "frame",
        "hand_found": landmarks is not None,
        "drawing": tip is not None,
        "hand": hand,
        "tip": None,
        "knuckle": None,
        "landmarks": None,
        "width": w,
        "height": h,
        "fps": round(fps, 1),
        "frame": base64.b64encode(jpeg.tobytes()).decode("ascii") if ok else "",
    }
    if landmarks is not None:
        pts = [[round(float(x), 1), round(float(y), 1)] for x, y in landmarks]
        msg["tip"] = pts[INDEX_TIP] if tip is None else [round(float(tip[0]), 1), round(float(tip[1]), 1)]
        msg["knuckle"] = pts[INDEX_KNUCKLE]
        msg["landmarks"] = pts
    return msg


def main():
    parser = argparse.ArgumentParser(description="Point & Learn vision helper")
    parser.add_argument("--camera", type=int, default=0)
    # 1280x720: text needs ~8+ px tall letters for ocr, 640x480 was too small (12/20 test)
    parser.add_argument("--width", type=int, default=1280)
    parser.add_argument("--height", type=int, default=720)
    parser.add_argument("--quality", type=int, default=80, help="JPEG quality sent to Java")
    parser.add_argument("--models", default=DEFAULT_MODEL_DIR)
    parser.add_argument("--fake", action="store_true", help="synthetic frames, no camera/models")
    parser.add_argument("--max-frames", type=int, default=0, help="stop after N frames (testing)")
    args = parser.parse_args()

    threading.Thread(target=watch_parent, daemon=True).start()

    tracker = None
    if args.fake:
        source = FakeSource(args.width, args.height)
        emit({"type": "status", "message": "Fake camera mode (no webcam, no models)"})
    else:
        source = open_camera(args.camera, args.width, args.height)
        if source is None:
            emit({"type": "error", "message": f"Could not open camera {args.camera}. "
                                              "Is it plugged in or used by another app?"})
            return 2
        try:
            tracker = HandTracker(args.models)
            emit({"type": "status", "message": "Camera and hand models ready"})
        except Exception as exc:  # no models or no onnxruntime
            log(f"hand models unavailable: {exc!r}")
            emit({"type": "error", "message": "Hand models not loaded - showing camera only. "
                                              "Run scripts/download_assets.py. (" + str(exc)[:160] + ")"})

    frames = 0
    failures = 0
    fps = 0.0
    last = time.time()
    try:
        while True:
            ok, frame = source.read()
            if not ok or frame is None:
                failures += 1
                if failures in (1, 30):
                    emit({"type": "error", "message": "Camera stopped sending frames"})
                if failures > 300:
                    return 3
                time.sleep(0.05)
                continue
            failures = 0

            landmarks = tip = None
            hand = 0
            if args.fake:
                landmarks = source.landmarks()
                tip = landmarks[INDEX_TIP]
            elif tracker is not None:
                try:
                    landmarks, tip = tracker.process(frame)
                    hand = tracker.drawer.id if tip is not None else 0
                except Exception as exc:
                    log(f"tracking error: {exc!r}")
                    tracker.reset()

            now = time.time()
            fps = 0.9 * fps + 0.1 * (1.0 / max(now - last, 1e-3))
            last = now

            emit(build_message(frame, landmarks, tip, fps, args.quality, hand))
            frames += 1
            if args.max_frames and frames >= args.max_frames:
                return 0
    except (BrokenPipeError, KeyboardInterrupt):
        return 0
    finally:
        source.release()


if __name__ == "__main__":
    sys.exit(main())
