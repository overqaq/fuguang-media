#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""blackfix_ D5（黑边审计 20261219 §四 D5）：四边黑边带厚机检。

一条命令量出每张截图「上/左/右/下」四条底色带的像素厚度，任一条超过阈值即 FAIL。
断言的边可配（默认只断言左右两条侧边）：hero 页 hero 下方本来就是内容区，
把「下带」当黑框会误判；顶带在 TV 首页/详情页已推到物理边（blackfix_ D2/D1），
需要时可用 --edges top,left,right 一起断言。

用法:
  python3 checks/check_no_black_bands.py <png|目录>... [--bg 0B0B0C] [--tol 6]
                                         [--max 8] [--edges left,right]
退出码: 0=全 PASS / 1=有 FAIL / 2=用法或环境错

口径说明（与审计同源，勿改判据口径不改本文件）:
  - 底色 = 页面背景 token（TV 端 TvPalette.Bg = #0B0B0C，手机/平板 FanqieColors.Ink
    = #0B0E12）。近黑判定 = 三通道与底色差均 ≤ tol。
  - 「带厚」= 从物理边向内扫，到第一个非底色像素为止的像素数。
  - 满载态才测：空态/骨架屏的暗底会让带厚失真（审计首拍即踩过这坑），
    截图必须先在 dump 里见到内容文本。

2026-12-20 改严（主人令「脚本肯定要改得更严一点」）：
  旧版每条边只扫**一条线**（左/右取 y=35% 那一行，上/下取中间那一列），一条线定生死，
  会被两种东西骗：
    1) hero 自带的左侧变暗渐变（海报本身很暗）——main tip 详情页实拍被误报「左 57px」，
       而像素探针证实 x=2 那一列 y=0~640 全是海报色，画面其实铺到了物理边；
    2) hero 下方本来就是内容区，单行扫描落在那里就把内容内缩当黑边。
  新版：**沿边等距取 SAMPLES 条扫描线，只有「整条边都内缩」才算黑边**——断言条件 =
  带厚超阈的扫描线占比 ≥ COVERAGE（默认 0.9）**且** 中位带厚超阈。
  真黑边 = 整条边一起内缩 → 占比接近 100% → 依旧 FAIL（改前 tv 详情页左 276px /
  首页上 56px 两张旧证依旧抓红）；hero 下方内容区本来就有内缩（电视首页下半屏
  左内缩 40px、详情页 276px）只占半条边 → 占比不够 → 不再误报。
"""
import os
import statistics
import sys
from collections import Counter

try:
    from PIL import Image
except ImportError:  # pragma: no cover
    print("FAIL: 需要 Pillow（python3 -m pip install pillow）")
    sys.exit(2)


def hex_to_rgb(text):
    text = text.lstrip('#')
    if len(text) != 6:
        raise ValueError(text)
    return tuple(int(text[i:i + 2], 16) for i in (0, 2, 4))


def near(px, bg, tol):
    return all(abs(px[i] - bg[i]) <= tol for i in range(3))


# 沿边等距取的扫描线条数（不含两端，避开圆角与状态栏边缘）。
SAMPLES = 41
# 黑边认定：超阈扫描线至少要占这么多比例（整条边都内缩才叫黑边）。
COVERAGE = 0.9

# 自检样本（改前红 / 改后绿 / 误报回归，全部是已提交的实拍）。
# 跑法：python3 checks/check_no_black_bands.py --selftest
SELFTEST = [
    ('outputs/evidence/blackaudit_20261219/03_vod_browse.png', 'top,left,right', '0B0B0C', 'FAIL'),
    ('outputs/evidence/blackaudit_20261219/02_home_loaded.png', 'top', '0B0B0C', 'FAIL'),
    ('outputs/evidence/blackaudit_20261219/after_tv_detail_final.png', 'top,left,right', '0B0B0C', 'PASS'),
    ('outputs/evidence/blackaudit_20261219/after_tv_home_final.png', 'top,left,right', '0B0B0C', 'PASS'),
    ('outputs/evidence/blackaudit_20261219/after_phone_vod.png', 'left,right', '0B0E12', 'PASS'),
    ('outputs/evidence/blackaudit_20261219/after_tablet_vod.png', 'left,right', '0B0E12', 'PASS'),
    # 暗色海报 + hero 下方内容区内缩：旧版单行扫描会误报「左 57px」（2026-12-20）。
    ('outputs/evidence/blackaudit_20261219/falsepos_dark_hero_art.png', 'top,left,right', '0B0B0C', 'PASS'),
]


def _scan_line(px, w, h, edge, at, bg, tol):
    """一条扫描线上的带厚：从物理边向内，到第一个非底色像素为止。"""
    if edge == 'left':
        return next((x for x in range(w // 2) if not near(px[x, at], bg, tol)), w // 2)
    if edge == 'right':
        return next((w - 1 - x for x in range(w - 1, w // 2, -1) if not near(px[x, at], bg, tol)), w // 2)
    if edge == 'top':
        return next((y for y in range(h // 2) if not near(px[at, y], bg, tol)), h // 2)
    return next((h - 1 - y for y in range(h - 1, int(h * 0.2), -1) if not near(px[at, y], bg, tol)), h // 2)


def bands(img, bg, tol, samples=SAMPLES, max_band=8):
    """返回每条边的 (中位带厚, 最大带厚, 超阈扫描线占比)。

    黑边 = 整条边一起内缩：超阈线占比 ≥ COVERAGE 且中位带厚超阈才算。
    只占半条边的内缩（hero 下方内容区、暗色海报渐变）占比不够 → 不误报。
    """
    w, h = img.size
    px = img.load()
    out = {}
    for edge in ('top', 'left', 'right', 'bottom'):
        across = w if edge in ('top', 'bottom') else h
        vals = [
            _scan_line(px, w, h, edge, int((i + 1) * across / (samples + 1)), bg, tol)
            for i in range(samples)
        ]
        over = sum(1 for v in vals if v > max_band) / len(vals)
        out[edge] = (int(statistics.median(vals)), max(vals), round(over, 2))
    return out


def dominant_bg(img, sample=48):
    """兜底：未给 --bg 时取四边中位色当底色（截图窗口背景）。"""
    w, h = img.size
    px = img.load()
    edge = [px[x, 1] for x in range(0, w, max(1, w // sample))]
    edge += [px[x, h - 2] for x in range(0, w, max(1, w // sample))]
    counter = Counter(edge)
    return counter.most_common(1)[0][0]


def collect(paths):
    out = []
    for p in paths:
        if os.path.isdir(p):
            out += sorted(os.path.join(p, f) for f in os.listdir(p) if f.lower().endswith(('.png', '.jpg', '.jpeg')))
        elif os.path.isfile(p):
            out.append(p)
        else:
            print(f"FAIL: 找不到 {p}")
            sys.exit(2)
    return out


def selftest():
    """钉死判据口径：改前样本必须红、改后与误报样本必须绿。

    样本路径按仓库根解析（不靠调用时的 CWD），这样挂进 run_all_checks.sh 从哪跑都一样。
    """
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    bad = 0
    for path, edge_str, bg_hex, expect in SELFTEST:
        full = os.path.join(root, path)
        if not os.path.isfile(full):
            print(f"SELFTEST FAIL 缺样本 {path}")
            bad += 1
            continue
        with Image.open(full) as im:
            measured = bands(im.convert('RGB'), hex_to_rgb(bg_hex), 6, max_band=8)
        edges = tuple(e.strip() for e in edge_str.split(','))
        hit = [e for e in edges if measured[e][0] > 8 and measured[e][2] >= COVERAGE]
        got = 'FAIL' if hit else 'PASS'
        ok = got == expect
        bad |= 0 if ok else 1
        print(
            f"{'ok  ' if ok else 'FAIL'} {os.path.basename(path)} 期望{expect} 实得{got}"
            + (f" 超标 {'+'.join(hit)}" if hit else '')
        )
    print(f"check_no_black_bands selftest: {'FAIL' if bad else 'PASS'} 共 {len(SELFTEST)} 样本")
    return 1 if bad else 0


def main(argv):
    args = [a for a in argv]
    if not args:
        print(__doc__)
        return 2
    if args[0] == '--selftest':
        return selftest()
    bg = None
    tol = 6
    max_band = 8
    coverage = COVERAGE
    edges = ('left', 'right')
    positional = []
    i = 0
    while i < len(args):
        a = args[i]
        if a == '--bg':
            bg = hex_to_rgb(args[i + 1]); i += 2
        elif a == '--tol':
            tol = int(args[i + 1]); i += 2
        elif a == '--max':
            max_band = int(args[i + 1]); i += 2
        elif a == '--edges':
            edges = tuple(e.strip() for e in args[i + 1].split(',')); i += 2
        elif a == '--coverage':
            coverage = float(args[i + 1]); i += 2
        else:
            positional.append(a); i += 1
    files = collect(positional)
    if not files:
        print("FAIL: 没有可测图片")
        return 2
    unknown = [e for e in edges if e not in ('top', 'left', 'right', 'bottom')]
    if unknown:
        print(f"FAIL: --edges 取值非法 {unknown}")
        return 2

    fail = 0
    for f in files:
        with Image.open(f) as im:
            im = im.convert('RGB')
            use_bg = bg or dominant_bg(im)
            measured = bands(im, use_bg, tol, max_band=max_band)
        bad = [e for e in edges if measured[e][0] > max_band and measured[e][2] >= coverage]
        verdict = 'FAIL' if bad else 'PASS'
        fail |= 1 if bad else 0
        label = {'top': '上', 'left': '左', 'right': '右', 'bottom': '下'}
        detail = ' '.join(
            f"{label[e]}={measured[e][0]}px(最大{measured[e][1]},整边占比{int(measured[e][2] * 100)}%)"
            for e in ('top', 'left', 'right', 'bottom')
        )
        print(
            f"{verdict} {os.path.basename(f)} {detail} "
            f"(底色 #{use_bg[0]:02X}{use_bg[1]:02X}{use_bg[2]:02X} 阈值 {max_band}px "
            f"断言边 {'+'.join(edges)} 沿边 {SAMPLES} 线，整边占比≥{int(coverage * 100)}% 才算黑边)"
            + (f" ← 超标 {'+'.join(bad)}" if bad else '')
        )
    print(f"check_no_black_bands: {'FAIL' if fail else 'PASS'} 共 {len(files)} 张")
    return fail


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
