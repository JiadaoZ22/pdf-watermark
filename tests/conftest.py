"""Shared helpers for the tests."""

from __future__ import annotations

from pathlib import Path

from reportlab.pdfgen import canvas

A4 = (595, 842)


def make_pdf(path: Path, pages: int = 2, size: tuple[float, float] = A4, body: str = "Hello body") -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    c = canvas.Canvas(str(path), pagesize=size)
    for index in range(pages):
        c.setFont("Helvetica", 14)
        c.drawString(72, size[1] - 72, f"{body} page {index + 1}")
        c.showPage()
    c.save()
    return path
