from pathlib import Path
from threading import Event, Lock, Thread
from typing import Any

import pytest
from pytest_mock import MockerFixture

from immich_ml.models.clip.textual import OpenClipTextualEncoder
from immich_ml.models.clip.visual import OpenClipVisualEncoder
from immich_ml.models.depth_estimation.depth import DepthEstimator


class FakeRepository:
    """Stands in for `snapshot_download`: the small `model.onnx` of each model lands before the weights it refers to,
    and a second caller waits for the first, as `huggingface_hub`'s per-file locks make it."""

    def __init__(self) -> None:
        self.lock = Lock()
        self.graphs_written = Event()
        self.send_weights = Event()
        self.interrupted = False

    def __call__(self, repo_id: str, *, local_dir: Path, **_: Any) -> None:
        for model_type in ("textual", "visual"):
            (local_dir / model_type).mkdir(parents=True, exist_ok=True)
            (local_dir / model_type / "model.onnx").touch()
        self.graphs_written.set()
        if self.interrupted:
            raise ConnectionError("connection reset")
        self.send_weights.wait(5)
        with self.lock:
            for model_type in ("textual", "visual"):
                (local_dir / model_type / "model.safetensors").touch()


@pytest.fixture
def repository(mocker: MockerFixture) -> FakeRepository:
    repository = FakeRepository()
    mocker.patch("immich_ml.models.base.snapshot_download", side_effect=repository)
    return repository


class TestSharedDownload:
    def test_a_model_waits_for_the_download_another_started(self, tmp_path: Path, repository: FakeRepository) -> None:
        visual = Thread(target=OpenClipVisualEncoder("ViT-B-32__openai", cache_dir=tmp_path).download)
        visual.start()
        assert repository.graphs_written.wait(5)

        weights_present: list[bool] = []

        def download_textual() -> None:
            OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=tmp_path).download()
            weights_present.append((tmp_path / "textual/model.safetensors").is_file())

        textual = Thread(target=download_textual)
        textual.start()
        textual.join(0.2)  # long enough to return, were it going to do so early
        repository.send_weights.set()
        textual.join(5)
        visual.join(5)

        assert weights_present == [True]

    def test_an_interrupted_download_is_resumed(self, tmp_path: Path, repository: FakeRepository) -> None:
        repository.send_weights.set()
        repository.interrupted = True
        with pytest.raises(ConnectionError):
            OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=tmp_path).download()
        repository.interrupted = False

        OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=tmp_path).download()

        assert (tmp_path / "textual/model.safetensors").is_file()

    def test_a_finished_download_is_not_repeated(self, tmp_path: Path, mocker: MockerFixture) -> None:
        repository = FakeRepository()
        repository.send_weights.set()
        snapshot_download = mocker.patch("immich_ml.models.base.snapshot_download", side_effect=repository)
        OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=tmp_path).download()

        OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=tmp_path).download()
        OpenClipVisualEncoder("ViT-B-32__openai", cache_dir=tmp_path).download()

        snapshot_download.assert_called_once()

    def test_files_put_in_the_cache_by_hand_are_used(self, tmp_path: Path, mocker: MockerFixture) -> None:
        snapshot_download = mocker.patch("immich_ml.models.base.snapshot_download")
        (tmp_path / "textual").mkdir()
        (tmp_path / "textual/model.onnx").touch()

        OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=tmp_path).download()

        snapshot_download.assert_not_called()

    def test_a_gallery_hosted_model_resumes_an_interrupted_download(
        self, tmp_path: Path, mocker: MockerFixture
    ) -> None:
        def interrupted(repo_id: str, *, local_dir: Path, **_: Any) -> None:
            (local_dir / "depth").mkdir(parents=True, exist_ok=True)
            (local_dir / "depth/model.onnx").touch()
            raise ConnectionError("connection reset")

        snapshot_download = mocker.patch("immich_ml.models.gallery_hosted.snapshot_download", side_effect=interrupted)
        mocker.patch("immich_ml.models.gallery_hosted.fold_chained_casts")
        # a host with only a CPU takes `model_int8.onnx` instead
        mocker.patch("immich_ml.models.depth_estimation.depth._cpu_only", return_value=False)
        with pytest.raises(ConnectionError):
            DepthEstimator("distill-any-depth-small", cache_dir=tmp_path).download()
        snapshot_download.side_effect = None

        DepthEstimator("distill-any-depth-small", cache_dir=tmp_path).download()

        assert snapshot_download.call_count == 2
