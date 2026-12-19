"""Generate deterministic fictional chat screenshots for offline OCR evaluation.

All names and messages are fictional. Run with Pillow installed:

    python eval/generate_ocr_samples.py

The images + ground_truth.json are written to eval/results/ocr_samples/.
They are synthetic approximations of common chat UIs (light/dark, group labels,
plain timestamped export, and a noisy/blurred variant) for measuring the
Tesseract fallback. They do not contain real user data.
"""

from __future__ import annotations

import argparse
import json
import random
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "results" / "ocr_samples"

FONT_CANDIDATES = [
    "C:/Windows/Fonts/msyh.ttc",
    "C:/Windows/Fonts/msyhbd.ttc",
    "C:/Windows/Fonts/simhei.ttf",
    "/System/Library/Fonts/PingFang.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
]


def find_font() -> str:
    for path in FONT_CANDIDATES:
        if Path(path).exists():
            return path
    raise SystemExit("No CJK font found; pass --font /path/to/cjk-font.ttf")


def wrap_text(draw: ImageDraw.ImageDraw, text: str, font: ImageFont.FreeTypeFont,
              max_width: int) -> list[str]:
    lines: list[str] = []
    current = ""
    for ch in text:
        trial = current + ch
        if current and draw.textlength(trial, font=font) > max_width:
            lines.append(current)
            current = ch
        else:
            current = trial
    if current:
        lines.append(current)
    return lines


def draw_bubble_chat(draw: ImageDraw.ImageDraw, messages: list[dict], *,
                     width: int, top: int, font: ImageFont.FreeTypeFont,
                     small_font: ImageFont.FreeTypeFont,
                     dark: bool, group_labels: bool, accent: tuple[int, int, int],
                     left_bg: tuple[int, int, int], right_bg: tuple[int, int, int],
                     text_color: tuple[int, int, int], max_width: int = 640) -> int:
    y = top
    pad_x, pad_y = 18, 12
    for msg in messages:
        side = msg["side"]
        lines = wrap_text(draw, msg["text"], font, max_width - 2 * pad_x)
        line_h = int(font.size * 1.35)
        bubble_w = max(int(draw.textlength(line, font=font)) for line in lines) + 2 * pad_x
        bubble_h = line_h * len(lines) + 2 * pad_y
        if group_labels and side == "left":
            draw.text((36, y), msg["speaker"], font=small_font, fill=accent)
            y += int(small_font.size * 1.45)
        if side == "left":
            x0 = 32
            color = left_bg
        else:
            x0 = width - 32 - bubble_w
            color = right_bg
        draw.rounded_rectangle((x0, y, x0 + bubble_w, y + bubble_h), radius=14,
                               fill=color)
        ty = y + pad_y
        for line in lines:
            draw.text((x0 + pad_x, ty), line, font=font, fill=text_color)
            ty += line_h
        y += bubble_h + 20
    return y


def render_bubble_sample(spec: dict, font_path: str) -> Image.Image:
    width, height = spec["size"]
    dark = spec.get("dark", False)
    bg = (24, 24, 26) if dark else (237, 237, 237)
    topbar = (38, 38, 42) if dark else (247, 247, 247)
    text_color = (240, 240, 240) if dark else (28, 28, 28)
    left_bg = (58, 58, 62) if dark else (255, 255, 255)
    right_bg = (54, 112, 68) if dark else (149, 236, 105)
    accent = (150, 200, 235) if dark else (70, 110, 150)

    img = Image.new("RGB", (width, height), bg)
    draw = ImageDraw.Draw(img)
    title_font = ImageFont.truetype(font_path, 28)
    font = ImageFont.truetype(font_path, spec.get("font_size", 24))
    small_font = ImageFont.truetype(font_path, 19)
    draw.rectangle((0, 0, width, 68), fill=topbar)
    draw.text((28, 18), spec["title"], font=title_font, fill=text_color)
    if spec.get("timestamp"):
        draw.text((width // 2 - 80, 86), spec["timestamp"], font=small_font, fill=(130, 130, 130))
    end_y = draw_bubble_chat(
        draw, spec["messages"], width=width, top=120, font=font, small_font=small_font,
        dark=dark, group_labels=spec.get("group", False), accent=accent,
        left_bg=left_bg, right_bg=right_bg, text_color=text_color,
        max_width=min(640, width - 180),
    )
    if end_y > height:
        raise ValueError(f"{spec['id']} needs height >= {end_y}, got {height}")
    return img


def render_plain_sample(spec: dict, font_path: str) -> Image.Image:
    width, height = spec["size"]
    img = Image.new("RGB", (width, height), (255, 255, 255))
    draw = ImageDraw.Draw(img)
    font = ImageFont.truetype(font_path, 23)
    y = 36
    for line in spec["lines"]:
        for wrapped in wrap_text(draw, line, font, width - 64):
            draw.text((32, y), wrapped, font=font, fill=(25, 25, 25))
            y += 40
        y += 18
    if y > height:
        raise ValueError(f"{spec['id']} needs height >= {y}, got {height}")
    return img


SPECS = [
    {
        "id": "wechat_light_single", "kind": "bubble", "style": "wechat_light_single",
        "size": [720, 900], "title": "苏晚晴", "group": False, "dark": False,
        "messages": [
            {"side": "left", "speaker": "苏晚晴", "text": "周末一起去吃火锅吗？"},
            {"side": "right", "speaker": "我", "text": "好呀，你想吃什么锅底？"},
            {"side": "left", "speaker": "苏晚晴", "text": "我喜欢吃火锅，但是完全不能吃辣，每次都点清汤锅。"},
            {"side": "right", "speaker": "我", "text": "那我们去试试新开的那家店吧。"},
            {"side": "left", "speaker": "苏晚晴", "text": "下周三晚上七点可以吗？"},
            {"side": "right", "speaker": "我", "text": "可以，我提前订位置。"},
        ],
    },
    {
        "id": "wechat_dark_single", "kind": "bubble", "style": "wechat_dark_single",
        "size": [720, 860], "title": "陆子昂", "group": False, "dark": True,
        "messages": [
            {"side": "left", "speaker": "陆子昂", "text": "你上次说的那本书我买到了。"},
            {"side": "right", "speaker": "我", "text": "太好了，看完借我看看。"},
            {"side": "left", "speaker": "陆子昂", "text": "我最近在准备换工作，有点忙。"},
            {"side": "right", "speaker": "我", "text": "加油，周末出来喝杯咖啡聊聊？"},
            {"side": "left", "speaker": "陆子昂", "text": "周六下午三点见。"},
        ],
    },
    {
        "id": "wechat_group", "kind": "bubble", "style": "wechat_group_labels",
        "size": [720, 1100], "title": "周末爬山群(4)", "group": True, "dark": False,
        "messages": [
            {"side": "left", "speaker": "苏晚晴", "text": "周六早上八点在地铁站集合。"},
            {"side": "right", "speaker": "我", "text": "收到，我带水和零食。"},
            {"side": "left", "speaker": "沈听澜", "text": "天气预报说下午有雨，记得带伞。"},
            {"side": "left", "speaker": "苏晚晴", "text": "路线不难，慢慢走就行。"},
            {"side": "right", "speaker": "我", "text": "下山后一起去吃火锅吗？"},
            {"side": "left", "speaker": "顾南乔", "text": "好呀，我知道一家清汤锅很好吃。"},
        ],
    },
    {
        "id": "qq_light_single", "kind": "bubble", "style": "qq_light_single",
        "size": [720, 900], "title": "沈听澜", "group": False, "dark": False,
        "timestamp": "2026-12-19 15:20",
        "messages": [
            {"side": "left", "speaker": "沈听澜", "text": "明天下午三点有空吗？"},
            {"side": "right", "speaker": "我", "text": "有空的，怎么了？"},
            {"side": "left", "speaker": "沈听澜", "text": "想约你去看摄影展。"},
            {"side": "right", "speaker": "我", "text": "好，在哪里碰面？"},
            {"side": "left", "speaker": "沈听澜", "text": "美术馆门口见。"},
        ],
    },
    {
        "id": "sms_plain", "kind": "plain", "style": "plain_timestamped_export",
        "size": [680, 720],
        "lines": [
            "[2026-12-19 09:12] 顾南乔：明天下午三点有空吗？",
            "[2026-12-19 09:15] 我：有空的，怎么了？",
            "[2026-12-19 09:16] 顾南乔：想约你去看摄影展。",
            "[2026-12-19 09:18] 我：好，在哪里碰面？",
            "[2026-12-19 09:20] 顾南乔：美术馆门口见。",
            "[2026-12-19 09:21] 我：没问题，到时候见。",
        ],
    },
    {
        "id": "wechat_noisy_blur", "kind": "bubble", "style": "noisy_blurred",
        "size": [720, 900], "title": "夏柚", "group": False, "dark": False,
        "noise": True,
        "messages": [
            {"side": "left", "speaker": "夏柚", "text": "周末一起去看电影吗？"},
            {"side": "right", "speaker": "我", "text": "什么电影？"},
            {"side": "left", "speaker": "夏柚", "text": "新上映的那部喜剧片。"},
            {"side": "right", "speaker": "我", "text": "好呀，周六晚上可以。"},
            {"side": "left", "speaker": "夏柚", "text": "那我买七点的票。"},
        ],
    },
]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out-dir", default=str(OUT))
    parser.add_argument("--font", default=None)
    args = parser.parse_args()
    out = Path(args.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    font_path = args.font or find_font()
    truth = []
    for spec in SPECS:
        if spec["kind"] == "plain":
            img = render_plain_sample(spec, font_path)
        else:
            img = render_bubble_sample(spec, font_path)
        if spec.get("noise"):
            rng = random.Random(20261219 + len(spec["id"]))
            px = img.load()
            for yy in range(img.height):
                for xx in range(img.width):
                    r, g, b = px[xx, yy]
                    delta = rng.randint(-14, 14)
                    px[xx, yy] = (
                        max(0, min(255, r + delta)),
                        max(0, min(255, g + delta)),
                        max(0, min(255, b + delta)),
                    )
            img = img.filter(ImageFilter.GaussianBlur(radius=0.7))
        path = out / f"{spec['id']}.png"
        img.save(path, optimize=True)
        if spec["kind"] == "plain":
            full_text = "\n".join(spec["lines"])
            messages = []
            for line in spec["lines"]:
                body = line.split("] ", 1)[1]
                speaker, text = body.split("：", 1)
                messages.append({"speaker": speaker, "text": text})
        else:
            full_text = "\n".join(
                f"{m['speaker']}：{m['text']}" if spec.get("group") and m["side"] == "left"
                else m["text"]
                for m in spec["messages"]
            )
            messages = [{"speaker": m["speaker"], "text": m["text"]} for m in spec["messages"]]
        truth.append({
            "id": spec["id"],
            "file": path.name,
            "style": spec["style"],
            "title": spec.get("title", "顾南乔"),
            "message_count": len(messages),
            "speakers": sorted({m["speaker"] for m in messages}),
            "messages": messages,
            "full_text": full_text,
        })
        print(f"wrote {path} ({img.width}x{img.height})")
    (out / "ground_truth.json").write_text(
        json.dumps(truth, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
