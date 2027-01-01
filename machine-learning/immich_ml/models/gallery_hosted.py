from __future__ import annotations

import fcntl
import mmap
import os
from collections.abc import Iterator
from pathlib import Path

import onnx
from google.protobuf.message import DecodeError
from huggingface_hub import snapshot_download

from immich_ml.config import log, settings
from immich_ml.models.base import _IGNORED_PATTERNS, InferenceModel
from immich_ml.models.gallery_download import marked_unfinished, unfinished
from immich_ml.schemas import ModelFormat, Options

GALLERY_HF_ORG = "open-noodle"


class GalleryHostedModel[O: Options](InferenceModel[O]):
    """A Gallery-only model, published in Gallery's Hugging Face org rather than upstream's.

    Upstream's `download()` fetches `{settings.model_organization}/{name}` at `settings.model_revision`, and keeps each
    revision in its own cache folder once one is set. Neither applies to these repositories, which carry none of
    upstream's revisions: they always fetch `main`, into the unversioned folder existing installs already have.

    Graph preparation is not covered: `sessions/ort.py` keys fp16 conversion and graph rewrites for accelerators off the
    global `settings.legacy_models`, so setting `MACHINE_LEARNING_MODEL_REVISION` applies them to these models too.
    The one shape of ours upstream's fp16 derivation cannot take, chained Casts, is folded here before it runs.
    """

    def download(self) -> None:
        if not self.cached or unfinished(self.cache_dir):
            model_type = self.model_type.replace("-", " ")
            log.info(f"Downloading {model_type} model '{self.model_name}' to {self.model_dir}. This may take a while.")
            with marked_unfinished(self.cache_dir):
                snapshot_download(
                    f"{GALLERY_HF_ORG}/{self.model_name}",
                    cache_dir=self.cache_dir,
                    local_dir=self.cache_dir,
                    ignore_patterns=self.ignore_patterns,
                )
            if not self.cached:  # as upstream: this is what sends an RKNN/ARMNN model back to ONNX
                raise FileNotFoundError(f"Model file not found: {self.model_path}")
        if self.model_format == ModelFormat.ONNX and not settings.legacy_models:
            # only where `sessions/ort.py` narrows to fp16, which a legacy install never does: the check reads the
            # whole model. Every load, not only a fetch: an install's cache from before the fold still holds the chains
            fold_chained_casts(self.model_path)

    @property
    def ignore_patterns(self) -> list[str]:
        """Repository files this install never loads, left undownloaded. A model that ships variants extends this."""
        return _IGNORED_PATTERNS.get(self.model_format, [])

    @property
    def _cache_dir_default(self) -> Path:
        return settings.cache_folder / self.model_task.value / self.model_name


# The weights live in their own records of the graph. Fields may come in any order, so these pass through unparsed.
_GRAPH = onnx.ModelProto.DESCRIPTOR.fields_by_name["graph"].number
_WEIGHTS = {onnx.GraphProto.DESCRIPTOR.fields_by_name[name].number for name in ("initializer", "sparse_initializer")}


def fold_chained_casts(path: Path) -> None:
    """Drop the second of two Casts to the same type, an exact no-op, in place. Upstream's `f16.derive` removes such
    identity Casts using sources it read before removing any, so the second of a chain rewires its consumers onto the
    first's orphaned output and the fp16 graph fails its topological check (issue 1253). torch exports DINOv2's
    position-embedding interpolation with two such chains, which is every pet-recognition model.

    Only the graph's own fields are parsed. Parsing a whole model in this process kept its size resident in every
    worker after the load, and re-serializing it peaked at five times its size, more than its preparation takes.
    A file that does not read is left for preparation to report, which is what clears and refetches the cache."""
    if not path.is_file():
        return
    staged = path.with_name(f"{path.name}.{os.getpid()}.folding")  # workers loading at once each stage their own
    try:
        # the lock preparation takes, so no worker prepares this model while another rewrites it
        with path.with_suffix(".lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            # opened under the lock: a worker that waited reads what the one before it wrote, not the file it saw
            with path.open("rb") as source, mmap.mmap(source.fileno(), 0, access=mmap.ACCESS_READ) as mapped:
                folded = _fold_mapped(memoryview(mapped), staged)
            if folded:
                os.replace(staged, path)  # each reader sees a whole file, old or new
        if folded:
            log.info(f"Folded {folded} chained Cast(s) in {path} so it can be narrowed to fp16")
    except (OSError, ValueError, DecodeError) as error:
        staged.unlink(missing_ok=True)
        log.warning(f"Could not fold chained Casts in {path}; accelerators may fail to narrow it to fp16: {error}")


def _fold_mapped(view: memoryview, staged: Path) -> int:
    try:
        top = list(_records(view, 0, len(view)))
        graphs = [record for record in top if record[0] == _GRAPH]
        if len(graphs) != 1:
            return 0
        _, _, start, end = graphs[0]
        inner = list(_records(view, start, end))
        graph = onnx.GraphProto()
        graph.ParseFromString(b"".join(view[a:b] for field, a, _, b in inner if field not in _WEIGHTS))
        folded = _fold_graph(graph)
        if not folded:
            return 0
        light = graph.SerializeToString()
        weights = [(a, b) for field, a, _, b in inner if field in _WEIGHTS]
        with staged.open("wb") as out:
            for field, a, _, b in top:
                if field != _GRAPH:
                    out.write(view[a:b])
                    continue
                out.write(_varint_bytes(_GRAPH << 3 | 2))
                out.write(_varint_bytes(len(light) + sum(b - a for a, b in weights)))
                out.write(light)
                for a, b in weights:
                    out.write(view[a:b])  # streamed from the mapping, never held
        return folded
    finally:
        view.release()


def _records(buffer: memoryview, start: int, end: int) -> Iterator[tuple[int, int, int, int]]:
    """Each protobuf field in `buffer[start:end]` as (number, record start, payload start, record end)."""
    position = start
    while position < end:
        record = position
        key, position = _varint(buffer, position)
        match key & 7:
            case 0:
                _, position = _varint(buffer, position)
                payload = position
            case 1:
                payload, position = position, position + 8
            case 2:
                length, payload = _varint(buffer, position)
                position = payload + length
            case 5:
                payload, position = position, position + 4
            case _:
                raise ValueError(f"unsupported wire type {key & 7}")
        if position > end:
            raise ValueError("truncated model")
        yield key >> 3, record, payload, position


def _varint(buffer: memoryview, position: int) -> tuple[int, int]:
    value = shift = 0
    while True:
        if position >= len(buffer) or shift > 63:
            raise ValueError("truncated model")
        byte = buffer[position]
        position += 1
        value |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return value, position
        shift += 7


def _varint_bytes(value: int) -> bytes:
    out = bytearray()
    while value > 0x7F:
        out.append(value & 0x7F | 0x80)
        value >>= 7
    out.append(value)
    return bytes(out)


def _fold_graph(graph: onnx.GraphProto) -> int:
    if any(attribute.g.node or attribute.graphs for node in graph.node for attribute in node.attribute):
        return 0  # a subgraph may read a folded name from the outer scope, which the renames below do not reach

    def to(node: onnx.NodeProto) -> int | None:
        return next((attribute.i for attribute in node.attribute if attribute.name == "to"), None)

    producers = {output: node for node in graph.node for output in node.output}
    outputs = {output.name for output in graph.output}
    renames: dict[str, str] = {}
    folded = []
    for node in graph.node:
        first = producers.get(node.input[0]) if node.op_type == "Cast" and node.input else None
        if first is not None and first.op_type == "Cast" and to(first) == to(node) and node.output[0] not in outputs:
            renames[node.output[0]] = node.input[0]
            folded.append(node)
    if not folded:
        return 0

    def resolve(name: str) -> str:
        while name in renames:  # a chain of three folds onto its first Cast
            name = renames[name]
        return name

    for node in graph.node:
        for index, name in enumerate(node.input):
            node.input[index] = resolve(name)
    for node in folded:
        graph.node.remove(node)
    kept = [info for info in graph.value_info if info.name not in renames]
    del graph.value_info[:]
    graph.value_info.extend(kept)
    return len(folded)
