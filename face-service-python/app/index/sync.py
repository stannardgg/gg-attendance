"""向量快照同步（CR-002，2026-11-19 批准；CR-031 增补条件请求与阈值同步）。

设计：
  - 每 60 秒向 Java 拉一次**全量快照**，然后整体替换内存索引；
  - 学生被删除/归档后，下一次拉取自然消失（Java 侧只返回 ACTIVE 学生的向量）；
  - 拉取失败不打断服务：保留旧索引继续比对，下个周期重试——
    课堂签到不能因为 Java 一次网络抖动就全停。

为什么全量而不是增量游标：删除传播靠全量替换天然覆盖，
快照还有自愈性（Python 侧状态漂移自动修正）。

CR-031 条件请求：全量快照随规模线性增长（5000 人 × 5 样本 ≈ 70MB base64），
且每个 uvicorn worker 各拉一份。现在带 If-None-Match 拉取，数据没变时 Java
回 304、零传输零解码，只有真正变化的周期才走全量——保留全量快照的全部语义
（删除传播、自愈），只省掉「没变也搬一遍」的浪费。

CR-031 阈值同步：快照里的 thresholds（PASS / MARGIN）来自 sys_config，
与 Java commit 复核同源。缺字段或值非法时保留本地默认值，不改行为。
"""
from __future__ import annotations

import base64
import logging
import threading
import time

import numpy as np

from app.metrics import metrics

logger = logging.getLogger("face-service.vector-sync")

# 阈值合法区间：余弦相似度阈值必须落在 (0, 1)；margin 允许 [0, 1)。
# 越界值多半是库里手误（如 45 而不是 0.45），宁可不用也不能让判定全开或全关。
_THRESHOLD_KEYS = {
    "passThreshold": ("pass_threshold", 0.0, 1.0, False),
    "marginThreshold": ("margin_threshold", 0.0, 1.0, True),
}


class VectorSync:
    def __init__(self, vector_index, base_url: str, token: str,
                 fetch=None, dim: int = 512, match_cfg=None, challenge_cfg=None):
        self.index = vector_index
        self.base_url = base_url.rstrip("/")
        self.token = token
        self.dim = dim
        self._fetch = fetch or self._http_get
        self._stop = threading.Event()
        self._etag: str | None = None
        self._pending_etag: str | None = None
        self._match_cfg = match_cfg
        self._challenge_cfg = challenge_cfg
        self.last_refresh_at: float | None = None
        self.not_modified_count = 0

    # ---------------- 拉取 ----------------
    def pull_once(self) -> int:
        """拉一次快照并整体替换索引。返回向量条数（304 时返回现有条数）。"""
        self._pending_etag = None
        data = self._fetch(self._url())
        if data is None:
            # 304 Not Modified：索引与 Java 一致，什么都不用做
            self.not_modified_count += 1
            self.last_refresh_at = time.time()
            metrics.inc("fa_face_vector_sync_total", outcome="304")
            return self.index.size()

        vectors = data.get("vectors", [])
        pairs = []
        skipped = 0
        for item in vectors:
            try:
                raw = base64.b64decode(item["vector"], validate=True)
                vec = np.frombuffer(raw, dtype="<f4")
            except Exception:                                       # noqa: BLE001
                skipped += 1
                continue
            if vec.size != int(item.get("dim", self.dim)) or vec.size != self.dim:
                # 维度不符说明模型换代了（如换了 256 维模型），静默收下会把
                # 不同空间的向量混进一个索引里比对——必须跳过并告警
                logger.error("vector dim mismatch studentId=%s dim=%s",
                             item.get("studentId"), vec.size)
                skipped += 1
                continue
            pairs.append((int(item["studentId"]), vec))
        n = self.index.replace_all(pairs)
        self._apply_thresholds(data.get("thresholds"))
        # 索引替换成功之后才记住 ETag：中途异常时下次仍走全量，不会被 304 卡在旧数据上
        self._etag = self._pending_etag
        self.last_refresh_at = time.time()
        metrics.inc("fa_face_vector_sync_total", outcome="ok")
        if skipped:
            logger.warning("snapshot skipped %d malformed vectors", skipped)
        logger.info("vector snapshot loaded %d entries (serverTime=%s)",
                    n, data.get("serverTime"))
        return n

    def _apply_thresholds(self, thresholds) -> None:
        if not isinstance(thresholds, dict):
            return
        cfg = self._match_cfg
        if cfg is None:
            from app.config import settings
            cfg = settings.match
        for key, (attr, lo, hi, allow_lo) in _THRESHOLD_KEYS.items():
            if key not in thresholds:
                continue
            try:
                value = float(thresholds[key])
            except (TypeError, ValueError):
                logger.error("threshold %s not a number: %r", key, thresholds[key])
                continue
            ok = (lo <= value < hi) if allow_lo else (lo < value < hi)
            if not ok:
                logger.error("threshold %s out of range: %s, keep %s",
                             key, value, getattr(cfg, attr))
                continue
            old = getattr(cfg, attr)
            if abs(old - value) > 1e-9:
                setattr(cfg, attr, value)
                logger.warning("threshold %s updated from sys_config: %s -> %s",
                               key, old, value)
        if "multiFaceMinPx" in thresholds:
            ch_cfg = self._challenge_cfg
            if ch_cfg is None:
                from app.config import settings
                ch_cfg = settings.challenge
            try:
                px = int(thresholds["multiFaceMinPx"])
            except (TypeError, ValueError):
                logger.error("threshold multiFaceMinPx not an int: %r",
                             thresholds["multiFaceMinPx"])
                return
            if 20 <= px <= 1000:
                if ch_cfg.multi_face_min_px != px:
                    logger.warning("threshold multiFaceMinPx updated from sys_config: %s -> %s",
                                   ch_cfg.multi_face_min_px, px)
                    ch_cfg.multi_face_min_px = px
            else:
                logger.error("threshold multiFaceMinPx out of range: %s, keep %s",
                             px, ch_cfg.multi_face_min_px)

    def _url(self) -> str:
        return self.base_url + "/internal/face/vectors"

    def _http_get(self, url: str) -> dict | None:
        import json as _json
        import urllib.error
        import urllib.request
        headers = {"X-Internal-Token": self.token}
        if self._etag:
            headers["If-None-Match"] = self._etag
        req = urllib.request.Request(url, headers=headers, method="GET")
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                self._pending_etag = resp.headers.get("ETag")
                return _json.loads(resp.read().decode())
        except urllib.error.HTTPError as exc:
            if exc.code == 304:
                return None
            raise

    # ---------------- 后台轮询 ----------------
    def start_background(self, interval: float = 60.0) -> threading.Thread:
        def loop():
            # 先立即拉一次（失败不致命：索引为空时比对会全部 FA-4005，
            # 所以首次拉取失败要重试几次再进入正常节奏）
            for attempt in range(3):
                try:
                    self.pull_once()
                    break
                except Exception as exc:                        # noqa: BLE001
                    logger.error("initial vector pull failed (%d/3): %s",
                                 attempt + 1, exc)
                    if self._stop.wait(5.0):
                        return
            while not self._stop.wait(interval):
                try:
                    self.pull_once()
                except Exception as exc:                        # noqa: BLE001
                    metrics.inc("fa_face_vector_sync_total", outcome="error")
                    logger.error("vector pull failed, keep stale index: %s", exc)

        t = threading.Thread(target=loop, name="vector-sync", daemon=True)
        t.start()
        return t

    def stop(self) -> None:
        self._stop.set()
