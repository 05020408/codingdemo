"""Rasterize one verified local export in the calling worker's private directory."""
import math
import sys
from pathlib import Path

import pymupdf


def render(filename, expected):
    output_bytes = 0
    with pymupdf.open(filename) as document:
        if len(document) != expected:
            return 2
        for number, page in enumerate(document, start=1):
            width, height = page.rect.width, page.rect.height
            if not all(math.isfinite(size) and 1 <= size <= 20000 for size in (width, height)):
                return 2
            scale = min(1600 / width, 1200 / height)
            image = page.get_pixmap(matrix=pymupdf.Matrix(scale, scale), alpha=False)
            target = Path(f"page-{number}.png")
            image.save(target)
            output_bytes += target.stat().st_size
            if output_bytes > 200 * 1024 * 1024:
                return 3
            Path(f"text-{number}.txt").write_text(page.get_text(), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(render(sys.argv[1], int(sys.argv[2])))
