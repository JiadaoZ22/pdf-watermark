# pdf-watermark

A fully local command-line tool that stamps a **tiled, rotated text watermark** onto every
page of a PDF — either one file or every PDF under a folder (recursively). Text is yours to
choose; the default rotation is **45°** and the text repeats across the whole page.

Nothing is uploaded: watermarking is done locally with [pypdf](https://github.com/py-pdf/pypdf)
and [reportlab](https://www.reportlab.com/) (BSD-licensed).

## Android app

A native Android 17 (API 37) port lives in [`android/`](android/README.md): pick PDFs or a
folder, type the watermark text, get the same 45° tiled watermark. It asks for **no
storage or network permission** (system document picker + scoped `MediaStore`/SAF
outputs), and has **no Service / WorkManager**, so swiping the app away stops everything.
Build it with `cd android && ./gradlew :app:assembleDebug` (JDK 17, SDK Platform 37.0,
Build-Tools 37.0.0).

## Features

- Single PDF file or a whole folder (recursive by default, optional `--no-recursive`)
- Your watermark text; ASCII uses built-in Helvetica, CJK text auto-selects an installed
  Chinese font (or pass `--font /path/to/font.ttf`)
- Tiled all over every page, diagonal by default (`--angle 45`)
- Tunable `--opacity`, `--font-size`, `--color`, `--gap`, `--suffix`
- Folder mode mirrors the input tree into `<folder>-watermarked/` by default
- Skips existing outputs (use `--force`), optional `--in-place`, `--dry-run`
- Normalises pages that were stored rotated (`/Rotate`), keeping page count and page sizes
- Handles encrypted PDFs that open with an empty password; reports a clear error otherwise

## Install

Requires Python 3.10+.

```bash
# From a clone, isolated CLI install (uv)
uv tool install .

# or pipx
pipx install .
```

Or run from the checkout without installing:

```bash
uv sync
uv run pdfwm --help
```

## Usage

```bash
# One file -> report-watermarked.pdf next to it
pdfwm report.pdf -t "CONFIDENTIAL"

# One file -> explicit output path
pdfwm report.pdf -t "CONFIDENTIAL" -o out/report_stamped.pdf

# A folder -> ./docs-watermarked/ (tree mirrored, all PDFs under docs/)
pdfwm docs -t "内部资料 请勿外传"

# A folder -> explicit output folder, overwriting old outputs
pdfwm docs -t "DRAFT" -o stamped --force

# Only the top level of a folder, and tune the look
pdfwm docs -t "DRAFT" --no-recursive --opacity 0.25 --font-size 48 --color "#666666"

# Overwrite the originals instead of copying
pdfwm docs -t "COPY" --in-place

# Preview what would happen
pdfwm docs -t "COPY" --dry-run
```

### Options

| Option | Default | Meaning |
| --- | --- | --- |
| `-t, --text` | required | Watermark text (single line) |
| `-o, --output` | see below | Output file, or output folder for a folder input |
| `-a, --angle` | `45` | Rotation in degrees (positive = rising left-to-right) |
| `--opacity` | `0.16` | Opacity 0..1 |
| `--font-size` | `0` (auto) | Points; auto = 9% of the shorter page side |
| `--color` | `#808080` | `#RRGGBB`, `#RGB`, or `r,g,b` (0..255) |
| `--gap` | `1.0` | Spacing multiplier between tiles (>1 = sparser) |
| `--font` | auto | Path to `.ttf`/`.ttc` font for the text |
| `--suffix` | `-watermarked` | Added before `.pdf` in output names |
| `--in-place` | off | Overwrite input PDFs (cannot be combined with `-o`) |
| `--force` | off | Overwrite existing outputs |
| `--no-recursive` | off (recursive) | Folder mode: top level only |
| `--dry-run` | off | Print the plan, write nothing |
| `-q, --quiet` | off | Only print the final summary |

**Where outputs go**

- Single file, no `-o`: `report.pdf` → `report-watermarked.pdf` in the same folder.
- Single file with `-o some_dir/` (an existing directory, or a path ending in `/`):
  `some_dir/report-watermarked.pdf`; otherwise `-o` is used as the output file path.
- Folder, no `-o`: `docs/` → sibling `docs-watermarked/` mirroring subfolders and file names.
- Folder, `-o out`: `out/` mirroring the tree. If `out` lives inside the input folder, it is
  excluded from the scan so outputs are never watermarked twice.

Outputs are written atomically (temp file + rename). Existing outputs are skipped unless
`--force` or `--in-place` is given. Exit code is `0` on success, `1` if any PDF failed,
`2` for invalid input/options.

### CJK / non-ASCII text

For text containing non-ASCII characters the tool looks for a TrueType Chinese font
(Noto Sans CJK, WenQuanYi, AR PL UMing/UKai, PingFang, Microsoft YaHei/SimHei) and embeds
it; reportlab's built-in `STSong-Light` CID font is the last resort. If rendering looks
wrong in your viewer, pass an explicit font: `--font /usr/share/fonts/truetype/arphic/uming.ttc`.

## Development

```bash
uv sync
uv run pytest -q
```

Tests cover single-file/folder behaviour, output mirroring, skip/force, in-place,
dry-run, broken PDF handling, rotated source pages, the 45° content-stream rotation and
CJK text. If your `$TMPDIR` points at a symlink or a directory owned by another user
(e.g. a root-owned NTFS mount), run the tests with `TMPDIR=/tmp uv run pytest -q`.

## License

MIT — see [LICENSE](LICENSE).
