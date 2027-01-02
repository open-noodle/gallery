"""Tells a finished model download from one that is still running or was cut off.

A model counts as cached once its `model.onnx` exists. `snapshot_download` fetches a repository's files in parallel, so
that small file lands long before the weights it refers to. A second model of the repository (textual beside visual,
recognition beside detection) would then load files that are not there yet, and a process stopped mid-download would
never fetch the rest. A marker in the cache folder says the download has not finished. Whoever finds it calls
`snapshot_download` again, which waits on `huggingface_hub`'s file locks and fetches only what is missing.
"""

from collections.abc import Iterator
from contextlib import contextmanager, suppress
from pathlib import Path

MARKER = ".downloading"


def unfinished(cache_dir: Path) -> bool:
    return (cache_dir / MARKER).is_file()


@contextmanager
def marked_unfinished(cache_dir: Path) -> Iterator[None]:
    """Holds the marker while the body downloads. A body that raises leaves it for the next attempt."""
    marker = cache_dir / MARKER
    with suppress(OSError):  # a folder that cannot be written to fails in the download, which says why
        cache_dir.mkdir(parents=True, exist_ok=True)
        marker.touch()
    yield
    with suppress(OSError):
        marker.unlink()
