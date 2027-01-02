"""Writes the tiny ONNX model used by OnnxRuntimeSmokeTest (standard library only, no numpy/onnx needed).

Graph: logistic regression with fixed weights and TWO outputs
  contributions = features * w            (Mul: per-feature reasons)
  probability   = Sigmoid(ReduceSum(contributions, axis 1) + b)
Usage: python3 ml/make_smoke_model.py src/test/resources/fraud
"""
import sys

from onnx_proto import FLOAT, INT64, f_bytes, keepdims_attr, model, node, tensor, value_info

w, b = [1.5, -2.0, 0.5], -1.0
graph = (
    f_bytes(1, node("Mul", ["features", "w"], ["contributions"]))
    + f_bytes(1, node("ReduceSum", ["contributions", "axes"], ["dot"], keepdims_attr()))
    + f_bytes(1, node("Add", ["dot", "b"], ["logit"]))
    + f_bytes(1, node("Sigmoid", ["logit"], ["probability"]))
    + f_bytes(2, "lr_with_reasons")
    + f_bytes(5, tensor("w", FLOAT, [3], w))
    + f_bytes(5, tensor("b", FLOAT, [1], [b]))
    + f_bytes(5, tensor("axes", INT64, [1], [1]))
    + f_bytes(11, value_info("features", ["N", 3]))
    + f_bytes(12, value_info("probability", ["N", 1]))
    + f_bytes(12, value_info("contributions", ["N", 3]))
)
out_model = model("smoke", graph)

out = sys.argv[1]
open(f"{out}/smoke-lr.onnx", "wb").write(out_model)
print(f"wrote {len(out_model)} bytes")
