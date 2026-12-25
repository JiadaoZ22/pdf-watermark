"""Add a tiled, rotated text watermark to PDF files."""

from .watermark import WatermarkError, WatermarkStyle, parse_color, watermark_pdf

__version__ = "0.1.0"

__all__ = ["WatermarkError", "WatermarkStyle", "parse_color", "watermark_pdf", "__version__"]
