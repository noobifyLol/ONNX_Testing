"""
reads text (printed + handwritten) for the java app, runs in bg no window
java writes 1 json line per picture to stdin, gets 1 json line back (OcrBridge.java)

    in:  {"id": 1, "image": "<base64 png/jpg>"}
    out: {"type": "words", "id": 1, "ms": 210,
          "words": [{"text": "CAT", "x": 10, "y": 20, "w": 90, "h": 40, "confidence": 98.1, "line": 0}]}

status/errors = {"type": "ready" | "error", "message": "..."}
model = PP-OCRv6 small thru rapidocr (runs on onnxruntime), comes inside the pip package

python ocr.py picture.png = read 1 picture and print it, handy for testing
"""

import base64
import json
import re
import sys
import time

import cv2
import numpy as np

# raw pass keeps full size for small print, evened out pass is shrunk bc the finder misses
# big thin marker letters when theyre huge
RAW_SIDE = 1280
FLAT_SIDE = 736
MIN_SCORE = 0.5
PAPER = 235.0


def emit(obj):
    sys.stdout.write(json.dumps(obj, separators=(",", ":")) + "\n")
    sys.stdout.flush()


def log(msg):
    print("[ocr] " + str(msg), file=sys.stderr, flush=True)


def flatten(gray):
    """divide by the background so dim/uneven light goes away: paper white, ink dark"""
    h, w = gray.shape
    f = min(1.0, 320.0 / max(h, w))  # background is blurry anyway so do it small = fast
    small = cv2.resize(gray, None, fx=f, fy=f, interpolation=cv2.INTER_AREA)
    k = max(9, min(small.shape) // 6) | 1
    bg = cv2.morphologyEx(small, cv2.MORPH_CLOSE, np.ones((k, k), np.uint8))  # erases the ink
    bg = cv2.resize(cv2.GaussianBlur(bg, (0, 0), k / 3.0), (w, h)).astype(np.float32)
    out = gray.astype(np.float32) * PAPER / np.maximum(bg, 1.0)
    lo = float(np.percentile(out, 1))
    # max ~3x more contrast or blank paper turns into noise
    out = (out - lo) * 255.0 / max(80.0, PAPER - lo)
    return np.clip(out, 0, 255).astype(np.uint8)


def ink_lines(flat):
    """boxes (x, y, w, h) around rows of dark strokes. backup for when the model's finder misses"""
    h, w = flat.shape
    blur = cv2.GaussianBlur(flat, (3, 3), 0)
    limit, _ = cv2.threshold(blur, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
    ink = (blur < min(limit, 190)).astype(np.uint8)
    n, _, stats, _ = cv2.connectedComponentsWithStats(ink, connectivity=8)
    parts = []
    for x, y, bw, bh, area in stats[1:n].tolist():
        # touches the edge = hand, table, page edge. not text
        if x <= 1 or y <= 1 or x + bw >= w - 1 or y + bh >= h - 1:
            continue
        if bh < max(8, 0.04 * h) or area < 12 or bw > 0.9 * w:
            continue
        parts.append([x, y, bw, bh])
    if not parts:
        return []
    tall = max(p[3] for p in parts)
    parts = sorted(p for p in parts if p[3] >= 0.3 * tall)
    lines = []
    for x, y, bw, bh in parts:
        for ln in lines:
            overlap = min(ln[3], y + bh) - max(ln[1], y)
            if overlap > 0.35 * min(bh, ln[3] - ln[1]) and x - ln[2] < 1.3 * max(bh, ln[3] - ln[1]):
                ln[0], ln[1] = min(ln[0], x), min(ln[1], y)
                ln[2], ln[3] = max(ln[2], x + bw), max(ln[3], y + bh)
                break
        else:
            lines.append([x, y, x + bw, y + bh])
    lines.sort(key=lambda ln: ln[1])
    return [(a, b, c - a, d - b) for a, b, c, d in lines if c - a >= 12]


def split_words(text, x, y, w, h, score, line):
    """1 line -> its words, boxes by letter count (close enough for picking the nearest word)"""
    out = []
    for m in re.finditer(r"\S+", text):
        out.append({"text": m.group(), "x": int(x + w * m.start() / len(text)), "y": int(y),
                    "w": int(np.ceil(w * len(m.group()) / len(text))), "h": int(np.ceil(h)),
                    "confidence": round(100.0 * score, 1), "line": line})
    return out


def letters(words):
    return sum(len(re.sub(r"[^A-Za-z]", "", w["text"])) for w in words)


def sure(words):
    """how sure on average, long words count more"""
    n = letters(words)
    return sum(w["confidence"] * letters([w]) for w in words) / n if n else 0.0


def pick(passes):
    """3 tries at the same picture, take what most of them agree on"""
    groups = {}
    for words in passes.values():
        words = [dict(w, text=re.sub(r"(?<=[A-Za-z])\.(?=[A-Za-z])", "", w["text"]))  # C.AT -> CAT
                 for w in words if w["confidence"] >= 100 * MIN_SCORE]
        # same letters = same answer, even if one try saw "C AT" and another "CAT"
        key = "".join(re.findall(r"[a-z0-9]", "".join(w["text"] for w in words).lower()))
        if letters(words):
            groups.setdefault(key, []).append(words)
    if not groups:
        return []
    best = max(groups.values(), key=lambda g: sum(sure(w) * letters(w) for w in g))
    # spaces: spread out letters get split a lot (S T ONE), so fewest lonely letters first,
    # then the most common way, tie = fewest words
    splits = [len(w) for w in best]

    def lonely(words):
        return sum(1 for w in words if re.fullmatch(r"[B-HJ-Zb-hj-z]", w["text"]))

    return max(best, key=lambda w: (-lonely(w), splits.count(len(w)), -len(w), sure(w)))


class Reader:
    def __init__(self, threads=4):
        import logging

        from rapidocr import RapidOCR

        logging.disable(logging.WARNING)  # rapidocr is chatty
        self.engine = RapidOCR(params={
            "Global.log_level": "critical",
            "Det.limit_type": "max",
            "Det.limit_side_len": RAW_SIDE,
            "EngineConfig.onnxruntime.intra_op_num_threads": threads,  # leave some cpu for the hand tracker
        })

    def find_and_read(self, bgr):
        """model finds the lines + reads them"""
        # say use_det every time! rapidocr remembers the False from read_line
        r = self.engine(bgr, use_det=True, use_cls=False, return_word_box=True, text_score=MIN_SCORE)
        out = []
        if not r.txts:
            return out
        lines = r.word_results or []
        for i, text in enumerate(r.txts):
            b = np.asarray(r.boxes[i], dtype=float)
            x, y = b.min(axis=0)
            w, h = b.max(axis=0) - (x, y)
            words = lines[i] if i < len(lines) else None
            # 1 empty line = rapidocr skips the word boxes for all of them, so cut it up ourselves
            if not isinstance(words, (tuple, list)) or any(wd[2] is None for wd in words):
                out += split_words(text, x, y, w, h, float(r.scores[i]), i)
                continue
            for word, score, box in words:
                if word.strip():
                    b = np.asarray(box, dtype=float)
                    x, y = b.min(axis=0)
                    w, h = b.max(axis=0) - (x, y)
                    out.append({"text": word, "x": int(x), "y": int(y), "w": int(np.ceil(w)),
                                "h": int(np.ceil(h)), "confidence": round(100.0 * float(score), 1), "line": i})
        return out

    def find_small(self, bgr, side):
        f = min(1.0, side / max(bgr.shape[:2]))
        if f == 1.0:
            return self.find_and_read(bgr)
        words = self.find_and_read(cv2.resize(bgr, None, fx=f, fy=f, interpolation=cv2.INTER_AREA))
        for w in words:
            for k in "xywh":
                w[k] = int(round(w[k] / f))
        return words

    def read_line(self, flat, box, line):
        """1 cut out line, model only reads it"""
        x, y, w, h = box
        p = max(4, int(0.2 * h))
        x1, y1 = max(0, x - p), max(0, y - p)
        cut = flat[y1:y + h + p, x1:x + w + p]
        r = self.engine(cv2.cvtColor(cut, cv2.COLOR_GRAY2BGR), use_det=False, use_cls=False)
        if not r.txts or not r.txts[0].strip():
            return []
        return split_words(r.txts[0], x, y, w, h, float(r.scores[0]), line)

    def passes(self, bgr):
        flat = flatten(cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY))
        ink = []
        for i, box in enumerate(ink_lines(flat)[:12]):
            ink += self.read_line(flat, box, i)
        return {
            "raw": self.find_and_read(bgr),
            "flat": self.find_small(cv2.cvtColor(flat, cv2.COLOR_GRAY2BGR), FLAT_SIDE),
            "ink": ink,
        }

    def read(self, bgr):
        return pick(self.passes(bgr))


def main():
    try:
        reader = Reader()
        reader.read(np.full((64, 200, 3), 200, np.uint8))  # first run is slow, get it over with
    except Exception as exc:
        log(repr(exc))
        emit({"type": "error", "message": "Better text reader not installed, run: "
                                          "pip install -r vision_tracker/requirements.txt (" + str(exc)[:120] + ")"})
        return 2
    emit({"type": "ready", "message": "Text reader ready"})
    for line in sys.stdin:  # java closes stdin when it quits, then this ends
        if not line.strip():
            continue
        msg = {}
        t = time.time()
        try:
            msg = json.loads(line)
            data = np.frombuffer(base64.b64decode(msg["image"]), np.uint8)
            img = cv2.imdecode(data, cv2.IMREAD_COLOR)
            if img is None:
                raise ValueError("not a picture")
            words = reader.read(img)
            emit({"type": "words", "id": msg.get("id"), "ms": int((time.time() - t) * 1000), "words": words})
        except Exception as exc:  # 1 bad picture shouldnt kill it
            log(repr(exc))
            emit({"type": "failed", "id": msg.get("id") if isinstance(msg, dict) else None, "message": str(exc)[:200]})
    return 0


if __name__ == "__main__":
    if len(sys.argv) > 1:
        picture = cv2.imread(sys.argv[1])
        if picture is None:
            sys.exit("cant open " + sys.argv[1])
        for found in Reader().read(picture):
            print(found)
    else:
        sys.exit(main())
