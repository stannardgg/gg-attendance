"""引擎门面：四个模型的装配点。

之所以要个门面而不是让上层直接 new 四个类：
  1. 模型的加载状态（哪些可用、哪些降级）要集中暴露给 /health；
  2. 上层只需要「检测→特征→活体→ROI」这条链，不应该关心会话怎么开。
"""
from __future__ import annotations

import threading

import cv2
import numpy as np

from app.config import settings
from app.engine.detector import Detector, Face
from app.engine.landmark import Embedder, Landmarker
from app.engine.liveness_model import LivenessModel
from app.engine.models import ModelRegistry, ModelUnavailable

# 懒加载锁：服务端 startup 只调一次看不出问题，但压测/工具类的多线程
# 首次并发调用会在「都看到 _registry is None」后互相覆盖，部分线程拿到 None。
_load_lock = threading.Lock()

_registry: ModelRegistry | None = None
_detector: Detector | None = None
_embedder: Embedder | None = None
_landmarker: Landmarker | None = None
_liveness: LivenessModel | None = None


def load_all() -> dict[str, bool]:
    """加载全部模型。必选模型缺失时抛 ModelUnavailable。

    返回可选模型的状态位，供 /health 展示三模型就绪位。
    """
    global _registry, _detector, _embedder, _landmarker, _liveness
    if _registry is None:
        with _load_lock:
            if _registry is None:          # 双检：等锁期间别人可能已加载完
                registry = ModelRegistry(settings.models)
                registry.load_required()   # 加载完才赋全局变量，读方永远看到完整对象
                _detector = Detector(registry, settings.models.det_size,
                                     settings.models.det_thresh, settings.models.nms_thresh)
                _embedder = Embedder(registry)
                _landmarker = Landmarker(registry, settings.models.landmark_size,
                                         settings.models.landmark_margin)
                _liveness = LivenessModel(registry, settings.models.liveness_live_index,
                                          settings.models.liveness_input_scale,
                                          settings.models.liveness_crop_scale)
                _registry = registry
    return _registry.load_optional()


def optional_status() -> dict[str, bool]:
    if _registry is None:
        return {"landmark": False, "liveness": False}
    return {"landmark": _registry.lmd is not None, "liveness": _registry.live is not None}


def runtime_info() -> dict:
    if _registry is None:
        return {"providers": ["CPUExecutionProvider"], "intraThreads": 1}
    return {
        "providers": list(_registry.active_providers),
        "intraThreads": _registry.intra_threads,
    }


def detector() -> Detector:
    return _detector


def embedder() -> Embedder:
    return _embedder


def landmarker() -> Landmarker:
    return _landmarker


def liveness() -> LivenessModel:
    return _liveness


def decode_b64_jpeg(data_b64: str) -> np.ndarray:
    """Base64 JPEG → BGR ndarray。失败抛 ValueError（→ 400）。

    兼容浏览器 `canvas.toDataURL()` 的 "data:image/jpeg;base64,..." 形式：
    契约（face-api.yaml）要求纯 base64，但移动端曾把整串 data URL 直接传上来，
    `b64decode(validate=True)` 会因 ':' ';' ',' 报 "Only base64 data is allowed"。
    这里多剥一次前缀，避免解码层成为整条签到链路的单点故障。
    """
    import base64
    if data_b64.startswith("data:"):
        _, _, data_b64 = data_b64.partition(",")
    data_b64 = data_b64.strip()
    try:
        raw = base64.b64decode(data_b64, validate=True)
    except Exception as exc:
        raise ValueError(f"Base64 解码失败：{exc}") from exc
    arr = np.frombuffer(raw, dtype=np.uint8)
    img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    if img is None:
        raise ValueError("JPEG 解码失败，请检查图像数据")
    return img


def read_jpeg_bytes(data: bytes) -> np.ndarray:
    arr = np.frombuffer(data, dtype=np.uint8)
    img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    if img is None:
        raise ValueError("JPEG 解码失败，请检查图像数据")
    return img


__all__ = [
    "Face", "ModelUnavailable", "load_all", "optional_status",
    "detector", "embedder", "landmarker", "liveness",
    "decode_b64_jpeg", "read_jpeg_bytes",
]
