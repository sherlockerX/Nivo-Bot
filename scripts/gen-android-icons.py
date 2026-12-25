#!/usr/bin/env python3
"""从随仓库保存的原图编译Nivo的Android图标。需要FFmpeg，无需联网。"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BRAND = ROOT / "assets" / "brand"
RES = ROOT / "android" / "src" / "android" / "app" / "src" / "main" / "res"

# iOS生成器仍导入这几个常量和mark_path，不改变其输入。
STROKE_START = "#015CFB"
STROKE_END = "#0186FB"
TILE_LIGHT = "#FFFFFF"
TILE_DARK = "#0F1B33"

# 启动资源后缀、位图后缀、原稿、前景内缩比例。保留旧版三个入口的资源名。
ICONS = (
    ("", "", "iris.png", 16.5),
    ("_classic_light", "_light", "spectrum.png", 15),
    ("_classic_dark", "_dark", "graphite.png", 17),
    ("_gold", "_gold", "gold.png", 16),
    ("_sunset", "_sunset", "sunset.jpg", 15),
)
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}

# 状态栏会抹去渐变。保留原稿的折线与底环，通过弧线、圆环、菱形和星芒区分款式。
LIGHT_STROKES = (
    "M39,135 C53,109 73,79 88,68 C104,56 114,67 117,86 "
    "C124,120 120,121 137,96 L159,62 C170,45 193,54 179,74 "
    "L146,121 C132,139 112,133 107,118 C102,103 101,83 96,86 "
    "C87,89 71,125 59,145 C50,163 29,156 39,135 Z "
    "M90,162 C89,141 136,123 156,135 C180,151 132,181 103,175 "
    "C95,174 90,169 90,162 Z M110,155 C110,146 138,139 141,146 "
    "C145,154 111,166 110,155 Z"
)
NOTICE_MARKS = {
    "_light": (
        "M78,52 A38,38 0,0 1,150,52 L134,58 A21,21 0,0 0,94,58 Z " + LIGHT_STROKES
    ),
    "_sunset": (
        "M117,17 Q121,35 142,39 Q121,43 117,62 Q113,43 92,39 Q113,35 117,17 Z "
        + LIGHT_STROKES
    ),
    "_dark": (
        "M114,20 a19,19 0,1 1,-0.1,0 Z M114,31 a8,8 0,1 1,-0.1,0 Z "
        "M33,135 C46,111 69,79 85,65 C103,52 117,64 119,84 "
        "C124,121 121,119 139,93 L162,59 C174,40 198,52 182,74 "
        "L147,122 C133,142 110,135 105,118 C100,100 101,84 95,87 "
        "C85,93 69,130 57,149 C45,169 22,159 33,135 Z "
        "M89,165 C88,141 137,122 160,137 C186,154 132,186 101,179 "
        "C92,177 89,172 89,165 Z M110,157 C111,147 140,139 143,147 "
        "C148,156 111,169 110,157 Z"
    ),
    "_gold": (
        "M114,18 L136,39 L114,60 L92,39 Z "
        "M36,134 C49,109 69,79 86,66 C103,53 116,65 118,85 "
        "C123,120 122,119 139,94 L161,60 C173,43 195,54 180,74 "
        "L146,121 C132,141 111,134 106,117 C102,100 101,84 95,87 "
        "C85,93 70,128 58,148 C47,166 24,158 36,134 Z "
        "M89,164 C88,141 136,122 159,136 C185,153 132,184 102,177 "
        "C93,175 89,171 89,164 Z M110,156 C110,147 139,139 142,147 "
        "C147,156 111,168 110,156 Z"
    ),
}

# 沿5号原稿的圆点、折线和镂空圆环描出轮廓。小尺寸留出笔画间隙。
SILHOUETTE = (
    "M662,164 C772,164 772,325 662,325 C552,325 552,164 662,164 Z "
    "M222,792 C266,711 372,537 446,434 C524,318 649,324 680,436 "
    "C698,500 699,631 734,631 C771,631 809,505 921,349 "
    "C997,246 1120,303 1045,420 C952,562 863,751 731,751 "
    "C582,751 636,489 570,489 C528,489 419,757 346,867 "
    "C266,973 148,917 222,792 Z "
    "M520,952 C520,828 792,737 916,824 C1056,923 856,1045 671,1045 "
    "C584,1045 520,1015 520,952 Z "
    "M644,924 C647,867 809,824 842,868 C882,921 652,1002 644,924 Z"
)


def mark_path() -> str:
    """读取旧版iOS生成器使用的路径。"""
    svg = (BRAND / "nanomuse-mark.svg").read_text(encoding="utf-8")
    match = re.search(r'<path[^>]*\sd="([^"]+)"', svg)
    if not match:
        sys.exit("assets/brand/nanomuse-mark.svg: no <path d=...>")
    return match.group(1)


def adaptive(suffix: str, inset: float) -> str:
    """按原稿的留白设置比例，避免圆形桌面裁掉笔画。"""
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- nanoMuse: 由scripts/gen-android-icons.py生成，日夜共用同一款原图。 -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground>
        <inset android:drawable="@mipmap/ic_launcher_foreground{suffix}"
            android:inset="{inset}%" />
    </foreground>
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
'''


def vector(size: int, viewport: int, path: str = SILHOUETTE, center: int = 627) -> str:
    """桌面单色蒙版留出运动空间；通知图标占据约20dp。"""
    offset = viewport // 2 - center
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- nanoMuse: 由scripts/gen-android-icons.py生成，颜色由系统指定。 -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{size}dp" android:height="{size}dp"
    android:viewportWidth="{viewport}" android:viewportHeight="{viewport}">
    <group android:translateX="{offset}" android:translateY="{offset}">
        <path android:fillColor="#FFFFFFFF" android:fillType="evenOdd"
            android:pathData="{path}" />
    </group>
</vector>
'''


def raster(source: Path, pixels: int) -> bytes:
    """仅按Android密度编译位图，原稿不进入安装包。"""
    command = [
        "ffmpeg",
        "-nostdin",
        "-v",
        "error",
        "-i",
        str(source),
        "-vf",
        f"scale={pixels}:{pixels}:flags=lanczos,format=rgb24",
        "-map_metadata",
        "-1",
        "-frames:v",
        "1",
        "-c:v",
        "png",
        "-f",
        "image2pipe",
        "pipe:1",
    ]
    return subprocess.run(command, stdout=subprocess.PIPE, check=True).stdout


def resources() -> dict[Path, bytes]:
    """先生成完整资源集，再写回，避免工具缺失导致半更新。"""
    output = {
        RES / "drawable/ic_launcher_monochrome.xml": vector(108, 1860).encode(),
        RES / "drawable/ic_stat_nanomuse.xml": vector(24, 1060).encode(),
        # 系统通知头按应用读取图标。为其分配独立的资源名，保留桌面组件和五个别名。
        RES / "mipmap-anydpi-v26/nm_nivo_application.xml": adaptive("", 16).encode(),
    }
    for launcher, suffix, filename, inset in ICONS:
        if suffix:
            mark = vector(24, 184, NOTICE_MARKS[suffix], 108)
            output[RES / "drawable" / f"nm_stat_nivo{suffix}.xml"] = mark.encode()
        source = BRAND / "nivo-android" / filename
        xml = adaptive(suffix, inset).encode()
        name = f"ic_launcher{launcher}.xml"
        output[RES / "mipmap-anydpi-v26" / name] = xml
        if not launcher or launcher.startswith("_classic"):
            output[RES / "mipmap-night-anydpi-v26" / name] = xml
        for density, scale in DENSITIES.items():
            folder = RES / f"mipmap-{density}"
            image = raster(source, round(108 * scale))
            output[folder / f"ic_launcher_foreground{suffix}.png"] = image
            if not launcher:
                legacy = raster(source, round(48 * scale))
                output[folder / "ic_launcher.png"] = legacy
                night = RES / f"mipmap-night-{density}"
                output[night / "ic_launcher.png"] = legacy
                output[night / "ic_launcher_foreground.png"] = image
    return output


def main() -> int:
    """生成或只读校验全部Android图标。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="仅检查图标是否为最新")
    options = parser.parse_args()
    output = resources()
    changed = 0
    for path, data in output.items():
        if path.exists() and path.read_bytes() == data:
            continue
        changed += 1
        print(path.relative_to(ROOT))
        if not options.check:
            path.parent.mkdir(exist_ok=True, parents=True)
            path.write_bytes(data)
    print(f"Android: {len(output)} resources, {changed} differences")
    return int(options.check and changed > 0)


if __name__ == "__main__":
    sys.exit(main())
