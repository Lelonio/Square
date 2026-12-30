# PlayPlay clean-room resources

`program.bin.gz`, `initial-memory.bin.gz`, and `imports.inc` are semantic
P-code resources and metadata from
[SpotiRip-Lossless](https://github.com/mcbabel/SpotiRip-Lossless)
(`internal/spotifyclean/native`, CC BY-NC-SA 4.0). They were produced by
clean-room analysis of the Spotify Linux client 1.3.8.620 and contain no
Spotify executable code. `tables.bin` and the block-transform/nested-VM Rust
ports derive from the same project's Spotify 1.3.8.620 analysis.

They are used here for interoperability with the user's own Spotify account.
For commercial redistribution, replace these resources with equivalents
generated from a licensed/clean source or observe CC BY-NC-SA 4.0 terms.
