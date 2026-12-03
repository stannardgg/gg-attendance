"""管理端实时变更通道（/api/v1/admin/live）场景。

链路证据：管理端写接口 → 数据库事务提交 → AdminChangeBroadcaster 广播 →
客户端 1.5 秒内收到 EVT_*_CHANGED。事件只含 type/scope（如 class:12），
不含数据本体——前端按 scope refetch，数据权限由 GET 接口的 DataScope 把关。

场景：
1. 未携带令牌的连接拿不到 EVT_CONNECTED：握手 101 先放行（浏览器 WS 契约口径），
   afterConnectionEstablished 验签失败后以 1008 POLICY_VIOLATION 关闭。
2. 管理员新建班级 → 1.5 秒内收到 EVT_CLASS_CHANGED（scope=class:{id}）；
   删除班级 → 再次收到（归档与物理删除两个分支都发事件）。
   用例自己造数据、随机后缀防撞，结束即删，不留组织骨架。
"""
from __future__ import annotations

import uuid

import flows
from conftest import ADMIN_PWD, ADMIN_USER, BASE
from e2e_client import Client
from ws import LiveChannel


def _admin_channel(token: str) -> LiveChannel:
    return LiveChannel(BASE, 0, token, path=f"/api/v1/admin/live?token={token}")


def test_admin_live_rejects_anonymous():
    ch = LiveChannel(BASE, 0, "", path="/api/v1/admin/live")
    try:
        assert ch.wait_for("EVT_CONNECTED", timeout=2.0) is None, (
            "未携带令牌的连接不应收到 EVT_CONNECTED"
        )
        assert ch.events == []
    finally:
        ch.sock.close()


def test_admin_live_pushes_class_change():
    token = flows.login(BASE, ADMIN_USER, ADMIN_PWD)
    client = Client(BASE, token)
    ch = _admin_channel(token)
    try:
        assert ch.wait_for("EVT_CONNECTED", timeout=2.0) is not None, (
            "教师/管理员令牌应能订阅管理端实时通道"
        )

        sfx = uuid.uuid4().hex[:8].upper()
        created = client.ok("/api/v1/admin/classes", {
            "code": f"WS{sfx}",
            "name": f"实时同步冒烟{sfx}",
            "grade": "2026",
            "remark": "test_admin_live_pushes_class_change 自动清理",
        }, method="POST")
        cid = created.data["id"]

        evt = ch.wait_for("EVT_CLASS_CHANGED", timeout=1.5)
        assert evt is not None, "新建班级 1.5 秒内未收到 EVT_CLASS_CHANGED"
        assert evt["scope"] == f"class:{cid}"

        client.ok(f"/api/v1/admin/classes/{cid}", method="DELETE")
        evt2 = ch.wait_for("EVT_CLASS_CHANGED", timeout=1.5)
        assert evt2 is not None, "删除班级 1.5 秒内未收到 EVT_CLASS_CHANGED"
    finally:
        ch.sock.close()
