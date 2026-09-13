"""读取 ADB 导出的记录和地图，复核比较基准、坐标变换与关键帧几何。"""
from pathlib import Path
import argparse
import json
import struct
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / ".tooling/audit-python"))


def pose(value):
    return np.array(value["matrix_column_major"]).reshape(4, 4, order="F")


def angle(matrix):
    return float(np.degrees(np.arccos(np.clip((np.trace(matrix[:3, :3]) - 1) / 2, -1, 1))))


def difference(a, b):
    return {"translation_cm": float(np.linalg.norm(a[:3, 3] - b[:3, 3]) * 100),
            "rotation_deg": angle(np.linalg.inv(a) @ b)}


def read_map(path):
    with path.open("rb") as stream:
        def read(fmt):
            return struct.unpack(">" + fmt, stream.read(struct.calcsize(">" + fmt)))

        def utf():
            return stream.read(read("H")[0]).decode("utf-8")

        assert read("ii") == (0x41524631, 1)
        metadata = {"id": utf(), "session": utf(), "created_ms": read("q")[0], "cloud": utf()}
        frames = []
        for index in range(read("i")[0]):
            width, height, timestamp = read("iiq")
            transform = np.array(read("16d")).reshape(4, 4, order="F")
            intrinsics = read("4d")
            keys, descriptors, points = [], [], []
            for _ in range(read("i")[0]):
                keys.append(read("2f"))
                descriptors.append(read("256f"))
                points.append(read("3d") if read("?")[0] else [np.nan] * 3)
            frames.append(dict(index=index, width=width, height=height, timestamp=timestamp,
                               pose=transform, intrinsics=intrinsics, keys=np.array(keys, dtype=np.float32),
                               desc=np.array(descriptors, dtype=np.float32), points=np.array(points)))
        assert not stream.read()
    return metadata, frames


def sheet(items, destination, columns=4):
    if not items:
        return
    width, height = 320, 266
    canvas = Image.new("RGB", (columns * width, ((len(items) + columns - 1) // columns) * height), "white")
    draw = ImageDraw.Draw(canvas)
    font_path = Path("C:/Windows/Fonts/msyh.ttc")
    font = ImageFont.truetype(str(font_path), 14) if font_path.exists() else ImageFont.load_default()
    for i, (label, path) in enumerate(items):
        image = Image.open(path).convert("RGB")
        image.thumbnail((width, height - 26))
        x, y = (i % columns) * width, (i // columns) * height
        canvas.paste(image, (x, y + 26))
        draw.text((x + 5, y + 5), label, fill="black", font=font)
    canvas.save(destination)


def image_geometry(base, selected, output, pairs):
    """用两张图像估计旋转，与地图位姿和 ARCore 位姿分别对照。"""
    import cv2
    import onnxruntime as ort

    options = ort.SessionOptions()
    options.intra_op_num_threads = 3
    options.inter_op_num_threads = 1
    models = ROOT / "app/src/main/assets/models"
    extractor = ort.InferenceSession(str(models / "superpoint_512.onnx"), options)
    matcher = ort.InferenceSession(str(models / "superpoint_lightglue.onnx"), options)
    features = {}
    latest = selected[-1]
    records = {r["round_index"]: r for r in selected
               if (r["map_id"], r["session_id"]) == (latest["map_id"], latest["session_id"])}
    results = []
    flip = np.diag([1., -1., -1.])
    for a, b in pairs:
        if a not in records or b not in records:
            continue
        pair = [records[a], records[b]]
        for record in pair:
            rid = record["trial_id"]
            if rid not in features:
                gray = np.asarray(Image.open(base / "trials" / rid / "observation.jpg").convert("L"), dtype=np.float32) / 255
                keys, _, desc = extractor.run(None, {"image": gray[None, None]})
                h, w = gray.shape
                normalized = ((keys - [w / 2, h / 2]) / (max(w, h) / 2)).astype(np.float32)
                features[rid] = (keys[0].astype(np.float32), normalized, desc)
        k0, n0, d0 = features[pair[0]["trial_id"]]
        k1, n1, d1 = features[pair[1]["trial_id"]]
        indices, _, scores, _ = matcher.run(None, {"kpts0": n0, "kpts1": n1, "desc0": d0, "desc1": d1})
        valid = (indices[0] >= 0) & (scores[0] >= 0.2)
        row = {"a": a, "b": b, "matches": int(valid.sum())}
        if valid.sum() >= 8:
            pixels = [k0[valid], k1[indices[0][valid]]]
            normalized = []
            for r, p in zip(pair, pixels):
                fx, fy, cx, cy = r["intrinsics"]
                normalized.append((p - [cx, cy]) / [fx, fy])
            cv2.setRNGSeed(42)
            essential, mask = cv2.findEssentialMat(*normalized, np.eye(3), method=cv2.RANSAC, prob=0.999, threshold=0.003)
            if essential is not None and essential.shape == (3, 3):
                n, rotation, translation, mask = cv2.recoverPose(essential, *normalized, np.eye(3), mask=mask)
                row["cheirality_inliers"] = n
                for name, key in [("lightglue", "map_from_camera"), ("arcore", "world_from_camera")]:
                    if all(key in r for r in pair):
                        predicted = np.linalg.inv(pose(pair[1][key])) @ pose(pair[0][key])
                        predicted_rotation = flip @ predicted[:3, :3] @ flip
                        delta = np.eye(4)
                        delta[:3, :3] = rotation.T @ predicted_rotation
                        row[name + "_rotation_error_deg"] = angle(delta)
                row["image_rotation_deg"] = angle(np.block([[rotation, np.zeros((3, 1))], [np.zeros((1, 3)), np.ones((1, 1))]]))
        results.append(row)
        print(json.dumps(row, ensure_ascii=False), flush=True)
    (output / "image-geometry.json").write_text(json.dumps(results, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--image-geometry", action="store_true", help="复核最新会话的双视图几何，需要 OpenCV 与 ONNX Runtime")
    parser.add_argument("--pairs", help="轮次对，例如 17:18,18:19；默认比较相邻轮次")
    args = parser.parse_args()
    base = args.folder / "files/experiments"
    records = sorted((json.loads(p.read_text(encoding="utf-8")) for p in (base / "trials").glob("*/result.json")),
                     key=lambda r: r["created_wall_ms"])
    by_id = {r["trial_id"]: r for r in records}
    selected = [r for r in records if "arcore_comparison_status" in r]
    rows = []
    alignments = {}
    for r in selected:
        row = {"round": r["round_index"], "id": r["trial_id"], "status": r["status"],
               "map_id": r["map_id"], "session_id": r["session_id"],
               "baseline": r.get("baseline_round_index"), "geometry": r.get("geometry"),
               "arcore_method": r.get("arcore_comparison_method", "raw_world_poses"),
               "recorded_difference_cm": r.get("lightglue_arcore_translation_difference_m", 0) * 100
               if "lightglue_arcore_translation_difference_m" in r else None}
        if "map_from_camera" in r:
            m, w = pose(r["map_from_camera"]), pose(r["world_from_camera"])
            current_alignment = m @ np.linalg.inv(w)
            alignment = alignments.setdefault((r["map_id"], r["session_id"]), current_alignment)
            row["alignment_vs_first"] = difference(alignment, current_alignment)
            row["gravity_in_map"] = current_alignment[:3, 1].tolist()
            previous = by_id.get(r.get("previous_trial_id"))
            if previous and previous["session_id"] == r["session_id"] and "world_from_camera" in previous:
                light = np.linalg.inv(pose(previous["map_from_camera"])) @ m
                ar = np.linalg.inv(pose(previous["world_from_camera"])) @ w
                row["same_baseline_difference"] = difference(light, ar)
                row["correct_ar_displacement_cm"] = float(np.linalg.norm(ar[:3, 3]) * 100)
                row["correct_ar_rotation_deg"] = angle(ar)
                row["recorded_baseline_matches"] = previous["trial_id"] == r.get("arcore_previous_trial_id")
        rows.append(row)
    (args.folder / "audit.json").write_text(json.dumps(rows, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    sheet([(f"第 {r['round_index']} 轮 · " + ("定位成功" if r["status"] == "localized" else "未定位"), base / "trials" / r["trial_id"] / "observation.jpg")
           for r in selected if (base / "trials" / r["trial_id"] / "observation.jpg").exists()], args.folder / "trials.jpg")
    for map_id in dict.fromkeys(r["map_id"] for r in selected):
        map_path = base / "maps" / map_id / "map.bin"
        if not map_path.exists():
            continue
        _, frames = read_map(map_path)
        sheet([(f"关键帧 {f['index']}", map_path.parent / "keyframes" / f"{f['index']:03}.jpg")
               for f in frames if (map_path.parent / "keyframes" / f"{f['index']:03}.jpg").exists()],
              args.folder / f"keyframes-{map_id}.jpg")
    print(f"已分析 {len(records)} 条记录，含 ARCore 对比 {len(rows)} 条；结果：{args.folder / 'audit.json'}")
    if args.image_geometry and selected:
        latest = selected[-1]
        rounds = [r["round_index"] for r in selected if (r["map_id"], r["session_id"]) == (latest["map_id"], latest["session_id"])
                  and (base / "trials" / r["trial_id"] / "observation.jpg").exists()]
        pairs = [tuple(map(int, pair.split(":"))) for pair in args.pairs.split(",")] if args.pairs else list(zip(rounds, rounds[1:]))
        if any(len(pair) != 2 for pair in pairs):
            parser.error("--pairs 每组需要两个轮次编号")
        image_geometry(base, selected, args.folder, pairs)


if __name__ == "__main__":
    main()
