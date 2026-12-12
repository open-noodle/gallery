from __future__ import annotations

import os
from pathlib import Path

import onnx
from huggingface_hub import snapshot_download

from immich_ml.config import log, settings
from immich_ml.models.base import _IGNORED_PATTERNS, InferenceModel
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
        if not self.cached:
            model_type = self.model_type.replace("-", " ")
            log.info(f"Downloading {model_type} model '{self.model_name}' to {self.model_dir}. This may take a while.")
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


def fold_chained_casts(path: Path) -> None:
    """Drop the second of two Casts to the same type, an exact no-op, in place. Upstream's `f16.derive` removes such
    identity Casts using sources it read before removing any, so the second of a chain rewires its consumers onto the
    first's orphaned output and the fp16 graph fails its topological check (issue 1253). torch exports DINOv2's
    position-embedding interpolation with two such chains, which is every pet-recognition model."""
    if not path.is_file():
        return
    model = onnx.load(path.as_posix(), load_external_data=False)
    graph = model.graph
    if any(attribute.g.node or attribute.graphs for node in graph.node for attribute in node.attribute):
        return  # a subgraph may read a folded name from the outer scope, which the renames below do not reach

    def to(node: onnx.NodeProto) -> int | None:
        return next((attribute.i for attribute in node.attribute if attribute.name == "to"), None)

    producers = {output: node for node in graph.node for output in node.output}
    outputs = {output.name for output in graph.output}
    renames: dict[str, str] = {}
    folded = []
    for node in graph.node:
        first = producers.get(node.input[0]) if node.op_type == "Cast" else None
        if first is not None and first.op_type == "Cast" and to(first) == to(node) and node.output[0] not in outputs:
            renames[node.output[0]] = node.input[0]
            folded.append(node)
    if not folded:
        return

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

    staged = path.with_suffix(".folding")
    try:
        onnx.save(model, staged.as_posix())
        os.replace(staged, path)  # workers loading at once each see a whole file, old or new
    except OSError as error:
        staged.unlink(missing_ok=True)
        log.warning(f"Could not fold chained Casts in {path}; accelerators may fail to narrow it to fp16: {error}")
        return
    log.info(f"Folded {len(folded)} chained Cast(s) in {path} so it can be narrowed to fp16")
