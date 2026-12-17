#!/usr/bin/env bash
# 사용법: sample/load.sh http://localhost:8080/sample [초]
BASE=${1:-http://localhost:8080}
SECS=${2:-60}
END=$((SECONDS + SECS))
while [ $SECONDS -lt $END ]; do
  for i in 1 2 3 4; do curl -s -o /dev/null "$BASE/random" & done
  wait
done
