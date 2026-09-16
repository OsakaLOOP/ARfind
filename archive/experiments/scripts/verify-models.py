"""验证实际 ONNX 权重的固定输入输出、同图对应和不同画面的特征匹配。"""
from pathlib import Path
import json
import time

import numpy as np
import onnxruntime as ort
from PIL import Image

MODEL_WIDTH, MODEL_HEIGHT = 640, 480
KEYPOINT_LIMIT, FEATURE_DIM = 512, 256
SHIFT_X, SHIFT_Y = 16, 8


def normalize(keypoints):
    """与 LightGlue 一致的关键点归一化：以最长边的一半为尺度。"""
    scale = max(MODEL_WIDTH, MODEL_HEIGHT) / 2.0
    shift = np.array([MODEL_WIDTH / 2.0, MODEL_HEIGHT / 2.0], dtype=np.float32)
    return ((np.asarray(keypoints, dtype=np.float32) - shift) / scale).astype(np.float32)


def matcher_inputs(keys, scores, descriptors):
    """按 LightGlueEngine 的约定截断有效关键点，再零补齐到固定上限。"""
    count = int(np.count_nonzero(scores > 0))
    assert np.all(scores[:count] > 0) and np.all(scores[count:] == 0), scores
    points = np.zeros((1, KEYPOINT_LIMIT, 2), dtype=np.float32)
    vectors = np.zeros((1, KEYPOINT_LIMIT, FEATURE_DIM), dtype=np.float32)
    points[0, :count] = normalize(keys[:count])
    vectors[0, :count] = descriptors[:count]
    return count, points, vectors


def main():
    root = Path(__file__).resolve().parents[1]
    options = ort.SessionOptions()
    options.intra_op_num_threads = 3
    options.inter_op_num_threads = 1
    start = time.perf_counter()
    models = root / "app/src/main/assets/models"
    extractor = ort.InferenceSession(str(models / "superpoint_512.onnx"), options, providers=["CPUExecutionProvider"])
    matcher = ort.InferenceSession(str(models / "superpoint_lightglue.onnx"), options, providers=["CPUExecutionProvider"])
    assert list(extractor.get_inputs()[0].shape) == [1, 1, MODEL_HEIGHT, MODEL_WIDTH], extractor.get_inputs()[0].shape
    assert [x.name for x in matcher.get_inputs()] == ["kpts0", "kpts1", "desc0", "desc1"], matcher.get_inputs()
    figure = Image.open(root / "app/src/androidTest/assets/scene.jpg").convert("L").resize((MODEL_WIDTH, MODEL_HEIGHT))
    pixels = np.asarray(figure, dtype=np.float32) / 255
    keys, scores, desc = extractor.run(None, {"image": pixels[None, None]})
    assert keys.shape == (1, KEYPOINT_LIMIT, 2) and keys.dtype == np.int64, keys.shape
    assert scores.shape == (1, KEYPOINT_LIMIT), scores.shape
    assert desc.shape == (1, KEYPOINT_LIMIT, FEATURE_DIM), desc.shape
    count, points, vectors = matcher_inputs(keys[0], scores[0], desc[0])
    assert count >= 100, count
    indices, _, confidence, _ = matcher.run(None, {"kpts0": points, "kpts1": points, "desc0": vectors, "desc1": vectors})
    identity = indices[0][:count]
    valid = identity >= 0
    # 互惠 argmax 允许少量近邻竞争失败，失败槽位记 -1 而不是错配到其他点。
    assert np.array_equal(identity[valid], np.arange(count)[valid]), identity
    assert valid.sum() > 0.8 * count, valid.sum()
    padded_matches = int(np.count_nonzero(indices[0][count:] >= 0))
    shifted = np.zeros_like(pixels)
    shifted[SHIFT_Y:, SHIFT_X:] = pixels[:-SHIFT_Y, :-SHIFT_X]
    keys2, scores2, desc2 = extractor.run(None, {"image": shifted[None, None]})
    count2, points2, vectors2 = matcher_inputs(keys2[0], scores2[0], desc2[0])
    matched, _, matched_scores, _ = matcher.run(None, {"kpts0": points, "kpts1": points2, "desc0": vectors, "desc1": vectors2})
    good = (matched[0][:count] >= 0) & (matched_scores[0][:count] >= 0.2)
    offsets = keys2[0][matched[0][:count][good]] - keys[0][:count][good]
    median_error = float(np.median(np.linalg.norm(offsets - [SHIFT_X, SHIFT_Y], axis=1)))
    assert good.sum() > 100, good.sum()
    assert median_error <= 2.0, median_error
    report = {
        "onnxruntime": ort.__version__,
        "platform": "Windows CPU",
        "extractor_inputs": [{"name": x.name, "shape": x.shape} for x in extractor.get_inputs()],
        "extractor_outputs": [{"name": x.name, "type": x.type, "shape": x.shape} for x in extractor.get_outputs()],
        "matcher_inputs": [{"name": x.name, "shape": x.shape} for x in matcher.get_inputs()],
        "keypoint_limit": KEYPOINT_LIMIT,
        "model_input": f"{MODEL_WIDTH}x{MODEL_HEIGHT}",
        "detected_keypoints": count,
        "shifted_keypoints": count2,
        "identity_matches": int(np.count_nonzero(identity >= 0)),
        "padded_matches": padded_matches,
        "translated_matches": int(good.sum()),
        "translation_median_error_px": median_error,
        "total_seconds": round(time.perf_counter() - start, 3),
    }
    print(json.dumps(report, indent=2, ensure_ascii=False))
    (root / "artifacts").mkdir(exist_ok=True)
    (root / "artifacts/model-verification.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()