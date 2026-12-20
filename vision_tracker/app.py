"""
point & learn vision helper, runs in bg no window
prints 1 json line per frame to stdout, java reads it (PythonBridge.java)

    {"type": "frame", "hand_found": true,
     "tip": [x, y],          # landmark 8 fingertip, px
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

import cv2
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_MODEL_DIR = os.path.join(HERE, "models")
PALM_MODEL = "palm_detection_full_inf_post_192x192.onnx"
LANDMARK_MODEL = "hand_landmark_sparse_Nx3x224x224.onnx"

INDEX_TIP = 8
INDEX_KNUCKLE = 5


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
    return ort.InferenceSession(path, sess_options=opts, providers=["CPUExecutionProvider"])


def _dim(value, fallback):
    return value if isinstance(value, int) and value > 0 else fallback


class PalmDetector:
    """palm model. rows = score, box x y size, kp0 x y, kp2 x y (0-1 of padded square)
    kp0 wrist, kp2 middle knuckle, used for rotation"""

    def __init__(self, path, score_threshold=0.6):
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


class HandTracker:
    def __init__(self, model_dir):
        self.palm = PalmDetector(os.path.join(model_dir, PALM_MODEL))
        self.landmarker = HandLandmarker(os.path.join(model_dir, LANDMARK_MODEL))
        self.tracked = None  # last frame box

    def process(self, frame):
        """21x2 pts or None"""
        if self.tracked is not None:
            result = self.landmarker.run(frame, *self.tracked)
            if result is not None:
                self.tracked = region_from_landmarks(result[0])
                return result[0]
            self.tracked = None

        for _score, cx, cy, size, rotation in self.palm.detect(frame)[:1]:
            result = self.landmarker.run(frame, cx, cy, size, rotation)
            if result is not None:
                self.tracked = region_from_landmarks(result[0])
                return result[0]
        return None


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
def build_message(frame, landmarks, fps, quality):
    h, w = frame.shape[:2]
    ok, jpeg = cv2.imencode(".jpg", frame, [int(cv2.IMWRITE_JPEG_QUALITY), quality])
    msg = {
        "type": "frame",
        "hand_found": landmarks is not None,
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
        msg["tip"] = pts[INDEX_TIP]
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

            if args.fake:
                landmarks = source.landmarks()
            elif tracker is not None:
                try:
                    landmarks = tracker.process(frame)
                except Exception as exc:
                    log(f"tracking error: {exc!r}")
                    tracker.tracked = None
                    landmarks = None
            else:
                landmarks = None

            now = time.time()
            fps = 0.9 * fps + 0.1 * (1.0 / max(now - last, 1e-3))
            last = now

            emit(build_message(frame, landmarks, fps, args.quality))
            frames += 1
            if args.max_frames and frames >= args.max_frames:
                return 0
    except (BrokenPipeError, KeyboardInterrupt):
        return 0
    finally:
        source.release()


if __name__ == "__main__":
    sys.exit(main())
