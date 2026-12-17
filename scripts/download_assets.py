"""downloads stuff thats not in the repo
2 hand models (PINTO0309/hand-gesture-recognition-using-onnx) + eng.traineddata (tessdata_fast)
run: python scripts/download_assets.py
"""
import os
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

PINTO = "https://github.com/PINTO0309/hand-gesture-recognition-using-onnx/raw/{branch}/model/{path}"
FILES = [
    ([PINTO.format(branch=b, path="palm_detection/palm_detection_full_inf_post_192x192.onnx")
      for b in ("main", "master")],
     os.path.join(ROOT, "vision_tracker", "models", "palm_detection_full_inf_post_192x192.onnx")),
    ([PINTO.format(branch=b, path="hand_landmark/hand_landmark_sparse_Nx3x224x224.onnx")
      for b in ("main", "master")],
     os.path.join(ROOT, "vision_tracker", "models", "hand_landmark_sparse_Nx3x224x224.onnx")),
    (["https://github.com/tesseract-ocr/tessdata_fast/raw/main/eng.traineddata"],
     os.path.join(ROOT, "tessdata", "eng.traineddata")),
]


def download(urls, dest):
    if os.path.exists(dest) and os.path.getsize(dest) > 0:
        print(f"ok      {os.path.relpath(dest, ROOT)} (already there)")
        return True
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    for url in urls:
        try:
            print(f"get     {url}")
            req = urllib.request.Request(url, headers={"User-Agent": "point-and-learn-setup"})
            with urllib.request.urlopen(req, timeout=60) as resp:
                data = resp.read()
            with open(dest + ".part", "wb") as f:
                f.write(data)
            os.replace(dest + ".part", dest)
            print(f"saved   {os.path.relpath(dest, ROOT)} ({len(data) / 1e6:.1f} MB)")
            return True
        except Exception as exc:
            print(f"failed  {exc}")
    return False


if __name__ == "__main__":
    results = [download(urls, dest) for urls, dest in FILES]
    sys.exit(0 if all(results) else 1)
