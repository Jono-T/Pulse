# Pulse audio analysis file

Sync to audio can import a transcript and/or pace plan for a track, and export what it made.
On the Train tab, tap **Use my own pacing**, pick the audio, then paste the JSON or CSV (or choose a file).
Your pacing is used exactly as given, with no analysis. It's saved with that audio file, matched by the file's content, so the next time you choose the same audio it loads instantly.
For a track that's already loaded, **Import pacing** does the same. **Export** writes the JSON format.

Pulse reads:

- **Pacing spreadsheet** (`.csv`), described below
- **Pulse JSON** (below)
- **Subtitles** (`.srt` or `.vtt`), used as the transcript

## Pacing spreadsheet (CSV)

Use one row per part of the track, with the columns `start, end, phase, intensity or bpm, note`.
A header row is optional, and commas, semicolons or tabs all work as separators.

```csv
start,end,phase,intensity,note
0:00,0:45,build,0.3,slow tease
0:45,1:00,rest,0,told to stop
1:00,1:30,build,120,faster
1:30,1:45,hold,,stay at the edge
```

- The 4th column is the strength. A value from 0 to 1 is intensity. Anything above 1 is read as bpm (45 to 150).
- If the 4th column is left blank, the part uses 0.4.
- `phase` is `build`, `rest` or `hold`. If blank, the part is `build`.

## Pulse JSON (version 1)

```json
{
  "format": "pulse-audio-analysis",
  "version": 1,
  "track": "Optional name",
  "transcript": [
    { "start": "0:00", "end": "0:04.2", "text": "Take it slow." }
  ],
  "pace": [
    { "start": "0:00", "end": "0:45", "phase": "build", "intensity": 0.3, "note": "slow tease" },
    { "start": "0:45", "end": "1:00", "phase": "rest", "note": "told to stop" },
    { "start": "1:00", "end": "1:30", "phase": "build", "bpm": 120 }
  ]
}
```

| Field | Meaning |
| --- | --- |
| `start`, `end` | Seconds (`12.5`) or clock time (`1:23`, `1:23.5`, `0:01:23.500`) from the start of the audio. A transcript line with no `end` runs until the next line. |
| `transcript[].text` | What is said. Pulse reads spoken cues from it ("stop", "faster", countdowns…). |
| `pace[].phase` | `build` (keep going), `rest` (stop / hands off) or `hold` (stay still at the edge). |
| `pace[].intensity` | 0 (slowest) to 1 (fastest). Or give `bpm` (strokes per minute, 45 to 150) instead. |
| `pace[].rhythm` | Optional, for build parts. `steady` (one even pace), `speed_up` (climbs to the intensity), `wave` (rises and falls), `stairs` (steps up) or `tease` (bursts with stops). Leave it out for auto, which eases up from the part before. |
| `pace[].note` | Optional, shown during the session (up to 60 characters). |

You need a transcript, a pace plan, or both.

- **Transcript only:** Pulse plans the pace from it with its phrase rules and the voice.
- **Pace plan only:** any part of the track the plan doesn't cover follows the voice tone.
- **Skipped pace parts:** any part shorter than 2 seconds, or overlapping an earlier one, is skipped.

The file limit is 5 MB.

Imported results are saved (encrypted) like any other analysis when saving is on. Exported files are **not** encrypted.

## Getting one made for you

Open **File format → Copy prompt** in the app. Then use it in any chat tool you like, outside Pulse, together with the audio or its transcript. Pulse itself never connects to the internet.
