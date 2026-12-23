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

## With no network

Soloist without a network says it is no longer the account's player, or stops.
That is not another device taking the music, unless one is known to have it:

- A file goes on. The queue is shown as Soloist last said it, and Soloist is
  made the player again when it is back. Gone still when the file ends, it is
  sent the queue anew, a song on.
- After six seconds the app is offline, and the songs of the queue that are on
  the phone go to librespot, from the one playing. Back online, the queue goes
  to Soloist again at the next song.
- Soloist that cannot sign in for want of a network has not failed.
- Soloist is never waited for by a file: it starts as its list is sent, and
  one librespot is playing already is taken up as it plays.

## What waiting costs

Seen on 22 December 2026: Soloist, made to wait on a 7 MB song, fetched all of
it within nine seconds. A downloaded song costs its data again, once, until it
leaves Soloist's cache. What a download is for is lost on mobile data.

To do: Soloist is not to be put on a song that has a file. It is left paused at
the end of the song before; the files that follow, known from its queue, are
played here; and it is sent on to the first song after them that has none, the
ones queued by hand among them taken out of its queue. Whether it fetches the
next song ahead by itself, near the end of one, is to be seen first.

## Parts

| Part | What it is |
|---|---|
| `Turns` | The rule above as a pure function: state and event in, state and commands out. No Android, all of it under test. |
| `Changes` | Soloist's changes of song, each counted once, whichever of its two messages comes first. |
| `FileVoice` | librespot's player alone, never through Connect. |
| `SoloistPlayer` | The one Media3 player while Soloist is the engine. It shows Soloist's queue as before, sends `Turns` what Soloist says, and does what it answers. |

`SoloistPlayer` was to be written again. What was wrong in it was the handover,
and that is what goes: the mirror of the queue, the place on the music clock,
the edits and the other devices are kept, since they work. The switch is
`one_queue`, on since 2.14: `am broadcast -a dev.lelonio.square.GLASS --ez
onequeue false` in dev builds puts the old way back, from the app's next start.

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
- Seen: a song played from its file is in the history once, not twice.
- A `spotify:local:` song has no id of Spotify's and cannot be reported.

## In order

1. Done: `Turns` and its tests, with every fault of December 2026 as a case: the
   shuffle lost after a download, two songs going round, the same download
   twice, one queued by hand, the hand queue emptied.
2. Done: `FileVoice`, and `SoloistPlayer` with it.
3. Used on a phone on 22 December 2026, with the switch on: a file queued by
   hand and one of the shuffled list, pause, seek, the end by itself, a skip
   out of it, two in a row, each in the account's history. Found there: the
   network gone and back during a file built the engine again, and another
   song was loaded in it; it now goes on with the file. Still to be seen:
   that, repeat, and what Soloist fetches of a song it only waits on.
4. Written, not yet heard: the dissolve from a streamed song into a file.
   Soloist says the next song as far ahead as libpulse keeps, which is at
   least the crossfade: the file starts that long before the old song's end,
   which goes on and fades, and Soloist is told to wait only after it.
5. The handover taken out, once this has been used for some days. Offline it
   stays: there Soloist cannot play, and librespot has the queue.

## Files uploaded to Spotify (December 2026)

Spotify's "Import to Your Library" makes each file an episode. Seen on one
upload, in a playlist:

- The row is `spotify:episode:<id>`, not `spotify:local:`, with an attribute 17
  no other row there had (a UUID).
- `EPISODE_V4` has its title, its length, its cover, its show ("Local Files")
  and its audio files, several of them. The artist of the file's tags is not
  in it; the identity trait names the listener who uploaded it.
- Square shows and plays them as songs (see `ImportedFiles`), and reads a
  playlist with them whole; an episode of a podcast still sends it to the
  slower reading by pages.

### How a file is uploaded

Read in Spotify for Android 9.2.14, and what `SpotifyUploads` does: a
6.5 MB m4a was ready 67 seconds after it was sent. On the access point, under `/library-user-customization/api/v1/`, protobuf both ways:

1. `GET quota`: { 5: int64, 6: int64 }, the time used and allowed, in an order
   and a unit not yet seen.
2. `POST images`, the cover's bytes with their own content type: { 1: image id }.
3. `POST episodes`: { 1: title, 2: a text left out when blank, 6: media type
   (1 audio, 2 video), 7: how many parts (1 for audio), 9: image id, 11:
   length in ms, 12: artist, 13: album, 14: explicit }. The names cut at 200
   characters. Answers { 1, 2: strings, the episode's id or address among them,
   3: repeated { 1: url, 2: part number from 1 }, 4: a status }.
4. `PUT` on each url, the file cut in as many equal parts, with its own content
   type. Nothing is sent to say it is over.
5. `GET episodes/{id}/readiness` until it is ready: `READY`, `PROCESSING`,
   `FAILED`.

With no `app-platform` and `spotify-app-version` headers, `quota` and the list
of uploaded files (`spotify:playlist:37i9dQZEVXhds8kU6ckEgw`) answer 403; with
those the home page is asked with, both answer. `readiness` answers either way.
With no `Accept`, the answers are JSON.

That list is the only place found that says what a file was: each row has a
`local_file_uri`, `spotify:local:artist:album:title:seconds`.
A file uploaded from Square has none there: Spotify's app must write it some
other way, not found yet (its `swap-temp-library-user-customization-item`
signal, perhaps). Square remembers what it uploaded, on that phone alone.
