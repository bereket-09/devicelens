// Builds the DeviceLens documentation PDFs from docs/*.md.
//
//   cd tools/docs-pdf && npm ci && npm run build          # every book in books.json
//   CHROME=/path/to/chrome npm run build                    # another Chrome / Chromium
//
// Output: docs/pdf/<file>.pdf. Two passes per book: the first finds the page of every heading (pdf.js text
// search for invisible markers), the second prints the table of contents with those page numbers. The cover
// is printed separately (no running footer) and inserted in front; bookmarks and links survive.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Marked } from 'marked';
import puppeteer from 'puppeteer-core';
import { PDFDocument } from 'pdf-lib';
import * as pdfjs from 'pdfjs-dist/legacy/build/pdf.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, '../..');
const DOCS = path.join(ROOT, 'docs');
const OUT = path.join(DOCS, 'pdf');
const CHROME = process.env.CHROME || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const cfg = JSON.parse(fs.readFileSync(path.join(HERE, 'books.json'), 'utf8'));
const css = fs.readFileSync(path.join(HERE, 'style.css'), 'utf8');
const mermaidJs = path.join(HERE, 'node_modules/mermaid/dist/mermaid.min.js');

const esc = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const unesc = s => s.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&amp;/g, '&');
const slug = s => s.toLowerCase().replace(/<[^>]+>/g, '').replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '').slice(0, 60);
const chapterId = file => 'ch-' + slug(file.replace(/\.md$/, ''));

const MARK = `<svg viewBox="0 0 40 40" aria-hidden="true"><rect x="1" y="1" width="38" height="38" rx="10" fill="#4571ff"/>
  <circle cx="19" cy="19" r="9.5" fill="none" stroke="#04070f" stroke-width="2.6"/><circle cx="19" cy="19" r="3.4" fill="#04070f"/>
  <path d="M26 26l6 6" stroke="#04070f" stroke-width="2.8" stroke-linecap="round"/></svg>`;

/** Title of a chapter from its first heading, without the product prefix. */
function chapterTitle(md) {
  const h = (md.match(/^#\s+(.+)$/m) || [, 'Untitled'])[1];
  return h.replace(/^DeviceLens( DMC)?\s+[—-]\s+/, '').trim();
}

/** Markdown of one chapter to HTML; returns the HTML and its H2 headings for the contents. */
function renderChapter(file, md, inBook, n) {
  const cid = chapterId(file);
  const sections = [];
  let seq = 0;
  const marked = new Marked({ gfm: true });
  marked.use({
    renderer: {
      heading({ tokens, depth }) {
        const text = this.parser.parseInline(tokens);
        if (depth === 1) return '';   // printed by the chapter opener
        const id = `${cid}-${slug(text)}-${++seq}`;
        if (depth === 2) sections.push({ id, text: unesc(text.replace(/<[^>]+>/g, '')) });
        const marker = depth === 2 ? `<span class="mk">QXM${id}QXM</span>` : '';
        return `<h${depth} id="${id}">${marker}${text}</h${depth}>\n`;
      },
      code({ text, lang }) {
        if (lang === 'mermaid') return `<figure class="diagram"><pre class="mermaid">${esc(text)}</pre></figure>`;
        // keep every line intact (ASCII diagrams); wide blocks get a smaller font instead of wrapping
        const width = Math.max(...text.split('\n').map(l => [...l].length));
        const pt = width > 84 ? Math.max(5, (8 * 84) / width).toFixed(2) : null;
        return `<pre class="code"${pt ? ` style="font-size:${pt}pt"` : ''}><code>${esc(text)}</code></pre>`;
      },
      link({ href, tokens }) {
        const label = this.parser.parseInline(tokens);
        const m = href.match(/^([A-Za-z0-9_-]+\.md)(#.*)?$/);
        if (m) {
          return inBook.has(m[1]) ? `<a href="#${chapterId(m[1])}">${label}</a>` : `<span class="xref">${label}</span>`;
        }
        if (/^https?:/.test(href)) return `<a href="${esc(href)}">${label}</a>`;
        return label;   // repository-relative paths do not resolve inside a PDF
      },
      codespan({ text }) {
        // break opportunities after / ? & , = . { so long paths wrap at natural points, never mid-word
        return `<code>${[...unesc(text)].map(ch => esc(ch) + ('/?&,=.{'.includes(ch) ? '<wbr>' : '')).join('')}</code>`;
      },
      image({ href, text }) {
        // local SVG diagrams are inlined (vector, selectable text); the alt text becomes the caption
        const file = path.join(DOCS, href);
        if (/\.svg$/.test(href) && fs.existsSync(file)) {
          const svg = fs.readFileSync(file, 'utf8').replace(/<\?xml[^>]*>/, '');
          return `<figure class="diagram svgfig">${svg}<figcaption>${esc(text)}</figcaption></figure>`;
        }
        return `<em>${esc(text)}</em>`;
      },
      table(token) {
        const head = token.header.map(c => `<th${c.align ? ` style="text-align:${c.align}"` : ''}>${this.parser.parseInline(c.tokens)}</th>`).join('');
        // short identifiers (2.1, R43, 3868/sctp) never wrap mid-token
        const cls = c => (c.text.length <= 12 && !/\s/.test(c.text) ? ' class="nw"' : '');
        const rows = token.rows.map(r => '<tr>' + r.map(c => `<td${cls(c)}${c.align ? ` style="text-align:${c.align}"` : ''}>${this.parser.parseInline(c.tokens)}</td>`).join('') + '</tr>').join('');
        return `<div class="tbl"><table><thead><tr>${head}</tr></thead><tbody>${rows}</tbody></table></div>`;
      },
    },
  });
  const body = marked.parse(md);
  const title = chapterTitle(md);
  return {
    id: cid, title, sections,
    html: `<section class="chapter" id="${cid}">
      <header class="opener"><div class="eyebrow">Chapter ${n}</div><h1><span class="mk">QXM${cid}QXM</span>${esc(title)}</h1></header>
      ${body}</section>`,
  };
}

function toc(book, chapters, pages) {
  const pg = id => (pages && pages[id] ? pages[id] : '');
  let html = '<section class="toc"><h1 class="toc-title">Contents</h1>';
  let i = 0;
  for (const part of book.parts) {
    html += `<div class="toc-part">${esc(part.name)}</div>`;
    for (const _ of part.chapters) {
      const c = chapters[i++];
      html += `<a class="toc-ch" href="#${c.id}"><span class="n">${i}</span><span class="t">${esc(c.title)}</span><span class="dots"></span><span class="p">${pg(c.id)}</span></a>`;
      for (const s of c.sections) {
        html += `<a class="toc-sec" href="#${s.id}"><span class="t">${esc(s.text)}</span><span class="dots"></span><span class="p">${pg(s.id)}</span></a>`;
      }
    }
  }
  return html + '</section>';
}

function page(title, inner) {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>${esc(title)}</title>
<link rel="preconnect" href="https://fonts.googleapis.com"><link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
<link href="https://fonts.googleapis.com/css2?family=Geist:wght@400;500;600;700&family=Geist+Mono:wght@400;500&display=block" rel="stylesheet">
<style>${css}</style></head><body>${inner}</body></html>`;
}

function cover(book) {
  const d = new Date(cfg.date + 'T00:00:00Z').toLocaleDateString('en-GB', { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' });
  return `<section class="cover">
    <div class="cover-top"><div class="brand">${MARK}<span>DeviceLens</span></div><div class="eyebrow light">Device Management Center</div></div>
    <div class="cover-main"><div class="eyebrow light">DeviceLens DMC</div><h1>${esc(book.title)}</h1><p>${esc(book.subtitle)}</p></div>
    <div class="cover-foot"><div><span class="k">Version</span>${esc(cfg.version)}</div><div><span class="k">Date</span>${esc(d)}</div>
      <div><span class="k">Vendor</span>A Roha Labs product</div></div>
  </section>`;
}

async function renderMermaid(p) {
  await p.addScriptTag({ path: mermaidJs });
  await p.evaluate(async () => {
    window.mermaid.initialize({
      startOnLoad: false, theme: 'base', securityLevel: 'strict', flowchart: { htmlLabels: false, curve: 'basis' },
      themeVariables: { fontFamily: 'Geist, Helvetica, Arial, sans-serif', fontSize: '15px', primaryColor: '#eef2ff',
        primaryBorderColor: '#4571ff', primaryTextColor: '#0b0d10', lineColor: '#5b6575', clusterBkg: '#f6f7f9', clusterBorder: '#c9ced8' },
    });
    await window.mermaid.run({ querySelector: 'pre.mermaid' });
  });
}

async function printPdf(browser, html, withFooter, footerLabel) {
  const p = await browser.newPage();
  await p.setContent(html, { waitUntil: 'networkidle0', timeout: 120000 });
  await p.evaluate(() => document.fonts.ready);
  if (html.includes('class="mermaid"')) await renderMermaid(p);
  if (withFooter) {
    // anything wider than the text column makes Chrome shrink the whole document: report it and fail
    await p.emulateMediaType('print');
    await p.setViewport({ width: 658, height: 1000 });   // A4 width minus 2 x 18 mm margins, in CSS px
    const wide = await p.evaluate(() => [...document.querySelectorAll('body *')]
      .filter(e => e.getBoundingClientRect().right > 660 && !e.closest('svg') && !e.closest('pre') && getComputedStyle(e).position !== 'absolute')
      .filter(e => !e.parentElement || e.parentElement.getBoundingClientRect().right <= 660)
      .slice(0, 12).map(e => `${e.tagName.toLowerCase()}${e.className ? '.' + e.className : ''} ${Math.round(e.getBoundingClientRect().right)}px: ${e.textContent.trim().slice(0, 70)}`));
    if (wide.length) throw new Error('content wider than the page:\n  ' + wide.join('\n  '));
  }
  const pdf = await p.pdf({
    format: 'A4', printBackground: true, preferCSSPageSize: false, outline: true, tagged: true,
    margin: withFooter ? { top: '20mm', bottom: '20mm', left: '18mm', right: '18mm' } : { top: 0, bottom: 0, left: 0, right: 0 },
    displayHeaderFooter: withFooter,
    headerTemplate: withFooter ? `<div style="width:100%;font:8px Helvetica,Arial,sans-serif;color:#8a93a3;padding:0 18mm;display:flex;justify-content:space-between">
      <span>DeviceLens · ${esc(footerLabel)}</span><span>v${esc(cfg.version)}</span></div>` : '<span></span>',
    footerTemplate: withFooter ? `<div style="width:100%;font:8px Helvetica,Arial,sans-serif;color:#8a93a3;padding:0 18mm;display:flex;justify-content:space-between">
      <span>A Roha Labs product</span><span><span class="pageNumber"></span> / <span class="totalPages"></span></span></div>` : '<span></span>',
  });
  await p.close();
  return pdf;
}

/** Page (1-based, within the body PDF) of every QXM…QXM marker. */
async function markerPages(pdfBytes) {
  const doc = await pdfjs.getDocument({ data: new Uint8Array(pdfBytes), useSystemFonts: true }).promise;
  const pages = {};
  for (let i = 1; i <= doc.numPages; i++) {
    const tc = await (await doc.getPage(i)).getTextContent();
    const text = tc.items.map(t => t.str).join('');
    for (const m of text.matchAll(/QXM(.+?)QXM/g)) {
      if (!pages[m[1]]) pages[m[1]] = i;
    }
  }
  return { pages, total: doc.numPages };
}

async function build(browser, book) {
  const files = book.parts.flatMap(p => p.chapters);
  const inBook = new Set(files);
  const chapters = files.map((f, i) => renderChapter(f, fs.readFileSync(path.join(DOCS, f), 'utf8'), inBook, i + 1));
  const body = pages => page(book.title, toc(book, chapters, pages) + chapters.map(c => c.html).join('\n'));

  const pass1 = await printPdf(browser, body(null), true, book.title);
  const { pages } = await markerPages(pass1);
  const missing = chapters.filter(c => !pages[c.id]).map(c => c.id);
  if (missing.length) throw new Error(`page numbers not found for ${missing.join(', ')}`);
  const pass2 = await printPdf(browser, body(pages), true, book.title);
  const check = await markerPages(pass2);
  const moved = Object.keys(pages).filter(k => check.pages[k] !== pages[k]);
  if (moved.length) throw new Error(`contents page numbers shifted between passes: ${moved.slice(0, 5).join(', ')}`);

  const coverPdf = await printPdf(browser, page(book.title, cover(book)), false, book.title);
  const doc = await PDFDocument.load(pass2);
  const cov = await PDFDocument.load(coverPdf);
  const [cp] = await doc.copyPages(cov, [0]);
  doc.insertPage(0, cp);
  doc.setTitle(`DeviceLens — ${book.title}`);
  doc.setSubject(book.subtitle);
  doc.setAuthor('Roha Labs');
  doc.setCreator('DeviceLens docs build (tools/docs-pdf)');
  doc.setKeywords(['DeviceLens', 'DMC', 'SS7', 'Diameter', 'EIR']);
  const out = path.join(OUT, book.file);
  fs.writeFileSync(out, await doc.save());
  console.log(`${book.file}: ${check.total + 1} pages, ${chapters.length} chapters -> ${path.relative(ROOT, out)}`);
}

fs.mkdirSync(OUT, { recursive: true });
const browser = await puppeteer.launch({ executablePath: CHROME, headless: true, args: ['--no-sandbox', '--font-render-hinting=none'] });
try {
  for (const b of cfg.books.filter(x => !process.env.BOOK || x.file.includes(process.env.BOOK))) await build(browser, b);
} finally {
  await browser.close();
}
