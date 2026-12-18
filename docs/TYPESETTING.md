# Line breaking

A browser fills each line and moves on. A printed book chooses all of a paragraph's breaks together, so no line is
much looser than its neighbors. Libri sets every paragraph that way.

- `layout/TotalFit.kt`: the breaker, arithmetic over a paragraph's break candidates.
- `layout/Paragraph.kt`: gathers the words, lists the candidates (with stretch, shrink and hyphenation points), runs
  the breaker and makes the rows. First fit is the fallback for a paragraph past 3,000 words or one the breaker cannot
  set.
- A word broken at a hyphen becomes two segments; its row carries `ChapterLayout.HYPHEN`.

Everything after it (the pager, the page index, hit testing) works on rows and does not know how they were broken.
`TypesettingTest` holds the rules.
