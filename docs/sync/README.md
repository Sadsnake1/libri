# Reading and listening at one place

A book paired with its audiobook: from a page, Libri goes to the second where it is read, and back. All on the phone.

## How a place is found

1. The phone's offline voice reads the book round the place into memory.
2. The audiobook round the guessed second is decoded.
3. Both become features (16 kHz, a frame every 20 ms, nine cepstral numbers).
4. 30-second windows of the audiobook are laid over the voice's reading by dynamic time warping.
5. A place counts only when its window fits under 2.80. Far from its guess, another window must agree.

A jump looks at the pair's own guess first. Where the narrator cannot be heard, it lands on the nearest sentence it is
sure of and says "About here"; the next jump from there goes straight to it.

Pairing looks for five places through the two, each first close by and beside it, and keeps the pair once three are
found in order. It also picks the offline voice that fits the narrator best.

`reference/` holds the reference the Kotlin code ports (`core/sync`); its numbers are not changed without a new trial.

## What it cannot do

- Find the very sentence under music or sound effects: it lands beside it.
- An abridged reading, another translation or edition.
- A language with no offline voice on the phone.
