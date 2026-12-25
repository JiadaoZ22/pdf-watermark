"""Behavioural tests for pdf_watermark."""

from __future__ import annotations

from pathlib import Path

import pytest
from pypdf import PdfReader, PdfWriter

from pdf_watermark import WatermarkError, WatermarkStyle, parse_color, watermark_pdf
from pdf_watermark.cli import main

from conftest import A4, make_pdf


def _out_pdf(tmp_path: Path, pages: int = 2) -> Path:
    src = make_pdf(tmp_path / "in.pdf", pages=pages)
    dst = tmp_path / "out.pdf"
    watermark_pdf(src, dst, WatermarkStyle(text="CONFIDENTIAL"))
    return dst


def test_single_file_keeps_pages_size_and_body(tmp_path: Path) -> None:
    dst = _out_pdf(tmp_path)
    reader = PdfReader(str(dst))
    assert len(reader.pages) == 2
    page = reader.pages[0]
    assert round(float(page.mediabox.width)) == A4[0]
    assert round(float(page.mediabox.height)) == A4[1]
    text = page.extract_text()
    assert "Hello body page 1" in text
    assert text.count("CONFIDENTIAL") >= 10, "watermark should repeat all over the page"


def test_watermark_is_rotated_45_by_default(tmp_path: Path) -> None:
    dst = _out_pdf(tmp_path)
    data = PdfReader(str(dst)).pages[0].get_contents().get_data()
    assert b"0.707" in data, "45-degree rotation matrix expected in the content stream"

    straight = tmp_path / "straight.pdf"
    watermark_pdf(
        make_pdf(tmp_path / "in2.pdf", pages=1),
        straight,
        WatermarkStyle(text="CONFIDENTIAL", angle=0),
    )
    straight_data = PdfReader(str(straight)).pages[0].get_contents().get_data()
    assert b"0.707" not in straight_data


def test_watermark_spans_both_dimensions(tmp_path: Path) -> None:
    dst = _out_pdf(tmp_path)
    page = PdfReader(str(dst)).pages[0]
    text = page.extract_text()
    lines = [line for line in text.splitlines() if "CONFIDENTIAL" in line]
    assert len(lines) >= 5, f"watermark should fill the page, got {lines!r}"


def test_rotated_source_page_is_normalised(tmp_path: Path) -> None:
    src = make_pdf(tmp_path / "rot.pdf", pages=1)
    writer = PdfWriter(clone_from=src)
    writer.pages[0].rotate(90)
    rotated = tmp_path / "rot90.pdf"
    with open(rotated, "wb") as handle:
        writer.write(handle)

    dst = tmp_path / "rot-out.pdf"
    watermark_pdf(rotated, dst, WatermarkStyle(text="DRAFT"))
    page = PdfReader(str(dst)).pages[0]
    assert page.rotation == 0
    assert "DRAFT" in page.extract_text()


def test_cjk_text_uses_an_embedded_font(tmp_path: Path) -> None:
    dst = tmp_path / "cjk.pdf"
    try:
        watermark_pdf(make_pdf(tmp_path / "in.pdf", pages=1), dst, WatermarkStyle(text="机密文件"))
    except WatermarkError as exc:
        pytest.skip(f"no CJK font available: {exc}")
    text = PdfReader(str(dst)).pages[0].extract_text()
    assert text.count("机密文件") >= 10


def test_existing_output_is_skipped_unless_forced(tmp_path: Path) -> None:
    src = make_pdf(tmp_path / "in.pdf", pages=1)
    dst = tmp_path / "out.pdf"
    style = WatermarkStyle(text="X")
    assert watermark_pdf(src, dst, style) == "written"
    assert watermark_pdf(src, dst, style) == "skipped"
    assert watermark_pdf(src, dst, style, overwrite=True) == "written"


def test_folder_mode_is_recursive_and_mirrors_tree(tmp_path: Path) -> None:
    docs = tmp_path / "docs"
    make_pdf(docs / "a.pdf", pages=1)
    make_pdf(docs / "sub" / "b.pdf", pages=2)
    (docs / "note.txt").write_text("not a pdf")
    (docs / "sub" / "chart.png").write_bytes(b"png")

    code = main([str(docs), "-t", "INTERNAL"])
    assert code == 0
    out = tmp_path / "docs-watermarked"
    assert (out / "a-watermarked.pdf").is_file()
    assert (out / "sub" / "b-watermarked.pdf").is_file()
    assert not (out / "note.txt").exists()
    assert len(PdfReader(str(out / "sub" / "b-watermarked.pdf")).pages) == 2

    # Re-running skips everything; --force rewrites.
    code = main([str(docs), "-t", "INTERNAL", "-q"])
    assert code == 0
    code = main([str(docs), "-t", "INTERNAL", "--force", "-q"])
    assert code == 0


def test_folder_output_inside_input_is_not_reprocessed(tmp_path: Path) -> None:
    docs = tmp_path / "docs"
    make_pdf(docs / "a.pdf", pages=1)
    assert main([str(docs), "-t", "T", "-o", str(docs / "out"), "-q"]) == 0
    assert (docs / "out" / "a-watermarked.pdf").is_file()
    # A second run must ignore the outputs already sitting under docs/out.
    assert main([str(docs), "-t", "T", "-o", str(docs / "out"), "-q"]) == 0
    assert len(list((docs / "out").rglob("*.pdf"))) == 1


def test_no_recursive_only_processes_top_level(tmp_path: Path) -> None:
    docs = tmp_path / "docs"
    make_pdf(docs / "a.pdf", pages=1)
    make_pdf(docs / "sub" / "b.pdf", pages=1)
    assert main([str(docs), "-t", "T", "--no-recursive", "-q"]) == 0
    out = tmp_path / "docs-watermarked"
    assert (out / "a-watermarked.pdf").is_file()
    assert not (out / "sub" / "b-watermarked.pdf").exists()


def test_single_file_default_and_custom_outputs(tmp_path: Path) -> None:
    src = make_pdf(tmp_path / "report.pdf", pages=1)
    assert main([str(src), "-t", "COPY", "-q"]) == 0
    assert (tmp_path / "report-watermarked.pdf").is_file()

    out_dir = tmp_path / "dest"
    out_dir.mkdir()
    assert main([str(src), "-t", "COPY", "-o", str(out_dir), "-q"]) == 0
    assert (out_dir / "report-watermarked.pdf").is_file()

    custom = tmp_path / "custom_name.pdf"
    assert main([str(src), "-t", "COPY", "-o", str(custom), "--force", "-q"]) == 0
    assert custom.is_file()


def test_in_place_overwrites_original(tmp_path: Path) -> None:
    src = make_pdf(tmp_path / "doc.pdf", pages=1)
    before = src.stat().st_size
    assert main([str(src), "-t", "IN-PLACE", "--in-place", "-q"]) == 0
    assert "IN-PLACE" in PdfReader(str(src)).pages[0].extract_text()
    assert src.stat().st_size != before


def test_dry_run_writes_nothing(tmp_path: Path) -> None:
    src = make_pdf(tmp_path / "doc.pdf", pages=1)
    assert main([str(src), "-t", "DRY", "--dry-run"]) == 0
    assert not (tmp_path / "doc-watermarked.pdf").exists()


def test_invalid_pdf_reports_failure_and_continues(tmp_path: Path) -> None:
    docs = tmp_path / "docs"
    docs.mkdir()
    (docs / "broken.pdf").write_bytes(b"%PDF-1.4 not really a pdf")
    make_pdf(docs / "ok.pdf", pages=1)
    code = main([str(docs), "-t", "T", "-q"])
    assert code == 1
    assert (tmp_path / "docs-watermarked" / "ok-watermarked.pdf").is_file()


def test_rejects_bad_inputs(tmp_path: Path) -> None:
    not_pdf = tmp_path / "x.txt"
    not_pdf.write_text("hi")
    assert main([str(not_pdf), "-t", "T"]) == 2
    assert main([str(tmp_path / "missing.pdf"), "-t", "T"]) == 2
    with pytest.raises(SystemExit):
        main([str(not_pdf), "-t", "T", "--opacity", "2"])
    with pytest.raises(SystemExit):
        main([str(not_pdf), "-t", ""])


def test_parse_color() -> None:
    assert parse_color("#000000") == (0.0, 0.0, 0.0)
    assert parse_color("#fff") == (1.0, 1.0, 1.0)
    assert parse_color("255,0,0") == (1.0, 0.0, 0.0)
    with pytest.raises(WatermarkError):
        parse_color("#12")
    with pytest.raises(WatermarkError):
        parse_color("300,0,0")
