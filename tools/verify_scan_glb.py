#!/usr/bin/env python3
"""Check the exported scan has triangle geometry and a material with an embedded color image."""
import argparse
import json
import struct
from pathlib import Path


def inspect(path):
    size = path.stat().st_size
    with path.open("rb") as stream:
        magic, version, length = struct.unpack("<4sII", stream.read(12))
        if (magic, version, length) != (b"glTF", 2, size):
            raise ValueError("invalid GLB header or truncated file")
        json_length, kind = struct.unpack("<I4s", stream.read(8))
        if kind != b"JSON" or json_length % 4 or json_length > size - 28:
            raise ValueError("invalid GLB JSON chunk")
        doc = json.loads(stream.read(json_length))
        binary_length, kind = struct.unpack("<I4s", stream.read(8))
        binary_start = stream.tell()
        if kind != b"BIN\0" or binary_length % 4 or binary_start + binary_length != size:
            raise ValueError("invalid GLB binary chunk")

        def view_span(view):
            offset = view.get("byteOffset", 0)
            span = view["byteLength"]
            if view["buffer"] != 0 or offset < 0 or span < 0 or offset + span > binary_length:
                raise ValueError("buffer view points outside the embedded buffer")
            return offset, span

        def check_accessor(accessor, element_size):
            view = doc["bufferViews"][accessor["bufferView"]]
            _, span = view_span(view)
            offset = accessor.get("byteOffset", 0)
            stride = view.get("byteStride", element_size)
            count = accessor["count"]
            if count <= 0 or offset < 0 or stride < element_size:
                raise ValueError("invalid geometry accessor")
            if offset + (count - 1) * stride + element_size > span:
                raise ValueError("geometry accessor exceeds its buffer view")
            return count

        triangles = 0
        color_images = set()
        for mesh in doc["meshes"]:
            for primitive in mesh["primitives"]:
                if primitive.get("mode", 4) != 4:
                    continue
                position = doc["accessors"][primitive["attributes"]["POSITION"]]
                if position["type"] != "VEC3" or position["componentType"] != 5126:
                    raise ValueError("expected float VEC3 positions")
                vertices = check_accessor(position, 12)
                if "indices" in primitive:
                    indices = doc["accessors"][primitive["indices"]]
                    if indices["type"] != "SCALAR":
                        raise ValueError("expected scalar indices")
                    vertices = check_accessor(indices, {5121: 1, 5123: 2, 5125: 4}[indices["componentType"]])
                if vertices % 3:
                    raise ValueError("triangle primitive count is not divisible by three")
                triangles += vertices // 3
                if "material" not in primitive:
                    continue
                material = doc["materials"][primitive["material"]]
                color = material.get("pbrMetallicRoughness", {}).get("baseColorTexture")
                if not color:
                    continue
                source = doc["textures"][color["index"]]["source"]
                image = doc["images"][source]
                view = doc["bufferViews"][image["bufferView"]]
                offset, span = view_span(view)
                signatures = {"image/png": b"\x89PNG\r\n\x1a\n", "image/jpeg": b"\xff\xd8\xff"}
                signature = signatures[image["mimeType"]]
                if span < len(signature):
                    raise ValueError("embedded texture is too short")
                stream.seek(binary_start + offset)
                if stream.read(len(signature)) != signature:
                    raise ValueError("invalid embedded image signature")
                color_images.add(source)
        if triangles == 0 or not color_images:
            raise ValueError("expected triangle geometry and at least one embedded base-color texture")
        return {"triangles": triangles, "embedded_color_images": len(color_images), "bytes": size}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("glb", type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(inspect(args.glb)))
    except (OSError, ValueError, KeyError, IndexError, TypeError, struct.error) as error:
        parser.exit(1, f"Invalid scan GLB: {error}\n")
