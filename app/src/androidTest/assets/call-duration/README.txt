Synthetic silent Ogg/Opus duration fixtures, generated locally with FFmpeg 8.1.2.
No call audio or private metadata is included. short.oga is four seconds and
long.oga is six seconds. short-tone.oga is a four-second 1kHz synthetic tone at
a different compression setting; its duration matches short.oga despite a very
different byte count. These verify platform metadata extraction on a staged
file whose extension is .audio, as used by the production transfer pipeline.

Reproduce either file (substitute 4/6 and short/long):
ffmpeg -f lavfi -i anullsrc=r=48000:cl=mono -t 4 -c:a libopus -b:a 8k -f ogg short.oga
ffmpeg -f lavfi -i sine=frequency=1000:sample_rate=48000 -t 4 -c:a libopus -b:a 32k -f ogg short-tone.oga
