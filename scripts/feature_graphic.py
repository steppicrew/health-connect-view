#!/usr/bin/env python3
"""Draws the 1024x500 Play feature graphic for every listing language as SVG.

    python3 scripts/feature_graphic.py OUT_DIR

Writes OUT_DIR/<listing>.svg for each folder under app/src/main/play/listings. Every word comes
from the app's own translations (values-*/strings.xml) and the listing's short description, so a
renamed string changes the graphic too. The values are illustrative, not anyone's data.

Play shows the graphic cropped to about 1.8:1 with rounded corners: everything that matters stays
within x 90-934. Right-to-left languages get the composition mirrored, text read normally.
"""

from __future__ import annotations

import math
import random
import re
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"
LISTINGS = ROOT / "app/src/main/play/listings"
W, H = 1024, 500
FONT = 'font-family="Roboto, sans-serif"'

# listing folder -> values folder suffix ("" is the default English)
VALUES = {
    "ar": "ar", "de-DE": "de", "en-US": "", "es-419": "es", "es-ES": "es", "fr-FR": "fr",
    "hi-IN": "hi", "id": "in", "it-IT": "it", "ja-JP": "ja", "ko-KR": "ko", "nl-NL": "nl",
    "pl-PL": "pl", "pt-BR": "pt-rBR", "ru-RU": "ru", "tr-TR": "tr", "zh-CN": "zh-rCN",
    "zh-TW": "zh-rTW",
}


@dataclass(frozen=True)
class Numbers:
    """How a language writes the few numbers on the graphic."""

    group: str  # thousands separator
    percent: str  # "{}" is the number
    digits: str = "0123456789"
    date: str = "1 Nov – 30 Nov 2026"

    def num(self, value: int) -> str:
        text = f"{value:,}".replace(",", "\x00").replace("\x00", self.group)
        return text.translate(str.maketrans("0123456789", self.digits))

    def pct(self, value: int) -> str:
        return self.percent.format(self.num(value))


NNBSP = " "
ARABIC = "٠١٢٣٤٥٦٧٨٩"
NUMBERS: dict[str, Numbers] = {
    "ar": Numbers("٬", "{}٪", ARABIC, "١–٣٠ نوفمبر ٢٠٢٦"),
    "de-DE": Numbers(".", "{} %", date="1.11. – 30.11.2026"),
    "en-US": Numbers(",", "{}%"),
    "es-419": Numbers(",", "{} %", date="1 nov – 30 nov 2026"),
    "es-ES": Numbers(".", "{} %", date="1 nov – 30 nov 2026"),
    "fr-FR": Numbers(NNBSP, "{}" + NNBSP + "%", date="1 nov. – 30 nov. 2026"),
    "hi-IN": Numbers(",", "{}%", date="1 नव॰ – 30 नव॰ 2026"),
    "id": Numbers(".", "{}%", date="1 Nov – 30 Nov 2026"),
    "it-IT": Numbers(".", "{}%", date="1 nov – 30 nov 2026"),
    "ja-JP": Numbers(",", "{}%", date="2026/11/1～11/30"),
    "ko-KR": Numbers(",", "{}%", date="2026. 11. 1. – 11. 30."),
    "nl-NL": Numbers(".", "{}%", date="1 nov. – 30 nov. 2026"),
    "pl-PL": Numbers(NNBSP, "{}%", date="1–30 lis 2026"),
    "pt-BR": Numbers(".", "{}%", date="1–30 de nov. de 2026"),
    "ru-RU": Numbers(NNBSP, "{}" + NNBSP + "%", date="1–30 нояб. 2026 г."),
    "tr-TR": Numbers(".", "%{}", date="1–30 Kas 2026"),
    "zh-CN": Numbers(",", "{}%", date="2026年11月1日–30日"),
    "zh-TW": Numbers(",", "{}%", date="2026年11月1日–30日"),
}
RTL = {"ar"}

KEYS = [
    "report_title", "report_summary", "report_days", "report_col_part", "report_col_average",
    "report_col_grade", "bp_part_morning", "bp_part_evening", "report_overall",
    "insights_tile_title", "type_blood_pressure", "type_steps", "type_resting_heart_rate",
    "type_sleep_session", "type_weight", "unit_steps", "tile_goal_share",
]


def strings(suffix: str) -> dict[str, str]:
    folder = RES / ("values-" + suffix if suffix else "values")
    found: dict[str, str] = {}
    for el in ET.parse(folder / "strings.xml").getroot().iter("string"):
        name = el.get("name")
        if name in KEYS and el.text is not None:
            found[name] = el.text.replace("\\'", "'").replace('\\"', '"').replace("\\n", "\n")
    return found


def texts(listing: str) -> dict[str, str]:
    t = strings("") | strings(VALUES[listing])
    missing = [k for k in KEYS if k not in t]
    if missing:
        raise SystemExit(f"{listing}: missing strings {missing}")
    # "Average (mmHg)": the unit has no room on the miniature page
    t["report_col_average"] = re.sub(r"\s*[(（].*?[)）]\s*", "", t["report_col_average"])
    t["title"] = (LISTINGS / listing / "title.txt").read_text().strip()
    t["tagline"] = (LISTINGS / listing / "short-description.txt").read_text().strip()
    return t


def width(text: str, size: float) -> float:
    """Roughly how wide a line renders, by script; generous rather than tight."""
    total = 0.0
    for ch in text:
        o = ord(ch)
        if ch == " ":
            total += 0.26
        elif o >= 0x2E80:
            total += 1.0  # CJK, kana, hangul
        elif 0x0900 <= o < 0x0980:
            total += 0.58  # Devanagari
        elif 0x0600 <= o < 0x0700:
            total += 0.5
        elif ch.isupper():
            total += 0.64
        else:
            total += 0.52
    return total * size


def fit(text: str, size: float, room: float, smallest: float) -> float:
    """The largest size up to [size] at which [text] fits [room], but not below [smallest]."""
    return max(smallest, min(size, size * room / max(width(text, size), 1.0)))


def wrap(text: str, size: float, room: float) -> list[str]:
    """Lines that fit [room]: a sentence per line, then words, then characters for CJK."""
    if width(text, size) <= room:
        return [text]
    lines: list[str] = []
    for sentence in (p.strip() for p in re.findall(r"[^.。!！?？।]+[.。!！?？।]?", text)):
        if not sentence:
            continue
        units = sentence.split(" ") if " " in sentence else list(sentence)
        glue = " " if " " in sentence else ""
        line = ""
        for unit in units:
            candidate = line + glue + unit if line else unit
            # closing punctuation never starts a line
            if line and width(candidate, size) > room and unit not in "。、，．！？」）।":
                lines.append(line)
                line = unit
            else:
                line = candidate
        lines.append(line)
    return lines


class Scene:
    def __init__(self, rtl: bool) -> None:
        self.rtl = rtl
        self.parts: list[str] = []

    def add(self, svg: str) -> None:
        self.parts.append(svg)

    def text(self, x: float, y: float, s: str, size: float, fill: str, weight: str = "400",
             anchor: str = "start") -> str:
        """Text that reads normally even inside the mirrored scene, aligned to its mirror side."""
        body = escape(s)
        if not self.rtl:
            return (f'<text x="{x:.1f}" y="{y:.1f}" {FONT} font-size="{size}" '
                    f'font-weight="{weight}" fill="{fill}" text-anchor="{anchor}">{body}</text>')
        # The flip about x turns the anchor round with it: "start" now ends the text at x.
        flipped = anchor
        return (f'<text x="{x:.1f}" y="{y:.1f}" transform="translate({2 * x:.1f},0) scale(-1,1)" '
                f'{FONT} font-size="{size}" font-weight="{weight}" fill="{fill}" '
                f'text-anchor="{flipped}" direction="rtl">{body}</text>')

    def svg(self) -> str:
        inner = "".join(self.parts)
        if self.rtl:
            inner = f'<g transform="translate({W},0) scale(-1,1)">{inner}</g>'
        return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" '
                f'viewBox="0 0 {W} {H}">{DEFS}{inner}</svg>\n')


DEFS = (
    '<defs><linearGradient id="bg" x1="0" y1="0" x2="1" y2="1">'
    '<stop offset="0" stop-color="#00797D"/><stop offset="1" stop-color="#00292C"/></linearGradient>'
    '<radialGradient id="glow" cx="0.75" cy="0.45" r="0.5">'
    '<stop offset="0" stop-color="#7FF7EF" stop-opacity="0.18"/>'
    '<stop offset="1" stop-color="#7FF7EF" stop-opacity="0"/></radialGradient>'
    '<filter id="sh" x="-20%" y="-20%" width="140%" height="140%">'
    '<feDropShadow dx="0" dy="8" stdDeviation="10" flood-color="#000" flood-opacity="0.35"/></filter>'
    '<linearGradient id="gr"><stop offset="0" stop-color="#E39A9A"/>'
    '<stop offset="0.3" stop-color="#F0C98C"/><stop offset="0.42" stop-color="#8ACB88"/>'
    '<stop offset="0.58" stop-color="#8ACB88"/><stop offset="0.7" stop-color="#F0C98C"/>'
    '<stop offset="1" stop-color="#E39A9A"/></linearGradient></defs>'
)
MARK = (
    '<g transform="translate({x},{y})"><g fill="none" stroke="#7FF7EF" stroke-width="4.5" '
    'stroke-linecap="round" stroke-linejoin="round"><path d="M26 56 h9 l5-13 l7 26 l6-17 l5 4 h14"/>'
    '</g><g fill="#7FF7EF" opacity="0.55"><rect x="30" y="66" width="6" height="12" rx="2"/>'
    '<rect x="42" y="62" width="6" height="16" rx="2"/><rect x="54" y="68" width="6" height="10" rx="2"/>'
    '<rect x="66" y="58" width="6" height="20" rx="2"/></g></g>'
)


def card(x: float, y: float, w: float, h: float, fill: str) -> str:
    return f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="16" fill="{fill}" filter="url(#sh)"/>'


def monitor(sc: Scene) -> str:
    """A generic upper-arm blood pressure monitor in outline, as a faint backdrop."""
    t = (sc.text(190, 78, "120", 44, "#7FF7EF", "300", "end")
         + sc.text(190, 122, "80", 34, "#7FF7EF", "300", "end")
         + sc.text(40, 60, "SYS", 13, "#7FF7EF") + sc.text(40, 104, "DIA", 13, "#7FF7EF"))
    return (
        '<g transform="translate(90,40) scale(1.1)" opacity="0.16" fill="none" stroke="#7FF7EF" '
        'stroke-width="3"><rect x="0" y="0" width="230" height="200" rx="34"/>'
        '<rect x="28" y="26" width="174" height="108" rx="12"/>'
        f'<g stroke="none">{t}</g>'
        '<circle cx="115" cy="168" r="16"/><path d="M230 120 C300 120 300 260 380 250"/>'
        '<path d="M360 200 h150 a20 20 0 0 1 20 20 v80 a20 20 0 0 1 -20 20 h-150 '
        'a20 20 0 0 1 -20 -20 v-80 a20 20 0 0 1 20 -20z"/>'
        '<path d="M350 230 h170 M350 290 h170" stroke-dasharray="6 8"/></g>'
    )


def pdf_page(sc: Scene, t: dict[str, str], n: Numbers) -> str:
    """The blood pressure report as a tilted page."""
    ink, grey = "#1B1B1F", "#3F4948"
    g = '<g transform="translate(545,95) rotate(-7)"><rect width="230" height="320" rx="4" fill="#FFFFFF" filter="url(#sh)"/>'
    g += sc.text(18, 32, t["report_title"], 15, ink, "600")
    g += sc.text(18, 48, n.date, 10, "#5F6368")
    g += sc.text(18, 74, t["report_summary"], 11, ink, "600")
    g += '<rect x="18" y="80" width="194" height="16" fill="#E6F2F1"/>'
    g += sc.text(22, 92, t["report_col_part"], 8, grey, "600")
    g += sc.text(112, 92, t["report_col_average"], 8, grey, "600")
    g += sc.text(170, 92, t["report_col_grade"], 8, grey, "600")
    rows = [(t["bp_part_morning"], (124, 79), "#F2C14E"), (t["bp_part_evening"], (118, 75), "#4CAF50"),
            (t["report_overall"], (121, 77), "#4CAF50")]
    for i, (part, (s, d), colour) in enumerate(rows):
        y = 110 + i * 16
        g += sc.text(22, y, part, 8, grey) + sc.text(112, y, f"{n.num(s)}/{n.num(d)}", 8, grey)
        g += f'<circle cx="180" cy="{y - 3}" r="4" fill="{colour}"/>'
    g += sc.text(18, 170, t["report_days"], 11, ink, "600")
    g += '<line x1="18" y1="268" x2="212" y2="268" stroke="#C4C7C5"/>'
    rnd = random.Random(5)
    for i in range(15):
        hi = rnd.uniform(112, 132)
        lo = hi - rnd.uniform(36, 46)
        x = 24 + i * 12.5
        g += (f'<line x1="{x}" y1="{268 - (hi - 60):.1f}" x2="{x}" y2="{268 - (lo - 60):.1f}" '
              'stroke="#B3261E" stroke-width="3.5" stroke-linecap="round" opacity="0.85"/>')
    g += '<rect x="18" y="284" width="44" height="22" rx="5" fill="#B3261E"/>'
    g += sc.text(40, 300, "PDF", 12, "#FFFFFF", "700", "middle")
    return g + "</g>"


def changes(sc: Scene, t: dict[str, str], n: Numbers) -> str:
    """The "Changes this week" tile, after the app's own."""
    x, y = 684, 48
    g = card(x, y, 250, 190, "#E4E2E6") + sc.text(x + 16, y + 28, t["insights_tile_title"], fit(t["insights_tile_title"], 14, 218, 10), "#46464F", "500")
    rows = [("type_blood_pressure", 0.42, "#16A34A", 2), ("type_steps", 0.78, "#E8834F", 14),
            ("type_resting_heart_rate", 0.47, "#16A34A", 3), ("type_sleep_session", 0.56, "#16A34A", 4),
            ("type_weight", 0.50, "#16A34A", 1)]
    bx, bw = x + 138, 66
    for i, (key, at, colour, pct) in enumerate(rows):
        yy = y + 56 + i * 26
        g += sc.text(x + 16, yy + 4, t[key], fit(t[key], 11, bx - x - 24, 7.5), "#1B1B1F")
        g += (f'<rect x="{bx}" y="{yy - 4}" width="{bw}" height="7" rx="3.5" fill="url(#gr)"/>'
              f'<line x1="{bx + bw / 2}" y1="{yy - 8}" x2="{bx + bw / 2}" y2="{yy + 7}" stroke="#46464F" stroke-width="1.5"/>'
              f'<circle cx="{bx + bw * at:.1f}" cy="{yy - 0.5}" r="6" fill="{colour}" stroke="#fff" stroke-width="2"/>')
        g += sc.text(x + 234, yy + 4, n.pct(pct), 11, "#1B1B1F", "400", "end")
    return g


def ring_tile(sc: Scene, t: dict[str, str], n: Numbers) -> str:
    """A steps tile past its goal: the inner ring full, the outer one showing the 14 % beyond."""
    x, y = 780, 258
    g = card(x, y, 150, 170, "#D6E3FF") + sc.text(x + 14, y + 26, t["type_steps"], 13, "#46464F", "500")
    cx, cy, r = x + 75, y + 95, 46
    ro = r + 9
    co = 2 * math.pi * ro
    g += (f'<circle cx="{cx}" cy="{cy}" r="{ro}" fill="none" stroke="#A9B6D3" stroke-width="4"/>'
          f'<circle cx="{cx}" cy="{cy}" r="{ro}" fill="none" stroke="#16A34A" stroke-width="4" '
          f'stroke-linecap="round" stroke-dasharray="{co * 0.14:.1f} {co:.1f}" transform="rotate(-90 {cx} {cy})"/>'
          f'<circle cx="{cx}" cy="{cy}" r="{r}" fill="none" stroke="#16A34A" stroke-width="10"/>')
    g += sc.text(cx, cy - 2, n.num(12778), 20, "#0F1B3D", "400", "middle")
    share = t["tile_goal_share"].replace("%1$s", n.pct(114)).replace("%2$s", n.num(11180)).split("\n")
    for i, line in enumerate(share):
        g += sc.text(cx, cy + 14 + i * 10, line.strip(), 8, "#46464F", "500", "middle")
    g += sc.text(x + 14, y + 160, t["unit_steps"], 10, "#46464F", "500")
    return g


def graphic(listing: str) -> str:
    t, n, rtl = texts(listing), NUMBERS[listing], listing in RTL
    sc = Scene(rtl)
    sc.add(f'<rect width="{W}" height="{H}" fill="url(#bg)"/><rect width="{W}" height="{H}" fill="url(#glow)"/>')
    sc.add(monitor(sc))
    sc.add(pdf_page(sc, t, n))
    sc.add(changes(sc, t, n))
    sc.add(ring_tile(sc, t, n))
    # CJK glyphs render a little wider than the estimate, Latin ones narrower
    cjk = any(ord(ch) >= 0x2E80 for ch in t["tagline"])
    lines = wrap(t["tagline"], 19, 410 if cjk else 440)
    top = 360 - 26 * (len(lines) - 1) // 2
    sc.add(MARK.format(x=80, y=top - 145))
    sc.add(sc.text(96, top, t["title"], 40, "#E8FFFD", "500"))
    for i, line in enumerate(lines):
        sc.add(sc.text(96, top + 40 + i * 26, line, 19, "#8EEDE5"))
    return sc.svg()


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    listings = sorted(p.name for p in LISTINGS.iterdir() if p.is_dir())
    unknown = [name for name in listings if name not in VALUES or name not in NUMBERS]
    if unknown:
        raise SystemExit(f"no feature-graphic settings for listing(s) {unknown}")
    for listing in listings:
        (out / f"{listing}.svg").write_text(graphic(listing))
        print(out / f"{listing}.svg")


if __name__ == "__main__":
    main()
