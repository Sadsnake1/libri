# Architecture

One Android app in Kotlin, for Android 13 and up. No web view.

## Modules

```
:app     Android: screens, the page view, ink and paper, audio
:core    The library, shelves, stats, reviews, settings, backup, dictionary. Pure Kotlin
:engine  Book in, pages out. Pure Kotlin
:desk    A desktop tool for working on the engine without a phone
```

`engine` and `core` never import `android.*`, so their tests run in seconds on a computer.

## The phone, behind interfaces

Each has one Android implementation and one fake for tests: `Shaper` and `Fonts` (text), `Pen` (drawing),
`Hyphenator`, `MadeStore` (cached files), `Work` (threads), `Files`, `Storage` (SQLite), `Audio`, `SystemControls`.

## Threads

- **Main:** drawing and touches only.
- **Reading:** the open book: parse, style, lay out.
- **Background pool:** the page index, covers, search.
- **Database:** every storage call, in order.
- **Import, ink, pictures, sync, network:** one each, so none waits behind the page index.

No coroutines: a task is a `Runnable`, results come back through `Work.main`.

## A page

1. `Reader.open` lays out the saved page alone, on the reading thread.
2. The engine returns a `DisplayList`: glyph ids and positions.
3. `PageView` records it into a layer once. A turn moves finished layers.
4. The whole book is laid out in the background once, for page numbers.

## Screens

One activity, a stack of `Screen`s and at most one `Sheet`, built in Kotlin from `app/kit`. No XML layouts, no
fragments. Nothing in `app/kit`, `app/platform`, `app/shell` or `app/store` names a screen (`PackageRuleTest`).
