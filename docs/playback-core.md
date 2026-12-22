# Spotify playback with Soloist, made again

## What is wrong today

Two players each hold a queue: `SoloistPlayer`, which mirrors Soloist's, and
`LibrespotPlayer`, which has its own. A downloaded song in the middle of a
playlist moves the whole queue from one to the other and back. Everything a
queue is has to survive each move: the order, the shuffle, the songs queued by
hand, the context, the position. Each of those has been lost at some point.

On top of it both engines are Connect devices of the same account, and each is
told to stop when the other plays.

## The rule

**The queue is in one place: Soloist.** librespot never sees a queue. It is a
voice that plays one file and says when it has finished.

    Soloist      the queue, the shuffle, the context, autoplay, Connect
    FileVoice    one song from this phone: load, play, pause, seek, ended
    Turn         which of the two is heard: Streamed, or File(entry)

- Next, previous, a tap in the queue, shuffle, repeat, queue a song: always a
  command to Soloist, whoever is being heard.
- Soloist says which song is current. On this phone, it is played by the
  FileVoice while Soloist is held, paused, on that same song. Not on this
  phone, it is Soloist's to play.
- The file ends: Soloist is told `skip_next`. What it says next decides again.
- There is no handover, so there is nothing to hand over.

Offline there is no Soloist to hold the queue. The last queue it said is kept,
and moved along here, file by file, until it is back.

## Parts

| Part | What it is |
|---|---|
| `Turns` | The rule above as a pure function: state and event in, state and commands out. No Android, all of it under test. |
| `SoloistLink` | Soloist's process, socket and Connect commands. From `SoloistEngine`, without the queue mending. |
| `FileVoice` | librespot's player alone, never through Connect. |
| `SpotifyPlayer` | The one Media3 player, for as long as the app plays Spotify. Shows the state of `Turns`, sends it events. |

## What stays as it is

The launcher and the glibc runtime, libpulse, `SoloistAudio`, `AudioOutput` and
the effects, the downloads, the catalogue, and `LibrespotPlayer` for phones
without Soloist (32-bit, or no key): that is a whole engine of its own there,
with a queue and Connect, and has none of these troubles.

## To find out first, on a phone

1. Whether Soloist held on a song moves on with `skip_next` as it should, with
   the shuffle on and with songs queued by hand.
2. What Soloist does with a `spotify:local:` song in a playlist: whether it
   says it as current, or passes over it without a word.
3. How early the next song is known, for a dissolve between the two voices.

## In order

1. `Turns` and its tests, with every fault of December 2026 as a case: the
   shuffle lost after a download, two songs going round, the same download
   twice, one queued by hand, the hand queue emptied.
2. `FileVoice` and `SoloistLink`.
3. `SpotifyPlayer`, behind a switch in dev builds, beside the old one.
4. Dissolves, restoring at start, offline, another device playing.
5. The old path taken out once this one has been used for some days.
