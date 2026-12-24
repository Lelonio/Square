# What is heard, and when

The time on screen and the lyrics follow the sound that comes out of the
speaker. Not what an engine has decoded, nor what it says its position is: both
are ahead of the ear, by an amount that changes with the effects, the buffers
and the headphones. Each part of that used to be allowed for on its own, a
little wrong each time, and the lyrics came right only after a pause.

## The clock

Every `AudioOutput` has one `HeardClock`. It counts music, in milliseconds,
from when the output was made: it never goes back, a tempo set by the listener
makes it run faster, and a pause stops it.

- **Taken**: music given to the output.
- **Written**: with every piece written to the track goes how far into the
  music it reaches. What the effects still hold is not in it: the separator
  (two seconds) and the stretcher both say how much that is.
- **Heard**: the frames the track has played, less the way to the speaker
  (`Speaker`; the phone says it, a tenth of a second for its own speaker, more
  for wireless headphones), looked up among the pieces written.

What is dropped at a seek is never heard, and takes no time.

## Where the song is

`position = place in the song + music heard since that place`. The place has to
be exact once; from there the music is counted to the sample.

**A file, by librespot.** The sink is told where each packet begins
(`player::place`) and says so to the output when it is not simply on from the
one before: a song, a seek, a mix coming back to its tempo.

**Soloist.** It says "at this position, at this moment". Two things turn that
into a place on the music (`Stamps`, `SongLine`):

1. Our libpulse sends, with the music, the moment Soloist took each piece to
   be played (packet `T`). Reckoned from when Square read the music instead, it
   was off by whatever the FIFO held, up to a third of a second.
2. Soloist's word is still good to a tenth of a second or two only, and worse
   as a song begins: its clock starts with the music, while the first of that
   goes out as fast as it is taken, 0.7 s at once for the buffers alone and more
   than two with the voice being separated. So the place is
   taken from the first sample after a flush (packets `F` and `N`), where the
   song is known to be at the position asked for, and kept through the run.
   A later word counts only when it is clearly of something else.
   A seek into music Soloist already has starts again at once, and the position
   is only said with the music going: how long that had been is then read off
   Soloist's clock, not off the music. A word said during a pause is exact.

The end of the old song, dissolving alone while the next one loads, is no time
of the next one's: libpulse does not count it as played.

## Pause

A pause stops the track where it is, and nothing is thrown away. What the
engine still makes before it pauses too (a second or so) is kept behind it, and
the play goes on from the very sample. Emptied at every pause, as it was, a song
came back that much further on.

What was kept is dropped when it is no longer what comes next: a seek, a skip,
another song, a song let go of.

## On screen

`HeardPosition` reads the player itself, not the media controller, which goes
by the clock between two words of the session's. The lyrics read it at every
frame, through `Glide`, which smooths the steps the phone's audio moves in.

An offset set by hand for some headphones (#143) comes on top. The delay of
wireless headphones is now counted where the phone says it, so one set before
may want bringing back to nothing.
