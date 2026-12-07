# DeviceLens documentation PDFs

Builds `docs/pdf/DeviceLens-Technical-Documentation.pdf` and `docs/pdf/DeviceLens-Integration-Guide.pdf` from
`docs/*.md` (chapters and parts are listed in `books.json`).

```bash
cd tools/docs-pdf
npm ci
npm run build                 # both books
BOOK=Integration npm run build  # one book
```

Needs Google Chrome (or set `CHROME=/path/to/chrome`). Each book gets a cover, a contents page with page numbers
(two-pass build), PDF bookmarks, running header/footer, rendered Mermaid diagrams and inlined SVG figures from
`docs/diagrams/`. The build fails if any content is wider than the page instead of letting Chrome shrink it.
