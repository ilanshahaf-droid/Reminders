import { Document, Packer, Paragraph, TextRun, ImageRun, Table, TableRow, TableCell, WidthType, AlignmentType, LevelFormat, ShadingType, UnderlineType, Header, Footer, PageNumber, ExternalHyperlink, HeadingLevel, PageBreak, ColumnBreak, FootnoteReferenceRun, CommentRangeStart, CommentRangeEnd, CommentReference, InsertedTextRun, DeletedTextRun, PageOrientation, TableBorders, BorderStyle, LineRuleType, HorizontalPositionRelativeFrom, VerticalPositionRelativeFrom, TextWrappingType } from 'docx';
import mammoth from 'mammoth/mammoth.browser.js';
import JSZip from 'jszip';

const HEB = /[֐-׿]/;
const BLOCK = new Set(['DIV','P','H1','H2','H3','H4','H5','H6','UL','OL','LI','TABLE','BLOCKQUOTE','PRE','HR']);
const HLEVEL = { H1: HeadingLevel.HEADING_1, H2: HeadingLevel.HEADING_2, H3: HeadingLevel.HEADING_3, H4: HeadingLevel.HEADING_4, H5: HeadingLevel.HEADING_5, H6: HeadingLevel.HEADING_6 };
const PAGES = { A4: [11906, 16838], A5: [8391, 11906], Letter: [12240, 15840], Legal: [12240, 20160] };

/** paragraph properties kept as inline CSS by the editor ribbon (indent, spacing, direction) */
function ppOf(node, base) {
  const pp = { dir: base && base.dir, lh: base && base.lh };
  const s = (node.getAttribute && node.getAttribute('style')) || '';
  const g = re => { const m = re.exec(s); return m ? parseFloat(m[1]) : null; };
  const d = node.getAttribute && node.getAttribute('dir'); if (d === 'rtl' || d === 'ltr') pp.dir = d;
  let v;
  if ((v = g(/margin-inline-start:\s*(-?[\d.]+)px/)) != null) pp.start = Math.round(v * 15);
  if ((v = g(/text-indent:\s*(-?[\d.]+)px/)) != null) pp.first = Math.round(v * 15);
  if ((v = g(/line-height:\s*([\d.]+)\s*(;|$)/)) != null) pp.lh = v;
  if ((v = g(/margin-top:\s*([\d.]+)px/)) != null) pp.before = Math.round(v * 15);
  if ((v = g(/margin-bottom:\s*([\d.]+)px/)) != null) pp.after = Math.round(v * 15);
  return pp;
}
const HEAD = { H1: 40, H2: 34, H3: 30, H4: 28, H5: 26, H6: 24 };

function hex(c) {
  if (!c) return null;
  c = c.trim();
  let m = /^#([0-9a-f]{6})$/i.exec(c); if (m) return m[1].toUpperCase();
  m = /^#([0-9a-f]{3})$/i.exec(c); if (m) return m[1].split('').map(x => x + x).join('').toUpperCase();
  m = /^rgba?\((\d+)[ ,]+(\d+)[ ,]+(\d+)/i.exec(c);
  if (m) return [m[1], m[2], m[3]].map(n => (+n).toString(16).padStart(2, '0')).join('').toUpperCase();
  return null;
}
function style(el, name) { return el.style && el.style[name] ? el.style[name] : ''; }
const FSIZE = { 1: 10, 2: 13, 3: 16, 4: 18, 5: 24, 6: 32, 7: 48 };

function b64ToBytes(b64) {
  const s = atob(b64), u = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) u[i] = s.charCodeAt(i);
  return u;
}
function imgSize(src) {
  return new Promise(res => {
    const i = new Image();
    i.onload = () => res([i.naturalWidth || 200, i.naturalHeight || 200]);
    i.onerror = () => res([200, 200]);
    i.src = src;
  });
}

async function htmlToDocxB64(html, title, meta) {
  meta = meta || {};
  const dom = new DOMParser().parseFromString('<body>' + (html || '') + '</body>', 'text/html');
  let listInstance = 0, fnN = 0, chgId = 0;
  const footnotes = {}, comments = [], endnotes = [];
  const author = meta.author || 'אני', now = new Date();
  const bulletLevels = [0, 1, 2].map(l => ({ level: l, format: LevelFormat.BULLET, text: ['•', '◦', '▪'][l], alignment: AlignmentType.START, style: { paragraph: { indent: { left: 720 + l * 360, hanging: 360 } } } }));
  const numLevels = [0, 1, 2].map(l => ({ level: l, format: LevelFormat.DECIMAL, text: '%' + (l + 1) + '.', alignment: AlignmentType.START, style: { paragraph: { indent: { left: 720 + l * 360, hanging: 360 } } } }));
  const instances = [];

  async function blocks(parent, ctx) {
    const out = [];
    let runs = [], text = '';
    let pctx = ctx;
    async function flush(force) {
      if (!runs.length && !force) { text = ''; return; }
      const heb = HEB.test(text);
      const pp = pctx.pp || {};
      const rtl = pp.dir ? pp.dir === 'rtl' : heb;
      const opts = { children: runs.length ? runs : [new TextRun('')], bidirectional: rtl };
      let al = pctx.align;
      if (al === 'right') al = rtl ? AlignmentType.START : AlignmentType.END;
      else if (al === 'left') al = rtl ? AlignmentType.END : AlignmentType.START;
      else if (al === 'center') al = AlignmentType.CENTER;
      else if (al === 'justify') al = AlignmentType.BOTH;
      else al = null;
      if (al) opts.alignment = al;
      if (pctx.list) opts.numbering = { reference: pctx.list.ref, level: Math.min(pctx.list.level, 2), instance: pctx.list.instance };
      if (pp.start || pp.first) opts.indent = { start: Math.max(0, pp.start || 0), firstLine: pp.first > 0 ? pp.first : undefined, hanging: pp.first < 0 ? -pp.first : undefined };
      const sp = {};
      if (pctx.heading) { sp.before = 200; sp.after = 100; }
      if (pp.before != null) sp.before = pp.before;
      if (pp.after != null) sp.after = pp.after;
      if (pp.lh && pp.lh > 0) { sp.line = Math.round(240 * pp.lh); sp.lineRule = LineRuleType.AUTO; }
      if (Object.keys(sp).length) opts.spacing = sp;
      if (pctx.heading && HLEVEL[pctx.heading]) opts.heading = HLEVEL[pctx.heading];
      out.push(new Paragraph(opts));
      runs = []; text = '';
    }
    async function inline(node, st) {
      if (node.nodeType === 1 && node.classList && node.classList.contains('wc')) return;
      if (node.nodeType === 3) {
        const t = node.nodeValue.replace(/\s+/g, ' ');
        if (!t) return;
        text += t;
        const o = { text: t, bold: st.b, italics: st.i, strike: st.s, subScript: st.sub || undefined, superScript: st.sup || undefined, color: st.color || undefined, size: st.size || undefined, font: st.font || undefined, rightToLeft: HEB.test(t) };
        if (st.u) o.underline = { type: UnderlineType.SINGLE };
        if (st.bg) o.shading = { type: ShadingType.CLEAR, fill: st.bg, color: 'auto' };
        if (pctx.trk === 'ins') runs.push(new InsertedTextRun(Object.assign(o, { id: ++chgId, author, date: now.toISOString() })));
        else if (pctx.trk === 'del') runs.push(new DeletedTextRun(Object.assign(o, { id: ++chgId, author, date: now.toISOString() })));
        else runs.push(new TextRun(o));
        return;
      }
      if (node.nodeType !== 1) return;
      const tag = node.tagName;
      if (tag === 'SUP' && node.querySelector('a[id^="comment-ref"]')) return;
      if (tag === 'SUP' && node.classList.contains('fn')) {
        const n = ++fnN, ft = node.getAttribute('data-t') || '';
        footnotes[n] = { children: [new Paragraph({ children: [new TextRun({ text: ft, rightToLeft: HEB.test(ft) })], bidirectional: HEB.test(ft) })] };
        runs.push(new FootnoteReferenceRun(n)); return;
      }
      if (tag === 'SUP' && node.classList.contains('en')) {
        endnotes.push(node.getAttribute('data-t') || '');
        runs.push(new TextRun({ text: String(endnotes.length), superScript: true })); return;
      }
      if (tag === 'SPAN' && node.classList.contains('cm')) {
        const id = comments.length, ct = node.getAttribute('data-t') || '';
        comments.push({ id, author: node.getAttribute('data-a') || author, date: now, children: [new Paragraph({ children: [new TextRun({ text: ct, rightToLeft: HEB.test(ct) })], bidirectional: HEB.test(ct) })] });
        runs.push(new CommentRangeStart(id));
        if (!node.getAttribute('data-m')) for (const ch of node.childNodes) await inline(ch, st);
        runs.push(new CommentRangeEnd(id));
        runs.push(new TextRun({ children: [new CommentReference(id)] }));
        return;
      }
      if (tag === 'A' && /^(https?:|mailto:|tel:)/i.test(node.getAttribute('href') || '')) {
        const keep = runs; runs = [];
        const sA = Object.assign({}, st, { u: true, color: st.color || '1A73E8' });
        for (const ch of node.childNodes) await inline(ch, sA);
        const kids = runs; runs = keep;
        if (kids.length) runs.push(new ExternalHyperlink({ link: node.getAttribute('href'), children: kids }));
        return;
      }
      if (tag === 'BR') { runs.push(new TextRun({ break: 1 })); return; }
      if (tag === 'IMG') {
        const src = node.getAttribute('src') || '';
        const m = /^data:image\/(png|jpeg|jpg|gif|webp);base64,(.*)$/i.exec(src);
        if (!m) return;
        let type = m[1].toLowerCase(); if (type === 'jpeg') type = 'jpg';
        if (type === 'webp') return;
        let [w, h] = await imgSize(src);
        const pw = parseFloat(node.getAttribute('data-pw'));
        const aw = parseFloat(node.getAttribute('width')), ah = parseFloat(node.getAttribute('height'));
        if (!(pw > 0) && aw > 0 && ah > 0) { w = Math.round(Math.min(aw, 600)); h = Math.round(ah * Math.min(aw, 600) / aw); }
        else { const k = pw > 0 ? Math.min(2, (600 * pw / 100) / w) : Math.min(1, 480 / w); w = Math.round(w * k); h = Math.round(h * k); }
        const ax = parseFloat(node.getAttribute('data-ax')), ay = parseFloat(node.getAttribute('data-ay'));
        const opt = { type, data: b64ToBytes(m[2]), transformation: { width: w, height: h } };
        if (isFinite(ax) && isFinite(ay)) opt.floating = { horizontalPosition: { relative: HorizontalPositionRelativeFrom.MARGIN, offset: Math.round(ax * 9525) }, verticalPosition: { relative: VerticalPositionRelativeFrom.PARAGRAPH, offset: Math.round(ay * 9525) }, allowOverlap: true, wrap: { type: TextWrappingType.NONE } };
        runs.push(new ImageRun(opt));
        return;
      }
      const s2 = Object.assign({}, st);
      if (tag === 'B' || tag === 'STRONG' || /^(bold|[6-9]00)$/.test(style(node, 'fontWeight'))) s2.b = true;
      if (tag === 'I' || tag === 'EM' || style(node, 'fontStyle') === 'italic') s2.i = true;
      if (tag === 'U' || /underline/.test(style(node, 'textDecoration') + style(node, 'textDecorationLine'))) s2.u = true;
      if (tag === 'SUB') s2.sub = true;
      if (tag === 'SUP') s2.sup = true;
      if (tag === 'S' || tag === 'STRIKE' || tag === 'DEL' || /line-through/.test(style(node, 'textDecoration') + style(node, 'textDecorationLine'))) s2.s = true;
      if (tag === 'FONT') {
        if (node.getAttribute('color')) s2.color = hex(node.getAttribute('color')) || s2.color;
        if (node.getAttribute('face')) s2.font = node.getAttribute('face').split(',')[0].replace(/["']/g, '').trim();
        const sz = node.getAttribute('size'); if (sz && FSIZE[sz]) s2.size = FSIZE[sz] * 2;
      }
      const c = hex(style(node, 'color')); if (c) s2.color = c;
      const bg = hex(style(node, 'backgroundColor')); if (bg) s2.bg = bg;
      const fs = /^([\d.]+)px$/.exec(style(node, 'fontSize')); if (fs) s2.size = Math.round(parseFloat(fs[1]) * 1.5);
      const ff = style(node, 'fontFamily'); if (ff) s2.font = ff.split(',')[0].replace(/["']/g, '').trim();
      if (tag === 'A') { s2.u = true; s2.color = s2.color || '1A73E8'; }
      for (const ch of node.childNodes) await inline(ch, s2);
    }

    async function walk(node, st) {
      if (node.nodeType === 1 && node.classList && node.classList.contains('wc')) return;
      if (node.nodeType === 1 && BLOCK.has(node.tagName)) {
        await flush();
        const tag = node.tagName;
        if (tag === 'HR') {
          if (node.classList.contains('pb')) out.push(new Paragraph({ children: [new PageBreak()] }));
          else if (node.classList.contains('cb')) out.push(new Paragraph({ children: [new ColumnBreak()] }));
          else out.push(new Paragraph({ children: [], border: { bottom: { style: BorderStyle.SINGLE, size: 6, space: 1, color: '888888' } } }));
          return;
        }
        if (tag === 'UL' || tag === 'OL') {
          const cl = node.classList.contains('cl');
          let inst = 0;
          if (tag === 'OL') { inst = ++listInstance; }
          const level = (ctx.list ? ctx.list.level + 1 : 0);
          for (const li of node.children) {
            if (li.tagName !== 'LI') continue;
            const sub = Object.assign({}, ctx, {
              list: cl ? null : { ref: tag === 'OL' ? 'num' : 'bul', level, instance: inst },
              trk: node.getAttribute('data-trk') || (node.classList.contains('trk-del') ? 'del' : ctx.trk)
            });
            sub.pp = ppOf(li, ctx.pp);
            if (li.getAttribute('data-trk')) sub.trk = li.getAttribute('data-trk');
            let prefix = cl ? (li.classList.contains('done') ? '☑ ' : '☐ ') : '';
            // direct inline content of li, then nested lists
            const holder = dom.createElement('div');
            const liStyle = li.getAttribute('style'); if (liStyle) holder.setAttribute('style', liStyle);
            if (li.getAttribute('dir')) holder.setAttribute('dir', li.getAttribute('dir'));
            const nested = [];
            for (const ch of li.childNodes) {
              if (ch.nodeType === 1 && (ch.tagName === 'UL' || ch.tagName === 'OL')) nested.push(ch); else holder.appendChild(ch.cloneNode(true));
            }
            if (prefix) holder.insertBefore(dom.createTextNode(prefix), holder.firstChild);
            out.push(...await blocks(holder, sub));
            for (const n of nested) {
              const w = dom.createElement('div'); w.appendChild(n.cloneNode(true));
              out.push(...await blocks(w, Object.assign({}, sub, { list: { ref: 'bul', level: level + 1, instance: 0 } })));
            }
          }
          return;
        }
        if (tag === 'TABLE') {
          const rows = [];
          for (const tr of node.querySelectorAll('tr')) {
            const cells = [];
            for (const td of tr.children) {
              if (td.tagName !== 'TD' && td.tagName !== 'TH') continue;
              let kids = await blocks(td, ctx);
              if (!kids.length) kids = [new Paragraph('')];
              const co = { children: kids };
              const cs = parseInt(td.getAttribute('colspan') || '1', 10), rs = parseInt(td.getAttribute('rowspan') || '1', 10);
              if (cs > 1) co.columnSpan = cs;
              if (rs > 1) co.rowSpan = rs;
              const bgc = hex(style(td, 'backgroundColor'));
              if (bgc) co.shading = { type: ShadingType.CLEAR, fill: bgc, color: 'auto' };
              cells.push(new TableCell(co));
            }
            if (cells.length) rows.push(new TableRow({ children: cells }));
          }
          if (rows.length) {
            const to = { rows, width: { size: 100, type: WidthType.PERCENTAGE }, borders: node.getAttribute('data-nb') ? TableBorders.NONE : undefined, visuallyRightToLeft: node.getAttribute('dir') ? node.getAttribute('dir') === 'rtl' : HEB.test(node.textContent) };
            const cols = Array.from(node.querySelectorAll('col')).map(c => parseFloat((c.getAttribute('style') || '').replace(/.*width:\s*([\d.]+)%.*/, '$1')));
            if (cols.length && cols.every(n => n > 0)) to.columnWidths = cols.map(n => Math.round(n * 90));
            out.push(new Table(to)); out.push(new Paragraph(''));
          }
          return;
        }
        const align = (node.style && node.style.textAlign) || node.getAttribute('align') || ctx.align;
        const sub = Object.assign({}, ctx, { align, pp: ppOf(node, ctx.pp), trk: node.getAttribute('data-trk') || (node.classList.contains('trk-del') ? 'del' : ctx.trk) });
        const saved = pctx; pctx = sub;
        let st2 = st;
        if (HEAD[tag]) { st2 = Object.assign({}, st, { b: true, size: HEAD[tag] }); sub.heading = tag; }
        if (tag === 'BLOCKQUOTE' && !(sub.pp && sub.pp.start)) sub.pp = Object.assign({}, sub.pp, { start: 720 });
        for (const ch of node.childNodes) {
          if (ch.nodeType === 1 && BLOCK.has(ch.tagName)) { await flush(); await walkBlockChild(ch, sub, st2); }
          else await inline(ch, st2);
        }
        await flush(true);
        pctx = saved;
        return;
      }
      await inline(node, st);
    }
    async function walkBlockChild(ch, sub, st) {
      const w = dom.createElement('div'); w.appendChild(ch.cloneNode(true));
      out.push(...await blocks(w, sub));
    }

    for (const ch of parent.childNodes) {
      if (ch.nodeType === 1 && BLOCK.has(ch.tagName)) await walk(ch, {});
      else await inline(ch, {});
    }
    await flush();
    return out;
  }

  const children = await blocks(dom.body, {});
  if (!children.length) children.push(new Paragraph(''));
  if (endnotes.length) {
    children.push(new Paragraph({ children: [new TextRun({ text: 'הערות סיום', bold: true, rightToLeft: true })], bidirectional: true, heading: HeadingLevel.HEADING_2 }));
    endnotes.forEach((t, i) => children.push(new Paragraph({ children: [new TextRun({ text: (i + 1) + '. ' + t, rightToLeft: HEB.test(t) })], bidirectional: HEB.test(t) })));
  }
  const numbering = { config: [{ reference: 'bul', levels: bulletLevels }, { reference: 'num', levels: numLevels }] };
  const pg = meta.page || {}, mm = pg.m || [2.54, 2.54, 2.54, 2.54];   // top, right, bottom, left (cm)
  const dims = PAGES[pg.size] || PAGES.A4;
  const cm = v => Math.round(v * 567);
  const section = {
    properties: {
      page: {
        size: { width: dims[0], height: dims[1], orientation: pg.orient === 'l' ? PageOrientation.LANDSCAPE : PageOrientation.PORTRAIT },
        margin: { top: cm(mm[0]), right: cm(mm[1]), bottom: cm(mm[2]), left: cm(mm[3]) }
      },
      column: meta.cols > 1 ? { count: Math.min(4, meta.cols), space: 708 } : undefined
    },
    children
  };
  const para = (t, al) => new Paragraph({ children: [new TextRun({ text: t || '', rightToLeft: HEB.test(t || '') })], bidirectional: HEB.test(t || ''), alignment: al });
  const pnAl = { c: AlignmentType.CENTER, r: AlignmentType.END, l: AlignmentType.START };
  const pnPara = al => new Paragraph({ alignment: pnAl[al] || AlignmentType.CENTER, children: [new TextRun({ children: [PageNumber.CURRENT] })] });
  const pn = meta.pn || 'none';   // none | b-c | b-r | b-l | t-c | t-r | t-l
  const hKids = [], fKids = [];
  if (meta.header) hKids.push(para(meta.header));
  if (meta.footer) fKids.push(para(meta.footer));
  if (pn !== 'none') (pn[0] === 't' ? hKids : fKids).push(pnPara(pn[2]));
  if (hKids.length) section.headers = { default: new Header({ children: hKids }) };
  if (fKids.length) section.footers = { default: new Footer({ children: fKids }) };
  const hs = { run: { bold: true, color: '000000', font: 'Arial' } };
  const doc = new Document({
    title: title || 'מסמך',
    numbering,
    comments: comments.length ? { children: comments } : undefined,
    footnotes: Object.keys(footnotes).length ? footnotes : undefined,
    styles: {
      default: {
        document: { run: { font: meta.defFont || 'Arial', size: (meta.defSize || 12) * 2 } },
        heading1: Object.assign({ paragraph: { spacing: { before: 200, after: 100 } } }, { run: Object.assign({ size: 40 }, hs.run) }),
        heading2: { paragraph: { spacing: { before: 200, after: 100 } }, run: Object.assign({ size: 34 }, hs.run) },
        heading3: { paragraph: { spacing: { before: 200, after: 100 } }, run: Object.assign({ size: 30 }, hs.run) }
      }
    },
    sections: [section]
  });
  return await Packer.toBase64String(doc);
}

const HL = { yellow: 'FFFF00', green: '00FF00', cyan: '00FFFF', magenta: 'FF00FF', blue: '0000FF', red: 'FF0000', darkBlue: '000080', darkCyan: '008080', darkGreen: '008000', darkMagenta: '800080', darkRed: '800000', darkYellow: '808000', darkGray: '808080', lightGray: 'C0C0C0', black: '000000', white: 'FFFFFF' };

/** mammoth drops font colour, highlight and size: tag such runs with generated character styles, then turn those into inline styles. */
const FONTS = [];
async function tagRuns(b64) {
  const zip = await JSZip.loadAsync(b64ToBytes(b64));
  const df = zip.file('word/document.xml'), sf = zip.file('word/styles.xml');
  if (!df || !sf) return { ab: b64ToBytes(b64).buffer, map: [] };
  const xml = new DOMParser().parseFromString(await df.async('string'), 'application/xml');
  const names = new Set();
  // font size that comes from the document's styles (document defaults, paragraph style, table style) rather than from the run itself
  const sx = new DOMParser().parseFromString(await sf.async('string'), 'application/xml');
  const sty = {}; let defP = null;
  Array.from(sx.getElementsByTagNameNS(WNS, 'style')).forEach(st => {
    const id = wattr(st, 'styleId'); if (!id) return;
    const rp = kids(st, 'rPr')[0], z = rp && kids(rp, 'sz')[0], bo = kids(st, 'basedOn')[0];
    sty[id] = { sz: z ? wattr(z, 'val') : null, base: bo ? wattr(bo, 'val') : null };
    if (wattr(st, 'type') === 'paragraph' && wattr(st, 'default') === '1') defP = id;
  });
  const dd = sx.getElementsByTagNameNS(WNS, 'docDefaults')[0];
  const ddRp = dd && kids(dd, 'rPrDefault')[0], ddR = ddRp && kids(ddRp, 'rPr')[0], ddSz = ddR && kids(ddR, 'sz')[0];
  const docSz = ddSz ? wattr(ddSz, 'val') : null;
  const chainSz = id => { for (let i = 0; id && sty[id] && i < 12; i++) { if (sty[id].sz) return sty[id].sz; id = sty[id].base; } return null; };
  const upTo = (n, name) => { while (n && n.localName !== name) n = n.parentNode; return n; };
  const styleSz = r => {
    const par = upTo(r, 'p'); let ps = null;
    if (par) { const ppr = kids(par, 'pPr')[0], pst = ppr && kids(ppr, 'pStyle')[0]; ps = pst ? wattr(pst, 'val') : null; }
    let z = chainSz(ps || defP) ;
    if (!z) { const tb = upTo(r, 'tbl'), tpr = tb && kids(tb, 'tblPr')[0], ts = tpr && kids(tpr, 'tblStyle')[0]; if (ts) z = chainSz(wattr(ts, 'val')); }
    if (!z && ps && defP) z = chainSz(defP);
    return z || docSz;
  };
  const runs = xml.getElementsByTagNameNS(WNS, 'r');
  for (const r of Array.from(runs)) {
    let pr = Array.from(r.children).find(c => c.localName === 'rPr');
    if (pr && Array.from(pr.children).some(c => c.localName === 'rStyle')) continue;
    if (!pr && !Array.from(r.children).some(c => c.localName === 't')) continue;
    const inherited = styleSz(r);
    if (!pr) { if (!inherited || inherited === '22' || inherited === '24') continue; pr = xml.createElementNS(WNS, 'w:rPr'); r.insertBefore(pr, r.firstChild); }
    const g = n => Array.from(pr.children).find(c => c.localName === n);
    let col = wattr(g('color'), 'val'); if (!col || !/^[0-9a-f]{6}$/i.test(col) || /^000000$/i.test(col)) col = null;
    let hl = wattr(g('highlight'), 'val'); if (!hl || hl === 'none' || !HL[hl]) hl = null;
    const shd = g('shd'); let sh = shd && wattr(shd, 'fill'); if (!sh || !/^[0-9a-f]{6}$/i.test(sh)) sh = null;
    let sz = wattr(g('sz'), 'val'); if (!sz || !/^\d+$/.test(sz)) sz = null;
    if (!sz && inherited && /^\d+$/.test(inherited) && inherited !== '22' && inherited !== '24') sz = inherited;
    let fn = wattr(g('rFonts'), 'ascii') || wattr(g('rFonts'), 'cs'); let fi = null;
    if (fn && !/^(Arial|Calibri|Times New Roman)$/i.test(fn)) { fi = FONTS.indexOf(fn); if (fi < 0) { FONTS.push(fn); fi = FONTS.length - 1; } }
    if (!col && !hl && !sh && !sz && fi == null) continue;
    const name = 'dc_' + [col ? col.toUpperCase() : 'x', hl || 'x', sh ? sh.toUpperCase() : 'x', sz || 'x', fi == null ? 'x' : fi].join('_');
    names.add(name);
    const rs = xml.createElementNS(WNS, 'w:rStyle'); rs.setAttributeNS(WNS, 'w:val', name);
    pr.insertBefore(rs, pr.firstChild);
  }
  const pnames = new Set();
  for (const p of Array.from(xml.getElementsByTagNameNS(WNS, 'p'))) {
    const pr = Array.from(p.children).find(c => c.localName === 'pPr'); if (!pr) continue;
    const g = n => Array.from(pr.children).find(c => c.localName === n);
    if (g('pStyle') || g('numPr')) continue;
    const bd = g('bidi'), bidi = !!bd && !['0', 'false'].includes(wattr(bd, 'val'));
    const jc = wattr(g('jc'), 'val'), ind = g('ind'), sp = g('spacing');
    const start = ind ? (wattr(ind, 'start') || wattr(ind, 'left')) : null, fl = ind ? wattr(ind, 'firstLine') : null, hg = ind ? wattr(ind, 'hanging') : null;
    const before = sp ? wattr(sp, 'before') : null, after = sp ? wattr(sp, 'after') : null, line = sp && (wattr(sp, 'lineRule') || 'auto') === 'auto' ? wattr(sp, 'line') : null;
    const num = v => v != null && /^-?\d+$/.test(v) ? v.replace('-', 'n') : 'x';
    const first = fl != null ? fl : (hg != null ? '-' + hg : null);
    if (!bidi && !jc && !num(start).replace('x', '') && !num(first).replace('x', '') && !num(before).replace('x', '') && !num(after).replace('x', '') && !num(line).replace('x', '')) continue;
    const name = 'dp_' + [jc || 'x', bidi ? '1' : '0', num(start), num(first), num(before), num(after), num(line)].join('_');
    pnames.add(name);
    const ps = xml.createElementNS(WNS, 'w:pStyle'); ps.setAttributeNS(WNS, 'w:val', name); pr.insertBefore(ps, pr.firstChild);
  }
  if (!names.size && !pnames.size) return { ab: b64ToBytes(b64).buffer, map: [], pmap: [], docSz };
  let st = await sf.async('string');
  const add = Array.from(names).map(n => '<w:style w:type="character" w:customStyle="1" w:styleId="' + n + '"><w:name w:val="' + n + '"/></w:style>').join('') +
    Array.from(pnames).map(n => '<w:style w:type="paragraph" w:customStyle="1" w:styleId="' + n + '"><w:name w:val="' + n + '"/></w:style>').join('');
  st = st.replace('</w:styles>', add + '</w:styles>');
  zip.file('word/styles.xml', st);
  zip.file('word/document.xml', new XMLSerializer().serializeToString(xml));
  return { ab: await zip.generateAsync({ type: 'arraybuffer' }), map: Array.from(names), pmap: Array.from(pnames), docSz };
}

function applyRunStyles(html) {
  html = html.replace(/<p><\/p>/g, '<p><br></p>');
  if (!/dc_|dp_|<dl>|footnote-ref|endnote-ref|comment-ref|hr class/.test(html)) return html;
  const doc = new DOMParser().parseFromString('<body>' + html + '</body>', 'text/html');
  doc.querySelectorAll('span[class^="dc_"]').forEach(sp => {
    const [, col, hl, sh, sz, fi] = sp.className.split('_');
    let css = '';
    if (fi !== undefined && fi !== 'x' && FONTS[+fi]) css += 'font-family:' + (/^ArialMT$/i.test(FONTS[+fi]) ? "'Times New Roman',Times,serif" : FONTS[+fi]) + ';';
    if (col !== 'x') css += 'color:#' + col + ';';
    if (hl !== 'x') css += 'background-color:#' + HL[hl] + ';';
    else if (sh !== 'x') css += 'background-color:#' + sh + ';';
    if (sz !== 'x') css += 'font-size:' + (parseInt(sz, 10) / 1.5).toFixed(1) + 'px;';
    sp.removeAttribute('class'); sp.setAttribute('style', css);
  });
  doc.querySelectorAll('p[class^="dp_"]').forEach(p => {
    const [, jc, bidi, start, first, before, after, line] = p.className.split('_');
    const v = x => x === 'x' ? null : parseInt(x.replace('n', '-'), 10);
    let css = '';
    const b = bidi === '1';
    if (b) css += 'direction:rtl;unicode-bidi:isolate;';
    if (jc === 'center') css += 'text-align:center;'; else if (jc === 'both') css += 'text-align:justify;';
    else if (jc === 'start' || jc === 'left') css += 'text-align:' + (b ? 'right' : 'left') + ';';
    else if (jc === 'end' || jc === 'right') css += 'text-align:' + (b ? 'left' : 'right') + ';';
    if (v(start) > 0) css += 'margin-inline-start:' + (v(start) / 15).toFixed(1) + 'px;';
    if (v(first) != null && v(first) !== 0) css += 'text-indent:' + (v(first) / 15).toFixed(1) + 'px;';
    if (v(before) != null) css += 'margin-top:' + (v(before) / 15).toFixed(1) + 'px;';
    if (v(after) != null) css += 'margin-bottom:' + (v(after) / 15).toFixed(1) + 'px;';
    if (v(line) != null) css += 'line-height:' + (v(line) === 240 ? '1.2' : (v(line) / 240).toFixed(2)) + ';';
    p.removeAttribute('class'); if (css) p.setAttribute('style', css);
  });
  doc.querySelectorAll('td p, th p').forEach(p => { const st = p.getAttribute('style') || ''; if (!/margin-top/.test(st)) p.style.marginTop = '0'; if (!/margin-bottom/.test(st)) p.style.marginBottom = '0'; if (!/line-height/.test(st)) p.style.lineHeight = '1.2'; });
  doc.querySelectorAll('body > p').forEach(p => { if (!p.textContent && !p.children.length) { p.innerHTML = '<br>'; if (!/line-height/.test(p.getAttribute('style') || '')) p.setAttribute('style', (p.getAttribute('style') || '') + 'line-height:1.2;'); } });
  doc.querySelectorAll('hr.pb,hr.cb').forEach(h => { [h.previousElementSibling, h.nextElementSibling].forEach(n => { if (n && n.tagName === 'P' && !n.textContent && !n.children.length) n.remove(); }); });
  const noteText = (id) => {
    const li = doc.getElementById(id); if (!li) return '';
    const c = li.cloneNode(true); c.querySelectorAll('a[href^="#footnote-ref"],a[href^="#endnote-ref"]').forEach(x => x.remove());
    li.setAttribute('data-del', '1'); return c.textContent.trim();
  };
  doc.querySelectorAll('sup > a[id^="footnote-ref-"], sup > a[id^="endnote-ref-"]').forEach(a => {
    const n = doc.createElement('sup'); n.className = a.id.indexOf('endnote') === 0 ? 'en' : 'fn';
    n.setAttribute('data-t', noteText(a.id.replace('-ref', ''))); n.setAttribute('contenteditable', 'false'); n.textContent = a.textContent;
    a.parentNode.replaceWith(n);
  });
  doc.querySelectorAll('li[data-del]').forEach(li => { const ol = li.parentNode; li.remove(); if (ol && !ol.children.length) ol.remove(); });
  doc.querySelectorAll('sup > a[id^="comment-ref-"]').forEach(a => {
    const dt = doc.getElementById(a.id.replace('-ref', '')), dd = dt && dt.nextElementSibling;
    let t = ''; if (dd) { const c = dd.cloneNode(true); c.querySelectorAll('a[href^="#comment-ref"]').forEach(x => x.remove()); t = c.textContent.trim(); }
    const sp = doc.createElement('span'); sp.className = 'cm'; sp.setAttribute('data-m', '1'); sp.setAttribute('data-t', t);
    sp.setAttribute('data-a', (a.textContent || '').replace(/[\[\]\d]/g, '')); sp.textContent = '\u200b';
    a.parentNode.replaceWith(sp);
  });
  doc.querySelectorAll('dl').forEach(dl => dl.remove());
  return doc.body.innerHTML;
}

async function docxToHtml(b64) {
  let src = { ab: b64ToBytes(b64).buffer, map: [] };
  try { src = await tagRuns(b64); } catch (e) { src = { ab: b64ToBytes(b64).buffer, map: [] }; }
  const styleMap = ['u => u', 'strike => s', "p[style-name='Title'] => h1:fresh", "p[style-name='Heading 1'] => h1:fresh", "p[style-name='Heading 2'] => h2:fresh", "p[style-name='Heading 3'] => h3:fresh", 'comment-reference => sup', "br[type='page'] => hr.pb", "br[type='column'] => hr.cb"]
    .concat(src.map.map(n => "r[style-name='" + n + "'] => span." + n)).concat((src.pmap || []).map(n => "p[style-name='" + n + "'] => p." + n + ':fresh'));
  const r = await mammoth.convertToHtml({ arrayBuffer: src.ab }, { styleMap, ignoreEmptyParagraphs: false });
  let html = applyRunStyles(r.value);
  if (src.docSz) { const px = (parseInt(src.docSz, 10) / 1.5).toFixed(1); html = html.replace(/<p style="([^"]*)"><br><\/p>|<p><br><\/p>|<p style="([^"]*)"><\/p>|<p><\/p>/g, (m0, a1, a2) => { const st = a1 || a2 || ''; return /font-size/.test(st) ? m0 : '<p style="' + st + (st && !/;$/.test(st) ? ';' : '') + 'font-size:' + px + 'px;"><br></p>'; }); }
  try { html = await imageSizes(b64, html); } catch (e) {}
  try { return await tableLayout(b64, html); } catch (e) { return html; }
}

const WNS = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main';
const wattr = (el, n) => el ? (el.getAttributeNS(WNS, n) || el.getAttribute('w:' + n)) : null;
function kids(el, name) { return Array.from(el.children).filter(c => c.localName === name); }

/** mammoth gives pictures their natural pixel size: use the size the document gives them (wp:extent, in EMU). */
async function imageSizes(b64, html) {
  if (html.indexOf('<img') < 0) return html;
  const zip = await JSZip.loadAsync(b64ToBytes(b64));
  const f = zip.file('word/document.xml'); if (!f) return html;
  const xml = new DOMParser().parseFromString(await f.async('string'), 'application/xml');
  const WP = 'http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing';
  const ext = [];
  Array.from(xml.getElementsByTagNameNS(WNS, 'drawing')).forEach(dw => {
    if (upToName(dw, 'Fallback')) return;
    const blips = Array.from(dw.getElementsByTagName('*')).filter(e => e.localName === 'blip');
    if (!blips.length) return;
    const e = Array.from(dw.getElementsByTagNameNS(WP, 'extent'))[0];
    const rec = e ? [parseInt(e.getAttribute('cx') || '0', 10), parseInt(e.getAttribute('cy') || '0', 10)] : null;
    const an = Array.from(dw.getElementsByTagNameNS(WP, 'anchor'))[0];
    if (rec && an) {
      const ph = Array.from(an.getElementsByTagNameNS(WP, 'positionH'))[0], pv = Array.from(an.getElementsByTagNameNS(WP, 'positionV'))[0];
      const off = n => { const o = n && Array.from(n.getElementsByTagNameNS(WP, 'posOffset'))[0]; return o ? parseInt(o.textContent, 10) : null; };
      const hx = off(ph), vy = off(pv);
      if (hx != null && vy != null && ph.getAttribute('relativeFrom') === 'margin' && pv.getAttribute('relativeFrom') === 'paragraph') rec.anchor = [Math.round(hx / 9525), Math.round(vy / 9525)];
    }
    ext.push(rec);
  });
  const doc = new DOMParser().parseFromString('<body>' + html + '</body>', 'text/html');
  const imgs = Array.from(doc.querySelectorAll('img'));
  if (!imgs.length || imgs.length !== ext.length) return html;
  imgs.forEach((im, i) => {
    const e = ext[i]; if (!e || !e[0] || !e[1]) return;
    const w = Math.round(e[0] / 9525), h = Math.round(e[1] / 9525);
    im.setAttribute('width', String(w)); im.setAttribute('height', String(h));
    if (e.anchor) {
      im.setAttribute('data-ax', String(e.anchor[0])); im.setAttribute('data-ay', String(e.anchor[1]));
      im.setAttribute('style', 'position:absolute;left:' + e.anchor[0] + 'px;top:' + e.anchor[1] + 'px;width:' + w + 'px;height:' + h + 'px;max-width:none;margin:0;border-radius:0;pointer-events:none;');
      const par = im.closest('p'); if (par) par.style.position = 'relative';
    } else im.setAttribute('style', 'max-width:100%;height:auto;');
  });
  return doc.body.innerHTML;
}
function upToName(n, name) { while (n) { if (n.localName === name) return n; n = n.parentNode; } return null; }

/** w:shd -> CSS colour: a plain fill, or a grey for patterns such as pct10 with fill="auto" */
function shdColor(shd) {
  if (!shd) return null;
  const f = wattr(shd, 'fill'); if (f && /^[0-9a-f]{6}$/i.test(f)) return f;
  const v = wattr(shd, 'val') || '', m = /^pct(\d+)$/.exec(v);
  if (m) { let c = wattr(shd, 'color'); const k = Math.min(100, parseInt(m[1], 10)) / 100; const base = c && /^[0-9a-f]{6}$/i.test(c) ? c : '000000';
    const ch = i => Math.round(255 - (255 - parseInt(base.substr(i, 2), 16)) * k).toString(16).padStart(2, '0'); return ch(0) + ch(2) + ch(4); }
  if (v === 'solid') { const c = wattr(shd, 'color'); if (c && /^[0-9a-f]{6}$/i.test(c)) return c; }
  return null;
}
/** mammoth drops the table design; read widths, direction and cell shading from the docx itself. */
async function tableLayout(b64, html) {
  const zip = await JSZip.loadAsync(b64ToBytes(b64));
  const f = zip.file('word/document.xml'); if (!f) return html;
  const xml = new DOMParser().parseFromString(await f.async('string'), 'application/xml');
  const body = xml.getElementsByTagNameNS(WNS, 'body')[0]; if (!body) return html;
  const tbls = kids(body, 'tbl');
  const TSTY = {};
  try {
    const sf = zip.file('word/styles.xml');
    if (sf) {
      const sx = new DOMParser().parseFromString(await sf.async('string'), 'application/xml');
      Array.from(sx.getElementsByTagNameNS(WNS, 'style')).forEach(st => {
        if (wattr(st, 'type') !== 'table') return;
        const id = wattr(st, 'styleId'), o = {};
        const fillOf = tp => { const tcp = tp && kids(tp, 'tcPr')[0], sh = tcp && kids(tcp, 'shd')[0], f = sh && wattr(sh, 'fill'); return f && /^[0-9a-f]{6}$/i.test(f) ? f : null; };
        const tcp0 = kids(st, 'tcPr')[0], sh0 = tcp0 && kids(tcp0, 'shd')[0], f0 = sh0 && wattr(sh0, 'fill'); if (f0 && /^[0-9a-f]{6}$/i.test(f0)) o.whole = f0;
        kids(st, 'tblStylePr').forEach(tp => { const ty = wattr(tp, 'type'); if (ty === 'firstRow') o.firstRow = fillOf(tp); else if (ty === 'lastRow') o.lastRow = fillOf(tp); });
        TSTY[id] = o;
      });
    }
  } catch (e) {}
  const sp0 = Array.from(xml.getElementsByTagNameNS(WNS, 'sectPr')).pop();
  let pageText = 0;
  if (sp0) { const pg = kids(sp0, 'pgSz')[0], mg = kids(sp0, 'pgMar')[0]; if (pg && mg) pageText = parseInt(wattr(pg, 'w') || '0', 10) - parseInt(wattr(mg, 'left') || '0', 10) - parseInt(wattr(mg, 'right') || '0', 10); }
  const doc = new DOMParser().parseFromString('<body>' + html + '</body>', 'text/html');
  const hts = Array.from(doc.body.children).filter(e => e.tagName === 'TABLE');
  if (!tbls.length || tbls.length !== hts.length) return html;
  tbls.forEach((t, ti) => {
    const ht = hts[ti];
    const pr = kids(t, 'tblPr')[0];
    const bidi = pr && kids(pr, 'bidiVisual')[0];
    ht.setAttribute('dir', bidi ? 'rtl' : 'ltr');
    // table width (relative to the text width of the page) and alignment
    try {
      const tw = pr && kids(pr, 'tblW')[0], tt = tw && wattr(tw, 'type'), tv = tw ? parseInt(wattr(tw, 'w') || '0', 10) : 0;
      let pctW = null;
      const gridSum = (kids(t, 'tblGrid')[0] ? kids(kids(t, 'tblGrid')[0], 'gridCol').reduce((acc, c) => acc + (parseInt(wattr(c, 'w') || '0', 10) || 0), 0) : 0);
      if (tt === 'pct' && tv) pctW = tv > 100 ? tv / 50 : tv; // 50ths of a percent
      else if (tt === 'dxa' && tv && pageText) pctW = tv * 100 / pageText;
      if (!pctW && pageText && gridSum) pctW = gridSum * 100 / pageText;
      if (pctW && pctW < 98) {
        const jcE = pr && kids(pr, 'jc')[0], jcv = jcE ? wattr(jcE, 'val') : null;
        const toRight = bidi ? !(jcv === 'right' || jcv === 'left' || jcv === 'end') || jcv === 'start' : (jcv === 'right' || jcv === 'end');
        const center = jcv === 'center';
        ht.style.width = Math.min(100, pctW).toFixed(1) + '%'; ht.style.minWidth = 'min(100%, 300px)';
        ht.style.marginLeft = center || toRight ? 'auto' : '0'; ht.style.marginRight = center || !toRight ? (center ? 'auto' : '0') : '0';
        if (toRight && !center) { ht.style.marginLeft = 'auto'; ht.style.marginRight = '0'; }
        else if (!center) { ht.style.marginLeft = '0'; ht.style.marginRight = 'auto'; }
      }
    } catch (e) {}
    const grid = kids(t, 'tblGrid')[0];
    if (grid) {
      const ws = kids(grid, 'gridCol').map(c => parseInt(wattr(c, 'w') || '0', 10)).filter(n => n > 0);
      const tot = ws.reduce((a, b) => a + b, 0);
      if (ws.length && tot) {
        const cg = doc.createElement('colgroup');
        ws.forEach(w => { const c = doc.createElement('col'); c.setAttribute('style', 'width:' + (w * 100 / tot).toFixed(2) + '%'); cg.appendChild(c); });
        ht.insertBefore(cg, ht.firstChild);
      }
    }
    const hrows = Array.from(ht.querySelectorAll('tr'));
    const rtlTbl = !!bidi;
    const tsId = pr && kids(pr, 'tblStyle')[0] ? wattr(kids(pr, 'tblStyle')[0], 'val') : null;
    const look = pr && kids(pr, 'tblLook')[0];
    const lookVal = look ? (wattr(look, 'val') || '') : '';
    const wantFirst = look ? (wattr(look, 'firstRow') != null ? wattr(look, 'firstRow') !== '0' : lookVal ? (parseInt(lookVal, 16) & 0x20) !== 0 : true) : true;
    const wantLast = look ? (wattr(look, 'lastRow') != null ? wattr(look, 'lastRow') !== '0' : lookVal ? (parseInt(lookVal, 16) & 0x40) !== 0 : false) : false;
    const trs = kids(t, 'tr');
    trs.forEach((tr, ri) => {
      const hr = hrows[ri]; if (!hr) return;
      const hcells = Array.from(hr.children).filter(c => c.tagName === 'TD' || c.tagName === 'TH');
      const trp = kids(tr, 'trPr')[0], trh = trp && kids(trp, 'trHeight')[0], hv = trh ? parseInt(wattr(trh, 'val') || '0', 10) : 0;
      hcells.forEach(c => {
        if (hv > 0) c.style.height = Math.round(hv / 15) + 'px';
        if (!c.textContent.trim() && !c.querySelector('img')) c.innerHTML = '<p><br></p>';
      });
      const tcs = kids(tr, 'tc').filter(tc => {
        const tcPr = kids(tc, 'tcPr')[0], vm = tcPr && kids(tcPr, 'vMerge')[0];
        return !(vm && wattr(vm, 'val') !== 'restart');
      });
      tcs.forEach((tc, ci) => {
        const hc = hcells[ci]; if (!hc) return;
        const tcPr = kids(tc, 'tcPr')[0], shd = tcPr && kids(tcPr, 'shd')[0];
        let fill = shdColor(shd);
        if (!fill) {
          const pp = kids(tc, 'p')[0], ppr = pp && kids(pp, 'pPr')[0], ps = ppr && kids(ppr, 'shd')[0]; fill = shdColor(ps);
        }
        if (!(fill && /^[0-9a-f]{6}$/i.test(fill)) && tsId && TSTY[tsId]) {
          const st = TSTY[tsId];
          if (ri === 0 && wantFirst && st.firstRow) fill = st.firstRow; else if (ri === trs.length - 1 && wantLast && st.lastRow) fill = st.lastRow; else if (st.whole) fill = st.whole;
        }
        // Word-like compact cells: tight line height, small padding, right-to-left cells keep their direction
        let css = 'line-height:1.25;padding:2px 5px;';
        if (fill && /^[0-9a-f]{6}$/i.test(fill)) css += 'background-color:#' + fill + ';';
        hc.setAttribute('style', (hc.getAttribute('style') ? hc.getAttribute('style') + ';' : '') + css);
        hc.querySelectorAll('p').forEach(pp => { const st = pp.getAttribute('style') || ''; let add = ''; if (!/margin-top/.test(st)) add += 'margin-top:0;'; if (!/margin-bottom/.test(st)) add += 'margin-bottom:0;'; if (!/line-height/.test(st)) add += 'line-height:1.2;'; if (add) pp.setAttribute('style', st + (st && !/;\s*$/.test(st) ? ';' : '') + add); });
        if (rtlTbl) hc.querySelectorAll('p').forEach(pp => { if (!/direction:/.test(pp.getAttribute('style') || '')) pp.setAttribute('style', (pp.getAttribute('style') || '') + 'direction:rtl;unicode-bidi:isolate;'); });
      });
    });
  });
  return doc.body.innerHTML;
}

/** page setup, columns, header/footer text and page-number position of an existing docx */
async function readMeta(b64) {
  const meta = { page: { size: 'A4', orient: 'p', m: [2.54, 2.54, 2.54, 2.54] }, cols: 1, header: '', footer: '', pn: 'none' };
  try {
    const zip = await JSZip.loadAsync(b64ToBytes(b64));
    const f = zip.file('word/document.xml'); if (!f) return meta;
    const xml = new DOMParser().parseFromString(await f.async('string'), 'application/xml');
    const sects = xml.getElementsByTagNameNS(WNS, 'sectPr'), sp = sects[sects.length - 1]; if (!sp) return meta;
    const pgSz = kids(sp, 'pgSz')[0], mar = kids(sp, 'pgMar')[0], cols = kids(sp, 'cols')[0];
    if (pgSz) {
      let w = +wattr(pgSz, 'w') || 11906, h = +wattr(pgSz, 'h') || 16838; if (w > h) { const t = w; w = h; h = t; meta.page.orient = 'l'; }
      if (wattr(pgSz, 'orient') === 'landscape') meta.page.orient = 'l';
      let best = 'A4', bd = 1e9; for (const k in PAGES) { const d = Math.abs(PAGES[k][0] - w) + Math.abs(PAGES[k][1] - h); if (d < bd) { bd = d; best = k; } }
      meta.page.size = best;
    }
    if (mar) { const g = n => { const v = +wattr(mar, n); return v > 0 ? Math.round(v / 567 * 100) / 100 : 2.54; }; meta.page.m = [g('top'), g('right'), g('bottom'), g('left')]; }
    if (cols) meta.cols = Math.max(1, Math.min(4, +wattr(cols, 'num') || 1));
    const rels = zip.file('word/_rels/document.xml.rels'), rx = rels ? await rels.async('string') : '';
    const refs = (name) => Array.from(sp.getElementsByTagNameNS(WNS, name)).filter(e => (wattr(e, 'type') || 'default') === 'default');
    const target = (rid) => { const m = new RegExp('Id="' + rid + '"[^>]*Target="([^"]+)"|Target="([^"]+)"[^>]*Id="' + rid + '"').exec(rx); return m ? (m[1] || m[2]) : null; };
    const readPart = async (ref) => {
      const rid = ref && (ref.getAttributeNS('http://schemas.openxmlformats.org/officeDocument/2006/relationships', 'id') || ref.getAttribute('r:id')); const t = rid && target(rid);
      const pf = t && zip.file('word/' + t.replace(/^\//, '').replace(/^word\//, '')); if (!pf) return null;
      const px = new DOMParser().parseFromString(await pf.async('string'), 'application/xml');
      const txt = Array.from(px.getElementsByTagNameNS(WNS, 'p')).map(p => Array.from(p.getElementsByTagNameNS(WNS, 't')).map(t => t.textContent).join('')).filter(Boolean).join(' ');
      const hasPg = /PAGE/.test(await pf.async('string'));
      const jc = px.getElementsByTagNameNS(WNS, 'jc')[0], al = jc ? wattr(jc, 'val') : null;
      return { txt, hasPg, al };
    };
    const h = await readPart(refs('headerReference')[0]), ft = await readPart(refs('footerReference')[0]);
    const pos = (al) => al === 'right' || al === 'end' ? 'r' : al === 'left' || al === 'start' ? 'l' : 'c';
    if (h) { meta.header = h.txt.replace(/PAGE/g, '').trim(); if (h.hasPg) meta.pn = 't-' + pos(h.al); }
    if (ft) { meta.footer = ft.txt.replace(/PAGE/g, '').trim(); if (ft.hasPg) meta.pn = 'b-' + pos(ft.al); }
  } catch (e) {}
  return meta;
}

window.DocLib = { htmlToDocxB64, docxToHtml, readMeta };
