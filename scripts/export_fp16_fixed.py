"""导出 512 关键点、512x384 输入的 FP16 固定模型。"""
from pathlib import Path
import argparse
import onnx
import torch
import sys
sys.path.insert(0, str(Path('.tooling/lightglue-onnx-v0.1.0').resolve()))
from lightglue_onnx import LightGlue, SuperPoint
from lightglue_onnx.end2end import normalize_keypoints


def fix_dim(value_info, names):
    shape = value_info.type.tensor_type.shape
    for dim, value in zip(shape.dim, names):
        dim.ClearField("dim_param")
        dim.dim_value = value


class HalfIO(torch.nn.Module):
    def __init__(self, model):
        super().__init__(); self.model = model.half().eval()
    def forward(self, *inputs):
        return tuple(x.float() for x in self.model(*(x.half() for x in inputs)))


class HalfMatcherIO(torch.nn.Module):
    def __init__(self, model):
        super().__init__(); self.model = model.half().eval()
    def forward(self, *inputs):
        outputs = self.model(*(x.half() for x in inputs))
        return outputs[0].long(), outputs[1].long(), outputs[2].float(), outputs[3].float()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", default="app/src/main/assets/models")
    parser.add_argument("--destination", default="app/src/main/assets/models")
    args = parser.parse_args()
    source = Path(args.source)
    destination = Path(args.destination)
    destination.mkdir(parents=True, exist_ok=True)
    image = torch.zeros(1, 1, 384, 512)
    extractor = HalfIO(SuperPoint(max_num_keypoints=512))
    torch.onnx.export(extractor, image, destination / "superpoint_512_fp16_fixed.onnx",
                      input_names=["image"], output_names=["keypoints", "scores", "descriptors"],
                      opset_version=16, dynamo=False)
    matcher = HalfMatcherIO(LightGlue("superpoint"))
    x = torch.zeros(1, 512, 2); d = torch.zeros(1, 512, 256)
    torch.onnx.export(matcher, (x, x, d, d), destination / "superpoint_lightglue_fp16_fixed.onnx",
                      input_names=["kpts0", "kpts1", "desc0", "desc1"],
                      output_names=["matches0", "matches1", "mscores0", "mscores1"],
                      opset_version=16, dynamo=False)
    for name in ("superpoint_512_fp16_fixed.onnx", "superpoint_lightglue_fp16_fixed.onnx"):
        onnx.checker.check_model(onnx.load(destination / name))


if __name__ == "__main__":
    main()
