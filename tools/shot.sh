#!/bin/sh
# Usage: tools/shot.sh <name> [scale]  -> saves full PNG + half-size preview in $SHOTS
SHOTS=${SHOTS:-/c/Users/hungs/AppData/Local/Temp/claude/s/678186264015/scratchpad/shots}
mkdir -p "$SHOTS"
adb -s ${DEV:-58334192} exec-out screencap -p > "$SHOTS/$1.png"
python -c "
import sys
from PIL import Image
im=Image.open(sys.argv[1]).convert('RGB'); s=float(sys.argv[3])
im.resize((int(im.width*s),int(im.height*s))).save(sys.argv[2])
" "$SHOTS/$1.png" "$SHOTS/$1_s.jpg" ${2:-0.4}
echo "$SHOTS/$1_s.jpg"
