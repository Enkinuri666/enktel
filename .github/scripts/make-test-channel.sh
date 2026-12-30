#!/usr/bin/env bash
#
# Draw the test channel: two minutes of picture that says what time it is, in
# three qualities, as one continuous MPEG-TS each. See TestBroadcast.kt.
#
# Usage: make-test-channel.sh OUTPUT_DIR
set -euo pipefail
out="$1"
mkdir -p "$out"

# Eleven bars of 16 pixels. Ten hold the time in fifths of a second, one bit
# each; the last is lit when an odd number of the others are.
bit() { echo "mod(floor(floor(N/5)/$((1 << $1))),2)"; }
sum="$(bit 0)"
for i in 1 2 3 4 5 6 7 8 9; do sum="$sum+$(bit "$i")"; done
clock="geq=lum='if(if(lt(X,160),mod(floor(floor(N/5)/pow(2,floor(X/16))),2),mod($sum,2)),235,16)':cb=128:cr=128"

make() { # name width height kbps
  ffmpeg -v error -y \
    -f lavfi -i "color=c=black:size=176x120:rate=25,format=yuv420p" \
    -f lavfi -t 119.97 -i "sine=frequency=440:sample_rate=48000" -t 120 \
    -vf "$clock,scale=$2:$3:flags=neighbor" \
    -c:v libx264 -preset veryfast -profile:v main -bf 2 -g 25 -keyint_min 25 -sc_threshold 0 -flags +cgop \
    -b:v "${4}k" -minrate "${4}k" -maxrate "${4}k" -bufsize "${4}k" -x264-params nal-hrd=cbr \
    -c:a aac -b:a 64k -ac 2 -mpegts_flags +pat_pmt_at_frames -f mpegts "$out/$1.ts"
}
make low 352 240 300 &
make mid 528 360 700 &
make high 704 480 1500 &
wait
ls -l "$out"
