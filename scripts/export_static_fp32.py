"""把原始动态 ONNX 资产改写为固定形状、算子集合与 QNN EP 一致的 FP32 模型。

处理链路：
1. 固定输入维度，交由 ONNX Runtime 基础图优化折叠形状算术；
2. Einsum 改写为 MatMul 与 Transpose；
3. Erf 形式的 GELU 改写为 com.microsoft.Gelu；
4. 提取器的关键点选择改写为掩码 TopK 与算术索引，去掉 NonZero、GatherND 与动态数量；
5. 匹配器尾部改用 dustbin 注入之前的相似度矩阵，写出静态匹配后处理；
6. 清理死节点后再执行一次基础优化，把 Shape、Range、ConstantOfShape 折叠为常量。

用法：
    python scripts/export_static_fp32.py --source .download --destination app/src/main/assets/models
"""
import hashlib
import json
import shutil
import sys
from argparse import ArgumentParser
from collections import deque
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
from onnx import TensorProto, helper, numpy_helper

KEYPOINT_LIMIT = 512
MODEL_WIDTH, MODEL_HEIGHT = 640, 480
DETECTION_THRESHOLD = 0.0005
BORDER = 4
MATCH_THRESHOLD = 0.1
FEATURE_DIM = 256
CONTRIB_DOMAIN = "com.microsoft"
EXTRACTOR_SCORES_MAP = "/Gather_3_output_0"
# QNN EP 官方支持算子清单；导出图中出现清单之外的算子，GPU 路径必然出现 CPU 分区。
# 清单逐项抄录自下面的文档页面，修改前需要重新核对来源。
QNN_SUPPORT_REFERENCE = "https://onnxruntime.ai/docs/execution-providers/QNN-ExecutionProvider.html"
QNN_SUPPORTED_OPERATORS = frozenset("""
    Abs Add And ArgMax ArgMin Asin Atan AveragePool BatchNormalization Cast Clip Concat Conv ConvTranspose
    Cos DepthToSpace DequantizeLinear Div Elu Equal Exp Expand Flatten Floor Gather Gelu Gemm GlobalAveragePool
    Greater GreaterOrEqual GridSample HardSwish InstanceNormalization LRN LayerNormalization LeakyRelu Less
    LessOrEqual Log LogSoftmax LpNormalization MatMul Max MaxPool Min Mul Neg Not Or Prelu Pad Pow
    QuantizeLinear ReduceMax ReduceMean ReduceMin ReduceProd ReduceSum Relu Resize Round Sigmoid Sign Sin Slice
    Softmax SpaceToDepth Split Sqrt Squeeze Sub Tanh Tile TopK Transpose Unsqueeze Where""".split())
# 官方清单遗漏但 QNN 图转换必须使用的形状算子，真机分区需要单独确认。
QNN_UNDOCUMENTED_OPERATORS = frozenset({"Reshape"})

EXTRACTOR_SHAPES = {"image": (1, 1, MODEL_HEIGHT, MODEL_WIDTH)}
MATCHER_SHAPES = {"kpts0": (1, KEYPOINT_LIMIT, 2), "kpts1": (1, KEYPOINT_LIMIT, 2),
                  "desc0": (1, KEYPOINT_LIMIT, FEATURE_DIM), "desc1": (1, KEYPOINT_LIMIT, FEATURE_DIM)}
EXTRACTOR_OUTPUTS = {"keypoints": ((1, KEYPOINT_LIMIT, 2), TensorProto.INT64),
                     "scores": ((1, KEYPOINT_LIMIT), TensorProto.FLOAT),
                     "descriptors": ((1, KEYPOINT_LIMIT, FEATURE_DIM), TensorProto.FLOAT)}
MATCHER_OUTPUTS = {"matches0": ((1, KEYPOINT_LIMIT), TensorProto.INT64),
                   "matches1": ((1, KEYPOINT_LIMIT), TensorProto.INT64),
                   "mscores0": ((1, KEYPOINT_LIMIT), TensorProto.FLOAT),
                   "mscores1": ((1, KEYPOINT_LIMIT), TensorProto.FLOAT)}


def node_attributes(node):
    return {attribute.name: helper.get_attribute_value(attribute) for attribute in node.attribute}


def make(op_type, inputs, outputs, domain="", **attributes):
    return helper.make_node(op_type, list(inputs), list(outputs), domain=domain, **attributes)


def constant_tensor(graph, name):
    """返回常量张量用于系数校验；非常量返回 None。"""
    for initializer in graph.initializer:
        if initializer.name == name:
            return numpy_helper.to_array(initializer)
    for node in graph.node:
        if node.op_type == "Constant" and name in node.output:
            return numpy_helper.to_array(node.attribute[0].t)
    return None


def add_constants(graph, entries):
    for name, array in entries:
        graph.initializer.append(numpy_helper.from_array(np.asarray(array), name))


def producer_map(graph):
    return {output: node for node in graph.node for output in node.output}


def consumer_map(graph):
    consumers = {}
    for node in graph.node:
        for value in node.input:
            consumers.setdefault(value, []).append(node)
    return consumers


def inferred_shapes(model):
    """返回张量名到形状的映射；位置无关的维度记作 None。"""
    inferred = onnx.shape_inference.infer_shapes(model, strict_mode=False)
    shapes = {}
    for value in list(inferred.graph.input) + list(inferred.graph.value_info) + list(inferred.graph.output):
        dims = value.type.tensor_type.shape.dim
        shapes[value.name] = [dim.dim_value if dim.HasField("dim_value") else None for dim in dims]
    return shapes


def fixed_shape_model(source, shapes, workdir, tag):
    """固定输入维度后执行 ORT 基础优化，把 Shape 与索引算术折叠为常量。"""
    model = onnx.load(source)
    for value in model.graph.input:
        dims = shapes[value.name]
        target = value.type.tensor_type.shape.dim
        if len(target) != len(dims):
            raise ValueError(f"输入维度不匹配：{value.name}")
        for dim, size in zip(target, dims):
            dim.ClearField("dim_param")
            dim.dim_value = size
    for value in model.graph.output:
        for dim in value.type.tensor_type.shape.dim:
            dim.ClearField("dim_param")
    stage = workdir / f"{tag}-fixed.onnx"
    onnx.save(model, stage)
    return optimize_basic(stage, workdir / f"{tag}-folded.onnx")


def optimize_basic(source, target):
    """执行一次 ORT 基础优化，返回写入 target 的模型路径。"""
    options = ort.SessionOptions()
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
    options.intra_op_num_threads = 4
    options.optimized_model_filepath = str(target)
    ort.InferenceSession(str(source), options, providers=["CPUExecutionProvider"])
    return target


def release_outputs(model, names):
    """给旧后处理链的输出改名，让新链路接管这些张量名。"""
    wanted = set(names)
    renamed = set()
    for node in model.graph.node:
        for index, output in enumerate(node.output):
            if output in wanted:
                node.output[index] = f"{output}/superseded"
                renamed.add(output)
    missing = wanted - renamed
    if missing:
        raise ValueError(f"未找到待替换的输出：{sorted(missing)}")


def eliminate_dead(model):
    """按依赖反向裁剪到不动点，返回删除的节点数。"""
    graph = model.graph
    removed = 0
    while True:
        needed = {value.name for value in graph.output}
        kept = []
        for node in reversed(list(graph.node)):
            if any(output in needed for output in node.output):
                kept.append(node)
                needed.update(node.input)
        if len(kept) == len(graph.node):
            break
        removed += len(graph.node) - len(kept)
        kept.reverse()
        del graph.node[:]
        graph.node.extend(kept)
    used = {value for node in graph.node for value in node.input}
    survivors = [initializer for initializer in graph.initializer if initializer.name in used]
    del graph.initializer[:]
    graph.initializer.extend(survivors)
    return removed


def topological_sort(model):
    """按张量依赖排序；新追加的节点必须排在消费者之前。"""
    graph = model.graph
    nodes = list(graph.node)
    produced_by = {}
    for position, node in enumerate(nodes):
        for output in node.output:
            produced_by[output] = position
    pending = [0] * len(nodes)
    dependents = [[] for _ in nodes]
    for position, node in enumerate(nodes):
        providers = set()
        for value in node.input:
            source = produced_by.get(value)
            if source is None or source == position:
                continue
            providers.add(source)
        pending[position] = len(providers)
        for source in providers:
            dependents[source].append(position)
    queue = deque(position for position, count in enumerate(pending) if count == 0)
    ordered = []
    while queue:
        position = queue.popleft()
        ordered.append(nodes[position])
        for dependent in dependents[position]:
            pending[dependent] -= 1
            if pending[dependent] == 0:
                queue.append(dependent)
    if len(ordered) != len(nodes):
        raise ValueError("图存在环，无法完成排序")
    del graph.node[:]
    graph.node.extend(ordered)


def set_output_shapes(model, specification):
    for value in model.graph.output:
        shape, element = specification[value.name]
        tensor = value.type.tensor_type
        tensor.elem_type = element
        del tensor.shape.dim[:]
        for size in shape:
            tensor.shape.dim.add().dim_value = size


def finalise(model, path, outputs):
    """排序、裁剪、写入固定输出形状并保存改写结果。"""
    topological_sort(model)
    removed = eliminate_dead(model)
    del model.graph.value_info[:]
    set_output_shapes(model, outputs)
    onnx.save(model, path)
    return removed


def rewrite_einsum(model):
    """把 Einsum 改写为 MatMul 与 Transpose，图中只涉及矩阵收缩与批量矩阵收缩。"""
    graph = model.graph
    rewritten, count = [], 0
    for node in graph.node:
        if node.op_type != "Einsum":
            rewritten.append(node)
            continue
        equation = node_attributes(node)["equation"].decode()
        left, right = node.input
        out = node.output[0]
        count += 1
        transpose = f"{out}/transpose"
        if equation == "b h i d, b h j d -> b h i j":
            rewritten.append(make("Transpose", [right], [transpose], perm=[0, 1, 3, 2]))
            rewritten.append(make("MatMul", [left, transpose], [out]))
        elif equation == "bhji, bhjd -> bhid":
            rewritten.append(make("Transpose", [left], [transpose], perm=[0, 1, 3, 2]))
            rewritten.append(make("MatMul", [transpose, right], [out]))
        elif equation == "bhij, bhjd -> bhid":
            rewritten.append(make("MatMul", [left, right], [out]))
        elif equation == "bmd,bnd->bmn":
            rewritten.append(make("Transpose", [right], [transpose], perm=[0, 2, 1]))
            rewritten.append(make("MatMul", [left, transpose], [out]))
        else:
            raise ValueError(f"未处理的 Einsum 表达式：{equation}")
    del graph.node[:]
    graph.node.extend(rewritten)
    return count


def rewrite_gelu(model):
    """把 0.5x(1+erf(x/sqrt2)) 的五个算子改写为单个精确 Gelu 节点。"""
    graph = model.graph
    nodes = list(graph.node)
    producers = {output: index for index, node in enumerate(nodes) for output in node.output}
    consumers = {}
    for index, node in enumerate(nodes):
        for value in node.input:
            consumers.setdefault(value, []).append(index)
    replacements, dropped = {}, set()
    for index, node in enumerate(nodes):
        if node.op_type != "Erf":
            continue
        division_index = producers[node.input[0]]
        division = nodes[division_index]
        if division.op_type != "Div":
            raise ValueError(f"Erf 前不是除法：{node.name}")
        source = division.input[0]
        downstream = consumers[node.output[0]]
        if len(downstream) != 1 or nodes[downstream[0]].op_type != "Add":
            raise ValueError(f"Erf 后不是单路加法：{node.name}")
        addition_index = downstream[0]
        addition = nodes[addition_index]
        downstream = consumers[addition.output[0]]
        if len(downstream) != 1 or nodes[downstream[0]].op_type != "Mul" or source not in nodes[downstream[0]].input:
            raise ValueError(f"未匹配到 GELU 乘法：{node.name}")
        scale_index = downstream[0]
        scale = nodes[scale_index]
        downstream = consumers[scale.output[0]]
        if len(downstream) != 1 or nodes[downstream[0]].op_type != "Mul":
            raise ValueError(f"未匹配到 GELU 收尾乘法：{node.name}")
        final_index = downstream[0]
        final = nodes[final_index]
        if not np.allclose(constant_tensor(graph, addition.input[1]), 1.0, atol=1e-6):
            raise ValueError(f"GELU 常数不等于 1：{node.name}")
        if not np.allclose(constant_tensor(graph, final.input[1]), 0.5, atol=1e-6):
            raise ValueError(f"GELU 常数不等于 0.5：{node.name}")
        divisor = np.abs(np.atleast_1d(constant_tensor(graph, division.input[1])))
        if not np.allclose(divisor, np.sqrt(2.0), rtol=1e-5):
            raise ValueError(f"GELU 除数不等于 sqrt(2)：{node.name}")
        replacements[final_index] = source
        dropped.update({division_index, index, addition_index, scale_index})
    if not replacements:
        return 0
    rewritten = []
    for index, node in enumerate(nodes):
        if index in dropped:
            continue
        if index in replacements:
            rewritten.append(make("Gelu", [replacements[index]], node.output, domain=CONTRIB_DOMAIN))
            continue
        rewritten.append(node)
    del graph.node[:]
    graph.node.extend(rewritten)
    if not any(entry.domain == CONTRIB_DOMAIN for entry in model.opset_import):
        model.opset_import.append(helper.make_opsetid(CONTRIB_DOMAIN, 1))
    return len(replacements)


def build_extractor_tail(model):
    """用掩码 TopK 与算术索引替换 NonZero、GatherND 与动态关键点数量。"""
    graph = model.graph
    producers = producer_map(graph)
    shapes = inferred_shapes(model)
    keypoints = producers.get("keypoints")
    if keypoints is None or keypoints.op_type != "Unsqueeze":
        raise ValueError("关键点输出结构不符合预期")
    keypoint_rows = keypoints.input[0]
    scores_map = EXTRACTOR_SCORES_MAP
    if scores_map not in producers:
        raise ValueError(f"未找到非极大值抑制输出 {scores_map}，请确认原始模型版本")
    if shapes.get(scores_map) != [1, MODEL_HEIGHT, MODEL_WIDTH]:
        raise ValueError(f"{scores_map} 形状与预期不符：{shapes.get(scores_map)}")
    release_outputs(model, {"scores", keypoint_rows})
    prefix = "static_extractor"
    add_constants(graph, [
        (f"{prefix}/slice_starts", np.array([BORDER, BORDER], dtype=np.int64)),
        (f"{prefix}/slice_ends", np.array([MODEL_HEIGHT - BORDER, MODEL_WIDTH - BORDER], dtype=np.int64)),
        (f"{prefix}/slice_axes", np.array([1, 2], dtype=np.int64)),
        (f"{prefix}/pads", np.array([0, BORDER, BORDER, 0, BORDER, BORDER], dtype=np.int64)),
        (f"{prefix}/zero", np.float32(0.0)),
        (f"{prefix}/threshold", np.float32(DETECTION_THRESHOLD)),
        (f"{prefix}/topk", np.array([KEYPOINT_LIMIT], dtype=np.int64)),
        (f"{prefix}/flat_shape", np.array([1, MODEL_HEIGHT * MODEL_WIDTH], dtype=np.int64)),
        (f"{prefix}/width", np.float32(MODEL_WIDTH)),
        (f"{prefix}/grid_axis", np.array([2], dtype=np.int64)),
        (f"{prefix}/batch_axis", np.array([0], dtype=np.int64)),
    ])
    graph.node.extend([
        make("Slice", [scores_map, f"{prefix}/slice_starts", f"{prefix}/slice_ends",
                       f"{prefix}/slice_axes"], [f"{prefix}/interior"]),
        make("Pad", [f"{prefix}/interior", f"{prefix}/pads"], [f"{prefix}/bordered"]),
        make("Greater", [f"{prefix}/bordered", f"{prefix}/threshold"], [f"{prefix}/above"]),
        make("Where", [f"{prefix}/above", f"{prefix}/bordered", f"{prefix}/zero"], [f"{prefix}/masked"]),
        make("Reshape", [f"{prefix}/masked", f"{prefix}/flat_shape"], [f"{prefix}/flat"]),
        make("TopK", [f"{prefix}/flat", f"{prefix}/topk"], ["scores", f"{prefix}/indices"],
             axis=1, largest=1, sorted=1),
        make("Cast", [f"{prefix}/indices"], [f"{prefix}/indices_float"], to=TensorProto.FLOAT),
        make("Div", [f"{prefix}/indices_float", f"{prefix}/width"], [f"{prefix}/row"]),
        make("Floor", [f"{prefix}/row"], [f"{prefix}/row_floor"]),
        make("Mul", [f"{prefix}/row_floor", f"{prefix}/width"], [f"{prefix}/row_offset"]),
        make("Sub", [f"{prefix}/indices_float", f"{prefix}/row_offset"], [f"{prefix}/column"]),
        make("Unsqueeze", [f"{prefix}/column", f"{prefix}/grid_axis"], [f"{prefix}/column_grid"]),
        make("Unsqueeze", [f"{prefix}/row_floor", f"{prefix}/grid_axis"], [f"{prefix}/row_grid"]),
        make("Concat", [f"{prefix}/column_grid", f"{prefix}/row_grid"], [f"{prefix}/grid"], axis=2),
        make("Cast", [f"{prefix}/grid"], [f"{prefix}/grid_int"], to=TensorProto.INT64),
        make("Squeeze", [f"{prefix}/grid_int", f"{prefix}/batch_axis"], [keypoint_rows]),
    ])


def find_scores_tensor(model):
    """定位 dustbin 注入之前的相似度矩阵，即对称 log-softmax 与两路 matchability 对数之和。"""
    graph = model.graph
    shapes = inferred_shapes(model)
    producers = producer_map(graph)
    for node in graph.node:
        if node.op_type != "ScatterND" or len(node.input) < 3:
            continue
        values = producers.get(node.input[2])
        depth = 0
        while values is not None and values.op_type in ("Reshape", "Expand") and depth < 4:
            values = producers.get(values.input[0])
            depth += 1
        if values is None or values.op_type != "Add":
            continue
        name = values.output[0]
        if shapes.get(name) == [1, KEYPOINT_LIMIT, KEYPOINT_LIMIT]:
            return name
    raise ValueError("未找到 dustbin 注入前的相似度矩阵，请确认原始模型版本")


def build_matcher_tail(model):
    """按 filter_matches 的语义写出静态匹配后处理；dustbin 行列不参与最终结果。"""
    graph = model.graph
    scores = find_scores_tensor(model)
    outputs = {value.name for value in graph.output}
    for name in MATCHER_OUTPUTS:
        if name not in outputs:
            raise ValueError(f"缺少输出：{name}")
    release_outputs(model, set(MATCHER_OUTPUTS))
    prefix = "static_matcher"
    add_constants(graph, [
        (f"{prefix}/arange", np.arange(KEYPOINT_LIMIT, dtype=np.int64).reshape(1, KEYPOINT_LIMIT)),
        (f"{prefix}/zero", np.float32(0.0)),
        (f"{prefix}/minus_one", np.int64(-1)),
        (f"{prefix}/threshold", np.float32(MATCH_THRESHOLD)),
        (f"{prefix}/squeeze_axis", np.array([1], dtype=np.int64)),
    ])
    graph.node.extend([
        make("ArgMax", [scores], [f"{prefix}/indices0"], axis=2, keepdims=0),
        make("ArgMax", [scores], [f"{prefix}/indices1"], axis=1, keepdims=0),
        make("ReduceMax", [scores], [f"{prefix}/max0"], axes=[2], keepdims=0),
        make("Exp", [f"{prefix}/max0"], [f"{prefix}/max0_exp"]),
        make("Gather", [f"{prefix}/indices1", f"{prefix}/indices0"], [f"{prefix}/probe"], axis=1),
        make("Squeeze", [f"{prefix}/probe", f"{prefix}/squeeze_axis"], [f"{prefix}/probe_flat"]),
        make("Equal", [f"{prefix}/arange", f"{prefix}/probe_flat"], [f"{prefix}/mutual0"]),
        make("Where", [f"{prefix}/mutual0", f"{prefix}/max0_exp", f"{prefix}/zero"], ["mscores0"]),
        make("Greater", ["mscores0", f"{prefix}/threshold"], [f"{prefix}/above"]),
        make("And", [f"{prefix}/mutual0", f"{prefix}/above"], [f"{prefix}/valid0"]),
        make("Gather", [f"{prefix}/indices0", f"{prefix}/indices1"], [f"{prefix}/mirror"], axis=1),
        make("Squeeze", [f"{prefix}/mirror", f"{prefix}/squeeze_axis"], [f"{prefix}/mirror_flat"]),
        make("Equal", [f"{prefix}/arange", f"{prefix}/mirror_flat"], [f"{prefix}/mutual1"]),
        make("Gather", [f"{prefix}/valid0", f"{prefix}/indices1"], [f"{prefix}/valid0_at_1"], axis=1),
        make("Squeeze", [f"{prefix}/valid0_at_1", f"{prefix}/squeeze_axis"], [f"{prefix}/valid0_flat"]),
        make("And", [f"{prefix}/mutual1", f"{prefix}/valid0_flat"], [f"{prefix}/valid1"]),
        make("Where", [f"{prefix}/valid0", f"{prefix}/indices0", f"{prefix}/minus_one"], ["matches0"]),
        make("Where", [f"{prefix}/valid1", f"{prefix}/indices1", f"{prefix}/minus_one"], ["matches1"]),
        make("Gather", ["mscores0", f"{prefix}/indices1"], [f"{prefix}/mscores0_at_1"], axis=1),
        make("Squeeze", [f"{prefix}/mscores0_at_1", f"{prefix}/squeeze_axis"], [f"{prefix}/mscores0_flat"]),
        make("Where", [f"{prefix}/mutual1", f"{prefix}/mscores0_flat", f"{prefix}/zero"], ["mscores1"]),
    ])
def open_session(path):
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    options.inter_op_num_threads = 1
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    return ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])


def verification_images(root):
    """优先使用仓库内的真实照片，缺少 Pillow 时退化为确定性合成纹理。"""
    scene = root / "app/src/androidTest/assets/scene.jpg"
    try:
        from PIL import Image
        image = Image.open(scene).convert("L").resize((MODEL_WIDTH, MODEL_HEIGHT), Image.BILINEAR)
        first = (np.asarray(image, dtype=np.float32) / 255.0)[None, None]
        origin = "app/src/androidTest/assets/scene.jpg"
    except Exception:
        rng = np.random.default_rng(20260914)
        blocks = rng.random((MODEL_HEIGHT // 8, MODEL_WIDTH // 8)).astype(np.float32)
        first = 0.2 + 0.6 * np.kron(blocks, np.ones((8, 8), dtype=np.float32))[None, None]
        origin = "合成纹理"
    shifted = np.zeros_like(first)
    shifted[0, 0, 8:, 16:] = first[0, 0, :-8, :-16]
    return {"scene": first, "shifted": shifted}, origin


def normalize_keypoints(keypoints):
    scale = max(MODEL_WIDTH, MODEL_HEIGHT) / 2.0
    shift = np.array([MODEL_WIDTH / 2.0, MODEL_HEIGHT / 2.0], dtype=np.float32)
    return ((keypoints.astype(np.float32) - shift) / scale).astype(np.float32)


def matcher_inputs(left, right):
    return (normalize_keypoints(left[0]), normalize_keypoints(right[0]),
            left[2].astype(np.float32), right[2].astype(np.float32))


def compare_extractor(original, candidate, images):
    reference, replacement = open_session(original), open_session(candidate)
    metrics = {}
    for name, image in images.items():
        expected = reference.run(None, {"image": image})
        actual = replacement.run(None, {"image": image})
        metrics[name] = {
            "keypoint_mismatches": int((expected[0][0] != actual[0][0]).any(axis=1).sum()),
            "scores_max_delta": float(np.abs(expected[1] - actual[1]).max()),
            "descriptor_max_delta": float(np.abs(expected[2] - actual[2]).max()),
        }
    return metrics


def compare_matcher(original, candidate, pairs):
    reference, replacement = open_session(original), open_session(candidate)
    metrics = {}
    for name, values in pairs.items():
        feed = dict(zip(("kpts0", "kpts1", "desc0", "desc1"), values))
        expected = reference.run(None, feed)
        actual = replacement.run(None, feed)
        metrics[name] = {
            "matches0_mismatches": int((expected[0] != actual[0]).sum()),
            "matches1_mismatches": int((expected[1] != actual[1]).sum()),
            "mscores0_max_delta": float(np.abs(expected[2] - actual[2]).max()),
            "mscores1_max_delta": float(np.abs(expected[3] - actual[3]).max()),
        }
    return metrics


def assert_extractor(metrics):
    for name, entry in metrics.items():
        if entry["keypoint_mismatches"] != 0:
            raise SystemExit(f"提取器关键点不一致：{name} {entry}")
        if entry["scores_max_delta"] > 1e-5 or entry["descriptor_max_delta"] > 1e-4:
            raise SystemExit(f"提取器数值超出容差：{name} {entry}")


def assert_matcher(metrics):
    """索引必须完全一致；分数容差放宽到 1e-4，Einsum 改写为 MatMul 后浮点累加顺序改变。"""
    for name, entry in metrics.items():
        if entry["matches0_mismatches"] or entry["matches1_mismatches"]:
            raise SystemExit(f"匹配索引不一致：{name} {entry}")
        if entry["mscores0_max_delta"] > 1e-4 or entry["mscores1_max_delta"] > 1e-4:
            raise SystemExit(f"匹配分数超出容差：{name} {entry}")


def assert_signature(path, inputs, outputs):
    """核对导出模型的实际输入输出形状，返回记录用的签名摘要。"""
    graph = onnx.load(path).graph
    shapes = {value.name: [dim.dim_value if dim.HasField("dim_value") else None
                           for dim in value.type.tensor_type.shape.dim]
              for value in list(graph.input) + list(graph.output)}
    for name, dims in inputs.items():
        if shapes.get(name) != list(dims):
            raise SystemExit(f"输入形状不符：{name} {shapes.get(name)} != {list(dims)}")
    for name, (dims, _) in outputs.items():
        if shapes.get(name) != list(dims):
            raise SystemExit(f"输出形状不符：{name} {shapes.get(name)} != {list(dims)}")
    return {"inputs": {name: list(dims) for name, dims in inputs.items()},
            "outputs": {name: list(dims) for name, (dims, _) in outputs.items()}}


def operator_histogram(path):
    counts = {}
    for node in onnx.load(path).graph.node:
        counts[node.op_type] = counts.get(node.op_type, 0) + 1
    return dict(sorted(counts.items()))


def remaining_unsupported(histogram):
    """返回 QNN 未覆盖的算子，用于确认整图可交给 QNN EP 执行。"""
    covered = QNN_SUPPORTED_OPERATORS | QNN_UNDOCUMENTED_OPERATORS
    return {name: count for name, count in histogram.items() if name not in covered}


def documentation_gaps(histogram):
    """返回图中使用、但官方支持表没有列出的算子，供真机分区核对。"""
    return {name: count for name, count in histogram.items() if name not in QNN_SUPPORTED_OPERATORS}


def write_manifest(destination, names):
    entries = []
    for name in names:
        payload = (destination / name).read_bytes()
        entries.append({"file": name, "bytes": len(payload),
                        "sha256": hashlib.sha256(payload).hexdigest()})
    (destination / "manifest.json").write_text(json.dumps(entries, indent=2) + "\n", encoding="utf-8")
    return entries


def main():
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = ArgumentParser(description="导出固定形状的 FP32 定位模型")
    parser.add_argument("--source", default=".download", help="原始动态 ONNX 所在目录")
    parser.add_argument("--destination", default="app/src/main/assets/models", help="导出目录")
    parser.add_argument("--workdir", default=".tooling/model-export", help="中间文件目录")
    parser.add_argument("--report", default="artifacts/model-export-report.json", help="比对报告路径")
    arguments = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    source = (root / arguments.source).resolve()
    destination = (root / arguments.destination).resolve()
    workdir = (root / arguments.workdir).resolve()
    workdir.mkdir(parents=True, exist_ok=True)
    destination.mkdir(parents=True, exist_ok=True)

    original_extractor = source / "superpoint_512.onnx"
    original_matcher = source / "superpoint_lightglue.onnx"
    for path in (original_extractor, original_matcher):
        if not path.is_file():
            raise SystemExit(f"缺少原始模型：{path}")

    images, origin = verification_images(root)
    report = {"keypoint_limit": KEYPOINT_LIMIT, "model_input": f"{MODEL_WIDTH}x{MODEL_HEIGHT}",
              "verification_image": origin, "source": str(source),
              "qnn_support_reference": QNN_SUPPORT_REFERENCE}

    reference = open_session(original_extractor)
    features = {}
    for name, image in images.items():
        keypoints, scores, descriptors = reference.run(None, {"image": image})
        if keypoints.shape[1] != KEYPOINT_LIMIT:
            raise SystemExit(f"原始提取器输出 {keypoints.shape[1]} 个关键点，无法用于固定形状比对")
        features[name] = (keypoints, scores, descriptors)
    pairs = {"identical": matcher_inputs(features["scene"], features["scene"]),
             "shifted": matcher_inputs(features["scene"], features["shifted"])}

    folded_extractor = fixed_shape_model(original_extractor, EXTRACTOR_SHAPES, workdir, "extractor")
    report["extractor_folding"] = compare_extractor(original_extractor, folded_extractor, images)
    extractor = onnx.load(folded_extractor)
    build_extractor_tail(extractor)
    report["extractor_pruned_nodes"] = finalise(extractor, workdir / "extractor-rewritten.onnx",
                                                EXTRACTOR_OUTPUTS)
    extractor_path = optimize_basic(workdir / "extractor-rewritten.onnx", workdir / "superpoint_512.onnx")
    report["extractor_signature"] = assert_signature(extractor_path, EXTRACTOR_SHAPES, EXTRACTOR_OUTPUTS)
    report["extractor_rewrite"] = compare_extractor(original_extractor, extractor_path, images)
    assert_extractor(report["extractor_rewrite"])

    folded_matcher = fixed_shape_model(original_matcher, MATCHER_SHAPES, workdir, "matcher")
    report["matcher_folding"] = compare_matcher(original_matcher, folded_matcher, pairs)
    matcher = onnx.load(folded_matcher)
    report["matcher_einsum_rewrites"] = rewrite_einsum(matcher)
    report["matcher_gelu_rewrites"] = rewrite_gelu(matcher)
    build_matcher_tail(matcher)
    report["matcher_pruned_nodes"] = finalise(matcher, workdir / "matcher-rewritten.onnx",
                                              MATCHER_OUTPUTS)
    matcher_path = optimize_basic(workdir / "matcher-rewritten.onnx", workdir / "superpoint_lightglue.onnx")
    report["matcher_signature"] = assert_signature(matcher_path, MATCHER_SHAPES, MATCHER_OUTPUTS)
    report["matcher_rewrite"] = compare_matcher(original_matcher, matcher_path, pairs)

    # 先写入比对结果再断言，便于失败时保留现场。
    report_path = root / arguments.report
    report_path.parent.mkdir(parents=True, exist_ok=True)
    report_path.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    assert_matcher(report["matcher_rewrite"])

    for candidate, name in ((extractor_path, "superpoint_512.onnx"),
                            (matcher_path, "superpoint_lightglue.onnx")):
        shutil.copyfile(candidate, destination / name)
    report["models"] = write_manifest(destination, ["superpoint_512.onnx", "superpoint_lightglue.onnx"])
    report["extractor_operators"] = operator_histogram(destination / "superpoint_512.onnx")
    report["matcher_operators"] = operator_histogram(destination / "superpoint_lightglue.onnx")
    report["unsupported_operators"] = {name: remaining_unsupported(report[key]) for name, key in
                                       (("extractor", "extractor_operators"), ("matcher", "matcher_operators"))}
    report["documentation_gaps"] = {name: documentation_gaps(report[key]) for name, key in
                                    (("extractor", "extractor_operators"), ("matcher", "matcher_operators"))}

    leftovers = {name: value for name, value in report["unsupported_operators"].items() if value}
    if leftovers:
        raise SystemExit(f"导出结果仍包含 QNN 不支持的算子：{leftovers}")

    for name, entry in report["extractor_rewrite"].items():
        print(f"提取器 {name}：关键点不一致 {entry['keypoint_mismatches']}，"
              f"分数偏差 {entry['scores_max_delta']:.3e}，描述子偏差 {entry['descriptor_max_delta']:.3e}")
    for name, entry in report["matcher_rewrite"].items():
        print(f"匹配器 {name}：索引不一致 {entry['matches0_mismatches']}/{entry['matches1_mismatches']}，"
              f"分数偏差 {entry['mscores0_max_delta']:.3e}/{entry['mscores1_max_delta']:.3e}")
    for name in ("superpoint_512.onnx", "superpoint_lightglue.onnx"):
        entry = next(item for item in report["models"] if item["file"] == name)
        print(f"导出 {name}：{entry['bytes']} 字节，sha256 {entry['sha256']}")
    print("提取器算子：" + "，".join(f"{key} {value}" for key, value in report["extractor_operators"].items()))
    print("匹配器算子：" + "，".join(f"{key} {value}" for key, value in report["matcher_operators"].items()))

    report_path.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()