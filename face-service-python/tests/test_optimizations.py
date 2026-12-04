"""CR-031 优化项单元测试（零模型/零外网依赖）。

覆盖：
  1. VectorIndex 向量化归约（multi-sample 聚合、student_count、candidate_ids 会话子集过滤与 margin 语义）
  2. VectorSync 条件请求（304 Not Modified 保留索引且不推进失败的 ETag）与阈值同步边界
  3. ModelRegistry 提供器自动降级与多 worker 线程配额计算
  4. MetricsRegistry Prometheus 文本输出格式
"""
from __future__ import annotations

import base64
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from app.config import ChallengeConfig, MatchConfig, ModelConfig  # noqa: E402
from app.engine.models import ModelRegistry      # noqa: E402
from app.index.sync import VectorSync            # noqa: E402
from app.index.vectors import VectorIndex        # noqa: E402
from app.metrics import MetricsRegistry          # noqa: E402


def _unit_vec(rng: np.random.Generator) -> np.ndarray:
    v = rng.normal(size=512).astype(np.float32)
    return (v / np.linalg.norm(v)).astype(np.float32)


def _b64_vec(v: np.ndarray) -> str:
    return base64.b64encode(v.astype("<f4").tobytes()).decode()


def _naive_search_top2(pairs: list[tuple[int, np.ndarray]], query: np.ndarray,
                       candidate_ids: set[int] | None = None):
    best: dict[int, float] = {}
    q = query.ravel()
    for sid, v in pairs:
        if candidate_ids is not None and sid not in candidate_ids:
            continue
        vn = v / (np.linalg.norm(v) or 1.0)
        s = float(vn @ q)
        if sid not in best or s > best[sid]:
            best[sid] = s
    if not best:
        return None, -1.0, None
    ranked = sorted(best.items(), key=lambda kv: kv[1], reverse=True)
    return ranked[0][0], ranked[0][1], (ranked[1][1] if len(ranked) > 1 else None)


def test_vector_index_matches_naive_and_filters_candidates():
    rng = np.random.default_rng(42)
    pairs = []
    # 故意乱序插入、每人多条样本，验证 pre-sort + reduceat 与朴素实现逐位等价
    for sid in [30, 10, 20, 10, 30, 20, 40, 10]:
        pairs.append((sid, _unit_vec(rng)))

    idx = VectorIndex()
    assert idx.replace_all(pairs) == len(pairs)
    assert idx.size() == len(pairs)
    assert idx.student_count() == 4

    # 查询贴近 20 号某条样本
    q = pairs[2][1]
    sid, sim, top2 = idx.search_top2(q)
    nsid, nsim, ntop2 = _naive_search_top2(pairs, q)
    assert sid == nsid == 20
    assert abs(sim - nsim) < 1e-5
    assert abs(top2 - ntop2) < 1e-5

    # 只查候选子集 {10, 40}：必须把 20 排除，且 margin 在子集内计算
    sub_sid, sub_sim, sub_top2 = idx.search_top2(q, candidate_ids={10, 40, 999})
    exp_sid, exp_sim, exp_top2 = _naive_search_top2(pairs, q, {10, 40, 999})
    assert sub_sid == exp_sid
    assert abs(sub_sim - exp_sim) < 1e-5
    assert abs(sub_top2 - exp_top2) < 1e-5

    # 单候选人 → top2 必须为 None（margin 不适用）
    one_sid, one_sim, one_top2 = idx.search_top2(q, candidate_ids={20})
    assert one_sid == 20 and one_sim > 0.999 and one_top2 is None

    # 空候选或全不在库 → 返回未命中
    assert idx.search_top2(q, candidate_ids=set()) == (None, -1.0, None)
    assert idx.search_top2(q, candidate_ids={999}) == (None, -1.0, None)


def test_vector_sync_etag_304_and_thresholds():
    rng = np.random.default_rng(7)
    v1 = _unit_vec(rng)
    idx = VectorIndex()
    match_cfg = MatchConfig()
    ch_cfg = ChallengeConfig()

    calls = 0

    def fetch_seq(url):
        nonlocal calls
        calls += 1
        if calls == 1:
            sync._pending_etag = '"v1-abc"'
            return {
                "count": 1,
                "serverTime": "2026-12-04T00:00:00Z",
                "thresholds": {
                    "passThreshold": 0.48,
                    "marginThreshold": 0.08,
                    "multiFaceMinPx": 100,
                },
                "vectors": [{"studentId": 5, "vector": _b64_vec(v1), "dim": 512}],
            }
        # 第二次模拟 304 Not Modified（fetch 返回 None）
        return None

    sync = VectorSync(idx, "http://java", "tok", fetch=fetch_seq,
                      match_cfg=match_cfg, challenge_cfg=ch_cfg)
    assert sync.pull_once() == 1
    assert sync._etag == '"v1-abc"'
    assert match_cfg.pass_threshold == 0.48
    assert match_cfg.margin_threshold == 0.08
    assert ch_cfg.multi_face_min_px == 100

    assert sync.pull_once() == 1
    assert sync.not_modified_count == 1
    assert idx.student_count() == 1

    # 非法阈值（越界 / 非数字）必须被拒绝，保留原配置
    sync._apply_thresholds({
        "passThreshold": 45.0,
        "marginThreshold": -0.1,
        "multiFaceMinPx": 5,
    })
    assert match_cfg.pass_threshold == 0.48
    assert match_cfg.margin_threshold == 0.08
    assert ch_cfg.multi_face_min_px == 100


def test_model_registry_provider_fallback_and_threads(monkeypatch):
    monkeypatch.setenv("FACE_WORKERS", "4")
    monkeypatch.setattr("app.engine.models.os.cpu_count", lambda: 8)
    cfg = ModelConfig(ort_providers=("NonExistentEP", "CUDAExecutionProvider", "CPUExecutionProvider"))
    reg = ModelRegistry(cfg)
    assert "CPUExecutionProvider" in reg.active_providers
    assert "NonExistentEP" not in reg.active_providers
    assert reg.intra_threads == 2


def test_metrics_prometheus_render():
    reg = MetricsRegistry()
    reg.inc("fa_face_finish_total", passed="true")
    reg.inc("fa_face_gate_rejects_total", gate="liveness")
    reg.observe("fa_face_frame_duration_seconds", 0.12)
    out = reg.render({"fa_face_vector_count": 42})
    assert 'fa_face_finish_total{passed="true"} 1' in out
    assert 'fa_face_gate_rejects_total{gate="liveness"} 1' in out
    assert 'fa_face_frame_duration_seconds_bucket{le="0.25"} 1' in out
    assert "fa_face_frame_duration_seconds_count 1" in out
    assert "fa_face_vector_count 42" in out
