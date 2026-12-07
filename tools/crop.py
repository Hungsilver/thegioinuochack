"""crop.py SRC OUT x0 y0 x1 y1 [scale] - crop a screenshot region (full-res coords) for inspection."""
import sys
from PIL import Image
src, out, x0, y0, x1, y1 = sys.argv[1], sys.argv[2], *map(int, sys.argv[3:7])
s = float(sys.argv[7]) if len(sys.argv) > 7 else 0.5
im = Image.open(src).convert("RGB").crop((x0, y0, x1, y1))
im.resize((max(1, int(im.width * s)), max(1, int(im.height * s)))).save(out)
