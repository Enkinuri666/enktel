#!/usr/bin/env bash
# Makes the short test clips the playback probe plays on the Windows runner.
#
# Each clip is one of the formats an Eagle 4K line actually sends, so the
# probe proves the bundled libVLC decodes it, not just that the app starts:
#   HEVC + AC-3 5.1 + subtitles (MKV)  - 4K films
#   H.264 + E-AC-3 5.1 (MPEG-TS)       - most HD live channels
#   MPEG-2 interlaced + MP2 (MPEG-TS)  - SD/DVB channels, needs deinterlace
#   H.264 + DTS (MKV), H.264 + TrueHD  - film releases
#   AV1 + Opus (MKV)                   - newer VOD
#   H.264 + AAC (MP4)                  - the plain case
# Generated, not committed, so the repo carries no binaries.
set -euo pipefail
out="${1:?usage: make-test-media.sh OUTDIR}"
mkdir -p "$out"
q=(-hide_banner -loglevel error -y)
V=(-f lavfi -i testsrc2=size=320x180:rate=25:duration=4)
A=(-f lavfi -i sine=frequency=440:duration=4:sample_rate=48000)
srt="$out/.t.srt"
printf '1\n00:00:00,000 --> 00:00:03,500\nEnkTel test\n' > "$srt"

ffmpeg "${q[@]}" "${V[@]}" "${A[@]}" -i "$srt" -map 0 -map 1 -map 2 \
  -c:v libx265 -x265-params log-level=error -preset ultrafast \
  -c:a ac3 -ac 6 -b:a 192k -c:s srt "$out/hevc_ac3_subs.mkv"
ffmpeg "${q[@]}" "${V[@]}" "${A[@]}" -c:v libx264 -preset ultrafast -c:a eac3 -ac 6 -b:a 192k -f mpegts "$out/h264_eac3.ts"
ffmpeg "${q[@]}" -f lavfi -i testsrc2=size=720x576:rate=25:duration=4 "${A[@]}" \
  -vf tinterlace=interleave_top,fieldorder=tff -c:v mpeg2video -flags +ilme+ildct -b:v 1M \
  -c:a mp2 -b:a 128k -f mpegts "$out/mpeg2_mp2_interlaced.ts"
ffmpeg "${q[@]}" "${V[@]}" "${A[@]}" -c:v libx264 -preset ultrafast -c:a dca -strict -2 -ac 2 "$out/h264_dts.mkv"
ffmpeg "${q[@]}" "${V[@]}" "${A[@]}" -c:v libx264 -preset ultrafast -c:a truehd -strict -2 -ac 2 "$out/h264_truehd.mkv"
if ffmpeg -hide_banner -encoders 2>/dev/null | grep -q libsvtav1; then
  ffmpeg "${q[@]}" "${V[@]}" "${A[@]}" -c:v libsvtav1 -preset 12 -c:a libopus -b:a 64k "$out/av1_opus.mkv" 2>/dev/null
else
  ffmpeg "${q[@]}" "${V[@]}" "${A[@]}" -c:v libaom-av1 -cpu-used 8 -row-mt 1 -c:a libopus -b:a 64k "$out/av1_opus.mkv"
fi
ffmpeg "${q[@]}" "${V[@]}" "${A[@]}" -c:v libx264 -preset ultrafast -c:a aac -movflags +faststart "$out/h264_aac.mp4"
rm -f "$srt"
for f in "$out"/*; do
  printf '%s: %s\n' "$(basename "$f")" "$(ffprobe -v error -show_entries stream=codec_name -of csv=p=0 "$f" | sort -u | tr '\n' ' ')"
done
