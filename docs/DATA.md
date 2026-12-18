# Data

Everything stays on the phone.

| What | Where |
|---|---|
| Library records | SQLite, one table per store, JSON under a key |
| Covers | `files/covers/<id>.jpg` |
| Page indexes and other made files | `cache/made/`, safe to clear |
| Backups | `files/backup/` and wherever the reader saves one: `library.json` plus covers |
| Pairing sound and readings | `cache/`, only while a pairing or a jump runs |

Books and audiobooks stay where the reader keeps them; Libri reads them in place with a lasting permission.

## Stores

`books`, `positions`, `bookmarks`, `highlights`, `settings`, `folders`, `audiobooks` (`core/platform/Storage`). A new
store gets a new table; none is changed or removed. Record shapes are in `core/model/Records.kt`.

## Ids

A book's id is the FNV-1a 64-bit hash of its file's URI, over UTF-16 code units, as 16 hex digits
(`core/util/Hash`). It never changes: positions, highlights and reviews hang on it.
