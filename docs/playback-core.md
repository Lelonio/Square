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

## Found out on a phone (Soloist 2.1.1, 22 December 2026)

1. Paused, Soloist goes on with `skip_next`, and starts the song it goes to by
   itself. So the end of a file is `skip_next` and nothing more; and when the
   next song is a file too, Soloist has to be paused again, and is not to be
   heard meanwhile.
2. A `play` with `player_options_override.shuffling_context` true is answered
   with the shuffle off. The shuffle is a `set_options` of its own, after it.
3. librespot refuses to play while the account has another device playing
   (`elsewhere_active`), which Soloist rightly is. Not when it is the player
   alone.
4. A queue comes in pieces: three songs, ten, then all.

Still to find out: what Soloist does with a `spotify:local:` song, and how
early the next song is known, for a dissolve between the two voices.

## The listening history

What is heard from a file has to be in the account's history, offline or not.
Soloist reports its own songs. For the files, `native/src/events.rs` does it:
events 557, 558 and 12, kept on disk while there is no connection and sent
when there is. The FileVoice keeps going through it, with the context Soloist
gives the song.

- Seen on a phone: 557, 558 and 12, the one that counts, accepted for a file
  online; and two songs heard in airplane mode kept, and accepted twenty
  seconds after the network was back.
- One listen, once: Soloist waiting on a file's song has played none of it,
  and has to be seen not to report it as well.
- A `spotify:local:` song has no id of Spotify's and cannot be reported.

## In order

1. Done: `Turns` and its tests, with every fault of December 2026 as a case: the
   shuffle lost after a download, two songs going round, the same download
   twice, one queued by hand, the hand queue emptied.
2. `FileVoice`: written, not yet heard on a phone. `SoloistLink`.
3. `SpotifyPlayer`, behind a switch in dev builds, beside the old one.
4. Dissolves, restoring at start, offline, another device playing.
5. The old path taken out once this one has been used for some days.
