import base64
import ctypes
import json
import os
import pickle
import platform
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from random import randint
from types import SimpleNamespace
from typing import Any, Callable, Iterator, TypeVar, cast
from unittest import mock

import cv2
import numpy as np
import onnxruntime as ort
import orjson
import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient
from numpy.typing import NDArray
from onnxruntime.capi.onnxruntime_pybind11_state import InvalidProtobuf
from PIL import Image
from pytest import MonkeyPatch
from pytest_mock import MockerFixture

import immich_ml.main as ml_main
import immich_ml.sessions.prepare as prepare_module
from immich_ml import allocator
from immich_ml.config import MaxBatchSize, PreloadModelData, Settings, settings
from immich_ml.main import (
    MODEL_FILE_ERRORS,
    PIPELINE_REQUEST,
    app,
    attempt,
    get_entries,
    lifespan,
    load,
    preload_models,
    update_state,
)
from immich_ml.main import run_inference as run_request
from immich_ml.models.base import InferenceEntry, InferenceModel
from immich_ml.models.cache import ModelCache
from immich_ml.models.clip.textual import MClipTextualEncoder, OpenClipTextualEncoder
from immich_ml.models.clip.visual import OpenClipVisualEncoder
from immich_ml.models.constants import get_model_source
from immich_ml.models.depth_estimation import DepthEstimator
from immich_ml.models.depth_estimation.depth import CANVASES
from immich_ml.models.facial_recognition.detection import FaceDetector
from immich_ml.models.facial_recognition.recognition import FaceRecognizer
from immich_ml.models.ocr.ctc import logits, probabilities
from immich_ml.models.ocr.detection import TextDetector
from immich_ml.models.ocr.recognition import TextRecognizer
from immich_ml.models.pet_detection import PetDetector
from immich_ml.models.pet_recognition import PetRecognizer
from immich_ml.schemas import (
    DepthEstimationOptions,
    FaceDetectionOptions,
    FaceRecognitionOptions,
    ModelFormat,
    ModelSource,
    ModelTask,
    ModelType,
    PetDetectionOptions,
    PetDetectionOutput,
    PetRecognitionOptions,
    Shape,
    TextDetectionOptions,
    TextRecognitionOptions,
    TextualOptions,
    VisualOptions,
)
from immich_ml.sessions.ann import AnnSession
from immich_ml.sessions.ort import Device, GraphSpec, OrtSession, flush_denormals, fresh, prepared
from immich_ml.sessions.policy import ShapePolicy, batches, runs
from immich_ml.sessions.rknn import RknnSession
from immich_ml.sessions.rknn import model_path as rknn_model_path
from immich_ml.sessions.rknn.rknnpool import RknnPoolExecutor


class TestBase:
    def test_sets_default_worker_timeout(self, monkeypatch: MonkeyPatch) -> None:
        monkeypatch.delenv("DEVICE", raising=False)
        monkeypatch.delenv("MACHINE_LEARNING_WORKER_TIMEOUT", raising=False)

        assert Settings().worker_timeout == 300

    def test_sets_rocm_default_worker_timeout(self, monkeypatch: MonkeyPatch) -> None:
        monkeypatch.setenv("DEVICE", "rocm")
        monkeypatch.delenv("MACHINE_LEARNING_WORKER_TIMEOUT", raising=False)

        assert Settings().worker_timeout == 900

    def test_worker_timeout_env_override(self, monkeypatch: MonkeyPatch) -> None:
        monkeypatch.setenv("DEVICE", "rocm")
        monkeypatch.setenv("MACHINE_LEARNING_WORKER_TIMEOUT", "1200")

        assert Settings().worker_timeout == 1200

    def test_sets_default_cache_dir(self) -> None:
        encoder = OpenClipTextualEncoder("ViT-B-32__openai")

        assert encoder.cache_dir == Path(settings.cache_folder) / "clip" / "ViT-B-32__openai" / "v2"

    def test_sets_cache_dir_kwarg(self) -> None:
        cache_dir = Path("/test_cache")
        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=cache_dir)

        assert encoder.cache_dir == cache_dir

    def test_sets_default_model_format(self, mocker: MockerFixture) -> None:
        mocker.patch.object(settings, "ann", True)
        mocker.patch("immich_ml.sessions.ann.loader.is_available", False)

        encoder = OpenClipTextualEncoder("ViT-B-32__openai")

        assert encoder.model_format == ModelFormat.ONNX

    def test_sets_default_model_format_to_armnn_if_available(self, path: mock.Mock, mocker: MockerFixture) -> None:
        mocker.patch.object(settings, "ann", True)
        mocker.patch("immich_ml.sessions.ann.loader.is_available", True)

        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=path)

        assert encoder.model_format == ModelFormat.ARMNN

    def test_sets_model_format_kwarg(self, mocker: MockerFixture) -> None:
        mocker.patch.object(settings, "ann", False)
        mocker.patch("immich_ml.sessions.ann.loader.is_available", False)

        encoder = OpenClipTextualEncoder("ViT-B-32__openai", model_format=ModelFormat.ARMNN)

        assert encoder.model_format == ModelFormat.ARMNN

    def test_hands_the_session_the_shapes_the_model_feeds(self, path: mock.Mock, mocker: MockerFixture) -> None:
        session = mocker.patch("immich_ml.models.base.OrtSession")

        FaceDetector("buffalo_l", cache_dir=path)._make_session()

        assert session.call_args.args[1].dims == (Shape(batch=1, height=640, width=640),)

    def test_opens_the_rknn_binary_compiled_for_the_requested_shapes(self, mocker: MockerFixture) -> None:
        mocker.patch("immich_ml.sessions.rknn.model_prefix", Path("rknpu/rk3588"))

        assert rknn_model_path(Path("/cache/detection"), "res1088") == Path(
            "/cache/detection/rknpu/rk3588/res1088/model.rknn"
        )
        assert rknn_model_path(Path("/cache/visual")) == Path("/cache/visual/rknpu/rk3588/model.rknn")
        mocker.patch.object(settings, "model_revision", "v2")  # the older exports come as ONNX alone
        detector = TextDetector(
            "PP-OCRv5_mobile", cache_dir="/cache", model_format=ModelFormat.RKNN, max_resolution=1088
        )
        assert detector.model_path == Path("/cache/detection/rknpu/rk3588/res1088/model.rknn")

    def test_sets_default_model_format_to_rknn_if_available(self, mocker: MockerFixture) -> None:
        mocker.patch.object(settings, "rknn", True)
        mocker.patch("immich_ml.sessions.rknn.is_available", True)

        encoder = OpenClipTextualEncoder("ViT-B-32__openai")

        assert encoder.model_format == ModelFormat.RKNN

    def test_casts_cache_dir_string_to_path(self) -> None:
        cache_dir = "/test_cache"
        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=cache_dir)

        assert encoder.cache_dir == Path(cache_dir)

    def test_clear_cache(self, rmtree: mock.Mock, path: mock.Mock, info: mock.Mock) -> None:
        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=path)
        encoder.clear_cache()

        rmtree.assert_called_once_with(encoder.cache_dir)
        info.assert_called_with(f"Cleared cache directory for model '{encoder.model_name}'.")

    def test_clear_cache_warns_if_path_does_not_exist(
        self, rmtree: mock.Mock, path: mock.Mock, warning: mock.Mock
    ) -> None:
        path.return_value.exists.return_value = False

        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=path)
        encoder.clear_cache()

        rmtree.assert_not_called()
        warning.assert_called_once()

    def test_clear_cache_raises_exception_if_vulnerable_to_symlink_attack(
        self, rmtree: mock.Mock, path: mock.Mock
    ) -> None:
        rmtree.avoids_symlink_attacks = False

        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=path)
        with pytest.raises(RuntimeError):
            encoder.clear_cache()

        rmtree.assert_not_called()

    def test_clear_cache_replaces_file_with_dir_if_path_is_file(
        self, rmtree: mock.Mock, path: mock.Mock, warning: mock.Mock
    ) -> None:
        path.return_value.is_dir.return_value = False

        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=path)
        encoder.clear_cache()

        rmtree.assert_not_called()
        path.return_value.unlink.assert_called_once()
        path.return_value.mkdir.assert_called_once()
        warning.assert_called_once()

    def test_unload_lets_go_of_the_session(self, stub_session: Callable[..., mock.Mock]) -> None:
        encoder = OpenClipTextualEncoder("ViT-B-32__openai", session=stub_session((1, 77)))

        encoder.unload()

        assert not encoder.loaded
        assert not hasattr(encoder, "session")

    def test_builds_by_warming_every_graph(self, stub_session: Callable[..., mock.Mock]) -> None:
        session = stub_session((1, 112, 112, 3), shapes=(Shape(batch=1), Shape(batch=4)))

        FaceRecognizer("buffalo_l", session=session).build()

        session.warm.assert_called_once()

    @pytest.mark.parametrize(
        ("symbols", "called"), [(["mi_collect", "malloc_trim"], "mi_collect"), (["malloc_trim"], "malloc_trim")]
    )
    def test_returns_memory_through_the_allocator_the_process_runs_on(
        self, mocker: MockerFixture, symbols: list[str], called: str
    ) -> None:
        process = mocker.patch("immich_ml.allocator._process", mock.Mock(spec=symbols))

        allocator.release()

        getattr(process, called).assert_called_once()

    def test_download(self, snapshot_download: mock.Mock) -> None:
        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir="/path/to/cache")
        encoder.download()

        snapshot_download.assert_called_once_with(
            "immich-app/ViT-B-32__openai",
            revision=settings.model_revision,
            cache_dir=encoder.cache_dir,
            local_dir=encoder.cache_dir,
            ignore_patterns=["*.armnn", "*.rknn"],
        )

    def test_download_downloads_armnn_if_preferred_format(self, snapshot_download: mock.Mock) -> None:
        encoder = OpenClipTextualEncoder("ViT-B-32__openai", model_format=ModelFormat.ARMNN)
        encoder.download()

        assert snapshot_download.call_args.kwargs["ignore_patterns"] == ["*.rknn"]

    def test_download_downloads_rknn_if_preferred_format(self, snapshot_download: mock.Mock) -> None:
        encoder = OpenClipTextualEncoder("ViT-B-32__openai", model_format=ModelFormat.RKNN)
        encoder.download()

        assert snapshot_download.call_args.kwargs["ignore_patterns"] == ["*.armnn"]

    def test_throws_exception_if_model_path_does_not_exist(
        self, ort_session: mock.Mock, path: mock.Mock, mocker: MockerFixture
    ) -> None:
        snapshot_download = mocker.patch("immich_ml.models.base.snapshot_download")  # which brings no such file
        path.return_value.__truediv__.return_value.__truediv__.return_value.is_file.return_value = False

        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=path)

        with pytest.raises(FileNotFoundError):
            encoder.load()

        snapshot_download.assert_called_once()
        ort_session.assert_not_called()


class TestShapePolicy:
    def test_pins_only_what_cannot_vary(self) -> None:
        policy = ShapePolicy(dims=(Shape(batch=1, height=64, width=64), Shape(batch=1, height=64, width=128)))

        assert policy.pinned == Shape(batch=1, height=64)

    def test_batches_follow_the_configured_maximum(self) -> None:
        assert batches(1) == (1,)
        assert batches(6) == (1, 6)  # a single row as well, so a remainder is never padded

    @pytest.mark.parametrize(
        ("total", "sizes", "expected"),
        [
            (10, (1, 6), [6, 1, 1, 1, 1]),  # the remainder runs a row at a time
            (12, (1, 6), [6, 6]),
        ],
    )
    def test_runs_split_the_rows_the_session_will_take(
        self, total: int, sizes: tuple[int, ...], expected: list[int]
    ) -> None:
        assert runs(total, sizes) == expected


@pytest.mark.usefixtures("ort_session")
class TestOrtSessions:
    CPU_EP = ["CPUExecutionProvider"]
    CUDA_EP = ["CUDAExecutionProvider", "CPUExecutionProvider"]
    OV_EP = ["OpenVINOExecutionProvider", "CPUExecutionProvider"]
    CUDA_EP_OUT_OF_ORDER = ["CPUExecutionProvider", "CUDAExecutionProvider"]
    TRT_EP = ["TensorrtExecutionProvider", "CUDAExecutionProvider", "CPUExecutionProvider"]
    ROCM_EP = ["MIGraphXExecutionProvider", "CPUExecutionProvider"]
    COREML_EP = ["CoreMLExecutionProvider", "CPUExecutionProvider"]
    TRT_RTX_EP = ["nv_tensorrt_rtx", "CUDAExecutionProvider", "CPUExecutionProvider"]

    @pytest.mark.providers(CPU_EP)
    def test_sets_cpu_provider(self, ort_session: mock.Mock, providers: list[str]) -> None:
        ort_sessions("ViT-B-32__openai")

        assert given_providers(ort_session) == self.CPU_EP

    @pytest.mark.providers(CUDA_EP)
    def test_sets_cuda_provider_if_available(self, ort_session: mock.Mock, providers: list[str]) -> None:
        ort_sessions("ViT-B-32__openai")

        assert given_providers(ort_session) == self.CUDA_EP

    @pytest.mark.ov_device_ids(["GPU.0", "CPU"])
    @pytest.mark.providers(OV_EP)
    def test_sets_openvino_provider_if_available(
        self, ort_session: mock.Mock, providers: list[str], ov_device_ids: list[str]
    ) -> None:
        ort_sessions("ViT-B-32__openai")

        assert given_providers(ort_session) == self.OV_EP

    @pytest.mark.providers(CUDA_EP_OUT_OF_ORDER)
    def test_sets_providers_in_correct_order(self, ort_session: mock.Mock, providers: list[str]) -> None:
        ort_sessions("ViT-B-32__openai")

        assert given_providers(ort_session) == self.CUDA_EP

    @pytest.mark.providers(TRT_EP)
    def test_ignores_unsupported_providers(self, ort_session: mock.Mock, providers: list[str]) -> None:
        ort_sessions("ViT-B-32__openai")

        assert given_providers(ort_session) == self.CUDA_EP

    @pytest.mark.providers(ROCM_EP)
    def test_uses_rocm(self, ort_session: mock.Mock, providers: list[str]) -> None:
        ort_sessions("ViT-B-32__openai")

        assert given_providers(ort_session) == self.ROCM_EP

    @pytest.mark.providers(COREML_EP)
    def test_uses_coreml(self, ort_session: mock.Mock, providers: list[str]) -> None:
        ort_sessions("ViT-B-32__openai")

        assert given_providers(ort_session) == self.COREML_EP

    @pytest.mark.providers(TRT_RTX_EP)
    def test_leaves_cuda_out_beside_tensorrt_rtx(self, ort_session: mock.Mock, providers: list[str]) -> None:
        ort_sessions("ViT-B-32__openai")

        assert given_providers(ort_session) == ["nv_tensorrt_rtx", "CPUExecutionProvider"]

    def test_leaves_a_dimension_free_when_the_model_feeds_several_sizes(
        self, ort_session: mock.Mock, mocker: MockerFixture
    ) -> None:
        sess_options = mocker.patch("immich_ml.sessions.ort.ort.SessionOptions").return_value
        policy = ShapePolicy(dims=(Shape(batch=1, height=64, width=64), Shape(batch=1, height=64, width=128)))

        ort_sessions("PP-OCRv5_mobile", providers=["CPUExecutionProvider"], shape_policy=policy)

        assert sess_options.add_free_dimension_override_by_name.call_args_list == [
            mock.call("batch", 1),
            mock.call("DynamicDimension.0", 1),
            mock.call("None", 1),
            mock.call("height", 64),
            mock.call("DynamicDimension.1", 64),
            mock.call("?", 64),
        ]

    def test_builds_one_graph_on_cpu_that_runs_a_row_at_a_time_at_any_size_of_what_varies(
        self, ort_session: mock.Mock
    ) -> None:
        widths = (Shape(batch=1, height=64, width=64), Shape(batch=4, height=64, width=128))
        session = ort_sessions("PP-OCRv5_mobile", providers=["CPUExecutionProvider"], shape_policy=ShapePolicy(widths))

        assert session.shapes == (Shape(batch=1, height=64),)  # the width is left out, so it takes any
        session.for_shape(Shape(batch=4, height=64, width=128))
        session.for_shape(Shape(batch=1, height=64, width=96))

        ort_session.assert_called_once()

    def test_builds_a_graph_once_for_the_requests_that_arrive_wanting_it(self, ort_session: mock.Mock) -> None:
        together = threading.Barrier(2)
        policy = ShapePolicy(dims=(Shape(batch=1, height=64, width=64), Shape(batch=1, height=64, width=128)))
        session = ort_sessions("PP-OCRv5_mobile", providers=["CoreMLExecutionProvider"], shape_policy=policy)

        def slow(*args: Any, **kwargs: Any) -> Any:  # long enough for the other to arrive
            time.sleep(0.05)
            return mock.DEFAULT

        ort_session.side_effect = slow

        def request(_: int) -> Any:
            together.wait()
            return session.for_shape(Shape(batch=1, height=64, width=64))

        with ThreadPoolExecutor(2) as pool:
            first, second = pool.map(request, range(2))

        assert first is second
        ort_session.assert_called_once()

    @pytest.mark.parametrize(
        ("provider", "expected"),
        [
            ("CoreMLExecutionProvider", ["open", "run at 64", "open", "run at 128"]),
            ("CPUExecutionProvider", ["run at 64"]),  # the one graph, opened when the session is
        ],
    )
    def test_warms_each_graph_before_opening_the_next(
        self, ort_session: mock.Mock, provider: str, expected: list[str]
    ) -> None:
        policy = ShapePolicy(dims=(Shape(batch=1, height=64, width=64), Shape(batch=1, height=64, width=128)))
        events: list[str] = []

        def open_graph(*args: Any, **kwargs: Any) -> Any:
            events.append("open")
            return mock.DEFAULT

        def run(output_names: Any, feed: dict[str, np.ndarray], run_options: Any = None) -> list[np.ndarray]:
            events.append(f"run at {feed['image'].shape[2]}")  # a dim the graph leaves free takes the shape's size
            return [np.zeros(1)]

        ort_session.side_effect = open_graph
        ort_session.return_value.get_inputs.return_value = [
            SimpleNamespace(name="image", shape=[1, 64, "width", 3], type="tensor(uint8)")
        ]
        ort_session.return_value.run.side_effect = run
        session = ort_sessions("PP-OCRv5_mobile", providers=[provider], shape_policy=policy)
        events.clear()

        session.warm()

        assert events == expected

    def test_opens_a_shape_while_another_is_still_being_built(self, ort_session: mock.Mock) -> None:
        policy = ShapePolicy(dims=(Shape(batch=1, height=64, width=64), Shape(batch=1, height=64, width=128)))
        session = ort_sessions("PP-OCRv5_mobile", providers=["CoreMLExecutionProvider"], shape_policy=policy)
        building, built = threading.Event(), threading.Event()

        def build(*args: Any, **kwargs: Any) -> Any:
            building.set()
            built.wait(5)
            return mock.DEFAULT

        ort_session.side_effect = build

        with ThreadPoolExecutor(1) as pool:
            slow = pool.submit(session.for_shape, Shape(batch=1, height=64, width=64))
            building.wait(5)
            ort_session.side_effect = None
            session.for_shape(Shape(batch=1, height=64, width=128))
            assert not slow.done()
            built.set()

    def test_builds_one_session_per_shape_it_is_asked_for(self, ort_session: mock.Mock) -> None:
        policy = ShapePolicy(dims=(Shape(batch=1, height=64, width=64), Shape(batch=1, height=64, width=128)))
        sessions = ort_sessions("PP-OCRv5_mobile", providers=["CoreMLExecutionProvider"], shape_policy=policy)
        assert sessions.shapes == policy.dims  # the policy speaks for graphs that do not exist yet
        ort_session.assert_not_called()

        for width in (128, 64, 128):
            sessions.for_shape(Shape(batch=1, height=64, width=width))

        assert ort_session.call_count == 2
        caches = [call.kwargs["provider_options"][0]["ModelCacheDirectory"] for call in ort_session.call_args_list]
        assert len(set(caches)) == 2  # CoreML keys its compiled model on the path, so variants cannot share one

    @pytest.mark.ov_device_ids(["GPU.0", "CPU"])
    def test_pins_clip_on_openvino(
        self, ort_session: mock.Mock, ov_device_ids: list[str], mocker: MockerFixture
    ) -> None:
        sess_options = mocker.patch("immich_ml.sessions.ort.ort.SessionOptions").return_value
        sess_options.inter_op_num_threads = 0

        # older Intel GPUs compute garbage for a free dim, and CLIP is the only model that would leave one
        ort_sessions("/cache/ViT-B-32__openai/textual/model.onnx", providers=["OpenVINOExecutionProvider"])

        assert sess_options.add_free_dimension_override_by_name.called

    def test_sets_provider_kwarg(self, ort_session: mock.Mock) -> None:
        providers = ["CUDAExecutionProvider"]
        ort_sessions("ViT-B-32__openai", providers=providers)

        assert given_providers(ort_session) == providers

    @pytest.mark.ov_device_ids(["GPU.0", "CPU"])
    def test_sets_default_provider_options(self, ort_session: mock.Mock, ov_device_ids: list[str]) -> None:
        model_path = "/cache/ViT-B-32__openai/textual/model.onnx"

        ort_sessions(model_path, providers=["OpenVINOExecutionProvider", "CPUExecutionProvider"])

        assert given_options(ort_session) == [
            {
                "device_type": "GPU.0",
                "cache_dir": "/cache/ViT-B-32__openai/textual/openvino/12.71.4-128eu/batch1",
            },
            {"arena_extend_strategy": "kSameAsRequested"},
        ]

    @pytest.mark.ov_device_ids(["GPU.0", "GPU.1", "CPU"])
    @pytest.mark.parametrize(("revision", "precision"), [("main", {"precision": "FP32"}), ("v2", {})])
    def test_sets_provider_options_for_openvino(
        self,
        ort_session: mock.Mock,
        ov_device_ids: list[str],
        mocker: MockerFixture,
        revision: str,
        precision: dict[str, str],
    ) -> None:
        mocker.patch.object(settings, "model_revision", revision)  # the older exports are fp32, the others fp16
        model_path = "/cache/ViT-B-32__openai/textual/model.onnx"
        os.environ["MACHINE_LEARNING_DEVICE_ID"] = "1"

        ort_sessions(model_path, providers=["OpenVINOExecutionProvider"])

        assert given_options(ort_session) == [
            {
                "device_type": "GPU.1",
                "cache_dir": "/cache/ViT-B-32__openai/textual/openvino/12.71.4-128eu/batch1",
                **precision,
            }
        ]

    @pytest.mark.ov_device_ids(["CPU"])
    def test_sets_provider_options_for_openvino_cpu(self, ort_session: mock.Mock, ov_device_ids: list[str]) -> None:
        model_path = "/cache/ViT-B-32__openai/model.onnx"
        ort_sessions(model_path, providers=["OpenVINOExecutionProvider"])

        assert given_options(ort_session) == [
            {"device_type": "CPU", "cache_dir": "/cache/ViT-B-32__openai/openvino/batch1"}
        ]

    def test_sets_provider_options_for_cuda(self, ort_session: mock.Mock) -> None:
        os.environ["MACHINE_LEARNING_DEVICE_ID"] = "1"

        ort_sessions("ViT-B-32__openai", providers=["CUDAExecutionProvider"])

        assert given_options(ort_session) == [{"arena_extend_strategy": "kSameAsRequested", "device_id": "1"}]

    def test_sets_provider_options_for_rocm(self, ort_session: mock.Mock, mocker: MockerFixture) -> None:
        model_path = "/cache/ViT-B-32__openai/textual/model.onnx"
        os.environ["MACHINE_LEARNING_DEVICE_ID"] = "1"

        ort_sessions(model_path, providers=["MIGraphXExecutionProvider"])

        assert given_options(ort_session) == [
            {"device_id": "1", "migraphx_model_cache_dir": "/cache/ViT-B-32__openai/textual/migraphx/gfx1100/batch1"}
        ]

    @pytest.mark.skipif(sys.platform != "linux" or platform.machine() != "x86_64", reason="an x86 register")
    def test_flushes_denormals_on_the_calling_thread(self) -> None:
        results: list[float] = []

        def probe() -> None:  # a fresh thread, as a request thread is
            flush_denormals()
            results.append(float((np.array([1e-39], np.float32) * np.float32(1))[0]))

        thread = threading.Thread(target=probe)
        thread.start()
        thread.join()

        assert results == [0.0]

    def test_sets_default_sess_options_if_cpu(self, ort_session: mock.Mock) -> None:
        ort_sessions("ViT-B-32__openai", providers=["CPUExecutionProvider"])

        assert given_sess_options(ort_session).execution_mode == ort.ExecutionMode.ORT_SEQUENTIAL
        assert given_sess_options(ort_session).inter_op_num_threads == 1
        assert given_sess_options(ort_session).intra_op_num_threads == 2
        assert given_sess_options(ort_session).get_session_config_entry("session.set_denormal_as_zero") == "1"

    def test_gives_a_model_the_cpu_threads_it_asks_for(self, ort_session: mock.Mock) -> None:
        ort_sessions("ViT-B-32__openai", providers=["CPUExecutionProvider"], threads=4)

        assert given_sess_options(ort_session).intra_op_num_threads == 4
        assert OpenClipTextualEncoder.threads == 4 and OpenClipVisualEncoder.threads == 2

    @pytest.mark.ov_device_ids(["CPU"])
    def test_sets_default_sess_options_if_openvino_cpu(self, ort_session: mock.Mock, ov_device_ids: list[str]) -> None:
        model_path = "/cache/ViT-B-32__openai/model.onnx"
        ort_sessions(model_path, providers=["OpenVINOExecutionProvider"])

        assert given_sess_options(ort_session).execution_mode == ort.ExecutionMode.ORT_SEQUENTIAL
        assert given_sess_options(ort_session).inter_op_num_threads == 0
        assert given_sess_options(ort_session).intra_op_num_threads == 0

    @pytest.mark.ov_device_ids(["GPU.0", "CPU"])
    def test_sets_default_sess_options_if_openvino_gpu(self, ort_session: mock.Mock, ov_device_ids: list[str]) -> None:
        model_path = "/cache/ViT-B-32__openai/model.onnx"
        ort_sessions(model_path, providers=["OpenVINOExecutionProvider"])

        assert given_sess_options(ort_session).inter_op_num_threads == 0
        assert given_sess_options(ort_session).intra_op_num_threads == 0

    def test_sets_default_sess_options_does_not_set_threads_if_non_cpu_and_default_threads(
        self, ort_session: mock.Mock
    ) -> None:
        ort_sessions("ViT-B-32__openai", providers=["CUDAExecutionProvider", "CPUExecutionProvider"])

        assert given_sess_options(ort_session).inter_op_num_threads == 0
        assert given_sess_options(ort_session).intra_op_num_threads == 0

    def test_sets_default_sess_options_sets_threads_if_non_cpu_and_set_threads(
        self, ort_session: mock.Mock, mocker: MockerFixture
    ) -> None:
        mock_settings = mocker.patch("immich_ml.sessions.ort.settings", autospec=True)
        mock_settings.model_inter_op_threads = 2
        mock_settings.model_intra_op_threads = 4

        ort_sessions("ViT-B-32__openai", providers=["CUDAExecutionProvider", "CPUExecutionProvider"])

        assert given_sess_options(ort_session).inter_op_num_threads == 2
        assert given_sess_options(ort_session).intra_op_num_threads == 4

    def test_uses_arena_if_enabled(self, ort_session: mock.Mock, mocker: MockerFixture) -> None:
        mock_settings = mocker.patch("immich_ml.sessions.ort.settings", autospec=True)
        mock_settings.model_inter_op_threads = 0
        mock_settings.model_intra_op_threads = 0
        mock_settings.model_arena = True

        ort_sessions("ViT-B-32__openai", providers=["CPUExecutionProvider"])

        assert given_sess_options(ort_session).enable_cpu_mem_arena

    def test_does_not_use_arena_if_disabled(self, ort_session: mock.Mock, mocker: MockerFixture) -> None:
        mock_settings = mocker.patch("immich_ml.sessions.ort.settings", autospec=True)
        mock_settings.model_inter_op_threads = 0
        mock_settings.model_intra_op_threads = 0
        mock_settings.model_arena = False

        ort_sessions("ViT-B-32__openai", providers=["CPUExecutionProvider"])

        assert not given_sess_options(ort_session).enable_cpu_mem_arena

    def test_feeds_channels_first_where_the_rewriter_moved_the_layout_out_of_the_graph(
        self, ort_session: mock.Mock
    ) -> None:
        # CoreML's plan retypes the image input, and the models go on handing over frames as they decoded them
        ort_session.return_value.get_inputs.return_value = [
            SimpleNamespace(name="image", type="tensor(uint8)", shape=["batch", 3, 224, 224])
        ]
        session = ort_sessions("ViT-B-32__openai", providers=["CoreMLExecutionProvider"]).for_shape(Shape(batch=1))
        frame = np.zeros((1, 224, 224, 3), dtype=np.uint8)
        frame[0, 5, 7] = (1, 2, 3)

        session.run(None, {"image": frame})

        fed = ort_session.return_value.run.call_args.args[1]["image"]
        assert fed.shape == (1, 3, 224, 224)
        assert fed[0, :, 5, 7].tolist() == [1, 2, 3]
        assert np.shares_memory(fed, frame)  # a view: ORT copies it once, as it would have copied the frame

    @pytest.mark.parametrize(
        "image",
        [
            SimpleNamespace(name="image", type="tensor(uint8)", shape=["batch", 224, 224, 3]),
            SimpleNamespace(name="input.1", type="tensor(float)", shape=[1, 3, 224, 224]),
        ],
    )
    def test_feeds_every_other_graph_what_it_was_handed(self, ort_session: mock.Mock, image: SimpleNamespace) -> None:
        ort_session.return_value.get_inputs.return_value = [image]
        session = ort_sessions("ViT-B-32__openai", providers=["CPUExecutionProvider"]).for_shape(Shape(batch=1))
        feed = {image.name: np.zeros((1, 3, 224, 224), dtype=np.float32)}

        session.run(None, feed)

        assert ort_session.return_value.run.call_args.args[1] is feed

    @pytest.mark.parametrize(
        ("machine", "disabled"),
        [("arm64", ["ConvAddActivationFusion"]), ("aarch64", ["ConvAddActivationFusion"]), ("x86_64", [])],
    )
    def test_disables_the_fusion_that_is_slower_on_arm_whatever_the_os_calls_it(
        self, ort_session: mock.Mock, mocker: MockerFixture, machine: str, disabled: list[str]
    ) -> None:
        mocker.patch("immich_ml.sessions.ort.platform.machine", return_value=machine)

        ort_sessions("ViT-B-32__openai", providers=["CPUExecutionProvider"])

        assert ort_session.call_args.kwargs["disabled_optimizers"] == disabled

    @pytest.mark.parametrize(
        ("providers", "disabled"),
        [
            (["CUDAExecutionProvider", "CPUExecutionProvider"], ["MatMulAddFusion"]),
            (["CoreMLExecutionProvider", "CPUExecutionProvider"], ["MatMulAddFusion"]),
            (["CPUExecutionProvider"], []),
        ],
    )
    def test_disables_the_fusion_that_is_slower_on_cuda_and_coreml(
        self, ort_session: mock.Mock, mocker: MockerFixture, providers: list[str], disabled: list[str]
    ) -> None:
        mocker.patch("immich_ml.sessions.ort.platform.machine", return_value="x86_64")

        ort_sessions("ViT-B-32__openai", providers=providers)

        assert ort_session.call_args.kwargs["disabled_optimizers"] == disabled

    def test_opens_the_graph_that_was_prepared_for_it(self, ort_session: mock.Mock, mocker: MockerFixture) -> None:
        mocker.patch("immich_ml.sessions.ort.prepared", return_value=Path("/cache/visual/cpu/free/model.onnx"))

        ort_sessions("/cache/visual/model.onnx", providers=["CPUExecutionProvider"])

        assert ort_session.call_args.args == ("/cache/visual/cpu/free/model.onnx",)


def linear_graph(directory: Path) -> Path:
    import onnx
    from onnx import TensorProto, helper, numpy_helper

    weight = numpy_helper.from_array(np.random.default_rng(0).random((64, 64), dtype=np.float32), name="weight")
    graph = helper.make_graph(
        [helper.make_node("MatMul", ["input", "weight"], ["output"])],
        "linear",
        [helper.make_tensor_value_info("input", TensorProto.FLOAT, ["batch", 64])],
        [helper.make_tensor_value_info("output", TensorProto.FLOAT, ["batch", 64])],
        [weight],
    )
    directory.mkdir(parents=True, exist_ok=True)
    onnx.save(
        helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)], ir_version=9), directory / "model.onnx"
    )
    return directory / "model.onnx"


def graph_spec(model_path: Path, providers: list[str] | None = None, **fields: Any) -> GraphSpec:
    fields = {"pins": {}, "overrides": [], "disabled_optimizers": [], **fields}
    return GraphSpec(model_path, providers=providers or ["CPUExecutionProvider"], **fields)


class TestPreparedGraphs:
    def test_opens_what_a_child_prepared_until_the_facts_change(self, tmp_path: Path, mocker: MockerFixture) -> None:
        graph = linear_graph(tmp_path)

        def spec() -> GraphSpec:  # a graph is opened once, so what holds while it is cannot change under it
            return graph_spec(graph, overrides=[("batch", 2)])

        def stand_in(*args: Any, **kwargs: Any) -> SimpleNamespace:
            prepare_module.prepare(pickle.loads(kwargs["input"]))
            return SimpleNamespace(returncode=0)

        child = mocker.patch("immich_ml.sessions.ort.subprocess.run", side_effect=stand_in)

        assert prepared(spec()) == prepared(spec()) == tmp_path / "cpu" / platform.machine() / "model.onnx"
        child.assert_called_once()
        assert child.call_args.args[0][1:] == ["-m", "immich_ml.sessions.prepare"]

        mocker.patch("immich_ml.sessions.ort.ort.__version__", "9.9.9")  # what it packed may not be read back the same
        prepared(spec())
        assert child.call_count == 2

    def test_shares_what_it_prepared_between_workers_on_different_devices(self, monkeypatch: MonkeyPatch) -> None:
        facts = []
        for device in ("0", "1"):
            monkeypatch.setenv("MACHINE_LEARNING_DEVICE_ID", device)
            facts.append(graph_spec(Path("/cache/model.onnx"), ["CUDAExecutionProvider"]).facts)

        assert facts[0] == facts[1]

    @pytest.mark.ov_device_ids(["GPU.0", "CPU"])
    @pytest.mark.parametrize(
        ("provider", "reader"),
        [
            ("OpenVINOExecutionProvider", "_intel_gpu"),
            ("MIGraphXExecutionProvider", "_amd_gpu"),
            ("nv_tensorrt_rtx", "_nvidia_gpu"),
        ],
    )
    def test_prepares_once_per_kind_of_device_and_again_for_another_version(
        self, provider: str, reader: str, ov_device_ids: mock.Mock, mocker: MockerFixture
    ) -> None:
        mocker.patch(
            f"immich_ml.sessions.ort.{reader}", side_effect=[Device("a", "1"), Device("a", "2"), Device("b", "1")]
        )
        first, updated, other = [graph_spec(Path("/cache/model.onnx"), [provider]) for _ in range(3)]

        assert first.directory == updated.directory and first.facts != updated.facts
        assert first.directory != other.directory

    @pytest.mark.parametrize(("returncode", "error"), [(3, InvalidProtobuf), (1, RuntimeError)])
    def test_tells_an_unreadable_source_from_a_failed_preparation(
        self, tmp_path: Path, mocker: MockerFixture, returncode: int, error: type[Exception]
    ) -> None:
        mocker.patch("immich_ml.sessions.ort.subprocess.run", return_value=SimpleNamespace(returncode=returncode))

        with pytest.raises(error):  # the first has the download cleared and fetched again
            prepared(graph_spec(linear_graph(tmp_path)))

    def test_the_child_reports_an_unreadable_source(self, tmp_path: Path, mocker: MockerFixture) -> None:
        tmp_path.joinpath("model.onnx").write_bytes(b"not a graph")
        request = pickle.dumps(graph_spec(tmp_path / "model.onnx"))
        mocker.patch(
            "immich_ml.sessions.prepare.sys.stdin", SimpleNamespace(buffer=SimpleNamespace(read=lambda: request))
        )

        with pytest.raises(SystemExit) as left:
            prepare_module.main()

        assert left.value.code == 3

    def test_packs_the_weights_into_an_artifact_that_gives_the_same_answer(self, tmp_path: Path) -> None:
        spec = graph_spec(linear_graph(tmp_path))
        feed = {"input": np.random.default_rng(1).random((2, 64), dtype=np.float32)}
        expected = ort.InferenceSession(spec.model_path.as_posix(), providers=spec.providers).run(None, feed)
        spec.directory.mkdir(parents=True)
        spec.directory.joinpath("left-by-a-child-that-did-not-finish").touch()

        prepare_module.prepare(spec)

        assert sorted(file.name for file in spec.directory.iterdir()) == ["manifest.json", "model.data", "model.onnx"]
        np.testing.assert_array_equal(
            spec.session(tmp_path / "cpu" / platform.machine() / "model.onnx").run(None, feed)[0], expected[0]
        )

    def test_compiles_where_the_provider_keeps_the_result(self, tmp_path: Path, mocker: MockerFixture) -> None:
        session = mocker.patch("immich_ml.sessions.ort.ort.InferenceSession")
        spec = graph_spec(linear_graph(tmp_path), ["CoreMLExecutionProvider", "CPUExecutionProvider"])

        prepare_module.prepare(spec)

        assert session.call_args.args == ((tmp_path / "coreml" / "model_fp16.onnx").as_posix(),)
        assert (
            session.call_args.kwargs["provider_options"][0]["ModelCacheDirectory"] == (tmp_path / "coreml").as_posix()
        )
        assert fresh(spec) == tmp_path / "coreml" / "model_fp16.onnx"

    def test_rewrites_only_the_exports_the_rewriter_was_written_for(
        self, tmp_path: Path, mocker: MockerFixture
    ) -> None:
        apply = mocker.patch("immich_ml.sessions.prepare.apply_rewrites")
        apply.side_effect = lambda source, plan: source.with_name("model.rw-abc.onnx")
        spec = graph_spec(linear_graph(tmp_path), ["CUDAExecutionProvider"])

        mocker.patch.object(settings, "model_revision", "main")
        assert prepare_module.rewritten(spec, spec.model_path) == spec.model_path
        mocker.patch.object(settings, "model_revision", "v2")
        assert prepare_module.rewritten(spec, spec.model_path) == tmp_path / "model.rw-abc.onnx"
        assert apply.call_args.args[1] is spec.plan

    @pytest.mark.parametrize(
        ("providers", "revision", "half"),
        [
            (["CUDAExecutionProvider", "CPUExecutionProvider"], "v2", True),
            (["CPUExecutionProvider"], "v2", False),
            (["CUDAExecutionProvider", "CPUExecutionProvider"], "main", False),
        ],
    )
    def test_narrows_to_half_precision_for_an_accelerator(
        self, tmp_path: Path, mocker: MockerFixture, providers: list[str], revision: str, half: bool
    ) -> None:
        mocker.patch.object(settings, "model_revision", revision)
        derive = mocker.patch("immich_ml.sessions.prepare.derive")
        spec = graph_spec(tmp_path / "model.onnx", providers)

        narrowed = prepare_module.narrowed(spec)

        assert spec.facts.half is half
        assert narrowed == (spec.directory / "model_fp16.onnx" if half else spec.model_path)
        assert derive.called is half

    def test_moves_skewed_regions_onto_the_boundary_without_losing_a_byte(self, tmp_path: Path) -> None:
        import onnx
        from onnx import TensorProto, helper, numpy_helper
        from onnx.external_data_helper import set_external_data

        # an odd-length region first, which is what skews every region after it
        arrays: dict[str, np.ndarray[Any, Any]] = {
            "odd": np.arange(7, dtype=np.uint8),
            "weight": np.arange(256, dtype=np.float32),
        }
        packed = bytes(range(200))  # the form MLAS packed `weight` into, which ORT files under the weight
        data, tensors = b"", []
        for name, array in arrays.items():
            tensor = numpy_helper.from_array(array, name=name)
            set_external_data(tensor, location="model.data", offset=len(data), length=array.nbytes)
            tensor.ClearField("raw_data")
            tensors.append(tensor)
            data += array.tobytes()
        tensors[1].external_data.add(key="prepacked_0", value=f"MatMul+hash|{len(data)};{len(packed)};checksum")
        (tmp_path / "model.data").write_bytes(data + packed)
        graph = helper.make_graph(
            [helper.make_node("Identity", ["weight"], ["output"])],
            "skewed",
            [],
            [helper.make_tensor_value_info("output", TensorProto.FLOAT, [256])],
            tensors,
        )
        onnx.save(helper.make_model(graph), (tmp_path / "model.onnx").as_posix())

        prepare_module.align(tmp_path / "model.onnx")

        moved = onnx.load((tmp_path / "model.onnx").as_posix(), load_external_data=False)
        entries = [{entry.key: entry.value for entry in tensor.external_data} for tensor in moved.graph.initializer]
        assert [entry["offset"] for entry in entries] == ["0", "64"]  # 0 and 7 before
        assert entries[1]["prepacked_0"] == "MatMul+hash|1088;200;checksum"  # at 1031 before
        written = (tmp_path / "model.data").read_bytes()
        assert written[0:7] == arrays["odd"].tobytes()
        assert written[64 : 64 + 1024] == arrays["weight"].tobytes()
        assert written[1088:] == packed and not any(written[7:64])


class TestAnnSession:
    def test_creates_ann_session(self, ann_session: mock.Mock, info: mock.Mock) -> None:
        model_path = mock.MagicMock(spec=Path)
        cache_dir = mock.MagicMock(spec=Path)

        AnnSession(model_path, cache_dir)

        ann_session.assert_called_once_with(tuning_level=2, tuning_file=(cache_dir / "gpu-tuning.ann").as_posix())
        ann_session.return_value.load.assert_called_once_with(
            model_path.as_posix(), cached_network_path=model_path.with_suffix(".anncache").as_posix(), fp16=False
        )
        info.assert_has_calls(
            [
                mock.call("Loading ANN model %s ...", model_path),
                mock.call("Loaded ANN model with ID %d", ann_session.return_value.load.return_value),
            ]
        )

    def test_get_inputs(self, ann_session: mock.Mock) -> None:
        ann_session.return_value.load.return_value = 123
        ann_session.return_value.input_shapes = {123: [(1, 3, 224, 224)]}
        session = AnnSession(Path("ViT-B-32__openai"))

        inputs = session.get_inputs()

        assert len(inputs) == 1
        assert inputs[0].name == "input.1"
        assert inputs[0].shape == (1, 3, 224, 224)

    def test_get_outputs(self, ann_session: mock.Mock) -> None:
        ann_session.return_value.load.return_value = 123
        ann_session.return_value.output_shapes = {123: [(1, 3, 224, 224)]}
        session = AnnSession(Path("ViT-B-32__openai"))

        outputs = session.get_outputs()

        assert len(outputs) == 1
        assert outputs[0].name == "output.1"
        assert outputs[0].shape == (1, 3, 224, 224)

    def test_run(self, ann_session: mock.Mock, mocker: MockerFixture) -> None:
        ann_session.return_value.load.return_value = 123
        np_spy = mocker.spy(np, "ascontiguousarray")
        session = AnnSession(Path("ViT-B-32__openai"))
        [input1, input2] = [np.random.rand(1, 3, 224, 224).astype(np.float32) for _ in range(2)]
        input_feed = {"input.1": input1, "input.2": input2}

        session.run(None, input_feed)

        ann_session.return_value.execute.assert_called_once_with(123, [input1, input2])
        assert np_spy.call_count == 2
        np_spy.assert_has_calls([mock.call(input1), mock.call(input2)])


class TestRknnSession:
    def test_creates_rknn_session(self, rknn_session: mock.Mock, info: mock.Mock, mocker: MockerFixture) -> None:
        model_path = mock.MagicMock(spec=Path)
        tpe = 1
        mocker.patch("immich_ml.sessions.rknn.soc_name", "rk3566")
        mocker.patch("immich_ml.sessions.rknn.is_available", True)
        RknnSession(model_path)

        rknn_session.assert_called_once_with(model_path=model_path.as_posix(), tpes=tpe)

        info.assert_has_calls(
            [mock.call(f"Loaded RKNN model from {model_path} with {tpe} threads sharing its weights.")]
        )

    def test_run_rknn(self, rknn_session: mock.Mock, mocker: MockerFixture) -> None:
        rknn_session.return_value.load.return_value = 123
        mocker.patch("immich_ml.sessions.rknn.soc_name", "rk3566")
        session = RknnSession(Path("ViT-B-32__openai"))
        [input1, input2] = [np.random.rand(1, 3, 224, 224).astype(np.float32) for _ in range(2)]
        input_feed = {"input.1": input1, "input.2": input2}

        session.run(None, input_feed)

        rknn_session.return_value.run.assert_called_once_with([input1, input2], "nchw")

    @pytest.mark.parametrize(
        ("soc", "threads", "expected"),
        [("rk3566", None, 1), ("rk3576", None, 2), ("rk3588", None, 3), ("rk3588", 2, 2)],
    )
    def test_uses_a_context_per_npu_core_unless_set(
        self, soc: str, threads: int | None, expected: int, rknn_session: mock.Mock, mocker: MockerFixture
    ) -> None:
        mocker.patch("immich_ml.sessions.rknn.soc_name", soc)
        mocker.patch.object(settings, "rknn_threads", threads)

        RknnSession(Path("ViT-B-32__openai"))

        assert rknn_session.call_args.kwargs["tpes"] == expected

    def test_run_rknn_rejects_a_shape_the_binary_was_not_compiled_for(
        self, rknn_session: mock.Mock, mocker: MockerFixture
    ) -> None:
        mocker.patch("immich_ml.sessions.rknn.soc_name", "rk3566")
        session = RknnSession(Path("ViT-B-32__openai"))

        # a wrong data_format label is not something librknnrt reports; it reinterprets the buffer
        with pytest.raises(ValueError, match="takes 3 channels"):
            session.run(None, {"input.1": np.zeros((1, 5, 112, 112), dtype=np.float32)})

    def test_shapes_come_from_the_binary(self, rknn_session: mock.Mock) -> None:
        rknn_session.return_value.custom_string = '{"dims":[{"height":736,"width":1472},{"height":736,"width":736}]}'

        session = RknnSession(Path("PP-OCRv5_mobile"))

        assert session.shapes == (
            Shape(batch=1, height=736, width=1472),
            Shape(batch=1, height=736, width=736),
        )

    def test_names_the_token_table_the_binary_left_to_the_host(self, rknn_session: mock.Mock) -> None:
        rknn_session.return_value.custom_string = '{"dims":[{}],"embedding":"token_embedding.weight_fp16"}'

        session = RknnSession(Path("ViT-B-32__openai"))

        assert session.get_metadata() == {"embedding": "token_embedding.weight_fp16"}
        assert session.shapes == (Shape(batch=1),)

    def test_offers_no_choice_of_shape_when_the_binary_has_one(self, rknn_session: mock.Mock) -> None:
        # a graph the exporter left no dim free in is stamped with one empty set
        rknn_session.return_value.custom_string = '{"dims":[{}]}'

        assert RknnSession(Path("buffalo_l")).shapes == (Shape(batch=1),)


class FakeRknn:
    """librknnrt for one input and one output, writing through the pointers as the runtime does."""

    def __init__(self, ranges: list[tuple[int, ...]] | None = None) -> None:
        self.ranges = ranges
        self.contexts = 0
        self.fed: list[tuple[int, int, int]] = []  # (context, type, fmt) per run
        self.data: list[bytes] = []
        self.buffers: list[int] = []
        self.output_queries = 0
        self.set_shapes: list[tuple[int, tuple[int, ...]]] = []
        self.rknn_destroy = mock.Mock(return_value=0)
        self.rknn_outputs_release = mock.Mock(return_value=0)
        self.rknn_run = mock.Mock(return_value=0)

    def rknn_init(self, ctx: Any, model: bytes, size: int, flag: int, extend: None) -> int:
        self.contexts += 1
        ctx._obj.value = self.contexts
        return 0

    def rknn_dup_context(self, ctx_in: Any, ctx_out: Any) -> int:
        self.contexts += 1
        ctx_out._obj.value = self.contexts
        return 0

    def rknn_query(self, ctx: int, cmd: int, info: Any, size: int) -> int:
        obj = info._obj
        if cmd == 0:
            obj.n_input, obj.n_output = 1, 1
        elif cmd == 1:
            self._fill(obj, b"x", self.ranges[0] if self.ranges else (1, 48, 320, 3), 0)
            obj.fmt = 1
        elif cmd == 2:
            self._fill(obj, b"logits", (1, 40, 97), 1)
        elif cmd == 7:
            obj.string = b'{"dims":[{}]}'
        elif cmd == 13:
            if self.ranges is None:
                return -1
            obj.shape_number, obj.n_dims, obj.fmt = len(self.ranges), 4, 1
            for i, shape in enumerate(self.ranges):
                obj.dyn_range[i][:4] = shape
        elif cmd == 15:
            self.output_queries += 1
            width = dict(self.set_shapes)[ctx][2]
            self._fill(obj, b"logits", (1, width // 8, 97), 1)
        return 0

    @staticmethod
    def _fill(attr: Any, name: bytes, dims: tuple[int, ...], dtype: int) -> None:
        attr.name, attr.n_dims, attr.type = name, len(dims), dtype
        attr.dims[: len(dims)] = dims

    def rknn_set_input_shapes(self, ctx: int, n: int, attrs: Any) -> int:
        self.set_shapes.append((ctx, tuple(attrs[0].dims[: attrs[0].n_dims])))
        return 0

    def rknn_inputs_set(self, ctx: int, n: int, inputs: Any) -> int:
        self.fed.append((ctx, inputs[0].type, inputs[0].fmt))
        self.data.append(ctypes.string_at(inputs[0].buf, inputs[0].size))
        self.buffers.append(inputs[0].buf)
        return 0

    def rknn_outputs_get(self, ctx: int, n: int, outputs: Any, extend: None) -> int:
        assert outputs[0].is_prealloc and not outputs[0].want_float
        np.frombuffer((ctypes.c_char * outputs[0].size).from_address(outputs[0].buf), np.uint8)[:] = 0
        return 0


class TestRknnPool:
    @pytest.fixture
    def lib(self, mocker: MockerFixture) -> FakeRknn:
        fake = FakeRknn()
        mocker.patch("immich_ml.sessions.rknn.rknnpool.lib", fake, create=True)
        return fake

    @pytest.fixture
    def dynamic_lib(self, mocker: MockerFixture) -> FakeRknn:
        fake = FakeRknn(ranges=[(1, 48, 320, 3), (1, 48, 640, 3)])
        mocker.patch("immich_ml.sessions.rknn.rknnpool.lib", fake, create=True)
        return fake

    def test_duplicates_one_context_per_thread(self, lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 3)

        assert pool.contexts == [1, 2, 3]
        assert pool.inputs[0] == ("x", (1, 48, 320, 3))
        assert pool.outputs[0] == ("logits", (1, 40, 97))
        assert pool.custom_string == '{"dims":[{}]}'
        assert not pool.dynamic

        pool.release()

        assert lib.rknn_destroy.call_args_list == [mock.call(3), mock.call(2), mock.call(1)]

    def test_feeds_the_dtype_given_as_nhwc(self, lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 1)
        image = np.arange(48 * 320 * 3, dtype=np.uint8).reshape(1, 48, 320, 3)

        pool.run([image], "nhwc")
        pool.run([image.transpose(0, 3, 1, 2).astype(np.float32)], "nchw")

        assert lib.fed == [(1, 3, 1), (1, 0, 1)]  # (context, rknn_tensor_type, rknn_tensor_format)
        assert lib.data[0] == image.tobytes()
        assert lib.data[1] == image.astype(np.float32).tobytes()  # transposed back to channels last

    def test_feeds_a_channels_first_view_of_channels_last_data_without_a_copy(self, lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 1)
        image = np.zeros((1, 48, 320, 3), dtype=np.float32)

        pool.run([image.transpose(0, 3, 1, 2)], "nchw")

        assert lib.buffers == [image.ctypes.data]

    def test_makes_every_input_contiguous(self, lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 1)
        image = np.arange(48 * 640 * 3, dtype=np.uint8).reshape(1, 48, 640, 3)[:, :, ::2]

        pool.run([image], "nhwc")

        assert lib.data == [np.ascontiguousarray(image).tobytes()]

    def test_returns_outputs_in_the_precision_computed(self, lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 1)

        [output] = pool.run([np.zeros((1, 48, 320, 3), dtype=np.uint8)], "nhwc")

        assert output.dtype == np.float16
        assert output.shape == (1, 40, 97)
        lib.rknn_outputs_release.assert_called_once()

    def test_a_failed_init_destroys_nothing(self, lib: FakeRknn, mocker: MockerFixture) -> None:
        mocker.patch.object(lib, "rknn_init", return_value=-6)

        with pytest.raises(RuntimeError, match="rknn_init failed"):
            RknnPoolExecutor("model.rknn", 3)

        lib.rknn_destroy.assert_not_called()

    def test_returns_the_context_when_a_run_fails(self, lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 2)
        lib.rknn_run.return_value = -1

        with pytest.raises(RuntimeError, match="rknn_run failed"):
            pool.run([np.zeros((1, 48, 320, 3), dtype=np.uint8)], "nhwc")

        assert pool.idle.qsize() == 2

    def test_runs_on_every_context_at_once(self, lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 3)
        barrier = threading.Barrier(3, timeout=5)  # breaks unless all three are inside rknn_run together
        lib.rknn_run.side_effect = lambda ctx, extend: barrier.wait() * 0

        with ThreadPoolExecutor(3) as executor:
            futures = [executor.submit(pool.run, [np.zeros((1, 48, 320, 3), dtype=np.uint8)], "nhwc") for _ in range(3)]
            [future.result() for future in futures]

        assert sorted(ctx for ctx, _, _ in lib.fed) == [1, 2, 3]

    def test_a_waiting_run_is_not_overtaken_by_the_caller_that_just_ran(self, lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 1)

        def run(ctx: int, extend: None) -> int:
            time.sleep(0.01)
            return 0

        lib.rknn_run.side_effect = run
        busy, waiting = np.zeros((1, 48, 320, 3), np.uint8), np.ones((1, 48, 320, 3), np.uint8)
        caller = threading.Thread(target=lambda: [pool.run([busy], "nhwc") for _ in range(20)])

        caller.start()
        time.sleep(0.005)
        pool.run([waiting], "nhwc")
        caller.join(5)

        assert [data[0] for data in lib.data].index(1) <= 2

    def test_does_not_set_shapes_for_a_static_binary(self, lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 1)

        pool.run([np.zeros((1, 48, 320, 3), dtype=np.uint8)], "nhwc")

        assert lib.set_shapes == []

    def test_routes_a_dynamic_binary_to_the_shape_fed(self, dynamic_lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 1)

        [wide] = pool.run([np.zeros((1, 3, 48, 640), dtype=np.float32)], "nchw")
        [narrow] = pool.run([np.zeros((1, 48, 320, 3), dtype=np.uint8)], "nhwc")

        assert pool.dynamic
        assert dynamic_lib.set_shapes == [(1, (1, 48, 640, 3)), (1, (1, 48, 320, 3))]
        assert wide.shape == (1, 80, 97)
        assert narrow.shape == (1, 40, 97)

    def test_sets_the_shape_on_the_context_that_runs(self, dynamic_lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 2)
        image = np.zeros((1, 48, 640, 3), dtype=np.uint8)

        pool.run([image], "nhwc")
        pool.run([image], "nhwc")

        assert dynamic_lib.set_shapes == [(1, (1, 48, 640, 3)), (2, (1, 48, 640, 3))]

    def test_sets_a_shape_again_only_when_it_changes(self, dynamic_lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 1)
        wide, narrow = np.zeros((1, 48, 640, 3), dtype=np.uint8), np.zeros((1, 48, 320, 3), dtype=np.uint8)

        for image in (wide, wide, narrow, narrow, wide):
            pool.run([image], "nhwc")

        assert dynamic_lib.set_shapes == [(1, (1, 48, 640, 3)), (1, (1, 48, 320, 3)), (1, (1, 48, 640, 3))]

    def test_queries_output_shapes_once_per_input_shape(self, dynamic_lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 2)
        image = np.zeros((1, 48, 640, 3), dtype=np.uint8)

        outputs = [pool.run([image], "nhwc")[0] for _ in range(4)]

        assert dynamic_lib.output_queries == 1
        assert all(output.shape == (1, 80, 97) for output in outputs)

    def test_rejects_a_shape_the_binary_was_not_compiled_for(self, dynamic_lib: FakeRknn) -> None:
        pool = RknnPoolExecutor("model.rknn", 1)

        with pytest.raises(ValueError, match="compiled for"):
            pool.run([np.zeros((1, 48, 480, 3), dtype=np.uint8)], "nhwc")

        assert pool.idle.qsize() == 1


class TestCLIP:
    embedding = np.random.rand(512).astype(np.float32)
    cache_dir = Path("test_cache")

    def test_basic_image(
        self,
        pil_image: Image.Image,
        mocker: MockerFixture,
        clip_model_cfg: dict[str, Any],
        clip_preprocess_cfg: Callable[[Path], dict[str, Any]],
    ) -> None:
        mocker.patch.object(OpenClipVisualEncoder, "download")
        mocker.patch.object(OpenClipVisualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipVisualEncoder, "preprocess_cfg", clip_preprocess_cfg)

        mocked = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        mocked.for_shape.return_value = mocked
        mocked.run.return_value = [[self.embedding]]

        clip_encoder = OpenClipVisualEncoder("ViT-B-32__openai", cache_dir="test_cache")
        embedding_str = clip_encoder.predict(pil_image, options=VisualOptions())
        assert isinstance(embedding_str, str)
        embedding = orjson.loads(embedding_str)
        assert isinstance(embedding, list)
        assert len(embedding) == clip_model_cfg["embed_dim"]
        mocked.run.assert_called_once()

    @pytest.mark.parametrize(
        ("normalizes_input", "expected_dtype", "expected_shape"),
        [(False, np.float32, (1, 3, 224, 224)), (True, np.uint8, (1, 224, 224, 3))],
    )
    def test_visual_feeds_the_contract_the_session_declares(
        self,
        normalizes_input: bool,
        expected_dtype: type[np.generic],
        expected_shape: tuple[int, ...],
        pil_image: Image.Image,
        mocker: MockerFixture,
        stub_session: Callable[..., mock.Mock],
        clip_model_cfg: dict[str, Any],
        clip_preprocess_cfg: dict[str, Any],
    ) -> None:
        mocker.patch.object(OpenClipVisualEncoder, "download")
        mocker.patch.object(OpenClipVisualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipVisualEncoder, "preprocess_cfg", clip_preprocess_cfg)
        session = stub_session(expected_shape, outputs=[[self.embedding]], normalizes_input=normalizes_input)
        mocker.patch.object(InferenceModel, "_make_session", return_value=session)

        OpenClipVisualEncoder("ViT-B-32__openai", cache_dir="test_cache").predict(pil_image, options=VisualOptions())

        fed = session.run.call_args.args[1]["image"]
        assert fed.dtype == expected_dtype
        assert fed.shape == expected_shape

    def test_visual_squashes_when_the_tower_was_calibrated_that_way(
        self,
        mocker: MockerFixture,
        stub_session: Callable[..., mock.Mock],
        clip_model_cfg: dict[str, Any],
        clip_preprocess_cfg: dict[str, Any],
    ) -> None:
        mocker.patch.object(OpenClipVisualEncoder, "download")
        mocker.patch.object(OpenClipVisualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipVisualEncoder, "preprocess_cfg", clip_preprocess_cfg | {"resize_mode": "squash"})
        session = stub_session((1, 224, 224, 3), outputs=[[self.embedding]], normalizes_input=True)
        mocker.patch.object(InferenceModel, "_make_session", return_value=session)

        # a stripe far enough left that a shortest-side crop of this frame would discard it
        image = Image.new("RGB", (600, 200), "black")
        image.paste(Image.new("RGB", (20, 200), "white"), (0, 0))
        OpenClipVisualEncoder("ViT-B-32__openai", cache_dir="test_cache").predict(image, options=VisualOptions())

        assert session.run.call_args.args[1]["image"][0, 0, 0].tolist() == [255, 255, 255]

    def test_basic_text(
        self,
        mocker: MockerFixture,
        clip_model_cfg: dict[str, Any],
        clip_tokenizer_cfg: Callable[[Path], dict[str, Any]],
    ) -> None:
        mocker.patch.object(OpenClipTextualEncoder, "download")
        mocker.patch.object(OpenClipTextualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipTextualEncoder, "tokenizer_cfg", clip_tokenizer_cfg)

        mocked = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        mocked.for_shape.return_value = mocked
        mocked.get_metadata.return_value = {}
        mocked.get_inputs.return_value = [SimpleNamespace(name="text")]
        mocked.run.return_value = [[self.embedding]]
        mocker.patch("immich_ml.models.clip.textual.Tokenizer.from_file", autospec=True)

        clip_encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir="test_cache")
        embedding_str = clip_encoder.predict("test search query", options=TextualOptions())
        assert isinstance(embedding_str, str)
        embedding = orjson.loads(embedding_str)
        assert isinstance(embedding, list)
        assert len(embedding) == clip_model_cfg["embed_dim"]
        mocked.run.assert_called_once()

    def test_feeds_the_token_rows_a_graph_left_to_the_host(
        self,
        mocker: MockerFixture,
        tmp_path: Path,
        clip_model_cfg: dict[str, Any],
        clip_tokenizer_cfg: Callable[[Path], dict[str, Any]],
    ) -> None:
        import onnx
        from onnx.external_data_helper import set_external_data

        table = np.arange(40, dtype=np.float16).reshape(10, 4)
        (tmp_path / "textual").mkdir()
        (tmp_path / "textual/model.safetensors").write_bytes(b"\0" * 16 + table.tobytes())  # the table past a header
        weights = onnx.numpy_helper.from_array(table, "tok")
        set_external_data(weights, "model.safetensors", offset=16, length=table.nbytes)
        weights.ClearField("raw_data")  # only the file holds it, as in an export
        onnx.save(
            onnx.helper.make_model(onnx.helper.make_graph([], "textual", [], [], [weights])),
            tmp_path / "textual/model.onnx",
        )
        mocker.patch.object(OpenClipTextualEncoder, "download")
        mocker.patch.object(OpenClipTextualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipTextualEncoder, "tokenizer_cfg", clip_tokenizer_cfg)
        mocker.patch("immich_ml.models.clip.textual.Tokenizer.from_file", autospec=True)
        session = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        session.for_shape.return_value = session
        session.get_metadata.return_value = {"embedding": "tok"}
        session.get_inputs.return_value = [SimpleNamespace(name="text"), SimpleNamespace(name="token_embeds")]
        session.run.return_value = [[self.embedding]]
        encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=tmp_path)
        mocker.patch.object(encoder, "tokenize", return_value={"text": np.array([[1, 3, 2]], np.int32)})

        encoder.predict("test search query", options=TextualOptions())

        feed = session.run.call_args.args[1]
        assert list(feed) == ["text", "token_embeds"]  # a binary reads its inputs in order
        assert feed["token_embeds"].dtype == np.float16
        assert feed["token_embeds"].tolist() == [[[4, 5, 6, 7], [12, 13, 14, 15], [8, 9, 10, 11]]]

    def test_reads_model_configs_as_utf8(self, mocker: MockerFixture, tmp_path: Path) -> None:
        original_open = Path.open

        def locale_default_is_ascii(self: Path, mode: str = "r", *args: Any, **kwargs: Any) -> Any:
            if "b" not in mode and kwargs.get("encoding") is None:
                kwargs["encoding"] = "ascii"
            return original_open(self, mode, *args, **kwargs)

        mocker.patch.object(OpenClipTextualEncoder, "download")
        mocker.patch.object(OpenClipVisualEncoder, "download")

        textual = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir=tmp_path)
        visual = OpenClipVisualEncoder("ViT-B-32__openai", cache_dir=tmp_path)
        paths = [
            textual.model_cfg_path,
            textual.tokenizer_file_path,
            textual.tokenizer_cfg_path,
            visual.model_cfg_path,
            visual.preprocess_cfg_path,
        ]
        for path in paths:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(orjson.dumps({"eos_token": "<|café|>"}).decode(), encoding="utf-8")

        mocker.patch.object(Path, "open", locale_default_is_ascii)

        assert textual.model_cfg["eos_token"] == "<|café|>"
        assert textual.tokenizer_file["eos_token"] == "<|café|>"
        assert textual.tokenizer_cfg["eos_token"] == "<|café|>"
        assert visual.model_cfg["eos_token"] == "<|café|>"
        assert visual.preprocess_cfg["eos_token"] == "<|café|>"

    def test_openclip_tokenizer(
        self,
        mocker: MockerFixture,
        clip_model_cfg: dict[str, Any],
        clip_tokenizer_cfg: Callable[[Path], dict[str, Any]],
    ) -> None:
        mocker.patch.object(OpenClipTextualEncoder, "download")
        mocker.patch.object(OpenClipTextualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipTextualEncoder, "tokenizer_cfg", clip_tokenizer_cfg)
        session = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        session.for_shape.return_value.get_metadata.return_value = {}  # no table left to the host
        mock_tokenizer = mocker.patch("immich_ml.models.clip.textual.Tokenizer.from_file", autospec=True).return_value
        mock_ids = [randint(0, 50000) for _ in range(77)]
        mock_tokenizer.encode.return_value = SimpleNamespace(ids=mock_ids)

        clip_encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir="test_cache")
        clip_encoder._load()
        tokens = clip_encoder.tokenize("test   search query")

        assert "text" in tokens
        assert isinstance(tokens["text"], np.ndarray)
        assert tokens["text"].shape == (1, 77)
        assert tokens["text"].dtype == np.int32
        assert np.allclose(tokens["text"], np.array([mock_ids], dtype=np.int32), atol=0)
        mock_tokenizer.encode.assert_called_once_with("test search query")

    def test_openclip_tokenizer_canonicalizes_text(
        self,
        mocker: MockerFixture,
        clip_model_cfg: dict[str, Any],
        clip_tokenizer_cfg: Callable[[Path], dict[str, Any]],
    ) -> None:
        clip_model_cfg["text_cfg"]["tokenizer_kwargs"] = {"clean": "canonicalize"}
        mocker.patch.object(OpenClipTextualEncoder, "download")
        mocker.patch.object(OpenClipTextualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipTextualEncoder, "tokenizer_cfg", clip_tokenizer_cfg)
        session = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        session.for_shape.return_value.get_metadata.return_value = {}  # no table left to the host
        mock_tokenizer = mocker.patch("immich_ml.models.clip.textual.Tokenizer.from_file", autospec=True).return_value
        mock_ids = [randint(0, 50000) for _ in range(77)]
        mock_tokenizer.encode.return_value = SimpleNamespace(ids=mock_ids)

        clip_encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir="test_cache")
        clip_encoder._load()
        tokens = clip_encoder.tokenize("Test   Search Query!")

        assert "text" in tokens
        assert isinstance(tokens["text"], np.ndarray)
        assert tokens["text"].shape == (1, 77)
        assert tokens["text"].dtype == np.int32
        assert np.allclose(tokens["text"], np.array([mock_ids], dtype=np.int32), atol=0)
        mock_tokenizer.encode.assert_called_once_with("test search query")

    def test_openclip_tokenizer_adds_flores_token_for_nllb(
        self,
        mocker: MockerFixture,
        clip_model_cfg: dict[str, Any],
        clip_tokenizer_cfg: Callable[[Path], dict[str, Any]],
    ) -> None:
        mocker.patch.object(OpenClipTextualEncoder, "download")
        mocker.patch.object(OpenClipTextualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipTextualEncoder, "tokenizer_cfg", clip_tokenizer_cfg)
        session = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        session.for_shape.return_value.get_metadata.return_value = {}  # no table left to the host
        mock_tokenizer = mocker.patch("immich_ml.models.clip.textual.Tokenizer.from_file", autospec=True).return_value
        mock_ids = [randint(0, 50000) for _ in range(77)]
        mock_tokenizer.encode.return_value = SimpleNamespace(ids=mock_ids)

        clip_encoder = OpenClipTextualEncoder("nllb-clip-base-siglip__mrl", cache_dir="test_cache")
        clip_encoder._load()
        clip_encoder.tokenize("test search query", language="de")

        mock_tokenizer.encode.assert_called_once_with("deu_Latntest search query")

    def test_openclip_tokenizer_removes_country_code_from_language_for_nllb_if_not_found(
        self,
        mocker: MockerFixture,
        clip_model_cfg: dict[str, Any],
        clip_tokenizer_cfg: Callable[[Path], dict[str, Any]],
    ) -> None:
        mocker.patch.object(OpenClipTextualEncoder, "download")
        mocker.patch.object(OpenClipTextualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipTextualEncoder, "tokenizer_cfg", clip_tokenizer_cfg)
        session = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        session.for_shape.return_value.get_metadata.return_value = {}  # no table left to the host
        mock_tokenizer = mocker.patch("immich_ml.models.clip.textual.Tokenizer.from_file", autospec=True).return_value
        mock_ids = [randint(0, 50000) for _ in range(77)]
        mock_tokenizer.encode.return_value = SimpleNamespace(ids=mock_ids)

        clip_encoder = OpenClipTextualEncoder("nllb-clip-base-siglip__mrl", cache_dir="test_cache")
        clip_encoder._load()
        clip_encoder.tokenize("test search query", language="de-CH")

        mock_tokenizer.encode.assert_called_once_with("deu_Latntest search query")

    def test_openclip_tokenizer_falls_back_to_english_for_nllb_if_language_code_not_found(
        self,
        mocker: MockerFixture,
        clip_model_cfg: dict[str, Any],
        clip_tokenizer_cfg: Callable[[Path], dict[str, Any]],
        warning: mock.Mock,
    ) -> None:
        mocker.patch.object(OpenClipTextualEncoder, "download")
        mocker.patch.object(OpenClipTextualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipTextualEncoder, "tokenizer_cfg", clip_tokenizer_cfg)
        session = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        session.for_shape.return_value.get_metadata.return_value = {}  # no table left to the host
        mock_tokenizer = mocker.patch("immich_ml.models.clip.textual.Tokenizer.from_file", autospec=True).return_value
        mock_ids = [randint(0, 50000) for _ in range(77)]
        mock_tokenizer.encode.return_value = SimpleNamespace(ids=mock_ids)

        clip_encoder = OpenClipTextualEncoder("nllb-clip-base-siglip__mrl", cache_dir="test_cache")
        clip_encoder._load()
        clip_encoder.tokenize("test search query", language="unknown")

        mock_tokenizer.encode.assert_called_once_with("eng_Latntest search query")
        warning.assert_called_once_with("Language 'unknown' not found, defaulting to 'en'")

    def test_openclip_tokenizer_does_not_add_flores_token_for_non_nllb_model(
        self,
        mocker: MockerFixture,
        clip_model_cfg: dict[str, Any],
        clip_tokenizer_cfg: Callable[[Path], dict[str, Any]],
    ) -> None:
        mocker.patch.object(OpenClipTextualEncoder, "download")
        mocker.patch.object(OpenClipTextualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(OpenClipTextualEncoder, "tokenizer_cfg", clip_tokenizer_cfg)
        session = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        session.for_shape.return_value.get_metadata.return_value = {}  # no table left to the host
        mock_tokenizer = mocker.patch("immich_ml.models.clip.textual.Tokenizer.from_file", autospec=True).return_value
        mock_ids = [randint(0, 50000) for _ in range(77)]
        mock_tokenizer.encode.return_value = SimpleNamespace(ids=mock_ids)

        clip_encoder = OpenClipTextualEncoder("ViT-B-32__openai", cache_dir="test_cache")
        clip_encoder._load()
        clip_encoder.tokenize("test search query", language="de")

        mock_tokenizer.encode.assert_called_once_with("test search query")

    def test_mclip_tokenizer(
        self,
        mocker: MockerFixture,
        clip_model_cfg: dict[str, Any],
        clip_tokenizer_cfg: Callable[[Path], dict[str, Any]],
    ) -> None:
        mocker.patch.object(MClipTextualEncoder, "download")
        mocker.patch.object(MClipTextualEncoder, "model_cfg", clip_model_cfg)
        mocker.patch.object(MClipTextualEncoder, "tokenizer_cfg", clip_tokenizer_cfg)
        session = mocker.patch.object(InferenceModel, "_make_session", autospec=True).return_value
        session.for_shape.return_value.get_metadata.return_value = {}  # no table left to the host
        mock_tokenizer = mocker.patch("immich_ml.models.clip.textual.Tokenizer.from_file", autospec=True).return_value
        mock_ids = [randint(0, 50000) for _ in range(77)]
        mock_attention_mask = [randint(0, 1) for _ in range(77)]
        mock_tokenizer.encode.return_value = SimpleNamespace(ids=mock_ids, attention_mask=mock_attention_mask)

        clip_encoder = MClipTextualEncoder("ViT-B-32__openai", cache_dir="test_cache")
        clip_encoder._load()
        tokens = clip_encoder.tokenize("test search query")

        assert "input_ids" in tokens
        assert "attention_mask" in tokens
        assert isinstance(tokens["input_ids"], np.ndarray)
        assert isinstance(tokens["attention_mask"], np.ndarray)
        assert tokens["input_ids"].shape == (1, 77)
        assert tokens["attention_mask"].shape == (1, 77)
        assert np.allclose(tokens["input_ids"], np.array([mock_ids], dtype=np.int32), atol=0)
        assert np.allclose(tokens["attention_mask"], np.array([mock_attention_mask], dtype=np.int32), atol=0)


def make_scrfd_heads(detections: list[tuple[int, int, float]]) -> list[np.ndarray]:
    """Build the 9 head tensors a SCRFD keypoint model emits at 640x640.

    `detections` is a list of (cell_x, cell_y, score) placed on the stride-8 level.
    Distances and keypoint offsets are fixed so the decoded geometry is known by
    hand rather than derived from the code under test:
        box  = [cx - 1*8, cy - 2*8, cx + 3*8, cy + 4*8]
        kps  = [cx, cy] + [0, 1, 2, ... 9] * 8, reshaped to 5 points
    """
    heads: list[np.ndarray] = []
    counts = [(640 // stride) ** 2 * 2 for stride in (8, 16, 32)]
    for channels in (1, 4, 10):
        for n in counts:
            heads.append(np.zeros((n, channels), dtype=np.float32))
    for cell_x, cell_y, score in detections:
        i = 2 * (cell_y * 80 + cell_x)  # anchor-major, 2 anchors per cell
        heads[0][i] = score
        heads[3][i] = [1, 2, 3, 4]
        heads[6][i] = np.arange(10)
    return heads


def expected_box(cell_x: int, cell_y: int) -> list[float]:
    cx, cy = cell_x * 8, cell_y * 8
    return [cx - 8, cy - 16, cx + 24, cy + 32]


def cosine(a: list[float], b: list[float]) -> float:
    x, y = np.asarray(a, dtype=np.float64), np.asarray(b, dtype=np.float64)
    return float(x @ y / np.linalg.norm(x) / np.linalg.norm(y))


M = TypeVar("M", bound=InferenceModel[Any])


def given_options(ort_session: mock.Mock) -> Any:
    return ort_session.call_args.kwargs["provider_options"]


def given_sess_options(ort_session: mock.Mock) -> Any:
    return ort_session.call_args.kwargs["sess_options"]


def given_providers(ort_session: mock.Mock) -> Any:
    return ort_session.call_args.kwargs["providers"]


def loaded(model: M, session: mock.Mock, mocker: MockerFixture) -> M:
    mocker.patch.object(model, "download")
    mocker.patch.object(model, "_make_session", return_value=session)
    model.load()
    return model


def ort_sessions(
    model_path: str,
    providers: list[str] | None = None,
    shape_policy: ShapePolicy = ShapePolicy(),
    threads: int = 2,
) -> OrtSession:
    return OrtSession(model_path, shape_policy, providers=providers, threads=threads)


def expected_landmarks(cell_x: int, cell_y: int) -> np.ndarray:
    cx, cy = cell_x * 8, cell_y * 8
    return (np.tile([cx, cy], 5) + np.arange(10) * 8).reshape(5, 2).astype(np.float32)


class TestFaceRecognition:
    @pytest.mark.parametrize("dtype", [np.float32, np.float16])  # a graph narrowed to half answers in it
    def test_detection(
        self, stub_session: Callable[..., mock.Mock], mocker: MockerFixture, dtype: type[np.generic]
    ) -> None:
        mocker.patch.object(FaceDetector, "load")
        face_detector = FaceDetector("buffalo_s", cache_dir="test_cache")

        heads = [head.astype(dtype) for head in make_scrfd_heads([(10, 10, 0.9), (50, 50, 0.8)])]
        session = stub_session((1, 3, 640, 640), outputs=heads)
        face_detector.session = session

        faces = face_detector.predict(Image.new("RGB", (640, 640)), options=FaceDetectionOptions(min_score=0.7))

        assert isinstance(faces, dict)
        assert set(faces) == {"boxes", "scores", "landmarks"}
        # NMS returns highest score first
        assert faces["boxes"].tolist() == [expected_box(10, 10), expected_box(50, 50)]
        assert np.allclose(faces["scores"], [0.9, 0.8], atol=1e-3)
        assert faces["landmarks"].shape == (2, 5, 2)
        assert np.allclose(faces["landmarks"][0], expected_landmarks(10, 10))
        assert np.allclose(faces["landmarks"][1], expected_landmarks(50, 50))

    def test_detection_applies_min_score_per_request(
        self, stub_session: Callable[..., mock.Mock], mocker: MockerFixture
    ) -> None:
        mocker.patch.object(FaceDetector, "load")
        face_detector = FaceDetector("buffalo_s", cache_dir="test_cache")

        session = stub_session((1, 3, 640, 640), outputs=make_scrfd_heads([(10, 10, 0.9), (50, 50, 0.5)]))
        face_detector.session = session

        # the threshold is a request parameter, so the same loaded model must honour both
        assert (
            face_detector.predict(Image.new("RGB", (640, 640)), options=FaceDetectionOptions(min_score=0.7))[
                "boxes"
            ].shape[0]
            == 1
        )
        assert (
            face_detector.predict(Image.new("RGB", (640, 640)), options=FaceDetectionOptions(min_score=0.4))[
                "boxes"
            ].shape[0]
            == 2
        )

    def test_detection_scales_boxes_back_to_the_original_image(
        self, stub_session: Callable[..., mock.Mock], mocker: MockerFixture
    ) -> None:
        mocker.patch.object(FaceDetector, "load")
        face_detector = FaceDetector("buffalo_s", cache_dir="test_cache")

        session = stub_session((1, 3, 640, 640), outputs=make_scrfd_heads([(10, 10, 0.9)]))
        face_detector.session = session

        # a 320x320 image is letterboxed up to 640, so coordinates come back halved
        faces = face_detector.predict(Image.new("RGB", (320, 320)), options=FaceDetectionOptions(min_score=0.7))

        assert faces["boxes"].tolist() == [[v / 2 for v in expected_box(10, 10)]]
        assert np.allclose(faces["landmarks"][0], expected_landmarks(10, 10) / 2)

    def test_recognition(self, stub_session: Callable[..., mock.Mock], mocker: MockerFixture) -> None:
        mocker.patch.object(FaceRecognizer, "load")
        face_recognizer = FaceRecognizer("buffalo_s", cache_dir="test_cache")

        # a uniform grey image whose crops land wholly inside it, so every sampled
        # pixel is 128 and the normalised value the session receives is exact
        image = Image.new("RGB", (600, 800), (128, 128, 128))
        num_faces = 2
        arcface_dst = np.array(
            [[38.2946, 51.6963], [73.5318, 51.5014], [56.0252, 71.7366], [41.5493, 92.3655], [70.7299, 92.2041]],
            dtype=np.float32,
        )
        kpss = np.stack([arcface_dst * 2 + [200, 300], arcface_dst * 2 + [220, 320]]).astype(np.float32)
        bbox = np.random.rand(num_faces, 4).astype(np.float32)
        scores = np.array([0.67] * num_faces).astype(np.float32)
        embeddings = np.random.rand(num_faces, 512).astype(np.float32)

        session = stub_session(("batch", 3, 112, 112), outputs=[embeddings], shapes=(Shape(batch=num_faces),))
        face_recognizer.session = session

        faces = face_recognizer.predict(
            image, {"boxes": bbox, "landmarks": kpss, "scores": scores}, options=FaceRecognitionOptions()
        )

        assert isinstance(faces, list)
        assert len(faces) == num_faces
        for face in faces:
            assert set(face["boundingBox"]) == {"x1", "y1", "x2", "y2"}
            assert all(isinstance(val, np.float32) for val in face["boundingBox"].values())
            embedding = orjson.loads(face["embedding"])
            assert isinstance(embedding, list)
            assert len(embedding) == 512
            assert isinstance(face.get("score", None), np.float32)

        session.run.assert_called_once()
        crops = session.run.call_args.args[1]["input.1"]
        assert crops.shape == (num_faces, 3, 112, 112)
        assert crops.dtype == np.float32
        # mean/std 127.5, not raw 0-255. atol is loose enough for the float32 cancellation
        # in normalize's scale-then-subtract, but still rejects a wrong mean or std
        assert np.allclose(crops, (128 - 127.5) / 127.5, atol=1e-6)

    @pytest.mark.parametrize(
        ("normalizes_input", "expected_dtype", "expected_shape"),
        [(False, np.float32, (1, 3, 640, 640)), (True, np.uint8, (1, 640, 640, 3))],
    )
    def test_detection_feeds_the_contract_the_session_declares(
        self,
        normalizes_input: bool,
        expected_dtype: type[np.generic],
        expected_shape: tuple[int, ...],
        stub_session: Callable[..., mock.Mock],
        mocker: MockerFixture,
    ) -> None:
        mocker.patch.object(FaceDetector, "load")
        face_detector = FaceDetector("buffalo_s", cache_dir="test_cache")
        face_detector.session = stub_session(
            expected_shape, outputs=make_scrfd_heads([(10, 10, 0.9)]), normalizes_input=normalizes_input
        )

        faces = face_detector.predict(Image.new("RGB", (640, 640)), options=FaceDetectionOptions(min_score=0.7))

        fed = face_detector.session.run.call_args.args[1]["input.1"]
        assert fed.dtype == expected_dtype
        assert fed.shape == expected_shape
        # whichever contract it fed, the decode is the same and lands on the same box
        assert faces["boxes"].tolist() == [expected_box(10, 10)]

    @pytest.mark.parametrize(
        ("normalizes_input", "expected_dtype", "expected_shape"),
        [(False, np.float32, (2, 3, 112, 112)), (True, np.uint8, (2, 112, 112, 3))],
    )
    def test_recognition_feeds_the_contract_the_session_declares(
        self,
        normalizes_input: bool,
        expected_dtype: type[np.generic],
        expected_shape: tuple[int, ...],
        stub_session: Callable[..., mock.Mock],
        mocker: MockerFixture,
    ) -> None:
        mocker.patch.object(FaceRecognizer, "load")
        face_recognizer = FaceRecognizer("buffalo_s", cache_dir="test_cache")
        face_recognizer.session = stub_session(
            expected_shape,
            outputs=[np.zeros((2, 512), dtype=np.float32)],
            normalizes_input=normalizes_input,
            shapes=(Shape(batch=2),),
        )
        faces: Any = {
            "boxes": np.array([[0, 0, 60, 60], [60, 60, 120, 120]], dtype=np.float32),
            "scores": np.array([0.9, 0.8], dtype=np.float32),
            "landmarks": np.stack([expected_landmarks(1, 1), expected_landmarks(8, 8)]),
        }

        face_recognizer.predict(Image.new("RGB", (200, 200)), faces, options=FaceRecognitionOptions())

        fed = face_recognizer.session.run.call_args.args[1]["input.1"]
        assert fed.dtype == expected_dtype
        assert fed.shape == expected_shape
        assert fed.flags.c_contiguous

    def test_recognition_returns_early_without_faces(self, pil_image: Image.Image, mocker: MockerFixture) -> None:
        mocker.patch.object(FaceRecognizer, "load")
        face_recognizer = FaceRecognizer("buffalo_s", cache_dir="test_cache")
        session = mock.Mock()
        face_recognizer.session = session

        empty = {
            "boxes": np.empty((0, 4), dtype=np.float32),
            "landmarks": np.empty((0, 5, 2), dtype=np.float32),
            "scores": np.empty(0, dtype=np.float32),
        }

        assert face_recognizer.predict(pil_image, empty, options=FaceRecognitionOptions()) == []
        session.run.assert_not_called()

    def test_recognition_batches_when_batch_size_is_set(
        self, pil_image: Image.Image, stub_session: Callable[..., mock.Mock], mocker: MockerFixture
    ) -> None:
        mocker.patch.object(FaceRecognizer, "load")
        face_recognizer = FaceRecognizer("buffalo_s", cache_dir="test_cache")

        num_faces = 5
        session = stub_session((1, 3, 112, 112), shapes=(Shape(batch=1), Shape(batch=2)))
        session.run.side_effect = lambda _, feed: [np.zeros((feed["input.1"].shape[0], 512), dtype=np.float32)]
        face_recognizer.session = session

        faces = {
            "boxes": np.random.rand(num_faces, 4).astype(np.float32),
            "landmarks": (np.random.rand(num_faces, 5, 2) * 100).astype(np.float32),
            "scores": np.array([0.67] * num_faces, dtype=np.float32),
        }
        assert len(face_recognizer.predict(pil_image, faces, options=FaceRecognitionOptions())) == num_faces
        assert session.run.call_count == 3  # 2 + 2 + 1
        assert [c.args[1]["input.1"].shape[0] for c in session.run.call_args_list] == [2, 2, 1]

    @pytest.mark.parametrize(
        ("provider", "shapes"),
        [
            ("CPUExecutionProvider", (Shape(batch=1),)),  # a row at a time
            ("CUDAExecutionProvider", (Shape(batch=1), Shape(batch=4))),  # the configured size, and one for the rest
        ],
    )
    def test_recognition_is_built_the_batches_it_asks_for(
        self, ort_session: mock.Mock, path: mock.Mock, mocker: MockerFixture, provider: str, shapes: tuple[Shape, ...]
    ) -> None:
        mocker.patch("immich_ml.models.base.InferenceModel.download")
        mocker.patch("immich_ml.sessions.ort.ort.get_available_providers", return_value=[provider])

        face_recognizer = FaceRecognizer("buffalo_s", cache_dir=path)
        face_recognizer.load()

        assert face_recognizer.session.shapes == shapes

    @pytest.mark.parametrize("model_format", [ModelFormat.RKNN, ModelFormat.ARMNN])
    def test_recognition_takes_the_batch_the_artifact_was_compiled_for(
        self,
        rknn_session: mock.Mock,
        ann_session: mock.Mock,
        path: mock.Mock,
        mocker: MockerFixture,
        model_format: ModelFormat,
    ) -> None:
        mocker.patch("immich_ml.models.base.InferenceModel.download")
        mocker.patch.object(settings, "max_batch_size", MaxBatchSize(facial_recognition=8))  # which cannot raise it
        rknn_session.return_value.inputs = [SimpleNamespace(name="image", shape=(1, 112, 112, 3))]

        face_recognizer = FaceRecognizer("buffalo_s", cache_dir=path, model_format=model_format)
        face_recognizer.load()

        assert face_recognizer.session.shapes == (Shape(batch=1),)

    def test_set_custom_max_batch_size(self, mocker: MockerFixture) -> None:
        mocker.patch.object(settings, "max_batch_size", MaxBatchSize(facial_recognition=2))

        recognizer = FaceRecognizer("buffalo_l", cache_dir="test_cache")

        assert recognizer.shape_policy.dims == (Shape(batch=1), Shape(batch=2))

    def test_ignore_other_custom_max_batch_size(self, mocker: MockerFixture) -> None:
        mocker.patch.object(settings, "max_batch_size", MaxBatchSize(ocr=2))

        recognizer = FaceRecognizer("buffalo_l", cache_dir="test_cache")

        assert recognizer.shape_policy.dims == (
            Shape(batch=1),
            Shape(batch=4),
        )  # another task's setting is not this one's


class TestOcr:
    @pytest.mark.parametrize("dtype", [np.float32, np.float16])  # a graph narrowed to half answers in it
    def test_det_min_score_is_per_request(
        self, path: mock.Mock, stub_session: Callable[..., mock.Mock], dtype: type[np.generic]
    ) -> None:
        text_detector = TextDetector("PP-OCRv5_mobile", cache_dir="test_cache")
        probs = np.zeros((1, 1, 64, 64), dtype=dtype)
        probs[..., 16:32, 8:56] = 0.6
        text_detector.session = stub_session((1, 3, 64, 64), outputs=[probs])
        image = Image.new("RGB", (64, 64))

        assert len(text_detector._predict(image, TextDetectionOptions(min_score=0.5))["boxes"]) == 1
        assert len(text_detector._predict(image, TextDetectionOptions(min_score=0.9))["boxes"]) == 0
        # the default must be unaffected by the request that just ran
        assert len(text_detector._predict(image, TextDetectionOptions())["boxes"]) == 1

    def test_fetches_the_older_exports_from_where_rapidocr_hosts_them(
        self, tmp_path: Path, snapshot_download: mock.Mock, mocker: MockerFixture
    ) -> None:
        fetch = mocker.patch("rapidocr.utils.download_file.DownloadFile.run")
        mocker.patch.object(settings, "model_revision", "main")

        TextRecognizer("EN__PP-OCRv5_mobile", cache_dir=tmp_path).download()

        fetched = fetch.call_args.args[0]
        assert fetched.file_url.endswith("/onnx/PP-OCRv5/rec/en_PP-OCRv5_rec_mobile.onnx")
        assert fetched.save_path == tmp_path / "recognition/model.onnx"
        TextDetector("PP-OCRv6_tiny", cache_dir=tmp_path).download()
        assert fetch.call_args.args[0].file_url.endswith("/onnx/PP-OCRv6/det/PP-OCRv6_det_tiny.onnx")
        snapshot_download.assert_not_called()

        mocker.patch.object(settings, "model_revision", "v2")
        TextDetector("PP-OCRv5_mobile", cache_dir=tmp_path).download()
        snapshot_download.assert_called_once()

    @pytest.mark.parametrize(("crop", "fed_width"), [(96, 224), (384, 480)])  # the floor, then a quarter past the text
    def test_rec_feeds_raw_rgb_padded_to_the_batch_width(
        self, path: mock.Mock, mocker: MockerFixture, stub_session: Callable[..., mock.Mock], crop: int, fed_width: int
    ) -> None:
        session = stub_session((1, 48, 224, 3), outputs=[np.zeros((1, 4, 8), np.float32)], normalizes_input=True)
        text_recognizer = loaded(TextRecognizer("PP-OCRv5_mobile", cache_dir=path), session, mocker)
        text_recognizer.decoder = mock.Mock()
        text_recognizer.decoder.return_value = (["hi"], np.array([0.95], dtype=np.float32))
        image = Image.new("RGB", (500, 100), (7, 8, 9))
        box = np.array([[[0, 0], [crop, 0], [crop, 48], [0, 48]]], dtype=np.float32)
        texts: Any = {"boxes": box, "scores": np.array([0.9], dtype=np.float32)}

        text_recognizer._predict(image, texts, TextRecognitionOptions())

        fed = session.run.call_args.args[1]["input.1"]
        assert fed.dtype == np.uint8 and fed.shape == (1, 48, fed_width, 3)
        assert fed[0, 0, 0].tolist() == [7, 8, 9]  # the crop, unnormalized
        assert fed[0, 0, -1].tolist() == [127, 127, 127]  # and the pad the batch was filled with

    def test_det_letterboxes_onto_the_canvas_the_session_takes(
        self, path: mock.Mock, stub_session: Callable[..., mock.Mock]
    ) -> None:
        text_detector = TextDetector("PP-OCRv5_mobile", max_resolution=64, cache_dir=path)
        text_detector.session = stub_session(
            (1, 64, 128, 3),
            outputs=[np.zeros((1, 64, 128), dtype=np.float32)],
            name="image",
            normalizes_input=True,
            shapes=(Shape(batch=1, height=64, width=128), Shape(batch=1, height=128, width=64)),
        )

        text_detector._predict(Image.new("RGB", (100, 100), (10, 20, 30)), TextDetectionOptions(max_resolution=64))

        fed = text_detector.session.run.call_args.args[1]["image"]
        assert fed.dtype == np.uint8 and fed.shape == (1, 64, 128, 3)  # the canvas costing it the least downscale
        assert fed[0, :, :64].all() and not fed[0, :, 64:].any()  # in the corner, with the rest left black
        # the legacy path swaps to BGR on the way in; the fused graph does its own
        assert fed[0, 0, 0].tolist() == [10, 20, 30]

    @pytest.mark.parametrize(("max_resolution", "label"), [(736, "res736"), (1000, "res1024"), (1080, "res1088")])
    def test_det_rounds_its_canvases_up_to_a_multiple_of_32(
        self, path: mock.Mock, max_resolution: int, label: str
    ) -> None:
        text_detector = TextDetector("PP-OCRv5_mobile", max_resolution=max_resolution, cache_dir=path)

        dims = [dim for shape in text_detector.shape_policy.dims for dim in (shape.height, shape.width)]
        assert dims and all(dim is not None and dim % 32 == 0 for dim in dims)  # the graph cannot take any other size
        assert text_detector.shape_policy.label == label  # up, so 1080 finds the res1088 binary RKNPU ships

    def test_det_resolutions_in_one_32_band_share_a_graph(self) -> None:
        graph = [TextDetector.graph(TextDetectionOptions(max_resolution=size)) for size in (1080, 1088, 1089)]

        assert graph[0] == graph[1]
        assert graph[1] != graph[2]  # the next band compiles canvases of its own

    def test_rec_runs_the_batch_at_a_compiled_width(
        self, path: mock.Mock, mocker: MockerFixture, stub_session: Callable[..., mock.Mock]
    ) -> None:
        session = stub_session(
            (1, 48, 400, 3),
            outputs=[np.zeros((1, 4, 8), np.float32)],
            normalizes_input=True,
            shapes=(Shape(batch=1, width=512), Shape(batch=1, width=400)),  # as a binary declares them, widest first
        )
        text_recognizer = loaded(TextRecognizer("PP-OCRv5_mobile", cache_dir=path), session, mocker)
        text_recognizer.decoder = mock.Mock()
        text_recognizer.decoder.return_value = (["hi"], np.array([0.95], dtype=np.float32))
        image = Image.new("RGB", (500, 100), (7, 8, 9))
        box = np.array([[[0, 0], [384, 0], [384, 48], [0, 48]]], dtype=np.float32)
        texts: Any = {"boxes": box, "scores": np.array([0.9], dtype=np.float32)}

        text_recognizer._predict(image, texts, TextRecognitionOptions())

        fed = session.run.call_args.args[1]["input.1"]
        assert fed.shape == (1, 48, 400, 3)  # 384 wide in its own right, run at the compiled width above it

    def test_rec_min_score_is_per_request(
        self, path: mock.Mock, mocker: MockerFixture, stub_session: Callable[..., mock.Mock]
    ) -> None:
        text_recognizer = loaded(
            TextRecognizer("PP-OCRv5_mobile", cache_dir="test_cache"),
            stub_session((1, 3, 48, 96), outputs=[np.zeros((1, 4, 8), dtype=np.float32)]),
            mocker,
        )
        text_recognizer.decoder = mock.Mock()
        text_recognizer.decoder.return_value = (["hello"], np.array([0.8], dtype=np.float32))
        mocker.patch.object(text_recognizer, "_crop", return_value=np.zeros((48, 96, 3), dtype=np.uint8))
        image = Image.new("RGB", (100, 50))
        box = np.array([[[0, 0], [96, 0], [96, 48], [0, 48]]], dtype=np.float32)

        def texts() -> Any:  # _predict normalizes the boxes in place, so each call needs its own
            return {"boxes": box.copy(), "scores": np.array([0.9], dtype=np.float32)}

        assert text_recognizer._predict(image, texts(), TextRecognitionOptions(min_score=0.7))["text"] == ["hello"]
        # the default (0.9) rejects a 0.8 score, and must be unaffected by the 0.7 request
        assert text_recognizer._predict(image, texts(), TextRecognitionOptions())["text"] == []

    def test_rec_decodes_the_half_precision_probabilities_a_host_decode_graph_emits(self) -> None:
        probs = np.zeros((1, 3, 4), dtype=np.float16)
        probs[0, 0, 2] = 0.75
        probs[0, 1, 3] = 2**-20  # subnormal in half precision, and still the likeliest class
        probs[0, 2, 1] = 0.5

        indices, picked = probabilities(probs)

        assert indices.tolist() == [[2, 3, 1]]
        assert picked.dtype == np.float32 and picked.tolist() == [[0.75, 2**-20, 0.5]]

    @pytest.mark.parametrize("dtype", [np.float32, np.float16])  # a binary hands back what the NPU computed in
    def test_rec_decodes_the_raw_logits_a_binary_emits(self, dtype: type[np.generic]) -> None:
        raw = np.full((1, 4, 1, 3), -5.0, dtype=dtype)  # steps, then a unit axis, then the classes
        raw[0, 0, 0, 2] = 5.0
        raw[0, 1, 0] = [-3.0, -1.0, -2.0]  # no logit above zero, which the half's bits order backwards
        raw[0, 2, 0] = [-3.0, -1.0, -2.0]  # a repeat, which the decode does not read
        raw[0, 3, 0] = [1.0, 1.0, 0.0]  # a tie goes to the first class, here the blank

        indices, confidence = logits(raw)

        assert indices.tolist() == [[2, 1, 1, 0]]
        assert np.allclose(confidence, [[1 / (1 + 2 * np.exp(-10)), 1 / (1 + np.exp(-1) + np.exp(-2)), 0, 0]])

    def test_rec_decodes_half_precision_logits_that_are_all_blank(self) -> None:
        raw = np.full((2, 3, 1, 3), -5.0, dtype=np.float16)
        raw[..., 0] = 5.0  # every step reads as the blank, so no character is kept

        indices, confidence = logits(raw)

        assert indices.tolist() == [[0, 0, 0], [0, 0, 0]]
        assert confidence.dtype == np.float32 and not confidence.any()

    def test_set_rec_set_default_max_batch_size(
        self, ort_session: mock.Mock, path: mock.Mock, mocker: MockerFixture
    ) -> None:
        mocker.patch("immich_ml.models.base.InferenceModel.download")

        text_recognizer = TextRecognizer("PP-OCRv5_mobile", cache_dir="test_cache")

        assert {shape.batch for shape in text_recognizer.shape_policy.dims} == {1, 6}

    def test_set_custom_max_batch_size(self, ort_session: mock.Mock, path: mock.Mock, mocker: MockerFixture) -> None:
        mocker.patch("immich_ml.models.base.InferenceModel.download")
        mocker.patch.object(settings, "max_batch_size", MaxBatchSize(ocr=4))

        text_recognizer = TextRecognizer("PP-OCRv5_mobile", cache_dir="test_cache")

        assert {shape.batch for shape in text_recognizer.shape_policy.dims} == {1, 4}

    def test_ignore_other_custom_max_batch_size(
        self, ort_session: mock.Mock, path: mock.Mock, mocker: MockerFixture
    ) -> None:
        mocker.patch("immich_ml.models.base.InferenceModel.download")
        mocker.patch.object(settings, "max_batch_size", MaxBatchSize(facial_recognition=3))

        text_recognizer = TextRecognizer("PP-OCRv5_mobile", cache_dir="test_cache")

        assert {shape.batch for shape in text_recognizer.shape_policy.dims} == {1, 6}


class TestDecodePil:
    @pytest.mark.parametrize(
        ("jxl", "pixel"),
        [
            pytest.param("ff0a4140240800010048004b188b1558bd86abff00a2f9e304806e5701", (200, 100, 100), id="srgb"),
            pytest.param("ff0a4140402637020800010048004b188b1558bd86abff00a2f9e304806e5701", (215, 93, 97), id="p3"),
            pytest.param(
                "ff0a41041090478f381c0000000002080001003c004b188b15805dd6ff0028529e9aa000", (187, 187, 187), id="pq"
            ),
            pytest.param(
                "ff0a410410906720d0630000000008080001003c004b188b15805dd6ff0028529e9aa000", (115, 115, 115), id="hlg"
            ),
        ],
    )
    def test_converts_to_srgb_once(self, jxl: str, pixel: tuple[int, int, int]) -> None:
        image = decode_pil(bytes.fromhex(jxl))

        assert image.getpixel((0, 0)) == pixel
        assert decode_pil(image) is image


def stub_model() -> mock.MagicMock:
    """A model class that makes mocks, where only what the cache does with its entries matters."""
    model = mock.MagicMock(sources=(ModelSource.INSIGHTFACE,))
    model.graph.return_value = None
    return model


def _graph_session(batches: tuple[int, ...] = (2, 1)) -> mock.Mock:
    """A stub session that is also its only graph, as upstream's `stub_session` fixture builds one. `batches` are
    the batch sizes a non-dynamic provider would admit."""
    session = mock.Mock()
    session.batches = batches
    session.for_shape.return_value = session
    return session


class TestPetDetectionModelSource:
    def test_resolves_rfdetr_models(self) -> None:
        assert get_model_source("rfdetr-nano") == ModelSource.RFDETR
        assert get_model_source("rfdetr-small") == ModelSource.RFDETR

    def test_yolo_names_are_no_longer_recognised(self) -> None:
        assert get_model_source("yolo11n") is None
        assert get_model_source("yolo11s") is None
        assert get_model_source("yolo11m") is None


class TestPetDetection:
    @staticmethod
    def _make_rfdetr_output(
        detections: list[tuple[float, float, float, float, int, float]],
        num_queries: int = 300,
    ) -> list[NDArray[np.float32]]:
        """Build mock RF-DETR outputs: dets (1, N, 4) + labels (1, N, 91).

        Each detection is (cx, cy, w, h, class_id, probability), with the box
        normalised to [0, 1] and the probability given post-sigmoid. Logits are
        back-computed so the detector's own sigmoid recovers the probability.
        """
        dets = np.zeros((1, num_queries, 4), dtype=np.float32)
        # -30 -> sigmoid ~= 1e-13, i.e. "off" without risking overflow warnings.
        logits = np.full((1, num_queries, 91), -30.0, dtype=np.float32)
        for i, (cx, cy, w, h, class_id, prob) in enumerate(detections):
            dets[0, i] = (cx, cy, w, h)
            prob = min(max(prob, 1e-6), 1 - 1e-6)
            logits[0, i, class_id] = float(np.log(prob / (1 - prob)))
        return [dets, logits]

    @staticmethod
    def _detector(mocker: MockerFixture, input_size: int = 384) -> PetDetector:
        mocker.patch.object(PetDetector, "load")
        detector = PetDetector("rfdetr-nano", cache_dir="test_cache")
        session = _graph_session()
        model_input = mock.Mock()
        model_input.name = "input"
        model_input.shape = [1, 3, input_size, input_size]
        session.get_inputs.return_value = [model_input]
        detector.session = session
        detector._input_name = "input"
        detector._input_size = input_size
        return detector

    # ---- preprocessing (spec #1-#6) ----

    def test_feeds_rgb_not_bgr(self, mocker: MockerFixture) -> None:
        """Spec #1. The original defect: a red image must arrive red, not blue."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([])

        red = Image.new("RGB", (64, 48), (255, 0, 0))
        detector.predict(red, options=PetDetectionOptions())

        blob = cast(mock.Mock, detector.session).run.call_args[0][1]["input"]
        # After ImageNet normalisation the red channel is the largest of the three.
        assert blob[0, 0].mean() > blob[0, 1].mean()
        assert blob[0, 0].mean() > blob[0, 2].mean()

    def test_preprocess_honours_input_size(self, mocker: MockerFixture) -> None:
        """Spec #2, consumer half: the blob matches the configured size."""
        for size in (384, 512):
            detector = self._detector(mocker, input_size=size)
            cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([])
            detector.predict(Image.new("RGB", (100, 200), (10, 20, 30)), options=PetDetectionOptions())
            blob = cast(mock.Mock, detector.session).run.call_args[0][1]["input"]
            assert blob.shape == (1, 3, size, size)

    def test_load_reads_input_size_from_session(self, mocker: MockerFixture) -> None:
        """Spec #2, producer half: _load must take the size from the ONNX signature.

        Without this, the consumer test above would still pass against a
        hardcoded 384 and rfdetr-small would silently run at the wrong size.
        """
        for size in (384, 512):
            detector = PetDetector("rfdetr-small", cache_dir="test_cache")
            session = _graph_session()
            model_input = mock.Mock()
            model_input.name = "input"
            model_input.shape = [1, 3, size, size]
            session.get_inputs.return_value = [model_input]
            mocker.patch.object(PetDetector, "_make_session", return_value=session)
            mocker.patch.object(PetDetector, "model_path", Path("unused.onnx"))

            detector._load()

            assert detector._input_size == size
            assert detector._input_name == "input"

    def test_applies_imagenet_normalisation(self, mocker: MockerFixture) -> None:
        """Spec #3. Scale to [0,1], then (v - mean) / std."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([])

        detector.predict(Image.new("RGB", (32, 32), (255, 255, 255)), options=PetDetectionOptions())

        blob = cast(mock.Mock, detector.session).run.call_args[0][1]["input"]
        expected = [(1.0 - 0.485) / 0.229, (1.0 - 0.456) / 0.224, (1.0 - 0.406) / 0.225]
        for channel, value in enumerate(expected):
            assert blob[0, channel].mean() == pytest.approx(value, abs=1e-4)

    def test_blob_is_nchw_float32(self, mocker: MockerFixture) -> None:
        """Spec #4."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([])
        detector.predict(Image.new("RGB", (64, 48), (128, 128, 128)), options=PetDetectionOptions())
        blob = cast(mock.Mock, detector.session).run.call_args[0][1]["input"]
        assert blob.dtype == np.float32
        assert blob.shape == (1, 3, 384, 384)

    def test_does_not_letterbox(self, mocker: MockerFixture) -> None:
        """Spec #5. A letterboxed 2:1 image would carry a grey 114 band; RF-DETR stretches."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([])

        detector.predict(Image.new("RGB", (200, 100), (255, 255, 255)), options=PetDetectionOptions())

        blob = cast(mock.Mock, detector.session).run.call_args[0][1]["input"]
        padded = (114 / 255.0 - 0.485) / 0.229
        assert not np.any(np.isclose(blob[0, 0], padded, atol=1e-3))

    def test_converts_non_rgb_input(self, mocker: MockerFixture) -> None:
        """Spec #6. Greyscale and palette images are converted, not rejected."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([])

        for mode in ("L", "P"):
            detector.predict(Image.new(mode, (32, 32)), options=PetDetectionOptions())
            blob = cast(mock.Mock, detector.session).run.call_args[0][1]["input"]
            assert blob.shape == (1, 3, 384, 384)

    # ---- postprocessing (spec #7-#17) ----

    def test_applies_sigmoid_to_logits(self, mocker: MockerFixture) -> None:
        """Spec #7. A raw logit of 0 is probability 0.5."""
        detector = self._detector(mocker)
        dets = np.zeros((1, 300, 4), dtype=np.float32)
        logits = np.full((1, 300, 91), -30.0, dtype=np.float32)
        dets[0, 0] = (0.5, 0.5, 0.2, 0.2)
        logits[0, 0, 18] = 0.0
        cast(mock.Mock, detector.session).run.return_value = [dets, logits]

        results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions(min_score=0.4))

        assert len(results) == 1
        assert results[0]["score"] == pytest.approx(0.5, abs=1e-4)

    def test_maps_pet_labels(self, mocker: MockerFixture) -> None:
        """Spec #8. 91-class ids, not YOLO's 80-class space."""
        expected = {17: "cat", 18: "dog"}
        for class_id, label in expected.items():
            detector = self._detector(mocker)
            cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output(
                [(0.5, 0.5, 0.2, 0.2, class_id, 0.9)]
            )
            results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())
            assert len(results) == 1
            assert results[0]["label"] == label

    def test_excludes_non_pet_domestic_classes(self, mocker: MockerFixture) -> None:
        """bird/horse/sheep/cow are scored but never emitted — only cats and dogs are pets."""
        for class_id in (16, 19, 20, 21):
            detector = self._detector(mocker)
            cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output(
                [(0.5, 0.5, 0.2, 0.2, class_id, 0.99)]
            )
            results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())
            assert results == []

    def test_non_pet_animal_is_dropped_not_relabelled(self, mocker: MockerFixture) -> None:
        """A horse must stay scored so it wins its own argmax and is dropped.

        Removing horse from the scoring subspace instead would make this query surface as a
        0.40 dog, filing horses and cows under the dog entry rather than discarding them.
        """
        detector = self._detector(mocker)
        dets = np.zeros((1, 300, 4), dtype=np.float32)
        logits = np.full((1, 300, 91), -30.0, dtype=np.float32)
        dets[0, 0] = (0.5, 0.5, 0.2, 0.2)
        logits[0, 0, 19] = float(np.log(0.99 / 0.01))  # horse
        logits[0, 0, 18] = float(np.log(0.40 / 0.60))  # dog
        cast(mock.Mock, detector.session).run.return_value = [dets, logits]

        results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())

        assert results == []

    def test_excludes_safari_classes(self, mocker: MockerFixture) -> None:
        """Spec #9. elephant/bear/zebra/giraffe at 0.99 emit nothing — the reported bug."""
        for class_id in (22, 23, 24, 25):
            detector = self._detector(mocker)
            cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output(
                [(0.5, 0.5, 0.2, 0.2, class_id, 0.99)]
            )
            results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())
            assert results == []

    def test_excludes_non_animal_classes(self, mocker: MockerFixture) -> None:
        """Spec #10. person=1, car=3."""
        for class_id in (1, 3):
            detector = self._detector(mocker)
            cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output(
                [(0.5, 0.5, 0.2, 0.2, class_id, 0.99)]
            )
            results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())
            assert results == []

    def test_score_is_max_over_domestic_subspace(self, mocker: MockerFixture) -> None:
        """Spec #11. A query scoring bear 0.99 / dog 0.60 reports dog at 0.60."""
        detector = self._detector(mocker)
        dets = np.zeros((1, 300, 4), dtype=np.float32)
        logits = np.full((1, 300, 91), -30.0, dtype=np.float32)
        dets[0, 0] = (0.5, 0.5, 0.2, 0.2)
        logits[0, 0, 23] = float(np.log(0.99 / 0.01))  # bear
        logits[0, 0, 18] = float(np.log(0.60 / 0.40))  # dog
        cast(mock.Mock, detector.session).run.return_value = [dets, logits]

        results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())

        assert len(results) == 1
        assert results[0]["label"] == "dog"
        assert results[0]["score"] == pytest.approx(0.60, abs=1e-3)

    def test_converts_boxes_to_pixels(self, mocker: MockerFixture) -> None:
        """Spec #12. Normalised cxcywh -> pixel xyxy against ORIGINAL dimensions."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([(0.5, 0.5, 0.4, 0.2, 18, 0.9)])

        results = detector.predict(Image.new("RGB", (200, 100), (0, 0, 0)), options=PetDetectionOptions())

        box = results[0]["boundingBox"]
        assert box == {"x1": 60, "y1": 40, "x2": 140, "y2": 60}
        assert all(isinstance(v, int) for v in box.values())

    def test_clips_boxes_to_image_bounds(self, mocker: MockerFixture) -> None:
        """Spec #13. A box overhanging the edge is clipped, not emitted negative."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([(0.1, 0.1, 0.6, 0.6, 18, 0.9)])

        results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())

        box = results[0]["boundingBox"]
        assert box["x1"] == 0
        assert box["y1"] == 0
        assert box["x2"] <= 100
        assert box["y2"] <= 100

    def test_honours_min_score(self, mocker: MockerFixture) -> None:
        """Spec #14. Just below is dropped, just above is kept."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([(0.5, 0.5, 0.2, 0.2, 18, 0.49)])
        assert (
            detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions(min_score=0.5)) == []
        )

        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([(0.5, 0.5, 0.2, 0.2, 18, 0.51)])
        assert (
            len(detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions(min_score=0.5)))
            == 1
        )

    def test_resolves_outputs_by_shape_not_order(self, mocker: MockerFixture) -> None:
        """Spec #15. Export order is not guaranteed; identify by trailing dimension."""
        detector = self._detector(mocker)
        dets, logits = self._make_rfdetr_output([(0.5, 0.5, 0.2, 0.2, 17, 0.9)])
        cast(mock.Mock, detector.session).run.return_value = [logits, dets]  # swapped

        results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())

        assert len(results) == 1
        assert results[0]["label"] == "cat"

    def test_returns_multiple_detections(self, mocker: MockerFixture) -> None:
        """Spec #16."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output(
            [
                (0.25, 0.25, 0.2, 0.2, 18, 0.9),
                (0.75, 0.75, 0.2, 0.2, 17, 0.8),
            ]
        )

        results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())

        assert len(results) == 2
        assert {r["label"] for r in results} == {"dog", "cat"}

    def test_returns_empty_list_when_nothing_passes(self, mocker: MockerFixture) -> None:
        """Spec #17. Empty is a list, not an error."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([])
        assert detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions()) == []

    # ---- edge cases (spec #18-#25) ----

    def test_degenerate_box_does_not_raise(self, mocker: MockerFixture) -> None:
        """Spec #18. Zero width/height."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([(0.5, 0.5, 0.0, 0.0, 18, 0.9)])
        results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())
        assert isinstance(results, list)

    def test_box_fully_outside_is_dropped(self, mocker: MockerFixture) -> None:
        """Spec #19. Clipping leaves zero area, so it must not be emitted."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([(1.8, 1.8, 0.2, 0.2, 18, 0.9)])
        assert detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions()) == []

    def test_extreme_aspect_ratio(self, mocker: MockerFixture) -> None:
        """Spec #20."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([(0.5, 0.5, 0.1, 0.5, 18, 0.9)])
        results = detector.predict(Image.new("RGB", (4000, 100), (0, 0, 0)), options=PetDetectionOptions())
        box = results[0]["boundingBox"]
        assert box["x1"] == 1800 and box["x2"] == 2200
        assert box["y1"] == 25 and box["y2"] == 75

    def test_tiny_image(self, mocker: MockerFixture) -> None:
        """Spec #21."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([(0.5, 0.5, 0.5, 0.5, 18, 0.9)])
        results = detector.predict(Image.new("RGB", (10, 10), (0, 0, 0)), options=PetDetectionOptions())
        assert isinstance(results, list)

    def test_all_queries_above_threshold(self, mocker: MockerFixture) -> None:
        """Spec #22. The 300-query maximum."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output(
            [(0.5, 0.5, 0.1, 0.1, 18, 0.9)] * 300
        )
        results = detector.predict(Image.new("RGB", (100, 100), (0, 0, 0)), options=PetDetectionOptions())
        assert len(results) == 300

    def test_min_score_follows_each_request(self, mocker: MockerFixture) -> None:
        """Spec #23. The model cache hands every request the instance the first one built, so a threshold the
        admin changes afterwards must come from the request itself, never from construction."""
        detector = self._detector(mocker)
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output([(0.5, 0.5, 0.2, 0.2, 18, 0.5)])

        assert detector.predict(Image.new("RGB", (100, 100)), options=PetDetectionOptions(min_score=0.6)) == []
        assert len(detector.predict(Image.new("RGB", (100, 100)), options=PetDetectionOptions(min_score=0.3))) == 1

    def test_min_score_from_request(self) -> None:
        """Spec #23, wire form: the server sends `minScore`, which must reach the detector as its options."""
        request = {"pet-detection": {"detection": {"modelName": "rfdetr-nano", "options": {"minScore": 0.8}}}}
        (entry,) = ml_main.PIPELINE_REQUEST.validate_json(orjson.dumps(request)).entries()
        assert entry.model is PetDetector
        assert entry.options == PetDetectionOptions(min_score=0.8)

    def test_detector_clamps_boxes_to_image_bounds(self, mocker: MockerFixture) -> None:
        """RF-DETR emits normalised centre/size; a query straddling the edge must not escape it."""
        detector = self._detector(mocker)
        # Boxes wider than the frame and centred on the edges: unclamped these produce negative
        # corners and corners past (600, 800).
        cast(mock.Mock, detector.session).run.return_value = self._make_rfdetr_output(
            [
                (0.95, 0.95, 0.5, 0.5, 18, 0.9),  # dog, overflows bottom-right
                (0.05, 0.05, 0.5, 0.5, 17, 0.85),  # cat, overflows top-left
            ]
        )

        results = detector.predict(Image.new("RGB", (600, 800)), options=PetDetectionOptions(min_score=0.5))

        assert len(results) == 2
        for detection in results:
            box = detection["boundingBox"]
            assert 0 <= box["x1"] <= box["x2"] <= 600
            assert 0 <= box["y1"] <= box["y2"] <= 800

    def test_model_path_prefers_standard_then_legacy(self, mocker: MockerFixture) -> None:
        """Spec #24."""
        mocker.patch.object(PetDetector, "load")
        detector = PetDetector("rfdetr-nano", cache_dir="test_cache")

        mocker.patch.object(Path, "is_file", return_value=True)
        assert detector.model_path.name == "model.onnx"

    def test_download_targets_expected_repo(self, mocker: MockerFixture) -> None:
        """Spec #25. Goes through `download()`, the entry point `load()` uses, so an override the base class
        stops calling fails here."""
        mocker.patch.object(settings, "model_revision", "v2")  # upstream's revisions do not exist in our org
        detector = PetDetector("rfdetr-nano", cache_dir="test_cache")
        mocker.patch.object(PetDetector, "cached", new_callable=mock.PropertyMock, side_effect=[False, True])
        snapshot_download = mocker.patch("immich_ml.models.gallery_hosted.snapshot_download")

        detector.download()

        snapshot_download.assert_called_once_with(
            "open-noodle/rfdetr-nano",
            cache_dir=detector.cache_dir,
            local_dir=detector.cache_dir,
            ignore_patterns=["*.armnn", "*.rknn"],
        )

    def test_default_cache_dir_ignores_model_revision(self, mocker: MockerFixture) -> None:
        mocker.patch.object(settings, "model_revision", "v2")
        detector = PetDetector("rfdetr-nano")

        assert detector.cache_dir == settings.cache_folder / "pet-detection" / "rfdetr-nano"

    def test_download_raises_when_the_format_is_missing(self, mocker: MockerFixture) -> None:
        """A repository with nothing in this format must raise, which is what sends a model back to ONNX."""
        detector = PetDetector("rfdetr-nano", cache_dir="test_cache", model_format=ModelFormat.RKNN)
        mocker.patch.object(PetDetector, "cached", new_callable=mock.PropertyMock, return_value=False)
        mocker.patch("immich_ml.models.gallery_hosted.snapshot_download")

        with pytest.raises(FileNotFoundError):
            detector.download()

    def test_legacy_model_path_is_onnx_only(self, mocker: MockerFixture) -> None:
        detector = PetDetector("rfdetr-nano", cache_dir="test_cache", model_format=ModelFormat.RKNN)
        # only the legacy ONNX file exists: an unguarded fallback would hand RKNN an .onnx path
        mocker.patch.object(Path, "is_file", autospec=True, side_effect=lambda path: path.suffix == ".onnx")

        assert detector.model_path.suffix == ".rknn"


class TestDepthEstimation:
    @staticmethod
    def _estimator(
        mocker: MockerFixture, *, cpu_only: bool = True, shapes: tuple[Shape, ...] = (Shape(batch=1),)
    ) -> DepthEstimator:
        mocker.patch("immich_ml.models.depth_estimation.depth._cpu_only", return_value=cpu_only)
        mocker.patch.object(DepthEstimator, "load")
        estimator = DepthEstimator("depth-anything-v2-small", cache_dir="test_cache")
        session = _graph_session()
        session.shapes = shapes
        model_input = mock.Mock()
        model_input.name = "pixel_values"
        session.get_inputs.return_value = [model_input]
        estimator.session = session
        return estimator

    @staticmethod
    def _disc(height: int, width: int, radius: float, blur: int = 0) -> NDArray[np.float32]:
        """A near disc (disparity 1) in front of a far plane (0.1): one subject with a sharp outline."""
        ys, xs = np.mgrid[0:height, 0:width]
        disc = np.where((ys - height / 2) ** 2 + (xs - width / 2) ** 2 <= radius**2, 1.0, 0.1).astype(np.float32)
        return cv2.GaussianBlur(disc, (0, 0), blur).astype(np.float32) if blur else disc

    def test_resolves_supported_models(self) -> None:
        for name in ("depth-anything-v2-small", "distill-any-depth-small", "distill-any-depth-large"):
            assert get_model_source(name) == ModelSource.DEPTH_ANYTHING

    def test_pipeline_resolves_depth_estimator(self) -> None:
        request = {"depth-estimation": {"depth": {"modelName": "distill-any-depth-large"}}}
        (entry,) = ml_main.PIPELINE_REQUEST.validate_json(orjson.dumps(request)).entries()
        assert entry.model is DepthEstimator
        assert entry.options == DepthEstimationOptions()

    def test_pipeline_rejects_a_model_from_another_source(self) -> None:
        request = {"depth-estimation": {"depth": {"modelName": "rfdetr-nano"}}}
        with pytest.raises(HTTPException) as e:
            ml_main.get_entries(orjson.dumps(request).decode())
        assert e.value.status_code == 422

    @pytest.mark.parametrize(
        ("size", "expected"),
        [
            ((4032, 3024), (518, 686)),  # 4:3 landscape keeps its own aspect
            ((3024, 4032), (686, 518)),
            ((1920, 1080), (518, 924)),
            ((8000, 1000), (518, 2240)),  # a panorama is capped at the export's 160 patches
        ],
    )
    def test_cpu_input_keeps_the_photo_aspect(
        self, mocker: MockerFixture, size: tuple[int, int], expected: tuple[int, int]
    ) -> None:
        estimator = self._estimator(mocker)
        assert estimator._input_size(size[1], size[0]) == expected

    @pytest.mark.parametrize(
        ("size", "expected"),
        [
            ((1000, 1000), (518, 518)),
            ((4032, 3024), (518, 686)),
            ((3024, 4032), (686, 518)),
            ((3000, 2000), (518, 770)),
            ((1080, 1920), (924, 518)),
            ((8000, 1000), (518, 924)),  # nothing wider is compiled, so a panorama takes the widest canvas
        ],
    )
    def test_static_input_snaps_to_the_nearest_canvas(
        self, mocker: MockerFixture, size: tuple[int, int], expected: tuple[int, int]
    ) -> None:
        estimator = self._estimator(mocker, cpu_only=False, shapes=CANVASES)
        assert estimator._input_size(size[1], size[0]) == expected

    def test_canvases_are_whole_patches(self) -> None:
        for shape in CANVASES:
            assert shape.height is not None and shape.width is not None
            assert shape.height % 14 == 0 and shape.width % 14 == 0
            assert min(shape.height, shape.width) == 518

    def test_predict_feeds_normalised_rgb_and_encodes_the_map(self, mocker: MockerFixture) -> None:
        estimator = self._estimator(mocker)
        graph = cast(mock.Mock, estimator.session)
        graph.run.return_value = [self._disc(518, 686, 150)[None] * 7.3 + 2.0]  # any scale and shift

        result = estimator.predict(Image.new("RGB", (4032, 3024), (255, 0, 0)), options=DepthEstimationOptions())

        feed = graph.run.call_args.args[1]["pixel_values"]
        assert feed.shape == (1, 3, 518, 686)
        assert feed.dtype == np.float32
        assert np.allclose(feed[0, 0], (1 - 0.485) / 0.229, atol=1e-4)  # red arrives in the first plane
        assert np.allclose(feed[0, 2], (0 - 0.406) / 0.225, atol=1e-4)
        assert (result["width"], result["height"]) == (686, 518)
        depth = cv2.imdecode(np.frombuffer(base64.b64decode(result["depth"]), np.uint8), cv2.IMREAD_UNCHANGED)
        assert depth is not None
        assert depth.shape == (518, 686) and depth.dtype == np.uint8
        assert depth[259, 343] == 255 and depth[5, 5] == 0  # near is bright, whatever the model's scale

    def test_predict_converts_non_rgb_input(self, mocker: MockerFixture) -> None:
        estimator = self._estimator(mocker)
        cast(mock.Mock, estimator.session).run.return_value = [self._disc(518, 518, 100)[None]]

        result = estimator.predict(Image.new("L", (800, 800), 128), options=DepthEstimationOptions())

        assert (result["width"], result["height"]) == (518, 518)

    def test_sharp_subject_scores_high(self) -> None:
        metrics = DepthEstimator.metrics(self._disc(518, 686, 150))

        assert metrics["boundarySharpness"] > 0.1
        assert metrics["foregroundRatio"] == pytest.approx(np.pi * 150**2 / (518 * 686), rel=0.05)
        assert metrics["focus"] == pytest.approx(1.0)

    @pytest.mark.parametrize(
        "disparity",
        [
            np.tile(np.linspace(0, 1, 518, dtype=np.float32)[:, None], (1, 686)),  # a ground plane
            np.zeros((518, 686), np.float32),  # nothing at all
        ],
    )
    def test_flat_scenes_score_low(self, disparity: NDArray[np.float32]) -> None:
        metrics = DepthEstimator.metrics(disparity)

        assert metrics["boundarySharpness"] < 0.01
        assert metrics["edgeDensity"] < 0.001

    def test_soft_blob_scores_low(self) -> None:
        """A screenshot's depth is a soft blur; normalising it must not make it look like a subject."""
        metrics = DepthEstimator.metrics(DepthEstimator._normalise(self._disc(518, 686, 150, blur=40)))

        assert metrics["boundarySharpness"] < 0.03
        assert metrics["edgeDensity"] < 0.02

    def test_cpu_loads_and_downloads_only_the_int8_copy(self, mocker: MockerFixture) -> None:
        estimator = self._estimator(mocker, cpu_only=True)

        assert estimator.model_path == estimator.model_dir / "model_int8.onnx"
        assert estimator.ignore_patterns == ["*.armnn", "*.rknn", "*/model.onnx"]

    def test_accelerators_load_and_download_only_fp32(self, mocker: MockerFixture) -> None:
        estimator = self._estimator(mocker, cpu_only=False)

        assert estimator.model_path == estimator.model_dir / "model.onnx"
        assert estimator.ignore_patterns == ["*.armnn", "*.rknn", "*/model_int8.onnx"]

    def test_large_model_runs_fp32_even_on_cpu(self, mocker: MockerFixture) -> None:
        """int8 kept only 85% of the large model's Spatial Scene decisions, so it never loads."""
        mocker.patch("immich_ml.models.depth_estimation.depth._cpu_only", return_value=True)
        mocker.patch.object(DepthEstimator, "load")
        estimator = DepthEstimator("distill-any-depth-large", cache_dir="test_cache")

        assert estimator.model_path == estimator.model_dir / "model.onnx"
        assert estimator.ignore_patterns == ["*.armnn", "*.rknn", "*/model_int8.onnx"]

    def test_download_targets_expected_repo(self, mocker: MockerFixture) -> None:
        mocker.patch("immich_ml.models.depth_estimation.depth._cpu_only", return_value=True)
        estimator = DepthEstimator("distill-any-depth-small", cache_dir="test_cache")
        mocker.patch.object(DepthEstimator, "cached", new_callable=mock.PropertyMock, side_effect=[False, True])
        snapshot_download = mocker.patch("immich_ml.models.gallery_hosted.snapshot_download")

        estimator.download()

        snapshot_download.assert_called_once_with(
            "open-noodle/distill-any-depth-small",
            cache_dir=estimator.cache_dir,
            local_dir=estimator.cache_dir,
            ignore_patterns=["*.armnn", "*.rknn", "*/model.onnx"],
        )

    def test_default_cache_dir(self, mocker: MockerFixture) -> None:
        mocker.patch.object(settings, "model_revision", "v2")
        estimator = DepthEstimator("depth-anything-v2-small")

        assert estimator.cache_dir == settings.cache_folder / "depth-estimation" / "depth-anything-v2-small"


class TestPetRecognition:
    @staticmethod
    def _pets() -> PetDetectionOutput:
        return [
            {"boundingBox": {"x1": 0, "y1": 0, "x2": 10, "y2": 10}, "score": 0.9, "label": "dog"},
            {"boundingBox": {"x1": 20, "y1": 20, "x2": 40, "y2": 40}, "score": 0.8, "label": "cat"},
        ]

    def test_recognizer_returns_one_embedding_per_pet(self, pil_image: Image.Image, mocker: MockerFixture) -> None:
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.session = _graph_session()
        recognizer._input_name = "input"
        recognizer.session.run.return_value = [np.random.rand(2, 512).astype(np.float32)]
        pets = self._pets()

        results = recognizer.predict(pil_image, pets, options=PetRecognitionOptions())

        assert isinstance(results, list)
        assert len(results) == 2
        for pet, result in zip(pets, results):
            assert result["boundingBox"] == pet["boundingBox"]
            assert result["score"] == pet["score"]
            assert result["label"] == pet["label"]
            embedding_str = result.get("embedding")
            assert isinstance(embedding_str, str)
            embedding = orjson.loads(embedding_str)
            assert isinstance(embedding, list)
            assert len(embedding) == 512

    def test_recognizer_returns_empty_for_no_pets(self, pil_image: Image.Image, mocker: MockerFixture) -> None:
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.session = _graph_session()
        recognizer._input_name = "input"

        results = recognizer.predict(pil_image, [], options=PetRecognitionOptions())

        assert results == []
        recognizer.session.run.assert_not_called()

    def test_recognizer_preprocesses_rgb_imagenet_224(self, mocker: MockerFixture) -> None:
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.session = _graph_session()
        recognizer._input_name = "input"
        recognizer.session.run.return_value = [np.random.rand(1, 512).astype(np.float32)]

        # R=200, G=100, B=10. A B/R mix-up would swap the first and last channels.
        image = Image.new("RGB", (50, 50), (200, 100, 10))
        pets: PetDetectionOutput = [
            {"boundingBox": {"x1": 0, "y1": 0, "x2": 50, "y2": 50}, "score": 0.9, "label": "dog"},
        ]

        recognizer.predict(image, pets, options=PetRecognitionOptions())

        call_kwargs = recognizer.session.run.call_args[0][1]
        blob = call_kwargs[recognizer._input_name]
        assert blob.shape == (1, 3, 224, 224)
        assert blob.dtype == np.float32

        mean = [0.485, 0.456, 0.406]
        std = [0.229, 0.224, 0.225]
        expected_r = (200 / 255 - mean[0]) / std[0]
        expected_g = (100 / 255 - mean[1]) / std[1]
        expected_b = (10 / 255 - mean[2]) / std[2]

        assert blob[0, 0, 0, 0] == pytest.approx(expected_r, abs=1e-4)
        assert blob[0, 1, 0, 0] == pytest.approx(expected_g, abs=1e-4)
        assert blob[0, 2, 0, 0] == pytest.approx(expected_b, abs=1e-4)

    def test_recognizer_crops_each_bounding_box(self, mocker: MockerFixture) -> None:
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.session = _graph_session()
        recognizer._input_name = "input"
        recognizer.session.run.return_value = [np.random.rand(2, 512).astype(np.float32)]

        image = np.zeros((100, 100, 3), dtype=np.uint8)
        image[0:50, 0:50] = (0, 0, 255)  # region A: pure blue (arrays are RGB, as decode_pil reads them)
        image[50:100, 50:100] = (255, 0, 0)  # region B: pure red
        pets: PetDetectionOutput = [
            {"boundingBox": {"x1": 0, "y1": 0, "x2": 50, "y2": 50}, "score": 0.9, "label": "dog"},
            {"boundingBox": {"x1": 50, "y1": 50, "x2": 100, "y2": 100}, "score": 0.8, "label": "cat"},
        ]

        recognizer.predict(image, pets, options=PetRecognitionOptions())

        blob = recognizer.session.run.call_args[0][1][recognizer._input_name]
        assert blob.shape == (2, 3, 224, 224)
        assert not np.allclose(blob[0], blob[1])

        mean = [0.485, 0.456, 0.406]
        std = [0.229, 0.224, 0.225]
        # region A is pure blue: R and G are 0, B is 255
        assert blob[0, 0, 0, 0] == pytest.approx((0 / 255 - mean[0]) / std[0], abs=1e-4)
        assert blob[0, 2, 0, 0] == pytest.approx((255 / 255 - mean[2]) / std[2], abs=1e-4)
        # region B is pure red: R is 255, G and B are 0
        assert blob[1, 0, 0, 0] == pytest.approx((255 / 255 - mean[0]) / std[0], abs=1e-4)
        assert blob[1, 2, 0, 0] == pytest.approx((0 / 255 - mean[2]) / std[2], abs=1e-4)

    def test_recognizer_clamps_out_of_bounds_boxes(self, mocker: MockerFixture) -> None:
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.session = _graph_session()
        recognizer._input_name = "input"
        recognizer.session.run.return_value = [np.random.rand(1, 512).astype(np.float32)]

        # The crop shape is the load-bearing assertion, not "an embedding came back": numpy reads a
        # negative slice bound from the END of the axis, so an unclamped image[-10:1000, -20:1000]
        # still yields a non-empty (10, 20) crop and still embeds — just of the wrong region.
        mock_resize = mocker.patch(
            "immich_ml.models.pet_recognition.recognition.cv2.resize",
            return_value=np.zeros((224, 224, 3), dtype=np.uint8),
        )

        image = np.zeros((50, 50, 3), dtype=np.uint8)
        pets: PetDetectionOutput = [
            {"boundingBox": {"x1": -20, "y1": -10, "x2": 1000, "y2": 1000}, "score": 0.9, "label": "dog"},
        ]

        results = recognizer.predict(image, pets, options=PetRecognitionOptions())

        assert mock_resize.call_count == 1
        assert mock_resize.call_args_list[0].args[0].shape == (50, 50, 3)

        assert len(results) == 1
        embedding_str = results[0].get("embedding")
        assert isinstance(embedding_str, str)
        embedding = orjson.loads(embedding_str)
        assert len(embedding) == 512

    def test_recognizer_skips_degenerate_box_but_recognizes_valid_sibling(self, mocker: MockerFixture) -> None:
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.session = _graph_session()
        recognizer._input_name = "input"
        # only the valid sibling box is ever sent to the model -> one embedding row
        recognizer.session.run.return_value = [np.random.rand(1, 512).astype(np.float32)]

        image = np.zeros((50, 50, 3), dtype=np.uint8)
        pets: PetDetectionOutput = [
            {"boundingBox": {"x1": 10, "y1": 10, "x2": 10, "y2": 10}, "score": 0.9, "label": "cat"},
            {"boundingBox": {"x1": 0, "y1": 0, "x2": 50, "y2": 50}, "score": 0.8, "label": "dog"},
        ]

        results = recognizer.predict(image, pets, options=PetRecognitionOptions())

        assert len(results) == 2
        degenerate_result, valid_result = results
        assert degenerate_result["boundingBox"] == pets[0]["boundingBox"]
        assert degenerate_result["label"] == "cat"
        assert "embedding" not in degenerate_result

        assert valid_result["label"] == "dog"
        embedding_str = valid_result.get("embedding")
        assert isinstance(embedding_str, str)
        embedding = orjson.loads(embedding_str)
        assert len(embedding) == 512

    def test_recognizer_skips_fully_out_of_bounds_box(self, mocker: MockerFixture) -> None:
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.session = _graph_session()
        recognizer._input_name = "input"

        image = np.zeros((50, 50, 3), dtype=np.uint8)
        pets: PetDetectionOutput = [
            {"boundingBox": {"x1": 1000, "y1": 1000, "x2": 1010, "y2": 1010}, "score": 0.9, "label": "dog"},
        ]

        results = recognizer.predict(image, pets, options=PetRecognitionOptions())

        assert len(results) == 1
        assert "embedding" not in results[0]
        recognizer.session.run.assert_not_called()

    def test_recognizer_uses_area_interpolation_downscaling_and_linear_upscaling(self, mocker: MockerFixture) -> None:
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.session = _graph_session()
        recognizer._input_name = "input"
        recognizer.session.run.return_value = [np.random.rand(2, 512).astype(np.float32)]

        mock_resize = mocker.patch(
            "immich_ml.models.pet_recognition.recognition.cv2.resize",
            return_value=np.zeros((224, 224, 3), dtype=np.uint8),
        )

        image = np.zeros((500, 500, 3), dtype=np.uint8)
        pets: PetDetectionOutput = [
            # 400x400 crop: larger than 224x224 by area -> downscale -> INTER_AREA
            {"boundingBox": {"x1": 0, "y1": 0, "x2": 400, "y2": 400}, "score": 0.9, "label": "dog"},
            # 100x100 crop: smaller than 224x224 by area -> upscale -> INTER_LINEAR
            {"boundingBox": {"x1": 400, "y1": 400, "x2": 500, "y2": 500}, "score": 0.8, "label": "cat"},
        ]

        recognizer.predict(image, pets, options=PetRecognitionOptions())

        assert mock_resize.call_count == 2
        assert mock_resize.call_args_list[0].kwargs["interpolation"] == cv2.INTER_AREA
        assert mock_resize.call_args_list[1].kwargs["interpolation"] == cv2.INTER_LINEAR

    def test_recognizer_batches_predictions_by_configured_max_batch_size(self, mocker: MockerFixture) -> None:
        mocker.patch.object(settings, "max_batch_size", MaxBatchSize(pet_recognition=1))
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        assert recognizer.shape_policy.dims == (Shape(batch=1),)

        recognizer.session = _graph_session(batches=(1,))
        recognizer._input_name = "input"

        call_sizes: list[int] = []

        def fake_run(_output_names: Any, feed: dict[str, NDArray[np.float32]]) -> list[NDArray[np.float32]]:
            blob = feed[recognizer._input_name]
            call_sizes.append(blob.shape[0])
            embedding = np.full((blob.shape[0], 512), len(call_sizes) - 1, dtype=np.float32)
            return [embedding]

        recognizer.session.run.side_effect = fake_run

        image = np.zeros((50, 50, 3), dtype=np.uint8)
        pets: PetDetectionOutput = [
            {"boundingBox": {"x1": 0, "y1": 0, "x2": 10, "y2": 10}, "score": 0.9, "label": "dog"},
            {"boundingBox": {"x1": 10, "y1": 10, "x2": 20, "y2": 20}, "score": 0.8, "label": "cat"},
            {"boundingBox": {"x1": 20, "y1": 20, "x2": 30, "y2": 30}, "score": 0.7, "label": "bird"},
        ]

        results = recognizer.predict(image, pets, options=PetRecognitionOptions())

        assert recognizer.session.run.call_count == 3
        assert call_sizes == [1, 1, 1]
        assert [orjson.loads(r["embedding"])[0] for r in results] == [0.0, 1.0, 2.0]

    def test_recognizer_raises_on_embedding_count_mismatch(self, mocker: MockerFixture) -> None:
        mocker.patch.object(PetRecognizer, "load")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.session = _graph_session()
        recognizer._input_name = "input"
        # two pets are sent to the model, but the session only returns one embedding row
        recognizer.session.run.return_value = [np.random.rand(1, 512).astype(np.float32)]

        image = np.zeros((50, 50, 3), dtype=np.uint8)
        pets = self._pets()

        with pytest.raises(ValueError):
            recognizer.predict(image, pets, options=PetRecognitionOptions())

    def test_pipeline_resolves_pet_recognition(self) -> None:
        request = {"pet-detection": {"recognition": {"modelName": "pet-recognition-base"}}}
        (entry,) = ml_main.PIPELINE_REQUEST.validate_json(orjson.dumps(request)).entries()
        assert entry.model is PetRecognizer

    def test_pipeline_resolves_pet_detector(self) -> None:
        request = {"pet-detection": {"detection": {"modelName": "rfdetr-nano"}}}
        (entry,) = ml_main.PIPELINE_REQUEST.validate_json(orjson.dumps(request)).entries()
        assert entry.model is PetDetector

    def test_pipeline_rejects_a_model_from_another_source(self) -> None:
        request = {"pet-detection": {"detection": {"modelName": "buffalo_l"}}}
        with pytest.raises(HTTPException) as e:
            ml_main.get_entries(orjson.dumps(request).decode())
        assert e.value.status_code == 422

    def test_download_uses_open_noodle_org(self, mocker: MockerFixture) -> None:
        snapshot_download = mocker.patch("immich_ml.models.gallery_hosted.snapshot_download")
        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        mocker.patch.object(PetRecognizer, "cached", new_callable=mock.PropertyMock, side_effect=[False, True])

        recognizer.download()

        snapshot_download.assert_called_once_with(
            "open-noodle/pet-recognition-base",
            cache_dir=recognizer.cache_dir,
            local_dir=recognizer.cache_dir,
            ignore_patterns=["*.armnn", "*.rknn"],
        )


class TestPetPipeline:
    @pytest.mark.asyncio
    async def test_recognition_overwrites_pet_detection_key_with_paired_embeddings(self, mocker: MockerFixture) -> None:
        """Endpoint-level pairing contract (F12/R7.6): the recognition entry's output overwrites the
        'pet-detection' response key produced by the detection entry, and each crop's deterministic
        fake embedding (mean pixel value, computed independently of the production zip) survives
        end-to-end through run_inference. A reversed zip inside PetRecognizer._predict would swap the
        two embeddings between labels and fail this test."""
        detector = PetDetector("rfdetr-nano", cache_dir="test_cache")
        detector.loaded = True
        detected_pets: PetDetectionOutput = [
            {"boundingBox": {"x1": 0, "y1": 0, "x2": 50, "y2": 50}, "score": 0.9, "label": "dog"},
            {"boundingBox": {"x1": 50, "y1": 50, "x2": 100, "y2": 100}, "score": 0.8, "label": "cat"},
        ]
        mocker.patch.object(PetDetector, "_predict", return_value=detected_pets)

        recognizer = PetRecognizer("pet-recognition-base", cache_dir="test_cache")
        recognizer.loaded = True
        recognizer._input_name = "input"
        recognizer.session = _graph_session()

        def fake_run(_output_names: Any, feed: dict[str, NDArray[np.float32]]) -> list[NDArray[np.float32]]:
            blob = feed[recognizer._input_name]
            means = blob.reshape(blob.shape[0], -1).mean(axis=1).astype(np.float32)
            return [np.stack([np.full(512, m, dtype=np.float32) for m in means])]

        recognizer.session.run.side_effect = fake_run

        def fake_get(entry: InferenceEntry[Any], ttl: int | None = None) -> Any:
            return detector if entry.model is PetDetector else recognizer

        mocker.patch.object(ml_main.model_cache, "get", side_effect=fake_get)

        # region A (dog crop): pure blue; region B (cat crop): pure red
        image = np.zeros((100, 100, 3), dtype=np.uint8)
        image[0:50, 0:50] = (0, 0, 255)
        image[50:100, 50:100] = (255, 0, 0)
        pil_image = Image.fromarray(image)

        request = {
            "pet-detection": {
                "detection": {"modelName": "rfdetr-nano"},
                "recognition": {"modelName": "pet-recognition-base"},
            }
        }
        entries = list(ml_main.PIPELINE_REQUEST.validate_json(orjson.dumps(request)).entries())

        response = await ml_main.run_inference(pil_image, entries)

        pet_detection_result = response["pet-detection"]
        assert len(pet_detection_result) == 2
        dog_result, cat_result = pet_detection_result
        assert dog_result["label"] == "dog"
        assert cat_result["label"] == "cat"
        assert "embedding" in dog_result
        assert "embedding" in cat_result

        from immich_ml.models.pet_recognition.recognition import _MEAN, _STD

        def expected_mean(rgb: tuple[int, int, int]) -> float:
            channel_values = [(c / 255.0 - _MEAN[i]) / _STD[i] for i, c in enumerate(rgb)]
            return float(np.mean(channel_values))

        dog_expected = expected_mean((0, 0, 255))  # region A
        cat_expected = expected_mean((255, 0, 0))  # region B

        dog_embedding = orjson.loads(dog_result["embedding"])
        cat_embedding = orjson.loads(cat_result["embedding"])
        assert np.allclose(dog_embedding, dog_expected, atol=1e-4)
        assert np.allclose(cat_embedding, cat_expected, atol=1e-4)


@pytest.mark.asyncio
class TestCache:
    async def test_caches(self) -> None:
        model_cache, model = ModelCache(), stub_model()
        model_cache.get(InferenceEntry(model, "buffalo_l", FaceRecognitionOptions()))
        model_cache.get(InferenceEntry(model, "buffalo_l", FaceRecognitionOptions()))
        assert len(model_cache._models) == 1
        model.create.assert_called_once()

    async def test_shares_an_instance_across_names_of_the_same_model(self) -> None:
        model_cache = ModelCache()
        bare = model_cache.get(InferenceEntry(OpenClipTextualEncoder, "ViT-B-32__openai", TextualOptions()))
        prefixed = model_cache.get(
            InferenceEntry(OpenClipTextualEncoder, "immich-app/ViT-B-32__openai", TextualOptions(language="en-US"))
        )
        assert bare is prefixed

    async def test_separate_instances_per_graph_option(self) -> None:
        # the real TextDetector, so that keying it on anything but its resolution fails this
        model_cache = ModelCache()

        for options in (
            TextDetectionOptions(),
            TextDetectionOptions(max_resolution=736, min_score=0.3),
            TextDetectionOptions(max_resolution=1088),
        ):
            model_cache.get(InferenceEntry(TextDetector, "PP-OCRv5_mobile", options))
        # the resolution picks the graphs a detector builds, so instances cannot share them; a score does not
        assert len(model_cache._models) == 2

    async def test_creates_the_model_from_the_request_options(self) -> None:
        model = stub_model()
        ModelCache().get(InferenceEntry(model, "buffalo_l", FaceDetectionOptions(min_score=0.3)))
        model.create.assert_called_once_with("buffalo_l", FaceDetectionOptions(min_score=0.3))

    async def test_separate_instances_per_model(self) -> None:
        model_cache = ModelCache()
        visual = model_cache.get(InferenceEntry(OpenClipVisualEncoder, "ViT-B-32__openai", VisualOptions()))
        text = model_cache.get(InferenceEntry(OpenClipTextualEncoder, "ViT-B-32__openai", TextualOptions()))
        assert isinstance(visual, OpenClipVisualEncoder) and isinstance(text, OpenClipTextualEncoder)
        assert len(model_cache._models) == 2

    async def test_lets_go_of_a_model_unused_for_its_ttl_and_returns_its_memory(self, mocker: MockerFixture) -> None:
        events: list[str] = []

        class Loaded:
            def __del__(self) -> None:
                events.append("destroyed")

        model = stub_model()
        model.create.side_effect = lambda name, options: Loaded()

        mocker.patch("immich_ml.models.cache.allocator.release", side_effect=lambda: events.append("released"))
        loop = mocker.patch("immich_ml.models.cache.asyncio.get_running_loop").return_value
        model_cache = ModelCache()

        model_cache.get(InferenceEntry(model, "buffalo_l", FaceRecognitionOptions()), ttl=100)
        delay, evict, key = loop.call_later.call_args.args
        evict(key)

        assert delay == 100
        assert events == ["destroyed", "released"]
        assert not model_cache._models

    async def test_a_use_starts_the_ttl_over(self, mocker: MockerFixture) -> None:
        loop = mocker.patch("immich_ml.models.cache.asyncio.get_running_loop").return_value
        model_cache, entry = ModelCache(), InferenceEntry(stub_model(), "buffalo_l", FaceRecognitionOptions())

        model_cache.get(entry, ttl=100)
        model_cache.get(entry, ttl=100)

        loop.call_later.return_value.cancel.assert_called_once()
        assert loop.call_later.call_count == 2

    async def test_keeps_a_preloaded_model_whatever_ttl_a_request_names(self, mocker: MockerFixture) -> None:
        loop = mocker.patch("immich_ml.models.cache.asyncio.get_running_loop").return_value
        model_cache, entry = ModelCache(), InferenceEntry(stub_model(), "buffalo_l", FaceRecognitionOptions())

        model_cache.get(entry)
        model_cache.get(entry, ttl=100)

        loop.call_later.assert_not_called()

    async def test_loads_mclip(self) -> None:
        request = PIPELINE_REQUEST.validate_python(
            {"clip": {"textual": {"modelName": "XLM-Roberta-Large-Vit-B-32", "options": {}}}}
        )

        [entry] = request.entries()
        model = ModelCache().get(entry)

        assert isinstance(model, MClipTextualEncoder)
        assert model.model_name == "XLM-Roberta-Large-Vit-B-32"

    async def test_refuses_a_model_its_slot_does_not_run(self) -> None:
        with pytest.raises(ValueError):
            InferenceEntry(OpenClipVisualEncoder, "buffalo_l", VisualOptions())

    async def test_refuses_an_unknown_model_name(self) -> None:
        with pytest.raises(ValueError):
            InferenceEntry(OpenClipTextualEncoder, "test_model_name", TextualOptions())

    async def test_preloads_clip_models(self, mocker: MockerFixture) -> None:
        os.environ["MACHINE_LEARNING_PRELOAD__CLIP__TEXTUAL"] = "ViT-B-32__openai"
        os.environ["MACHINE_LEARNING_PRELOAD__CLIP__VISUAL"] = "ViT-B-32__openai"

        settings = Settings()
        assert settings.preload is not None
        assert settings.preload.clip.textual == "ViT-B-32__openai"
        assert settings.preload.clip.visual == "ViT-B-32__openai"
        get = mocker.patch("immich_ml.main.model_cache.get")

        await preload_models(settings.preload)

        assert {call.args[0] for call in get.call_args_list} >= {
            InferenceEntry(OpenClipTextualEncoder, "ViT-B-32__openai", TextualOptions()),
            InferenceEntry(OpenClipVisualEncoder, "ViT-B-32__openai", VisualOptions()),
        }

    async def test_preloads_facial_recognition_models(self, mocker: MockerFixture) -> None:
        os.environ["MACHINE_LEARNING_PRELOAD__FACIAL_RECOGNITION__DETECTION"] = "buffalo_s"
        os.environ["MACHINE_LEARNING_PRELOAD__FACIAL_RECOGNITION__RECOGNITION"] = "buffalo_s"

        settings = Settings()
        assert settings.preload is not None
        assert settings.preload.facial_recognition.detection == "buffalo_s"
        assert settings.preload.facial_recognition.recognition == "buffalo_s"
        get = mocker.patch("immich_ml.main.model_cache.get")

        await preload_models(settings.preload)

        assert {call.args[0] for call in get.call_args_list} >= {
            InferenceEntry(FaceDetector, "buffalo_s", FaceDetectionOptions()),
            InferenceEntry(FaceRecognizer, "buffalo_s", FaceRecognitionOptions()),
        }

    async def test_preloads_ocr_models(self, mocker: MockerFixture) -> None:
        os.environ["MACHINE_LEARNING_PRELOAD__OCR__DETECTION"] = "PP-OCRv5_mobile"
        os.environ["MACHINE_LEARNING_PRELOAD__OCR__RECOGNITION"] = "PP-OCRv5_mobile"

        settings = Settings()
        assert settings.preload is not None
        assert settings.preload.ocr.detection == "PP-OCRv5_mobile"
        assert settings.preload.ocr.recognition == "PP-OCRv5_mobile"
        get = mocker.patch("immich_ml.main.model_cache.get")

        await preload_models(settings.preload)

        assert {call.args[0] for call in get.call_args_list} >= {
            InferenceEntry(TextDetector, "PP-OCRv5_mobile", TextDetectionOptions(settings.preload.ocr.max_resolution)),
            InferenceEntry(TextRecognizer, "PP-OCRv5_mobile", TextRecognitionOptions()),
        }
        get.return_value.build.assert_called()  # so that no request waits on a graph


@pytest.mark.asyncio
class TestLoad:
    async def test_load(self) -> None:
        mock_model = mock.Mock(spec=InferenceModel)
        mock_model.loaded = False
        mock_model.load_attempts = 0

        res: InferenceModel[Any] = await load(mock_model)

        assert res is mock_model
        mock_model.load.assert_called_once()
        mock_model.clear_cache.assert_not_called()

    async def test_load_returns_model_if_loaded(self) -> None:
        mock_model = mock.Mock(spec=InferenceModel)
        mock_model.loaded = True

        res: InferenceModel[Any] = await load(mock_model)

        assert res is mock_model
        mock_model.load.assert_not_called()

    async def test_load_clears_cache_and_retries_if_os_error(self) -> None:
        mock_model = mock.Mock(spec=InferenceModel)
        mock_model.model_name = "test_model_name"
        mock_model.model_type = ModelType.VISUAL
        mock_model.model_task = ModelTask.SEARCH
        mock_model.load.side_effect = [OSError, None]
        mock_model.loaded = False
        mock_model.load_attempts = 0

        res: InferenceModel[Any] = await load(mock_model)

        assert res is mock_model
        mock_model.unload.assert_called_once()  # so that the retry holds one copy while it loads
        mock_model.clear_cache.assert_called_once()
        assert mock_model.load.call_count == 2

    async def test_load_raises_if_os_error_and_already_retried(self) -> None:
        mock_model = mock.Mock(spec=InferenceModel)
        mock_model.model_name = "test_model_name"
        mock_model.model_type = ModelType.VISUAL
        mock_model.model_task = ModelTask.SEARCH
        mock_model.loaded = False
        mock_model.load_attempts = 2

        with pytest.raises(HTTPException):
            await load(mock_model)

        mock_model.clear_cache.assert_not_called()
        mock_model.load.assert_not_called()

    async def test_falls_back_to_onnx_if_other_format_does_not_exist(self, warning: mock.Mock) -> None:
        mock_model = mock.Mock(spec=InferenceModel)
        mock_model.model_name = "test_model_name"
        mock_model.model_type = ModelType.VISUAL
        mock_model.model_task = ModelTask.SEARCH
        mock_model.model_format = ModelFormat.ARMNN
        mock_model.loaded = False
        mock_model.load_attempts = 0
        error = FileNotFoundError()
        mock_model.load.side_effect = [error, None]

        await load(mock_model)

        mock_model.clear_cache.assert_not_called()
        mock_model.unload.assert_called_once()
        assert mock_model.load.call_count == 2
        warning.assert_called_once_with(
            "ARMNN is available, but model 'test_model_name' does not support it.", exc_info=error
        )
        assert mock_model.model_format == ModelFormat.ONNX

    async def test_leaves_the_cache_alone_when_a_request_fails_for_another_reason(self) -> None:
        mock_model = mock.Mock(spec=InferenceModel)
        mock_model.loaded = True
        mock_model.predict.side_effect = OSError("image file is truncated")

        with pytest.raises(OSError):
            await attempt(mock_model, mock_model.predict, MODEL_FILE_ERRORS)

        mock_model.clear_cache.assert_not_called()


def test_reads_each_entrys_options_as_its_model_takes_them(tmp_path: Path) -> None:
    request = {
        "ocr": {
            "detection": {"modelName": "PP-OCRv5_mobile", "options": {"minScore": 0.3, "cache_dir": str(tmp_path)}},
            "recognition": {"modelName": "PP-OCRv5_mobile"},
        },
        "clip": {"textual": {"modelName": "ViT-B-32__openai", "options": {"language": "de"}}},
        "facial-recognition": {"recognition": {"modelName": "buffalo_l"}},
    }

    entries = get_entries(json.dumps(request))

    # what a request leaves out keeps the default, which a preload of the same model shares; what no model takes,
    # such as where a model is cached, goes nowhere
    assert {entry.options for entry in entries} == {
        TextDetectionOptions(max_resolution=736, min_score=0.3),
        TextRecognitionOptions(min_score=0.9),
        TextualOptions(language="de"),
        FaceRecognitionOptions(),
    }


@pytest.mark.parametrize(
    "request_",
    [
        {"ocr": {"detection": {"modelName": "PP-OCRv5_mobile", "options": {"minScore": "high"}}}},
        {"clip": {"visual": {"modelName": "buffalo_l"}}},  # a model its slot does not run
        {"facial_recognition": {"recognition": {"modelName": "buffalo_l"}}},
        {"clip": {"visaul": {"modelName": "ViT-B-32__openai"}}},
        {"clip": {"visual": {"modelName": "ViT-B-32__openai", "option": {}}}},
        {},
    ],
)
def test_refuses_what_a_model_cannot_take(request_: dict[str, Any]) -> None:
    with pytest.raises(HTTPException) as refused:
        get_entries(json.dumps(request_))

    assert refused.value.status_code == 422


@pytest.mark.asyncio
async def test_feeds_a_model_the_output_of_the_one_it_depends_on(mocker: MockerFixture) -> None:
    detection = (ModelType.DETECTION, ModelTask.FACIAL_RECOGNITION)
    models = {
        FaceDetector: mock.Mock(spec=InferenceModel, depends=[], loaded=True),
        FaceRecognizer: mock.Mock(spec=InferenceModel, depends=[detection], loaded=True),
    }
    models[FaceDetector].predict.return_value = "faces"
    models[FaceRecognizer].predict.return_value = "embeddings"
    mocker.patch("immich_ml.main.model_cache.get", side_effect=lambda entry, ttl: models[entry.model])
    entries: list[InferenceEntry[Any]] = [  # the recognition first, so that only waiting on the detection feeds it
        InferenceEntry(FaceRecognizer, "buffalo_l", FaceRecognitionOptions()),
        InferenceEntry(FaceDetector, "buffalo_l", FaceDetectionOptions()),
    ]

    response = await run_request("image", entries)

    models[FaceRecognizer].predict.assert_called_once_with("image", "faces", options=FaceRecognitionOptions())
    assert response == {"facial-recognition": "embeddings"}


@pytest.mark.asyncio
async def test_refuses_a_model_whose_input_the_request_does_not_ask_for(mocker: MockerFixture) -> None:
    recognition = mock.Mock(spec=InferenceModel, depends=[FaceDetector.identity], loaded=True)
    mocker.patch("immich_ml.main.model_cache.get", return_value=recognition)
    entries: list[InferenceEntry[Any]] = [InferenceEntry(FaceRecognizer, "buffalo_l", FaceRecognitionOptions())]

    with pytest.raises(HTTPException) as refused:
        await run_request("image", entries)

    assert refused.value.status_code == 400
    recognition.predict.assert_not_called()


@pytest.mark.asyncio
async def test_waits_for_every_entry_before_failing_the_request(mocker: MockerFixture) -> None:
    finished = threading.Event()

    def model(load: Callable[[], None]) -> mock.Mock:
        stub = mock.Mock(spec=InferenceModel, depends=[], loaded=False, load_attempts=0)
        stub.load.side_effect = load
        return stub

    def slow() -> None:
        time.sleep(0.2)
        finished.set()

    models = {
        OpenClipVisualEncoder: model(slow),
        TextDetector: model(mock.Mock(side_effect=RuntimeError("fails at once"))),
    }
    mocker.patch("immich_ml.main.model_cache.get", side_effect=lambda entry, ttl: models[entry.model])
    entries: list[InferenceEntry[Any]] = [
        InferenceEntry(OpenClipVisualEncoder, "ViT-B-32__openai", VisualOptions()),
        InferenceEntry(TextDetector, "PP-OCRv5_mobile", TextDetectionOptions()),
    ]

    with ThreadPoolExecutor(2) as pool, pytest.raises(RuntimeError, match="fails at once"):
        mocker.patch("immich_ml.main.thread_pool", pool)
        await run_request("text", entries)

    assert finished.is_set()  # or it would still be loading with no request counted as active


@pytest.mark.asyncio
async def test_returns_what_a_preload_freed(mocker: MockerFixture) -> None:
    events: list[str] = []
    mocker.patch.object(settings, "preload", PreloadModelData())
    mocker.patch("immich_ml.main.preload_models", side_effect=lambda _: events.append("preloaded"))
    mocker.patch("immich_ml.main.allocator.release", side_effect=lambda: events.append("released"))

    async with lifespan(app):
        assert events == ["preloaded", "released"]


@pytest.mark.asyncio
async def test_returns_memory_once_requests_stop_unless_another_arrives(mocker: MockerFixture) -> None:
    mocker.patch("immich_ml.main.release", None)
    loop = mocker.patch("immich_ml.main.asyncio.get_running_loop").return_value
    first, second, third = update_state(), update_state(), update_state()
    await anext(first)
    await anext(second)

    await first.aclose()
    loop.call_later.assert_not_called()
    await second.aclose()
    loop.call_later.assert_called_once_with(5, allocator.release)

    await anext(third)
    loop.call_later.return_value.cancel.assert_called_once()
    await third.aclose()


@pytest.mark.parametrize("size", [(0, 100), (100, 0), (0, 0)])
def test_predict_rejects_empty_image(size: tuple[int, int], deployed_app: TestClient) -> None:
    with mock.patch("immich_ml.main.decode_pil", return_value=Image.new("RGB", size)):
        response = deployed_app.post(
            "http://localhost:3003/predict",
            data={"entries": json.dumps({"clip": {"visual": {"modelName": "ViT-B-32__openai"}}})},
            files={"image": b"fake image bytes"},
        )

    assert response.status_code == 400
    assert "zero" in response.json()["detail"].lower()


def test_root_endpoint(deployed_app: TestClient) -> None:
    response = deployed_app.get("http://localhost:3003")

    body = response.json()
    assert response.status_code == 200
    assert body == {"message": "Immich ML"}


def test_ping_endpoint(deployed_app: TestClient) -> None:
    response = deployed_app.get("http://localhost:3003/ping")

    assert response.status_code == 200
    assert response.text == "pong"


class TestPrometheusMetrics:
    def test_metrics_endpoint_returns_prometheus_text(self, deployed_app: TestClient) -> None:
        from immich_ml.metrics import reset_metrics_for_tests

        reset_metrics_for_tests()
        response = deployed_app.get("/metrics")

        assert response.status_code == 200
        assert "text/plain" in response.headers["content-type"]
        assert "immich_ml_active_requests" in response.text

    def test_predict_records_success_metrics(self, deployed_app: TestClient, mocker: MockerFixture) -> None:
        from immich_ml.metrics import reset_metrics_for_tests

        reset_metrics_for_tests()
        mocker.patch("immich_ml.main.run_inference", new_callable=mock.AsyncMock, return_value={"clip": "embedding"})
        entries = {"clip": {"textual": {"modelName": "ViT-B-32__openai"}}}

        response = deployed_app.post("/predict", data={"entries": orjson.dumps(entries).decode(), "text": "hello"})
        metrics = deployed_app.get("/metrics").text

        assert response.status_code == 200
        assert 'immich_ml_requests_total{status="success",task="clip",type="textual"} 1.0' in metrics
        assert 'immich_ml_request_duration_ms_count{status="success",task="clip",type="textual"} 1.0' in metrics
        assert "immich_ml_active_requests 0.0" in metrics

    def test_predict_records_validation_failure_with_unknown_labels(self, deployed_app: TestClient) -> None:
        from immich_ml.metrics import reset_metrics_for_tests

        reset_metrics_for_tests()

        response = deployed_app.post("/predict", data={"entries": "{", "text": "hello"})
        metrics = deployed_app.get("/metrics").text

        assert response.status_code == 422
        assert 'immich_ml_requests_total{status="validation_error",task="unknown",type="unknown"} 1.0' in metrics

    def test_render_aggregates_multiprocess_metrics(self, tmp_path: Path) -> None:
        record_script = """
from immich_ml import metrics
metrics.REQUESTS.labels(task="clip", type="textual", status="success").inc()
"""
        render_script = """
from immich_ml import metrics
print(metrics.render().decode())
"""
        env = {**os.environ, "PROMETHEUS_MULTIPROC_DIR": tmp_path.as_posix()}

        subprocess.run([sys.executable, "-c", record_script], check=True, env=env)
        subprocess.run([sys.executable, "-c", record_script], check=True, env=env)
        result = subprocess.run(
            [sys.executable, "-c", render_script],
            capture_output=True,
            check=True,
            env=env,
            text=True,
        )

        assert 'immich_ml_requests_total{status="success",task="clip",type="textual"} 2.0' in result.stdout

    def test_model_cache_entries_zeroes_removed_labels(self) -> None:
        from immich_ml import metrics

        metrics.reset_metrics_for_tests()
        metrics.set_model_cache_entries([("clip", "visual")])
        metrics.set_model_cache_entries([])

        rendered = metrics.render().decode()

        assert 'immich_ml_model_cache_entries{task="clip",type="visual"} 0.0' in rendered

    def test_prepare_prometheus_multiprocess_dir_cleans_stale_files(
        self, tmp_path: Path, monkeypatch: MonkeyPatch
    ) -> None:
        from immich_ml.prometheus import prepare_prometheus_multiprocess_dir

        stale_file = tmp_path / "counter_123.db"
        unrelated_file = tmp_path / "keep.txt"
        stale_file.write_text("stale")
        unrelated_file.write_text("keep")
        monkeypatch.setenv("PROMETHEUS_MULTIPROC_DIR", tmp_path.as_posix())

        result = prepare_prometheus_multiprocess_dir()

        assert result == tmp_path
        assert os.environ["PROMETHEUS_MULTIPROC_DIR"] == tmp_path.as_posix()
        assert not stale_file.exists()
        assert unrelated_file.exists()

    def test_gunicorn_child_exit_marks_worker_dead(self, mocker: MockerFixture) -> None:
        from immich_ml import gunicorn_conf

        mark_process_dead = mocker.patch("immich_ml.gunicorn_conf.multiprocess.mark_process_dead")

        gunicorn_conf.child_exit(mock.Mock(), SimpleNamespace(pid=1234))

        mark_process_dead.assert_called_once_with(1234)

    def test_refresh_model_cache_metrics_counts_cached_models(self, monkeypatch: MonkeyPatch) -> None:
        from immich_ml import metrics
        from immich_ml.main import refresh_model_cache_metrics

        metrics.reset_metrics_for_tests()
        mock_model = mock.Mock(spec=InferenceModel)
        mock_model.model_task = ModelTask.SEARCH
        mock_model.model_type = ModelType.VISUAL
        # a real ModelCache, so a rename of the attribute the refresh reads fails here rather than on /metrics
        cache = ModelCache()
        cache._models[(OpenClipVisualEncoder, "ViT-B-32__openai", None)] = mock_model
        monkeypatch.setattr("immich_ml.main.model_cache", cache)

        refresh_model_cache_metrics()
        rendered = metrics.render().decode()

        assert 'immich_ml_model_cache_entries{task="clip",type="visual"} 1.0' in rendered

    @pytest.mark.asyncio
    async def test_model_load_records_success_and_retry_metrics(self, deployed_app: TestClient) -> None:
        from immich_ml.metrics import reset_metrics_for_tests

        reset_metrics_for_tests()
        mock_model = mock.Mock(spec=InferenceModel)
        mock_model.model_name = "test_model_name"
        mock_model.model_type = ModelType.VISUAL
        mock_model.model_task = ModelTask.SEARCH
        mock_model.load.side_effect = [OSError, None]
        mock_model.loaded = False
        mock_model.load_attempts = 0

        await load(mock_model)
        metrics = deployed_app.get("/metrics").text

        assert 'immich_ml_model_load_duration_ms_count{status="error",task="clip",type="visual"} 1.0' in metrics
        assert 'immich_ml_model_load_duration_ms_count{status="success",task="clip",type="visual"} 1.0' in metrics


@pytest.mark.skipif(
    not settings.test_full,
    reason="More time-consuming since it deploys the app and loads models.",
)
class TestPredictionEndpoints:
    @pytest.fixture(autouse=True)
    def providers(self, mocker: MockerFixture) -> Iterator[None]:
        sessions = mocker.spy(ort, "InferenceSession")
        yield
        if settings.test_provider:
            providers = [session.get_providers()[0] for session in sessions.spy_return_list]
            assert providers == [settings.test_provider] * len(providers)
            devices = [call.kwargs["provider_options"][0].get("device_type") for call in sessions.call_args_list]
            assert all(device in (None, f"GPU.{settings.device_id}") for device in devices)

    def test_clip_image_endpoint(
        self, asset: Callable[[str], bytes], responses: dict[str, Any], deployed_app: TestClient
    ) -> None:
        response = deployed_app.post(
            "http://localhost:3003/predict",
            data={"entries": json.dumps({"clip": {"visual": {"modelName": "ViT-B-32__openai"}}})},
            files={"image": asset("albums/nature/silver_fir.jpg")},
        )

        assert response.status_code == 200
        assert cosine(orjson.loads(response.json()["clip"]), responses["clip"]["image"]) >= 0.999

    def test_clip_text_endpoint(self, responses: dict[str, Any], deployed_app: TestClient) -> None:
        response = deployed_app.post(
            "http://localhost:3003/predict",
            data={
                "entries": json.dumps({"clip": {"textual": {"modelName": "ViT-B-32__openai"}}}),
                "text": "a photo of a forest",
            },
        )

        assert response.status_code == 200
        assert cosine(orjson.loads(response.json()["clip"]), responses["clip"]["text"]) >= 0.999

    def test_face_endpoint(
        self, asset: Callable[[str], bytes], responses: dict[str, Any], deployed_app: TestClient
    ) -> None:
        expected = responses["facial-recognition"]

        response = deployed_app.post(
            "http://localhost:3003/predict",
            data={
                "entries": json.dumps(
                    {
                        "facial-recognition": {
                            "detection": {"modelName": "buffalo_l", "options": {"minScore": 0.7}},
                            "recognition": {"modelName": "buffalo_l"},
                        }
                    }
                )
            },
            files={"image": asset("metadata/faces/portrait.jpg")},
        )

        actual = response.json()
        assert response.status_code == 200
        assert actual["imageWidth"] == expected["imageWidth"]
        assert actual["imageHeight"] == expected["imageHeight"]
        assert len(actual["facial-recognition"]) == len(expected["faces"])

        for expected_face, actual_face in zip(expected["faces"], actual["facial-recognition"]):
            assert actual_face["boundingBox"] == pytest.approx(expected_face["boundingBox"], abs=1)
            assert actual_face["score"] == pytest.approx(expected_face["score"], abs=0.01)
            assert cosine(orjson.loads(actual_face["embedding"]), expected_face["embedding"]) >= 0.999

    def test_ocr_endpoint(
        self, asset: Callable[[str], bytes], responses: dict[str, Any], deployed_app: TestClient
    ) -> None:
        expected = responses["ocr"]

        response = deployed_app.post(
            "http://localhost:3003/predict",
            data={
                "entries": json.dumps(
                    {
                        "ocr": {
                            "detection": {
                                "modelName": "PP-OCRv5_mobile",
                                "options": {"maxResolution": 736, "minScore": 0.5},
                            },
                            "recognition": {"modelName": "PP-OCRv5_mobile", "options": {"minScore": 0.9}},
                        }
                    }
                )
            },
            files={"image": asset("albums/text/craft-beer.jpg")},
        )

        actual = response.json()["ocr"]
        assert response.status_code == 200
        # lines are matched by text, since one read differently can move in reading order
        found = {text: line for line, text in enumerate(actual["text"])}
        shared = [(found[text], line) for line, text in enumerate(expected["text"]) if text in found]
        assert len(shared) >= 0.9 * len(expected["text"])
        assert len(shared) >= 0.9 * len(actual["text"])
        for found_line, expected_line in shared:
            box = slice(8 * found_line, 8 * found_line + 8)
            assert actual["box"][box] == pytest.approx(
                expected["box"][8 * expected_line : 8 * expected_line + 8], abs=0.01
            )
