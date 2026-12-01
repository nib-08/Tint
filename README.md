# Tint
![Tint logo](Tint%20logo.jpeg)
![Tint banner](Tint%20banner.jpeg)

A lightweight, glass-style media player for old and low-power Android TVs. Built for a 2-core TV running Android 5.1, where modern streaming apps no longer work.

## How it was made
Tint was vibecoded using claude

## Features
- Library folders: add folders like "New Movies" and Tint lists every video inside, including subfolders
- List or grid view, sorted by newest or by name
- Remote friendly: Left/Right = 10 seconds back/forward, OK = pause, Up/Down/Menu = settings
- Subtitles (.srt, .vtt, .ass): on/off, pick a file from storage, adjustable size and timing, text-encoding option for non-English files
- Audio track switching and picture mode (fit, zoom, stretch)
- Resumes where you stopped and marks watched movies
- Frosted-glass theme with light animations (can be turned off)
- Low memory use: small buffers and nearest-key-frame seeking
- Built-in video info (decoder and start-up time) for troubleshooting

## Limitations
- Subtitles embedded inside video files are not supported yet
- What plays depends on the TV's hardware. 1080p H.264 works best; HEVC, 4K and AC3/DTS audio may not play
- No streaming services or YouTube

## Install
Download Tint.apk from the Releases page, copy to a USB drive, open it on the TV and allow unknown sources.

## License
MIT
