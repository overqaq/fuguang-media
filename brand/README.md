# 浮光 · 品牌资产（A 案「浮光之环」）

设计定稿：「浮光之环」矢量图标与多尺寸导出资产。

## 配色

| Token | 色值 | 用途 |
|---|---|---|
| Ink | `#0B0E12` | 主底色、Android 自适应图标背景 |
| Ember | `#E6B08C` | 光环主色 |
| Light | `#F6D9C6` | 光点、光环高光 |
| Deep | `#C98A5E` | 光环渐变尾部 |
| Steel | `#3A4654` | 水平面 |
| Paper | `#F6F1EA` | 浅底版背景 |
| Light Ink | `#B4632F` | 浅底版图形色 |

## 文件

| 文件 | 说明 |
|---|---|
| `fuguang-icon.svg` | 图标-only，暗底圆角方，主资产 |
| `fuguang-horizontal.svg` | 横版：图标 + 「浮光」字标，用于深色背景 |
| `fuguang-vertical.svg` | 竖版：图标 + 「浮光」字标，用于启动页/海报 |
| `fuguang-mono.svg` | 单色透明底，用于单色印刷/压印/跟随底色 |
| `fuguang-light.svg` | 浅底版：暖灰底 + 深琥珀图形，用于白/浅灰底 |
| `png/fuguang-icon-{16,32,48,96,192,512}.png` | 图标-only 位图导出，qlmanage 渲染 |

字标使用系统中文黑体（PingFang SC / Hiragino Sans GB / Noto Sans CJK SC），字重 600。
横版/竖版按深色背景设计，浅色背景请用 `fuguang-light.svg` 或单色版换色。

## Android 图标映射

- 自适应图标：`mipmap-anydpi-v26/ic_launcher.xml`、`ic_launcher_round.xml`
  - 背景：`@color/ic_launcher_background` = `#0B0E12`
  - 前景：`drawable/ic_launcher_foreground.xml`（108×108，图形按 0.42 缩放收在 66dp 安全区内，四周留约 6dp 呼吸位，避免圆形遮罩裁到顶部光点）
- 传统图标：`mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` 与 `ic_launcher_round.png`
  - 尺寸 48/72/96/144/192，由 `fuguang-icon.svg` 与圆形裁切版渲染
- 桌面显示名仍为 `@string/app_name` = 「浮光」，本次不改。
