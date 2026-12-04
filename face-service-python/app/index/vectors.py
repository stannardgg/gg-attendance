"""向量库：1:N 比对的索引。

★ 设计演进（CR-002 → CR-031）：
  单一写入口原则下，向量由 Java 写 face_vector 表，Python 通过
  GET /internal/face/vectors 拉取快照（支持 ETag / 304 条件请求）。

1:N 搜索不引入 FAISS 之类的库：
  - 万级以内 512 维 float32 矩阵不过几十 MB，BLAS 矩阵乘毫秒级；
  - CR-031 支持按本场 session_expected 应到学生子集过滤（candidate_ids），
    把全校 1:N 收敛为本班 1:K（几十人），同时消除跨班相似脸导致的 margin 误拒；
  - 少一个重依赖，少一类「索引文件损坏」的故障模式。
"""
from __future__ import annotations

import json
import os
import threading
from collections.abc import Collection

import numpy as np


class VectorIndex:
    """studentId → 512 维向量的内存索引。线程安全（模型服务是多 worker 的）。

    CR-031：按 studentId 预排序并记下每个学生的起止行，检索时用
    ``np.maximum.reduceat`` 一次性做「按学生取最大」，替代逐行 Python 循环——
    5000 人 × 5 样本时 25000 次字典操作变成一次向量化归约（<1ms），
    并支持按会话应到名单（candidate_ids）只对候选行做点积。
    """

    def __init__(self) -> None:
        self._ids: list[int] = []
        self._matrix: np.ndarray | None = None
        self._uniq: np.ndarray | None = None      # 去重后的 studentId（升序 int64）
        self._starts: np.ndarray | None = None    # 每个学生在矩阵里的起始行
        self._ends: np.ndarray | None = None      # 每个学生在矩阵里的结束行（开区间）
        self._lock = threading.Lock()

    def replace_all(self, pairs: list[tuple[int, list[float] | np.ndarray]]) -> int:
        """整体替换（加载/刷新都走这里，避免半新半旧的状态）。"""
        if not pairs:
            with self._lock:
                self._ids, self._matrix = [], None
                self._uniq, self._starts, self._ends = None, None, None
            return 0
        id_arr = np.asarray([int(p[0]) for p in pairs], dtype=np.int64)
        mat = np.asarray([p[1] for p in pairs], dtype=np.float32)
        norms = np.linalg.norm(mat, axis=1, keepdims=True)
        norms[norms == 0] = 1.0
        mat = mat / norms
        order = np.argsort(id_arr, kind="stable")
        id_arr = id_arr[order]
        mat = np.ascontiguousarray(mat[order])
        uniq, starts = np.unique(id_arr, return_index=True)
        ends = np.empty_like(starts)
        if starts.size > 1:
            ends[:-1] = starts[1:]
        ends[-1] = id_arr.size
        with self._lock:
            self._ids, self._matrix = id_arr.tolist(), mat
            self._uniq, self._starts, self._ends = uniq, starts, ends
        return len(id_arr)

    def load_json(self, path: str) -> int:
        """从 JSON 文件加载，格式：[{"studentId": 1, "vector": [...]}, ...]。

        这是 calibrate.py / 标定数据的落点，也是 B4 前唯一的真实数据源。
        """
        if not os.path.exists(path):
            return 0
        with open(path, encoding="utf-8") as fh:
            data = json.load(fh)
        return self.replace_all([(int(d["studentId"]), d["vector"]) for d in data])

    def size(self) -> int:
        with self._lock:
            return len(self._ids)

    def student_count(self) -> int:
        with self._lock:
            return 0 if self._uniq is None else int(self._uniq.size)

    def search_top2(
        self,
        emb: np.ndarray,
        candidate_ids: Collection[int] | None = None,
    ) -> tuple[int | None, float, float | None]:
        """返回 (top1_student_id, top1_sim, top2_sim)。

        top2 用于 MARGIN_THRESHOLD：top1 与 top2 差距太小说明"像两个人"，
        即使 top1 过阈值也要送人工复核（§10.2）。
        传入 ``candidate_ids`` 时只在该学生子集内检索与算 margin（会话级 1:K）。
        """
        with self._lock:
            if self._matrix is None or self._uniq is None or self._uniq.size == 0:
                return None, -1.0, None
            mat = self._matrix
            uniq = self._uniq
            starts = self._starts
            ends = self._ends

        v = np.asarray(emb, dtype=np.float32).ravel()
        if candidate_ids is not None:
            if not candidate_ids:
                return None, -1.0, None
            cands = np.unique(np.asarray(list(candidate_ids), dtype=np.int64))
            pos = np.searchsorted(uniq, cands)
            valid = (pos < uniq.size) & (uniq[np.minimum(pos, uniq.size - 1)] == cands)
            pos = pos[valid]
            if pos.size == 0:
                return None, -1.0, None
            s_arr = starts[pos]
            e_arr = ends[pos]
            counts = e_arr - s_arr
            sub_starts = np.zeros(pos.size, dtype=np.intp)
            if pos.size > 1:
                np.cumsum(counts[:-1], out=sub_starts[1:])
            row_idx = (np.arange(int(counts.sum()), dtype=np.intp)
                       - np.repeat(sub_starts, counts)
                       + np.repeat(s_arr, counts))
            sims = mat[row_idx] @ v
            best = np.maximum.reduceat(sims, sub_starts)
            cand_uniq = uniq[pos]
        else:
            sims = mat @ v
            # ★ 必须按 studentId 聚合取最大值再比：
            #   一个学生会有 5~10 条样本向量（face_vector 本来就是多行），
            #   直接按行排序会让"同一个人的两条样本"占掉 top1 和 top2，
            #   margin 恒为 0 → 所有正常签到都被判"像两个人"而失败。
            best = np.maximum.reduceat(sims, starts)
            cand_uniq = uniq

        if best.size == 1:
            return int(cand_uniq[0]), float(best[0]), None
        # argpartition 取前二再排序：O(N) 而不是整体排序的 O(N log N)
        top = np.argpartition(-best, 1)[:2]
        top = top[np.argsort(-best[top], kind="stable")]
        return int(cand_uniq[top[0]]), float(best[top[0]]), float(best[top[1]])


_index = VectorIndex()


def index() -> VectorIndex:
    return _index
