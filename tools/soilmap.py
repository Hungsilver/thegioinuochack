"""soilmap.py PNG - ASCII map of brown-soil pixels (25px blocks) for farm lattice calibration."""
import sys
import numpy as np
from PIL import Image
im = np.array(Image.open(sys.argv[1]).convert("RGB")).astype(int)
r, g, b = im[..., 0], im[..., 1], im[..., 2]
soil = (r > g + 8) & (g > b + 8) & (r - b > 25) & (r < 200) & (r > 100)
y0, y1 = int(sys.argv[2]) if len(sys.argv) > 2 else 700, int(sys.argv[3]) if len(sys.argv) > 3 else 1850
print("     " + "".join(str((x // 100) % 10) if x % 100 == 0 else " " for x in range(0, 1080, 25)))
for y in range(y0, y1, 25):
    print(f"{y:4d} " + "".join("#" if soil[y - 12:y + 12, max(0, x - 12):x + 12].mean() > 0.45 else "." for x in range(0, 1080, 25)))
