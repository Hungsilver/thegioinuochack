#!/bin/sh
# drag.sh "x1 y1" "x2 y2" ... : smooth drag through points via adb motionevent (15px steps)
python - "$@" <<'PY' > /tmp/_drag_cmds.txt
import sys, math
pts=[tuple(map(int,a.split())) for a in sys.argv[1:]]
print(f"DOWN {pts[0][0]} {pts[0][1]}")
for (x1,y1),(x2,y2) in zip(pts,pts[1:]):
    n=max(1,int(math.hypot(x2-x1,y2-y1)/15))
    for k in range(1,n+1):
        print(f"MOVE {round(x1+(x2-x1)*k/n)} {round(y1+(y2-y1)*k/n)}")
print(f"UP {pts[-1][0]} {pts[-1][1]}")
PY
# run all in one adb shell for speed
cmds=$(sed 's/^/input motionevent /' /tmp/_drag_cmds.txt | paste -sd';')
adb -s ${DEV:-58334192} shell "$cmds"
