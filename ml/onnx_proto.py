"""Minimal ONNX protobuf writer (standard library only, no numpy/onnx needed).

Enough of onnx/onnx.proto3 to write small float graphs: tensors, nodes, graph inputs/outputs and model metadata.
Used by make_smoke_model.py and train_fraud_model.py.
"""
import struct

FLOAT, INT64 = 1, 7
IR_VERSION, OPSET = 9, 17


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


def tensor(name, dtype, dims, values):
    raw = struct.pack(f"<{len(values)}{'f' if dtype == FLOAT else 'q'}", *values)
    return b"".join(f_varint(1, d) for d in dims) + f_varint(2, dtype) + f_bytes(8, name) + f_bytes(9, raw)


def value_info(name, dims):  # dims: int -> dim_value, str -> dim_param
    dim_msgs = b"".join(f_bytes(1, f_varint(1, d) if isinstance(d, int) else f_bytes(2, d)) for d in dims)
    tensor_type = f_varint(1, FLOAT) + f_bytes(2, dim_msgs)
    return f_bytes(1, name) + f_bytes(2, f_bytes(1, tensor_type))


def node(op, inputs, outputs, attrs=b""):
    return b"".join(f_bytes(1, i) for i in inputs) + b"".join(f_bytes(2, o) for o in outputs) + f_bytes(4, op) + attrs


def keepdims_attr():
    """AttributeProto INT keepdims=1 (for ReduceSum)."""
    return f_bytes(5, f_bytes(1, "keepdims") + f_varint(3, 1) + f_varint(20, 2))


def model(producer, graph, metadata=()):
    """ModelProto; metadata = (key, value) pairs written as metadata_props (field 14), in the given order."""
    props = b"".join(f_bytes(14, f_bytes(1, k) + f_bytes(2, v)) for k, v in metadata)
    return f_varint(1, IR_VERSION) + f_bytes(2, producer) + f_bytes(7, graph) + f_bytes(8, f_varint(2, OPSET)) + props


def f32(x):
    """Round a Python float to the nearest float32, as ONNX Runtime will see it."""
    return struct.unpack("<f", struct.pack("<f", x))[0]
