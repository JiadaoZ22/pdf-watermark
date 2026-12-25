"""Command line interface for pdf-watermark."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

from . import __version__
from .watermark import WatermarkError, WatermarkStyle, parse_color, watermark_pdf


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="pdfwm",
        description=(
            "Add a tiled, rotated text watermark to every page of a PDF file or of "
            "every PDF found under a folder (recursive). Runs fully locally."
        ),
    )
    parser.add_argument("input", type=Path, help="PDF file, or a folder of PDFs")
    parser.add_argument("-t", "--text", required=True, help="watermark text")
    parser.add_argument(
        "-o", "--output", type=Path, help="output file, or output folder for a folder input"
    )
    parser.add_argument(
        "-a", "--angle", type=float, default=45.0, help="rotation in degrees (default: 45)"
    )
    parser.add_argument(
        "--opacity", type=float, default=0.16, help="watermark opacity, 0..1 (default: 0.16)"
    )
    parser.add_argument(
        "--font-size",
        type=float,
        default=0.0,
        help="font size in points; 0 = auto, proportional to the page (default: 0)",
    )
    parser.add_argument(
        "--color", default="#808080", help="text colour as #RRGGBB or r,g,b (default: #808080)"
    )
    parser.add_argument(
        "--gap", type=float, default=1.0, help="spacing multiplier between tiles (default: 1.0)"
    )
    parser.add_argument(
        "--font", type=Path, help="path to a .ttf/.ttc/.otf font (CJK text is auto-detected)"
    )
    parser.add_argument(
        "--suffix",
        default="-watermarked",
        help="suffix added to output file names (default: -watermarked)",
    )
    parser.add_argument(
        "--in-place", action="store_true", help="overwrite the input PDFs instead of copying"
    )
    parser.add_argument("--force", action="store_true", help="overwrite existing outputs")
    parser.add_argument(
        "--no-recursive", action="store_true", help="only PDFs directly inside the folder"
    )
    parser.add_argument("--dry-run", action="store_true", help="print the plan, write nothing")
    parser.add_argument("-q", "--quiet", action="store_true", help="only print the summary")
    parser.add_argument("--version", action="version", version=f"%(prog)s {__version__}")
    return parser


def _single_file_target(src: Path, args: argparse.Namespace) -> Path:
    if args.in_place:
        return src
    if args.output is None:
        return src.with_name(f"{src.stem}{args.suffix}.pdf")
    out = args.output
    as_dir = out.is_dir() or str(args.output).endswith(("/", "\\"))
    if as_dir:
        return out / f"{src.stem}{args.suffix}.pdf"
    return out


def _collect_folder_jobs(
    root: Path, args: argparse.Namespace
) -> tuple[Path | None, list[tuple[Path, Path]]]:
    if args.in_place:
        if args.output is not None:
            raise WatermarkError("--in-place cannot be combined with --output")
        out_dir: Path | None = None
    else:
        candidate = (
            args.output if args.output is not None else root.parent / f"{root.name}-watermarked"
        )
        if candidate.exists() and candidate.resolve() == root.resolve():
            raise WatermarkError(
                "the output folder must differ from the input folder; use --in-place or another --output"
            )
        out_dir = candidate

    pattern = "*.pdf" if args.no_recursive else "**/*.pdf"
    candidates = sorted(p for p in root.glob(pattern) if p.is_file())
    jobs: list[tuple[Path, Path]] = []
    for pdf in candidates:
        if out_dir is not None and pdf.is_relative_to(out_dir):
            continue
        rel = pdf.relative_to(root)
        dst = pdf if args.in_place else out_dir / rel.parent / f"{pdf.stem}{args.suffix}.pdf"
        jobs.append((pdf, dst))
    return out_dir, jobs


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)

    text = args.text.strip()
    if not text or "\n" in text or "\r" in text:
        parser.error("--text must be a non-empty single line")
    if not 0.0 <= args.opacity <= 1.0:
        parser.error("--opacity must be between 0 and 1")
    if args.gap <= 0:
        parser.error("--gap must be greater than 0")
    if args.font_size < 0:
        parser.error("--font-size must be 0 (auto) or positive")
    if not args.in_place and not args.suffix:
        parser.error("--suffix must not be empty when not using --in-place")

    try:
        style = WatermarkStyle(
            text=text,
            angle=args.angle,
            opacity=args.opacity,
            font_size=args.font_size,
            color=parse_color(args.color),
            gap=args.gap,
            font_path=str(args.font) if args.font else None,
        )
    except WatermarkError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 2

    src: Path = args.input
    if not src.exists():
        print(f"error: input not found: {src}", file=sys.stderr)
        return 2

    try:
        if src.is_file():
            if src.suffix.lower() != ".pdf":
                print(f"error: not a PDF file: {src}", file=sys.stderr)
                return 2
            jobs = [(src, _single_file_target(src, args))]
            out_dir = None
        elif src.is_dir():
            out_dir, jobs = _collect_folder_jobs(src, args)
        else:
            print(f"error: unsupported input type: {src}", file=sys.stderr)
            return 2
    except WatermarkError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 2

    if not jobs:
        print("no PDF files found")
        return 0

    written = skipped = failed = 0
    for pdf, dst in jobs:
        if args.dry_run:
            action = "would skip" if dst.exists() and not (args.force or args.in_place) else "would add"
            if not args.quiet:
                print(f"{action}: {pdf} -> {dst}")
            continue
        overwrite = args.force or args.in_place
        try:
            status = watermark_pdf(pdf, dst, style, overwrite=overwrite)
        except WatermarkError as exc:
            failed += 1
            print(f"error: {exc}", file=sys.stderr)
            continue
        except Exception as exc:  # pragma: no cover - unexpected IO / library failure
            failed += 1
            print(f"error: {pdf}: {exc}", file=sys.stderr)
            continue
        if status == "written":
            written += 1
            if not args.quiet:
                print(f"written: {pdf} -> {dst}")
        else:
            skipped += 1
            if not args.quiet:
                print(f"skipped (exists, use --force): {dst}")

    if args.dry_run:
        print(f"dry run: {len(jobs)} PDF(s) planned")
        return 0

    target = str(out_dir) if out_dir is not None else str(jobs[0][1])
    summary = f"done: {written} written, {skipped} skipped, {failed} failed"
    if out_dir is not None:
        summary += f" -> {target}"
    print(summary)
    return 1 if failed else 0


if __name__ == "__main__":  # pragma: no cover
    raise SystemExit(main())
