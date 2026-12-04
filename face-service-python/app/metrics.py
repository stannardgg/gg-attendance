"""轻量级 Prometheus 指标收集器（零外部依赖，线程安全）。

输出格式遵循 Prometheus text exposition 0.0.4，挂在 ``/internal/metrics``
（不经 nginx 的 ``/face-api/`` 暴露给公网，仅容器网络内 Prometheus 抓取）。
"""
from __future__ import annotations

import threading

_HIST_BUCKETS = (0.05, 0.1, 0.25, 0.5, 1.0, 2.0, 5.0)


def _escape(val: str) -> str:
    return val.replace("\\", "\\\\").replace("\n", "\\n").replace('"', '\\"')


def _fmt_labels(labels: tuple[tuple[str, str], ...]) -> str:
    if not labels:
        return ""
    parts = [f'{k}="{_escape(v)}"' for k, v in labels]
    return "{" + ",".join(parts) + "}"


class MetricsRegistry:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._counters: dict[tuple[str, tuple[tuple[str, str], ...]], float] = {}
        # key -> [bucket_counts..., total_count, total_sum]
        self._hists: dict[str, list[float]] = {}

    def inc(self, name: str, value: float = 1.0, **labels: str) -> None:
        key = (name, tuple(sorted((k, str(v)) for k, v in labels.items())))
        with self._lock:
            self._counters[key] = self._counters.get(key, 0.0) + value

    def observe(self, name: str, seconds: float) -> None:
        val = max(0.0, float(seconds))
        with self._lock:
            arr = self._hists.get(name)
            if arr is None:
                arr = [0.0] * (len(_HIST_BUCKETS) + 2)
                self._hists[name] = arr
            for i, le in enumerate(_HIST_BUCKETS):
                if val <= le:
                    arr[i] += 1.0
            arr[-2] += 1.0
            arr[-1] += val

    def reset(self) -> None:
        with self._lock:
            self._counters.clear()
            self._hists.clear()

    def render(self, gauges: dict[str, float] | None = None) -> str:
        with self._lock:
            counters = list(self._counters.items())
            hists = {k: list(v) for k, v in self._hists.items()}

        lines: list[str] = []
        seen_types: set[str] = set()

        for (name, labels), val in sorted(counters):
            if name not in seen_types:
                lines.append(f"# TYPE {name} counter")
                seen_types.add(name)
            lines.append(f"{name}{_fmt_labels(labels)} {val:g}")

        for name, arr in sorted(hists.items()):
            lines.append(f"# TYPE {name} histogram")
            for i, le in enumerate(_HIST_BUCKETS):
                lines.append(f'{name}_bucket{{le="{le:g}"}} {arr[i]:g}')
            lines.append(f'{name}_bucket{{le="+Inf"}} {arr[-2]:g}')
            lines.append(f"{name}_sum {arr[-1]:.6f}")
            lines.append(f"{name}_count {arr[-2]:g}")

        if gauges:
            for name, val in sorted(gauges.items()):
                lines.append(f"# TYPE {name} gauge")
                lines.append(f"{name} {val:g}")

        return "\n".join(lines) + ("\n" if lines else "")


metrics = MetricsRegistry()
