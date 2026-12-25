#!/usr/bin/env python3
"""S1 收源脚本（浮光流水线第一步，VPS 车道）。

模块划分：

* :mod:`.norm`   —— 通用规范化层（S1 与 S11 EPG 兜底共用同一套规则）；
* :mod:`.parse`  —— M3U / TVBox ``名称,URL`` / ``#genre#`` 解析；
* :mod:`.fetch`  —— ``curl --noproxy '*'`` 抓取、截断护栏、失败回落；
* :mod:`.trim`   —— 分类配额 + 类内可播率/冷启动均衡 + 人工白名单裁剪；
* :mod:`.pipeline` —— 编排、产出（``sources.m3u`` / ``subscription.json`` /
  运行报告）、version 递增与幂等；
* :mod:`.cli`    —— 命令行入口。

产出**入库不下发**：本包只写 ``server/source_intake/out/``，绝不改 ``app/``
下的端上下发文件（流水线四格约束 8）。
"""

__version__ = "1.0.0"

__all__ = ["__version__"]
