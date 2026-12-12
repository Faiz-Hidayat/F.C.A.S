#!/usr/bin/env python3
"""Prepare the opt-in Android preview model from the bundled Maia 3 weights."""
import argparse
from hashlib import file_digest
from pathlib import Path
from tempfile import NamedTemporaryFile

import numpy as np
import onnx
from onnx import AttributeProto, TensorProto, numpy_helper

SOURCE_SHA256 = "405bf76c15727dad8728b352c06a8f3c1b80fb2760e8d666b32485c63d75b856"


def promote(tensor):
    if tensor.data_type == TensorProto.FLOAT16:
        tensor.CopyFrom(numpy_helper.from_array(numpy_helper.to_array(tensor).astype(np.float32), tensor.name))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if args.original.resolve() == args.output.resolve():
        parser.error("Use a separate output path for the generated model")
    with args.original.open("rb") as input:
        if file_digest(input, "sha256").hexdigest() != SOURCE_SHA256:
            raise SystemExit("Unexpected Maia 3 source model")
    model = onnx.load(args.original)
    for tensor in model.graph.initializer:
        promote(tensor)
    for node in model.graph.node:
        for attribute in node.attribute:
            if attribute.type == AttributeProto.TENSOR:
                promote(attribute.t)
            elif attribute.type == AttributeProto.TENSORS:
                for tensor in attribute.tensors:
                    promote(tensor)
            elif node.op_type == "Cast" and attribute.name == "to" and attribute.i == TensorProto.FLOAT16:
                attribute.i = TensorProto.FLOAT
    for value in (*model.graph.input, *model.graph.output, *model.graph.value_info):
        if value.type.tensor_type.elem_type == TensorProto.FLOAT16:
            value.type.tensor_type.elem_type = TensorProto.FLOAT
    onnx.checker.check_model(model, full_check=True)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=args.output.parent, suffix=".onnx", delete_on_close=False) as staging:
        path = Path(staging.name)
        staging.close()
        onnx.save(model, path)
        path.replace(args.output)


if __name__ == "__main__":
    main()
