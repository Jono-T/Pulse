# Pulse audio analysis file

Sync to audio can import a transcript and/or pace plan for a track, and export what it made.
Pick the track on the Train tab first, then use **Import analysis**. **Export** writes the same format.

Pulse reads:

- **Pulse JSON** (below)
- **Subtitles** (`.srt` or `.vtt`), used as the transcript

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
| `pace[].note` | Optional, shown during the session (up to 60 characters). |

You need a transcript, a pace plan, or both.

- **Transcript only:** Pulse plans the pace from it, using the online AI if it's on, otherwise phrase rules.
- **Pace plan only:** any part of the track the plan doesn't cover follows the voice tone.
- **Skipped pace parts:** any part shorter than 2 seconds, or overlapping an earlier one, is skipped.

The file limit is 5 MB.

Imported results are saved (encrypted) like any other analysis when saving is on. Exported files are **not** encrypted.

## Getting one from an AI

Open **File format → Copy AI prompt** in the app. Then paste the prompt into any AI chat together with the audio or its transcript.
