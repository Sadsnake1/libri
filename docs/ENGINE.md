# The engine

`engine` turns a book file into pages. Pure Kotlin, no dependencies.

```
file -> Zip -> XmlParser -> Dom -> Styler -> Layouter -> Pager -> PageBuilder -> DisplayList -> Pen
```

One chapter at a time. Only the page index (where each page starts) is kept for the whole book.

| Step | Where |
|---|---|
| Read the file, entry by entry, held to size limits | `io/` |
| Parse XHTML and tag soup into flat arrays | `xml/` |
| Parse and cascade CSS | `css/` |
| Shape each distinct word once | `text/` |
| Break a paragraph's lines together | `layout/Paragraph`, `layout/TotalFit` |
| Lay out blocks, pictures, tables, lists | `layout/Layouter`, `layout/TableLayout` |
| Cut rows into pages | `layout/Pager` |
| Build one page's glyphs | `render/` |
| EPUB, FB2, MOBI, comics, PDF outlines | `epub/`, `fb2/`, `mobi/`, `pages/` |
| Places (CFI), progress, search | `place/` |

## Why it is fast

- Flat arrays, no object per node, word or glyph.
- Names are interned numbers; selector matching compares integers.
- Each word is shaped once per font, in em units, for every size.
- A saved place lays out its page alone; the rest follows in the background, on every core.
- The display list is what `Canvas.drawGlyphs` takes. A theme change repaints with no layout.

## Not read

DRM books, AZW3, fixed layout (shown as flowing text), vertical text, WOFF2 fonts, JavaScript, audio, video, MathML.

## Odd books

Every odd book found gets a test that builds it in code. Books built to break the engine are in `RobustnessTest`.
