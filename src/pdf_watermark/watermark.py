"""Core watermarking logic: tiled, rotated text drawn over every PDF page."""

from __future__ import annotations

import math
import os
from dataclasses import dataclass
from io import BytesIO
from pathlib import Path

from pypdf import PdfReader, PdfWriter
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

BUILTIN_FONT = "Helvetica"
CJK_FONT_CANDIDATES = (
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/opentype/noto/NotoSerifCJK-Regular.ttc",
    "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
    "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
    "/usr/share/fonts/truetype/arphic/uming.ttc",
    "/usr/share/fonts/truetype/arphic/ukai.ttc",
    "/System/Library/Fonts/PingFang.ttc",
    "C:/Windows/Fonts/msyh.ttc",
    "C:/Windows/Fonts/simhei.ttf",
)

_FONT_CACHE: dict[tuple[str, str, int], str] = {}


class WatermarkError(RuntimeError):
    """Raised when a PDF or watermark option cannot be handled."""


@dataclass(frozen=True)
class WatermarkStyle:
    """How the watermark is drawn."""

    text: str
    angle: float = 45.0
    opacity: float = 0.16
    font_size: float = 0.0  # 0 means "auto": proportional to the page size
    color: tuple[float, float, float] = (0.5, 0.5, 0.5)
    gap: float = 1.0
    font_path: str | None = None


def parse_color(value: str) -> tuple[float, float, float]:
    """Parse '#RRGGBB' / '#RGB' / 'r,g,b' into a 0..1 RGB tuple."""
    value = value.strip()
    if value.startswith("#"):
        digits = value[1:]
        if len(digits) == 3:
            digits = "".join(ch * 2 for ch in digits)
        if len(digits) != 6:
            raise WatermarkError(f"invalid colour {value!r}: expected #RRGGBB or #RGB")
        try:
            return tuple(int(digits[i : i + 2], 16) / 255.0 for i in (0, 2, 4))  # type: ignore[return-value]
        except ValueError as exc:
            raise WatermarkError(f"invalid colour {value!r}: not hexadecimal") from exc
    parts = value.split(",")
    if len(parts) == 3:
        try:
            rgb = tuple(float(p) / 255.0 for p in parts)
        except ValueError as exc:
            raise WatermarkError(f"invalid colour {value!r}: expected r,g,b in 0..255") from exc
        if any(not 0.0 <= c <= 1.0 for c in rgb):
            raise WatermarkError(f"invalid colour {value!r}: components must be 0..255")
        return rgb  # type: ignore[return-value]
    raise WatermarkError(f"invalid colour {value!r}: use #RRGGBB")


def _register_ttf(path: Path, name: str) -> str:
    key = ("ttf", str(path), 0)
    if key in _FONT_CACHE:
        return _FONT_CACHE[key]
    if name not in pdfmetrics.getRegisteredFontNames():
        pdfmetrics.registerFont(TTFont(name, str(path), subfontIndex=0))
    _FONT_CACHE[key] = name
    return name


def resolve_font(text: str, font_path: str | None) -> str:
    """Pick a font that can render ``text``; builtin Helvetica for plain ASCII."""
    if font_path:
        path = Path(font_path).expanduser()
        if not path.is_file():
            raise WatermarkError(f"font file not found: {path}")
        return _register_ttf(path, "PdfWmUser")
    if all(ord(ch) < 128 for ch in text):
        return BUILTIN_FONT
    for candidate in CJK_FONT_CANDIDATES:
        path = Path(candidate)
        if path.is_file():
            try:
                return _register_ttf(path, "PdfWmCJK")
            except Exception:  # pragma: no cover - depends on the local font
                continue
    try:  # reportlab's built-in Simplified Chinese CID font, last resort
        from reportlab.pdfbase.cidfonts import UnicodeCIDFont

        if "STSong-Light" not in pdfmetrics.getRegisteredFontNames():
            pdfmetrics.registerFont(UnicodeCIDFont("STSong-Light"))
        return "STSong-Light"
    except Exception:  # pragma: no cover
        pass
    raise WatermarkError(
        "the watermark text contains non-ASCII characters and no CJK font was found; "
        "pass --font /path/to/font.ttf"
    )


def _effective_font_size(width: float, height: float, style: WatermarkStyle) -> float:
    if style.font_size > 0:
        return style.font_size
    return max(10.0, min(width, height) * 0.09)


def _build_overlay(width: float, height: float, style: WatermarkStyle, font_name: str) -> bytes:
    """Return a single-page PDF of the same size holding the tiled watermark."""
    font_size = _effective_font_size(width, height, style)
    text_width = pdfmetrics.stringWidth(style.text, font_name, font_size)
    step_x = max(text_width + font_size * 1.6, font_size * 3.0) * style.gap
    step_y = font_size * 2.4 * style.gap
    radius = math.hypot(width, height) / 2.0 + step_x

    buf = BytesIO()
    c = canvas.Canvas(buf, pagesize=(width, height))
    c.setFillColorRGB(*style.color)
    try:
        c.setFillAlpha(style.opacity)
    except AttributeError:  # pragma: no cover - old reportlab
        pass
    c.setFont(font_name, font_size)
    c.translate(width / 2.0, height / 2.0)
    c.rotate(style.angle)

    row = 0
    y = -radius
    while y <= radius:
        offset = (step_x / 2.0) if row % 2 else 0.0
        x = -radius - offset
        while x <= radius:
            c.drawString(x, y, style.text)
            x += step_x
        y += step_y
        row += 1

    c.showPage()
    c.save()
    return buf.getvalue()


def watermark_pdf(
    src: str | os.PathLike[str],
    dst: str | os.PathLike[str],
    style: WatermarkStyle,
    *,
    overwrite: bool = False,
) -> str:
    """Watermark one PDF. Returns ``"written"`` or ``"skipped"``.

    The output is written atomically next to the destination. ``src`` and
    ``dst`` may be the same path (in-place watermarking).
    """
    src_path = Path(src)
    dst_path = Path(dst)
    if dst_path.exists() and not overwrite:
        return "skipped"

    font_name = resolve_font(style.text, style.font_path)
    try:
        reader = PdfReader(str(src_path))
        if reader.is_encrypted:
            try:
                if not reader.decrypt(""):
                    raise WatermarkError(f"{src_path}: encrypted PDF (a password is required)")
            except WatermarkError:
                raise
            except Exception as exc:  # pypdf raises FileNotDecryptedError etc.
                raise WatermarkError(f"{src_path}: encrypted PDF (a password is required)") from exc
    except WatermarkError:
        raise
    except Exception as exc:
        raise WatermarkError(f"{src_path}: not a readable PDF ({exc})") from exc

    writer = PdfWriter(clone_from=reader)
    overlay_cache: dict[tuple[float, float], bytes] = {}

    for page in writer.pages:
        rotate_content = getattr(page, "transfer_rotation_to_content", None)
        if callable(rotate_content):
            try:
                rotate_content()
            except Exception:  # pragma: no cover - malformed rotation entries
                pass
        width = float(page.mediabox.width)
        height = float(page.mediabox.height)
        key = (round(width, 1), round(height, 1))
        overlay = overlay_cache.get(key)
        if overlay is None:
            overlay = _build_overlay(width, height, style, font_name)
            overlay_cache[key] = overlay
        page.merge_page(PdfReader(BytesIO(overlay)).pages[0])

    dst_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = dst_path.with_name(f".{dst_path.name}.tmp-{os.getpid()}")
    try:
        with open(tmp_path, "wb") as handle:
            writer.write(handle)
        os.replace(tmp_path, dst_path)
    finally:
        if tmp_path.exists():
            tmp_path.unlink()
    return "written"
