"""验证实际 ONNX 权重的输入输出、同图对应和不同画面的特征匹配。"""
from pathlib import Path
import json
import time

import numpy as np
import onnxruntime as ort
from PIL import Image


def main():
    root = Path(__file__).resolve().parents[1]
    options = ort.SessionOptions()
    options.intra_op_num_threads = 3
    options.inter_op_num_threads = 1
    start = time.perf_counter()
    models = root / "app/src/main/assets/models"
    extractor = ort.InferenceSession(str(models / "superpoint_512.onnx"), options, providers=["CPUExecutionProvider"])
    matcher = ort.InferenceSession(str(models / "superpoint_lightglue.onnx"), options, providers=["CPUExecutionProvider"])
    image = Image.open(root / "app/src/androidTest/assets/scene.jpg").convert("L").resize((512, 384))
    pixels = np.asarray(image, dtype=np.float32) / 255
    keys, scores, desc = extractor.run(None, {"image": pixels[None, None]})
    normalized = ((keys - np.array([256, 192])) / 256).astype(np.float32)
    indices, _, confidence, _ = matcher.run(None, {"kpts0": normalized, "kpts1": normalized, "desc0": desc, "desc1": desc})
    valid = indices[0] >= 0
    assert keys.shape == (1, 512, 2), keys.shape
    assert desc.shape == (1, 512, 256), desc.shape
    assert valid.sum() > 0.8 * keys.shape[1]
    assert np.all(indices[0][valid] == np.arange(keys.shape[1])[valid])
    shifted = np.zeros_like(pixels)
    shifted[8:, 16:] = pixels[:-8, :-16]
    k2, _, d2 = extractor.run(None, {"image": shifted[None, None]})
    n2 = ((k2 - np.array([256, 192])) / 256).astype(np.float32)
    m2, _, s2, _ = matcher.run(None, {"kpts0": normalized, "kpts1": n2, "desc0": desc, "desc1": d2})
    good = (m2[0] >= 0) & (s2[0] >= 0.2)
    offsets = k2[0, m2[0][good]] - keys[0, good]
    median_error = float(np.median(np.linalg.norm(offsets - [16, 8], axis=1)))
    assert good.sum() > 100
    assert median_error <= 2
    report = {
        "onnxruntime": ort.__version__,
        "platform": "Windows CPU",
        "extractor_inputs": [x.name for x in extractor.get_inputs()],
        "extractor_outputs": [{"name": x.name, "type": x.type, "shape": x.shape} for x in extractor.get_outputs()],
        "matcher_inputs": [x.name for x in matcher.get_inputs()],
        "keypoints": int(keys.shape[1]),
        "identity_matches": int(valid.sum()),
        "translated_matches": int(good.sum()),
        "translation_median_error_px": median_error,
        "total_seconds": round(time.perf_counter() - start, 3),
    }
    print(json.dumps(report, indent=2, ensure_ascii=False))
    (root / "artifacts").mkdir(exist_ok=True)
    (root / "artifacts/model-verification.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
