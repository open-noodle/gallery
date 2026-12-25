"""Fork test: the answer says where the eyes, the nose and the mouth of each face are, for the lenses of the editor."""

from typing import Any

import numpy as np

from immich_ml.models.facial_recognition.recognition import FaceRecognizer


def test_returns_the_landmarks_of_each_face_beside_its_embedding() -> None:
    recognizer = FaceRecognizer("buffalo_s", cache_dir="test_cache")
    landmarks = np.arange(20).reshape(2, 5, 2)
    faces: Any = {
        "boxes": np.array([[0, 0, 10, 10], [10, 10, 20, 20]], dtype=np.float32),
        "scores": np.array([0.9, 0.8], dtype=np.float32),
        "landmarks": landmarks.astype(np.float32),
    }

    output = recognizer.postprocess(faces, np.zeros((2, 512), dtype=np.float32))

    assert [face["landmarks"] for face in output] == landmarks.tolist()
    assert [face["boundingBox"]["x1"] for face in output] == [0, 10]
