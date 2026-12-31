"""Writes the tiny ONNX model used by OnnxRuntimeSmokeTest (standard library only, no numpy/onnx needed).

Graph: logistic regression with fixed weights and TWO outputs
  contributions = features * w            (Mul: per-feature reasons)
  probability   = Sigmoid(ReduceSum(contributions, axis 1) + b)
Field numbers come from onnx/onnx.proto3. Usage: python3 ml/make_smoke_model.py src/test/resources/fraud
"""
import struct
import sys


def varint(n):
    out = bytearray()
    n &= (1 << 64) - 1
    while True:
        b = n & 0x7F
        n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def key(field, wire):
    return varint((field << 3) | wire)


def f_varint(field, n):
    return key(field, 0) + varint(n)


def f_bytes(field, data):
    if isinstance(data, str):
        data = data.encode()
    return key(field, 2) + varint(len(data)) + data


FLOAT, INT64 = 1, 7


def tensor(name, dtype, dims, values):
    raw = struct.pack(f"<{len(values)}{'f' if dtype == FLOAT else 'q'}", *values)
    return b"".join(f_varint(1, d) for d in dims) + f_varint(2, dtype) + f_bytes(8, name) + f_bytes(9, raw)


def value_info(name, dims):  # dims: int -> dim_value, str -> dim_param
    dim_msgs = b"".join(f_bytes(1, f_varint(1, d) if isinstance(d, int) else f_bytes(2, d)) for d in dims)
    tensor_type = f_varint(1, FLOAT) + f_bytes(2, dim_msgs)
    return f_bytes(1, name) + f_bytes(2, f_bytes(1, tensor_type))


def node(op, inputs, outputs, attrs=b""):
    return b"".join(f_bytes(1, i) for i in inputs) + b"".join(f_bytes(2, o) for o in outputs) + f_bytes(4, op) + attrs


w, b = [1.5, -2.0, 0.5], -1.0
keepdims = f_bytes(5, f_bytes(1, "keepdims") + f_varint(3, 1) + f_varint(20, 2))  # AttributeProto INT
graph = (
    f_bytes(1, node("Mul", ["features", "w"], ["contributions"]))
    + f_bytes(1, node("ReduceSum", ["contributions", "axes"], ["dot"], keepdims))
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
model = f_varint(1, 9) + f_bytes(2, "smoke") + f_bytes(7, graph) + f_bytes(8, f_varint(2, 17))

out = sys.argv[1]
open(f"{out}/smoke-lr.onnx", "wb").write(model)
print(f"wrote {len(model)} bytes")
