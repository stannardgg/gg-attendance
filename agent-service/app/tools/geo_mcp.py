"""定位 MCP 客户端（CR-030）。

**为什么 Agent 直连 MCP，而不是让 Java 代转**：MCP 是「把外部能力暴露给模型」的协议，
Java 的工具目录负责的是**业务数据与写操作**的授权边界。定位/地理编码是只读的公开数据，
不涉及任何学生信息，把它塞进 Java 目录反而要在 Java 里再实现一遍 MCP 传输层。
边界因此划成两条：
  - 业务数据 → Java catalog（权限、审计、撤销都在那边）
  - 公开地理能力 → 本模块，硬编码白名单，模型只能看到这三个工具

**白名单不是可配置项**。MCP 服务端将来若新增 `geocode_batch` 之类的工具，
模型也调不到——避免「服务端升级 = Agent 悄悄多了一项能力」。

**未配置 GEO_MCP_URL 时整个模块静默关闭**：工具不出现在 prompt 里，
主链路（签到、查考勤）不受任何影响。这是刻意的，定位是增值能力，
不能因为一个 sidecar 没起来就让全班查不了考勤。
"""

from __future__ import annotations

import asyncio
import json
import logging
from concurrent.futures import ThreadPoolExecutor
from typing import Any

from app.config import settings
from app.tools.catalog import ToolError

log = logging.getLogger(__name__)

# 逻辑名 → (MCP 工具名, 说明, 参数 schema)
# MCP 服务端是 osm-mcp（MIT，无需 Key）；工具名与入参以它为准。
_GEO_TOOLS: dict[str, dict[str, Any]] = {
    "geo_reverse_geocode": {
        "mcp": "reverse_geocode",
        "description": "把 WGS84 经纬度换成中文地址（街道/建筑级）。用户问「这个坐标在哪」"
                       "或拿到签到锚点后要描述地点时使用。",
        "parameters": {
            "type": "object",
            "properties": {
                "lat": {"type": "number", "description": "纬度（WGS84）"},
                "lon": {"type": "number", "description": "经度（WGS84）"},
            },
            "required": ["lat", "lon"],
        },
    },
    "geo_geocode_address": {
        "mcp": "geocode",
        "description": "把地址或地点名换成经纬度。用户给出「教学楼 A」这类文字位置、"
                       "需要换算成坐标再算距离时使用。",
        "parameters": {
            "type": "object",
            "properties": {"address": {"type": "string", "description": "地址或地点名"}},
            "required": ["address"],
        },
    },
    "geo_distance": {
        "mcp": "straight_line_distance",
        "description": "计算两个 WGS84 坐标之间的直线距离（米）。用户问「我离签到点多远」"
                       "时，用 get_session_summary 拿到的 anchorLat/anchorLng 作为其中一点。",
        "parameters": {
            "type": "object",
            "properties": {
                "lat1": {"type": "number", "description": "点 1 纬度"},
                "lon1": {"type": "number", "description": "点 1 经度"},
                "lat2": {"type": "number", "description": "点 2 纬度"},
                "lon2": {"type": "number", "description": "点 2 经度"},
            },
            "required": ["lat1", "lon1", "lat2", "lon2"],
        },
    },
}


def enabled() -> bool:
    return bool(getattr(settings, "geo_mcp_url", ""))


def specs() -> list[dict[str, Any]]:
    """给 planner 的 OpenAI 风格工具定义；未启用时返回空列表。"""
    if not enabled():
        return []
    return [
        {
            "type": "function",
            "function": {
                "name": name,
                "description": spec["description"],
                "parameters": spec["parameters"],
            },
        }
        for name, spec in _GEO_TOOLS.items()
    ]


def is_geo_tool(name: str) -> bool:
    return name in _GEO_TOOLS


def invoke(name: str, params: dict[str, Any]) -> dict[str, Any]:
    """同步调用 MCP。超时/失败抛 ToolError，由 tool_node 走统一的失败话术。"""
    spec = _GEO_TOOLS.get(name)
    if spec is None:
        raise ToolError("FA-9002", f"未知的地理工具：{name}")
    if not enabled():
        raise ToolError("FA-9002", "定位服务未启用")

    args = _adapt(spec["mcp"], params)
    try:
        # asyncio.run 不能在已有事件循环的线程里跑（Streamlit 会占着主线程），
        # 因此固定丢到独立线程执行，超时由 future 控制。
        with ThreadPoolExecutor(max_workers=1) as pool:
            text = pool.submit(lambda: asyncio.run(_call_mcp(spec["mcp"], args))).result(timeout=10)
    except Exception as exc:  # noqa: BLE001 —— 网络/协议错误统一降级
        log.warning("geo-mcp-failed tool=%s err=%s", name, exc)
        raise ToolError("FA-9002", "定位服务暂时不可用，请稍后重试") from exc

    try:
        return _parse(text) if text else {}
    except ValueError:
        # Nominatim 偶尔返回纯文本错误；原样带回，至少让人能看出发生了什么
        return {"text": text}


def _parse(text: str) -> dict[str, Any]:
    """解析 MCP 返回。

    osm-mcp 的内容是「数据安全声明 + JSON」两段（声明是给别人抄的提示词，
    不是数据），直接 json.loads 必然失败。只取第一个 `{` 到最后一个 `}`，
    解析不出来才降级为纯文本——把整段原样当 `text` 交给模型，等于让它自己去
    数括号，实测它会把声明里的句子当结论。
    """
    start, end = text.find("{"), text.rfind("}")
    if start >= 0 and end > start:
        try:
            parsed = json.loads(text[start:end + 1])
            if isinstance(parsed, dict):
                return parsed
        except json.JSONDecodeError:
            pass
    raise ValueError("not a json payload")


def _adapt(mcp_tool: str, params: dict[str, Any]) -> dict[str, Any]:
    """把业务参数名收敛到 MCP 工具的入参名，并补上中文返回与默认值。

    坐标系在这里不做换算：上游约定就是 WGS84，换算在 Java 入口已经做过一次。
    这里再换一次只会把「已经归一的坐标」当成 GCJ-02 二次偏移。
    """
    if mcp_tool == "straight_line_distance":
        return {
            "from": f"{float(params['lat1'])},{float(params['lon1'])}",
            "to": f"{float(params['lat2'])},{float(params['lon2'])}",
            "language": "zh",
        }
    if mcp_tool == "reverse_geocode":
        return {"latitude": float(params["lat"]), "longitude": float(params["lon"]), "language": "zh"}
    if mcp_tool == "geocode":
        # limit=1：模型一次只需要最可能的那个点，多返回几条反而会挑错
        return {"query": str(params["address"]), "limit": 1, "language": "zh"}
    return params


async def _call_mcp(tool: str, args: dict[str, Any]) -> str:
    # 延迟导入：没装 mcp 包时整个功能不可用，但不影响服务启动与其它测试
    from mcp import ClientSession
    from mcp.client.streamable_http import streamablehttp_client

    async with streamablehttp_client(settings.geo_mcp_url) as (read, write, _):
        async with ClientSession(read, write) as session:
            await session.initialize()
            result = await session.call_tool(tool, arguments=args)
            parts = [c.text for c in result.content if getattr(c, "type", "") == "text"]
            text = "\n".join(parts)
            # MCP 的 isError 不会抛异常，只是把错误文本放进 content。
            # 不主动判它，上游会把「fetch failed」当成地址原样回给老师。
            if getattr(result, "isError", False):
                raise RuntimeError(text or "MCP 工具返回错误")
            return text
