/* Word-style ribbon for the document editor (doc mode only): tabs, sub-menus, tables, shapes, ink, comments, notes, header/footer,
   page layout, review (comments + tracked changes) and view. Mounted by note_editor.html with the editor's internal API. */
(function(g){
'use strict';
var D = document, R = { meta: null, tab: 'home', open: false, tracking: null, show: 'all', ink: { tool: 'pen', color: '#1a73e8', size: 4, snap: false }, shape: { fill: '#aecbfa', line: '#1a73e8' }, reg: [], collect: false, pendingPx: 0 };
var A, ed, root, bar, panel, strip, tabBtn, upd = [];

function $(t, c, h){ var e = D.createElement(t); if(c) e.className = c; if(h != null) e.innerHTML = h; return e; }
function esc(s){ return String(s == null ? '' : s).replace(/[&<>"]/g, function(c){ return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]; }); }
function toast(m){ if(A && A.toast) A.toast(m); }
function act(a){ if(g.Android && Android.act) Android.act(a); else toast('הפעולה זמינה רק באפליקציה'); }
function defMeta(){ return { page: { size: 'A4', orient: 'p', m: [2.54, 2.54, 2.54, 2.54] }, cols: 1, header: '', footer: '', pn: 'none', defFont: 'Arial', defSize: 12, author: 'אני' }; }
R.meta = defMeta();

/* ---------------- CSS ---------------- */
var css = [
'.rb{display:flex;flex:none;flex-direction:column;direction:rtl}',
'.rb-strip{display:flex;align-items:center;gap:2px;background:var(--ne-bar,#eceef3);border-top:1px solid var(--ne-line,#0002);padding:2px 4px;direction:rtl}',
'.rb-strip .sp{flex:1}',
'.rb-b{flex:none;min-width:40px;height:42px;border:0;border-radius:10px;background:transparent;color:var(--ne-fg,#14161f);font-size:19px;font-family:inherit;padding:0 8px;cursor:pointer}',
'.rb-b.on{background:var(--ne-chip,#4f46e533)}.rb-b:active{background:var(--ne-chip,#4f46e533)}.rb-b:disabled{opacity:.3}',
'.rb-tab{font-size:17px;color:#2b579a;font-weight:600;display:flex;gap:8px;align-items:center;padding:0 10px}.dark .rb-tab{color:#9ec1ff}',
'.rb-panel{flex:none;min-height:96px;max-height:300px;overflow-y:auto;-webkit-overflow-scrolling:touch;background:var(--ne-bar,#fff);direction:rtl}',
'.rb-panel.hide{display:none}',
'.rb-r{display:flex;align-items:center;gap:12px;min-height:46px;padding:0 14px;border-bottom:1px solid var(--ne-line,#0001);font-size:16px;cursor:pointer;position:relative}',
'.rb-r:active{background:var(--ne-chip,#4f46e522)}',
'.rb-r .i{width:30px;text-align:center;font-size:20px;flex:none;white-space:nowrap}.rb-r .l{flex:1}.rb-r .ch{flex:none;color:var(--ne-mute,#777);font-size:18px;width:22px;text-align:center}',
'.rb-r.dis{opacity:.4;pointer-events:none}',
'.rb-g{display:flex;border-bottom:1px solid var(--ne-line,#0001)}',
'.rb-g .rb-b{flex:1;height:48px;border-radius:0}',
'.rb-sub{background:var(--ne-bg2,rgba(127,127,127,.08));padding:6px 10px;border-bottom:1px solid var(--ne-line,#0001)}',
'.rb-sub .rb-r{border-bottom:0;min-height:40px;padding:0 6px}',
'.rb-chips{display:flex;flex-wrap:wrap;gap:6px;padding:4px 0}',
'.ne-ed{position:relative}.ne-live{position:fixed;z-index:60;touch-action:none;background:transparent}.ne-livebar{position:fixed;z-index:61;display:flex;gap:4px;padding:4px;background:#fffd;border-radius:14px;box-shadow:0 2px 10px #0004}.ne-livebar button{min-width:38px;height:38px;border:2px solid transparent;border-radius:10px;background:#f1f2f7;color:#14161f;font-size:18px}.ne-livebar button.on{border-color:#4f46e5}.ne-livebar button.ok{background:#4f46e5;color:#fff}',
'.rb-chip{min-width:46px;height:38px;border:1px solid var(--ne-line,#0003);border-radius:10px;background:transparent;color:inherit;font-size:16px;padding:0 10px;cursor:pointer}',
'.rb-chip.on{background:var(--ne-chip,#4f46e533);border-color:var(--ne-accent,#4f46e5)}',
'.rb-sw{display:grid;grid-template-columns:repeat(12,1fr);gap:4px;padding:4px 0}',
'.rb-sw button{aspect-ratio:1;border-radius:6px;border:1px solid #0003;padding:0;cursor:pointer}',
'.rb-2{display:flex;border-bottom:1px solid var(--ne-line,#0001)}.rb-2 .rb-b{flex:1;height:46px;border-radius:0;font-size:17px}',
'.rb-tabs{position:absolute;right:0;bottom:100%;background:#2b579a;color:#fff;min-width:150px;z-index:50;box-shadow:0 2px 10px #0006}',
'.rb-tabs div{padding:14px 20px;font-size:18px;text-align:right;cursor:pointer}.rb-tabs div.cur{background:#f3f3f3;color:#2b579a}',
'.rb-d label{display:block;font-size:14px;color:var(--ne-mute,#777);margin:8px 0 2px}',
'.rb-d input[type=text],.rb-d input[type=number],.rb-d textarea,.rb-d select{width:100%;box-sizing:border-box;font-size:17px;padding:8px;border:1px solid var(--ne-line,#0004);border-radius:10px;background:transparent;color:inherit;font-family:inherit}',
'.rb-d textarea{min-height:90px}',
'.rb-d .two{display:flex;gap:8px}.rb-d .two>div{flex:1}',
'.rb-list{max-height:48vh;overflow-y:auto}.rb-li{padding:10px 4px;border-bottom:1px solid var(--ne-line,#0001);font-size:15px}',
'.rb-li .a{display:flex;gap:6px;margin-top:6px}.rb-li .a button{border:0;border-radius:8px;background:var(--ne-chip,#4f46e533);color:inherit;padding:6px 12px;font-size:14px}',
'.rb-li ins{background:#ccefd3;text-decoration:none}.rb-li del{background:#f9d0cc}',
/* editor content */
'.ne.doc .ne-ed hr.pb,.ne.doc .ne-ed hr.cb{border:0;border-top:2px dashed var(--ne-mute,#8a8fa3);margin:18px 0;height:0;overflow:visible;position:relative}',
'.ne.doc .ne-ed hr.pb::after{content:"מעבר עמוד";position:absolute;top:-10px;left:50%;transform:translateX(-50%);background:var(--ne-sheet,#fff);padding:0 8px;font-size:12px;color:var(--ne-mute,#8a8fa3)}',
'.ne.doc .ne-ed hr.cb::after{content:"מעבר עמודה";position:absolute;top:-10px;left:50%;transform:translateX(-50%);background:var(--ne-sheet,#fff);padding:0 8px;font-size:12px;color:var(--ne-mute,#8a8fa3)}',
'.ne.doc .ne-ed [dir=rtl]{direction:rtl;unicode-bidi:isolate}.ne.doc .ne-ed [dir=ltr]{direction:ltr;unicode-bidi:isolate}',
'.ne.doc .ne-ed sup.fn,.ne.doc .ne-ed sup.en{color:#1a73e8;cursor:pointer;padding:0 1px}',
'.ne.doc .ne-ed span.cm{background:#fff3b0;border-bottom:2px solid #f5c542;cursor:pointer}.dark .ne.doc .ne-ed span.cm{background:#5b4d00}',
'.ne.doc .ne-ed span.cm[data-m]::after{content:"💬";font-size:13px}',
'.ne.doc .ne-ed table[data-nb] td,.ne.doc .ne-ed table[data-nb] th{border-color:transparent;border-style:dashed}',
'.ne.doc .ne-ed table[data-tb]{width:60%;margin-inline:auto}',
'.ne.doc .ne-ed{font-family:var(--df,Arial),"Noto Sans Hebrew",sans-serif}',
'.ne.page .ne-ed{width:var(--pw,794px);min-height:var(--ph,1123px);padding:var(--pt,56px) var(--pr,64px) var(--pb,56px) var(--pl,64px);column-count:var(--cols,1);column-gap:32px}',
'.ne.page .ne-ed[data-hh]::before{content:attr(data-hh);display:block;column-span:all;color:#777;font-size:12px;border-bottom:1px dashed #bbb;margin-bottom:14px;padding-bottom:4px}',
'.ne.page .ne-ed[data-hf]::after{content:attr(data-hf);display:block;column-span:all;color:#777;font-size:12px;border-top:1px dashed #bbb;margin-top:18px;padding-top:4px;text-align:center}',
/* tracked changes */
'.ne .trk-del{background:#fce8e6;color:#a50e0e;text-decoration:line-through;user-select:none;opacity:.9}',
'.ne [data-trk=ins]{background:#e6f4ea;border-inline-start:3px solid #188038}',
'.ne.trk-simple .trk-del{display:none}.ne.trk-simple [data-trk]{background:none;border-inline-start:3px solid #d93025}',
'.ne.trk-none .trk-del{display:none}.ne.trk-none [data-trk]{background:none;border:0}',
'.ne.trk-orig [data-trk=ins]{display:none}.ne.trk-orig .trk-del{text-decoration:none;color:inherit;background:none}',
'.ne-draw .ne-dcv{background:#fff}'
].join('\n');
var st = D.createElement('style'); st.textContent = css; D.head.appendChild(st);

/* ---------------- small UI kit ---------------- */
function reg(label, fn){ if(R.collect) R.reg.push({ l: label, f: fn }); }
function mkBtn(h, label, fn, stf){
  var b = $('button', 'rb-b', h); b.type = 'button'; b.title = label; b.setAttribute('aria-label', label);
  b.addEventListener('pointerdown', function(e){ e.preventDefault(); }); b.addEventListener('mousedown', function(e){ e.preventDefault(); });
  b.addEventListener('click', function(e){ e.preventDefault(); fn(b); upd.forEach(function(u){ u(); }); });
  if(stf){ upd.push(function(){ b.classList.toggle('on', !!stf()); }); }
  reg(label, fn); return b;
}
function grp(list){ var d = $('div', 'rb-g'); list.forEach(function(x){ d.appendChild(mkBtn(x[0], x[1], x[2], x[3])); }); return d; }
function row(icon, label, fn, o){
  o = o || {};
  var r = $('div', 'rb-r' + (o.dis ? ' dis' : '')); r.appendChild($('span', 'i', icon)); r.appendChild($('span', 'l', esc(label)));
  if(o.sw){ var s = $('span', 'ch'); s.textContent = o.sw() ? '☑' : '☐'; r.appendChild(s); r._sw = s; }
  if(o.sub) r.appendChild($('span', 'ch', '‹'));
  r.addEventListener('pointerdown', function(e){ e.preventDefault(); });
  r.addEventListener('click', function(e){ e.preventDefault(); fn(r); if(o.sw) r._sw.textContent = o.sw() ? '☑' : '☐'; });
  if(!o.sub) reg(label, fn);
  return r;
}
/* a row that opens an inline sub-menu below it */
function sub(icon, label, build){
  var wrap = $('div'), box = null;
  var r = row(icon, label, function(){
    if(box){ box.remove(); box = null; r.querySelector('.ch').textContent = '‹'; return; }
    var sibs = wrap.parentNode ? wrap.parentNode.querySelectorAll('.rb-sub') : []; Array.prototype.forEach.call(sibs, function(s){ if(s._row){ s._row.querySelector('.ch').textContent = '‹'; } s.remove(); });
    box = $('div', 'rb-sub'); box._row = r; r.querySelector('.ch').textContent = '⌄'; build(box, function(){ if(box){ box.remove(); box = null; r.querySelector('.ch').textContent = '‹'; } });
    wrap.appendChild(box);
  }, { sub: true });
  wrap.appendChild(r); return wrap;
}
function chips(list, cur, fn){
  var d = $('div', 'rb-chips');
  list.forEach(function(x){ var b = $('button', 'rb-chip', esc(x[1])); b.type = 'button'; if(cur && cur(x[0])) b.classList.add('on');
    b.addEventListener('pointerdown', function(e){ e.preventDefault(); }); b.addEventListener('click', function(e){ e.preventDefault(); fn(x[0], b); Array.prototype.forEach.call(d.children, function(c){ c.classList.remove('on'); }); if(cur && cur(x[0])) b.classList.add('on'); });
    d.appendChild(b); });
  return d;
}
function tint(hex, f){ var n = parseInt(hex.slice(1), 16), r = n >> 16, gg = (n >> 8) & 255, b = n & 255; function m(c){ return Math.round(c + (255 - c) * f); } return '#' + [m(r), m(gg), m(b)].map(function(c){ return ('0' + c.toString(16)).slice(-2); }).join(''); }
var BASE = ['#000000','#7f7f7f','#c00000','#ff0000','#ffc000','#ffff00','#92d050','#00b050','#00b0f0','#0070c0','#002060','#7030a0'];
function palette(fn, none){
  var d = $('div', 'rb-sw'); var all = BASE.slice(); [0.8, 0.6, 0.4].forEach(function(f){ BASE.forEach(function(c){ all.push(tint(c, f)); }); });
  all.forEach(function(c){ var b = $('button'); b.type = 'button'; b.style.background = c; b.addEventListener('pointerdown', function(e){ e.preventDefault(); }); b.addEventListener('click', function(e){ e.preventDefault(); fn(c); }); d.appendChild(b); });
  var wrapd = $('div'); wrapd.appendChild(d);
  if(none){ var x = $('button', 'rb-chip', esc(none)); x.type = 'button'; x.addEventListener('pointerdown', function(e){ e.preventDefault(); }); x.addEventListener('click', function(e){ e.preventDefault(); fn(null); }); wrapd.appendChild(x); }
  return wrapd;
}
function dlg(title, build, okLabel, onOk){
  A.saveSel();
  var ov = $('div', 'ne-cfg'), box = $('div', 'ne-cbox rb-d'); ov.appendChild(box);
  box.appendChild($('div', 'ne-ch', esc(title)));
  var body = $('div', 'ne-cl'); box.appendChild(body); build(body);
  var f = $('div', 'ne-cf'), cancel = $('button'), ok = $('button', 'ok');
  cancel.type = 'button'; cancel.textContent = okLabel === false ? 'סגירה' : 'ביטול'; ok.type = 'button'; ok.textContent = okLabel || 'אישור';
  function close(){ ov.remove(); }
  cancel.onclick = close; ok.onclick = function(){ if(onOk && onOk(body, close) === false) return; close(); };
  f.appendChild(cancel); if(okLabel !== false) f.appendChild(ok); box.appendChild(f);
  root.appendChild(ov); var first = body.querySelector('input,textarea'); if(first) setTimeout(function(){ first.focus(); }, 60);
  return close;
}
function field(body, label, el){ body.appendChild($('label', '', esc(label))); body.appendChild(el); return el; }
function input(type, val){ var i = $('input'); i.type = type || 'text'; i.value = val == null ? '' : val; return i; }
function sel(opts, cur){ var s = $('select'); opts.forEach(function(o){ var op = $('option'); op.value = o[0]; op.textContent = o[1]; if(String(o[0]) === String(cur)) op.selected = true; s.appendChild(op); }); return s; }

/* ---------------- selection helpers ---------------- */
function curEl(){ var s = g.getSelection(); if(!s || !s.rangeCount) return null; var n = s.anchorNode; if(n && n.nodeType === 3) n = n.parentNode; return n && ed.contains(n) ? n : null; }
function fx(){ if(D.activeElement !== ed) A.restoreSel(); }
function qs(c){ try { return D.queryCommandState(c); } catch(e){ return false; } }
function blocksInSel(retry){
  fx(); var s = g.getSelection(); if(!s || !s.rangeCount) return [];
  var r = s.getRangeAt(0), out = [];
  ed.querySelectorAll('p,div,h1,h2,h3,h4,h5,h6,li,td,th,blockquote').forEach(function(e){
    if(e.classList.contains('trk-del') || e.closest('.trk-del') || !r.intersectsNode(e)) return;
    if(e.tagName !== 'LI' && e.querySelector('p,div,h1,h2,h3,h4,h5,h6,li,table')) return;
    out.push(e);
  });
  if(!out.length && !retry){ D.execCommand('formatBlock', false, 'p'); return blocksInSel(true); }
  return out;
}
function eachBlock(fn){ var bl = blocksInSel(); bl.forEach(fn); A.changed(); return bl; }
function pxPt(v){ return Math.round(v * 4 / 3 * 10) / 10; }
function explicit(n, prop){ while(n && n !== ed){ if(n.style && n.style[prop]) return n.style[prop]; if(prop === 'fontFamily' && n.tagName === 'FONT' && n.getAttribute('face')) return n.getAttribute('face'); n = n.parentNode; } return ''; }
function curSizePt(){ var v = explicit(curEl(), 'fontSize'); var px = parseFloat(v); return px ? Math.round(px * 0.75 * 2) / 2 : (R.meta.defSize || 12); }
function curFont(){ var f = explicit(curEl(), 'fontFamily'); return f ? f.split(',')[0].replace(/["']/g, '').trim() : (R.meta.defFont || 'Arial'); }
function setSizePt(pt){ fx(); var px = pxPt(pt); R.pendingPx = px; A.applySize(px); }
function stepSize(d){ var l = [8,9,10,11,12,14,16,18,20,22,24,26,28,36,48,72], c = curSizePt(), i = 0; if(d > 0){ for(i = 0; i < l.length && l[i] <= c; i++); i = Math.min(i, l.length - 1); } else { for(i = l.length - 1; i >= 0 && l[i] >= c; i--); i = Math.max(i, 0); } setSizePt(l[i]); }

/* ---------------- panels ---------------- */
var FONTS = ['Arial','Times New Roman','Calibri','David','Miriam','Narkisim','Tahoma','Verdana','Georgia','Courier New','Comic Sans MS','Segoe UI'];
var SIZES = [8,9,10,11,12,14,16,18,20,24,28,32,36,48,72];

function homePanel(P){
  var lblSize, lblFont;
  var fr = $('div', 'rb-2');
  var bSize = mkBtn('', 'גודל גופן', function(){ toggleSub('size'); }); bSize.style.flex = '0 0 30%';
  var bFont = mkBtn('', 'גופן', function(){ toggleSub('font'); });
  var bm = mkBtn('A−', 'הקטן גופן', function(){ stepSize(-1); }), bp = mkBtn('A+', 'הגדל גופן', function(){ stepSize(1); });
  bm.style.flex = '0 0 16%'; bp.style.flex = '0 0 16%';
  fr.appendChild(bFont); fr.appendChild(bSize); fr.appendChild(bm); fr.appendChild(bp);
  upd.push(function(){ bSize.textContent = curSizePt(); bFont.textContent = curFont(); bFont.style.fontFamily = curFont(); });
  P.appendChild(fr);
  var holder = $('div'); P.appendChild(holder);
  function toggleSub(k){
    if(holder._k === k){ holder.innerHTML = ''; holder._k = null; return; }
    holder.innerHTML = ''; holder._k = k; var b = $('div', 'rb-sub'); holder.appendChild(b);
    if(k === 'size') b.appendChild(chips(SIZES.map(function(z){ return [z, z]; }), function(z){ return z === curSizePt(); }, function(z){ setSizePt(z); }));
    else { FONTS.forEach(function(f){ var r = row('', f, function(){ fx(); A.cmd('fontName', f); }); r.querySelector('.l').style.fontFamily = f; b.appendChild(r); }); }
  }
  P.appendChild(grp([
    ['<b>B</b>', 'מודגש', function(){ A.cmd('bold'); }, function(){ return qs('bold'); }],
    ['<i>I</i>', 'נטוי', function(){ A.cmd('italic'); }, function(){ return qs('italic'); }],
    ['<u>U</u>', 'קו תחתון', function(){ A.cmd('underline'); }, function(){ return qs('underline'); }],
    ['<s>ab</s>', 'קו חוצה', function(){ A.cmd('strikeThrough'); }, function(){ return qs('strikeThrough'); }]
  ]));
  P.appendChild(sub('🖍', 'סמן', function(b){ b.appendChild(palette(function(c){ fx(); A.cmd('hiliteColor', c || 'transparent'); }, 'ללא סימון')); }));
  P.appendChild(sub('<span style="color:#d93025;font-weight:700;border-bottom:3px solid #d93025">A</span>', 'צבע גופן', function(b){ b.appendChild(palette(function(c){ fx(); A.cmd('foreColor', c || '#000000'); }, 'אוטומטי')); }));
  P.appendChild(row('A⌫', 'נקה עיצוב', function(){ fx(); A.cmd('removeFormat'); }));
  P.appendChild(sub('X<sub>2</sub>', 'עיצוב נוסף', function(b){
    b.appendChild(grp([
      ['X<sub>2</sub>', 'כתב תחתי', function(){ A.cmd('subscript'); }, function(){ return qs('subscript'); }],
      ['X<sup>2</sup>', 'כתב עילי', function(){ A.cmd('superscript'); }, function(){ return qs('superscript'); }]
    ]));
  }));
  P.appendChild(sub('•≡', 'תבליטים', function(b, close){
    b.appendChild(row('•≡', 'תבליטים', function(){ fx(); A.plainList('UL'); close(); }));
    b.appendChild(row('☑', 'רשימת סימון', function(){ fx(); A.checklist(); close(); }));
  }));
  P.appendChild(row('1≡', 'מספור', function(){ fx(); A.plainList('OL'); }));
  P.appendChild(grp([
    ['≡→', 'הגדל הזחה', function(){ indent(1); }], ['←≡', 'הקטן הזחה', function(){ indent(-1); }],
    ['›¶', 'כיוון פסקה מימין לשמאל', function(){ setDir('rtl'); }, function(){ var b = blockInfo(); return b && b.dir === 'rtl'; }],
    ['¶‹', 'כיוון פסקה משמאל לימין', function(){ setDir('ltr'); }, function(){ var b = blockInfo(); return b && b.dir === 'ltr'; }]
  ]));
  P.appendChild(grp([
    [alIcon('justify'), 'יישור לשני הצדדים', function(){ setAlign('justify'); }, function(){ return curAlign() === 'justify'; }],
    [alIcon('left'), 'יישור לשמאל', function(){ setAlign('left'); }, function(){ return curAlign() === 'left'; }],
    [alIcon('center'), 'מרכוז', function(){ setAlign('center'); }, function(){ return curAlign() === 'center'; }],
    [alIcon('right'), 'יישור לימין', function(){ setAlign('right'); }, function(){ return curAlign() === 'right'; }]
  ].reverse()));
  P.appendChild(row('¶', 'עיצוב פיסקה', paraDialog, { sub: true }));
  P.appendChild(sub('Aa', 'סגנונות', function(b, close){
    [['p', 'רגיל'], ['h1', 'כותרת 1'], ['h2', 'כותרת 2'], ['h3', 'כותרת 3'], ['blockquote', 'ציטוט']].forEach(function(s){
      var r = row('', s[1], function(){ fx(); D.execCommand('formatBlock', false, s[0]); A.changed(); close(); });
      if(s[0] !== 'p') r.querySelector('.l').style.fontWeight = '700'; b.appendChild(r);
    });
  }));
  P.appendChild(row('🔍', 'חפש והחלף', findDialog));
}
function blockInfo(){ var b = blockOf(curEl()); if(!b) return null; var d = b.getAttribute('dir') || (b.closest && b.closest('[dir]') ? b.closest('[dir]').getAttribute('dir') : ''); return { el: b, dir: d }; }
function blockOf(n){ while(n && n !== ed){ if(/^(P|DIV|H[1-6]|LI|BLOCKQUOTE|TD|TH)$/.test(n.tagName)) return n; n = n.parentNode; } return null; }
function alIcon(k){
  var w = { left: [18, 11, 18, 11], right: [18, 11, 18, 11], center: [18, 11, 18, 11], justify: [18, 18, 18, 18] }[k], out = '';
  w.forEach(function(n, r){ var x = k === 'right' ? 21 - n : k === 'center' ? 12 - n / 2 : 3; out += '<rect x="' + x + '" y="' + (4 + r * 5) + '" width="' + n + '" height="2" rx="1" fill="currentColor"/>'; });
  return '<svg viewBox="0 0 24 24" width="24" height="24" style="display:block;margin:auto">' + out + '</svg>';
}
function curAlign(){
  var b = blockInfo(); if(!b || !b.el) return '';
  var cs = g.getComputedStyle(b.el), a = cs.textAlign, rtl = cs.direction === 'rtl';
  if(a === 'start') a = rtl ? 'right' : 'left'; else if(a === 'end') a = rtl ? 'left' : 'right';
  return a === 'match-parent' ? '' : a;
}
function setAlign(v){
  eachBlock(function(b){ b.removeAttribute('align'); b.style.textAlign = v; });
  A.changed();
}
function setDir(d){ eachBlock(function(b){ b.setAttribute('dir', d); b.style.textAlign = ''; }); }
function indent(dir){
  var bl = blocksInSel();
  if(bl.length && bl[0].tagName === 'LI'){ D.execCommand(dir > 0 ? 'indent' : 'outdent'); A.changed(); return; }
  bl.forEach(function(b){ var c = parseFloat(b.style.marginInlineStart) || 0, n = Math.max(0, c + dir * 48); if(n) b.style.marginInlineStart = n + 'px'; else b.style.removeProperty('margin-inline-start'); });
  A.changed();
}
function paraDialog(){
  var b0 = blocksInSel()[0], cs = b0 ? b0.style : {};
  dlg('עיצוב פיסקה', function(body){
    var lh = field(body, 'מרווח שורות', sel([['', 'ברירת מחדל'], ['1', 'יחיד'], ['1.15', '1.15'], ['1.5', '1.5'], ['2', 'כפול'], ['2.5', '2.5'], ['3', '3']], cs.lineHeight || ''));
    var t = $('div', 'two'); var d1 = $('div'), d2 = $('div'); t.appendChild(d1); t.appendChild(d2); body.appendChild(t);
    d1.appendChild($('label', '', 'רווח לפני (נק׳)')); var bf = input('number', cs.marginTop ? Math.round(parseFloat(cs.marginTop) * 0.75) : ''); d1.appendChild(bf);
    d2.appendChild($('label', '', 'רווח אחרי (נק׳)')); var af = input('number', cs.marginBottom ? Math.round(parseFloat(cs.marginBottom) * 0.75) : ''); d2.appendChild(af);
    var t2 = $('div', 'two'); var e1 = $('div'), e2 = $('div'); t2.appendChild(e1); t2.appendChild(e2); body.appendChild(t2);
    e1.appendChild($('label', '', 'הזחה מההתחלה (ס״מ)')); var ind = input('number', cs.marginInlineStart ? Math.round(parseFloat(cs.marginInlineStart) / 37.8 * 10) / 10 : ''); e1.appendChild(ind);
    e2.appendChild($('label', '', 'הזחת שורה ראשונה (ס״מ)')); var fl = input('number', cs.textIndent ? Math.round(parseFloat(cs.textIndent) / 37.8 * 10) / 10 : ''); e2.appendChild(fl);
    body._f = { lh: lh, bf: bf, af: af, ind: ind, fl: fl };
  }, 'החל', function(body){
    var f = body._f; A.restoreSel();
    eachBlock(function(b){
      function sp(prop, v, mul){ if(v === '' || isNaN(parseFloat(v))) b.style.removeProperty(prop); else b.style.setProperty(prop, (parseFloat(v) * mul) + (mul === 1 ? '' : 'px')); }
      sp('line-height', f.lh.value, 1); sp('margin-top', f.bf.value, 4 / 3); sp('margin-bottom', f.af.value, 4 / 3);
      sp('margin-inline-start', f.ind.value, 37.8); sp('text-indent', f.fl.value, 37.8);
    });
  });
}
function findDialog(){
  dlg('חיפוש והחלפה', function(body){
    var q = field(body, 'חפש', input('text')), r = field(body, 'החלף ב', input('text'));
    var info = $('div', 'ne-chint'); body.appendChild(info);
    var cb = $('div', 'rb-chips'); body.appendChild(cb);
    function btn(t, fn){ var b = $('button', 'rb-chip', t); b.type = 'button'; b.addEventListener('click', fn); cb.appendChild(b); }
    btn('חפש הבא', function(){ if(!q.value) return; var ok = g.find(q.value, false, false, true); info.textContent = ok ? '' : 'לא נמצא'; });
    btn('החלף', function(){
      var s = g.getSelection(); if(s && s.toString().toLowerCase() === q.value.toLowerCase() && q.value){ D.execCommand('insertText', false, r.value); A.changed(); }
      var ok = g.find(q.value, false, false, true); info.textContent = ok ? '' : 'לא נמצא';
    });
    btn('החלף הכל', function(){ if(!q.value) return; var n = replaceAll(q.value, r.value); info.textContent = n + ' החלפות'; });
  }, false);
}
function replaceAll(q, rep){
  var w = D.createTreeWalker(ed, NodeFilter.SHOW_TEXT), n, nodes = [], c = 0, lq = q.toLowerCase();
  while((n = w.nextNode())) nodes.push(n);
  nodes.forEach(function(t){
    var v = t.nodeValue, lv = v.toLowerCase(), i, idx = 0, o = '';
    while((i = lv.indexOf(lq, idx)) >= 0){ o += v.slice(idx, i) + rep; idx = i + q.length; c++; }
    if(idx){ t.nodeValue = o + v.slice(idx); }
  });
  if(c) A.changed(); return c;
}

/* ---- insert ---- */
function ins(html){ fx(); D.execCommand('insertHTML', false, html); A.changed(); }
function tableCell(){ var n = curEl(); return n && n.closest ? n.closest('td,th') : null; }
function tbHtml(r, c, hdr){
  var t = '<table><tbody>'; for(var i = 0; i < r; i++){ t += '<tr>'; for(var j = 0; j < c; j++) t += (hdr && i === 0 ? '<th>' : '<td>') + '<p><br></p>' + (hdr && i === 0 ? '</th>' : '</td>'); t += '</tr>'; }
  return t + '</tbody></table><p><br></p>';
}
function tableTools(b){
  var cell = tableCell(); if(!cell){ b.appendChild($('div', 'ne-chint', 'הצב את הסמן בתוך טבלה כדי לערוך אותה')); return; }
  var tr = cell.parentNode, tb = tr.closest('table'), rtl = g.getComputedStyle(tb).direction === 'rtl';
  function emptyCell(c){ var n = c.cloneNode(false); n.removeAttribute('colspan'); n.removeAttribute('rowspan'); n.innerHTML = '<p><br></p>'; return n; }
  function addRow(after){ var nr = tr.cloneNode(true); Array.prototype.forEach.call(nr.children, function(c){ c.innerHTML = '<p><br></p>'; }); tr.parentNode.insertBefore(nr, after ? tr.nextSibling : tr); A.changed(); }
  function addCol(right){
    var idx = Array.prototype.indexOf.call(tr.children, cell), after = rtl ? !right : right;
    tb.querySelectorAll('colgroup').forEach(function(x){ x.remove(); });
    tb.querySelectorAll('tr').forEach(function(r){ var c = r.children[idx]; if(!c) return; r.insertBefore(emptyCell(c), after ? c.nextSibling : c); }); A.changed();
  }
  var items = [
    ['הוסף שורה למעלה', function(){ addRow(false); }], ['הוסף שורה למטה', function(){ addRow(true); }],
    ['הוסף עמודה מימין', function(){ addCol(true); }], ['הוסף עמודה משמאל', function(){ addCol(false); }],
    ['מזג עם התא הבא', function(){ var nx = cell.nextElementSibling; if(!nx) return toast('אין תא נוסף למיזוג'); cell.setAttribute('colspan', (parseInt(cell.getAttribute('colspan') || '1', 10) + parseInt(nx.getAttribute('colspan') || '1', 10))); if(nx.textContent.trim()) cell.innerHTML += nx.innerHTML; nx.remove(); A.changed(); }],
    ['מחק שורה', function(){ if(tb.rows.length < 2) tb.remove(); else tr.remove(); A.changed(); }],
    ['מחק עמודה', function(){ var idx = Array.prototype.indexOf.call(tr.children, cell); tb.querySelectorAll('colgroup').forEach(function(x){ x.remove(); }); if(tr.children.length < 2) tb.remove(); else tb.querySelectorAll('tr').forEach(function(r){ if(r.children[idx]) r.children[idx].remove(); }); A.changed(); }],
    ['שורת כותרת (הפעל/כבה)', function(){ var f = tb.rows[0], th = f.children[0] && f.children[0].tagName === 'TH'; Array.prototype.slice.call(f.children).forEach(function(c){ var n = D.createElement(th ? 'td' : 'th'); Array.prototype.slice.call(c.attributes).forEach(function(a){ n.setAttribute(a.name, a.value); }); n.innerHTML = c.innerHTML; c.replaceWith(n); }); A.changed(); }],
    ['הצג/הסתר קווי טבלה', function(){ if(tb.getAttribute('data-nb')) tb.removeAttribute('data-nb'); else tb.setAttribute('data-nb', '1'); A.changed(); }],
    ['מחק טבלה', function(){ tb.remove(); A.changed(); }]
  ];
  items.forEach(function(it){ b.appendChild(row('', it[0], it[1])); });
  b.appendChild($('div', 'ne-chint', 'צבע רקע לתא'));
  b.appendChild(palette(function(c){ if(c) cell.style.backgroundColor = c; else cell.style.removeProperty('background-color'); A.changed(); }, 'ללא'));
}
function shapeUrl(kind, fill, line){
  var c = D.createElement('canvas'); c.width = 240; c.height = 160; var x = c.getContext('2d'); x.lineWidth = 5; x.fillStyle = fill; x.strokeStyle = line; x.lineJoin = 'round'; x.lineCap = 'round';
  var W = 240, H = 160, p = 10; x.beginPath();
  if(kind === 'rect') x.rect(p, p, W - 2 * p, H - 2 * p);
  else if(kind === 'round'){ var r = 24; x.moveTo(p + r, p); x.arcTo(W - p, p, W - p, H - p, r); x.arcTo(W - p, H - p, p, H - p, r); x.arcTo(p, H - p, p, p, r); x.arcTo(p, p, W - p, p, r); x.closePath(); }
  else if(kind === 'ellipse') x.ellipse(W / 2, H / 2, W / 2 - p, H / 2 - p, 0, 0, 6.2832);
  else if(kind === 'tri'){ x.moveTo(W / 2, p); x.lineTo(W - p, H - p); x.lineTo(p, H - p); x.closePath(); }
  else if(kind === 'diamond'){ x.moveTo(W / 2, p); x.lineTo(W - p, H / 2); x.lineTo(W / 2, H - p); x.lineTo(p, H / 2); x.closePath(); }
  else if(kind === 'arrow'){ x.moveTo(p, 50); x.lineTo(150, 50); x.lineTo(150, p); x.lineTo(W - p, H / 2); x.lineTo(150, H - p); x.lineTo(150, 110); x.lineTo(p, 110); x.closePath(); }
  else if(kind === 'star'){ for(var i = 0; i < 10; i++){ var a = -Math.PI / 2 + i * Math.PI / 5, rr = i % 2 ? 36 : 78; x.lineTo(W / 2 + Math.cos(a) * rr * 1.5, H / 2 + Math.sin(a) * rr + 4); } x.closePath(); }
  else if(kind === 'heart'){ x.moveTo(W / 2, H - p); x.bezierCurveTo(-30, 60, 60, -20, W / 2, 46); x.bezierCurveTo(W - 60, -20, W + 30, 60, W / 2, H - p); x.closePath(); }
  else { x.moveTo(p, H / 2); x.lineTo(W - p, H / 2); }
  if(kind !== 'line') x.fill(); x.stroke(); return c.toDataURL('image/png');
}
function selImg(){ return ed.querySelector('img.sel'); }
function resizeImg(d){
  var i = selImg(); if(!i) return toast('הקש על תמונה כדי לבחור אותה');
  var cur = parseFloat(i.getAttribute('data-pw')) || Math.round(i.getBoundingClientRect().width / Math.max(1, ed.clientWidth) * 100);
  var n = Math.max(10, Math.min(100, cur + d)); i.setAttribute('data-pw', n); i.style.width = n + '%'; i.style.height = 'auto'; A.changed();
}
function renumber(){ var a = 0, b = 0; ed.querySelectorAll('sup.fn,sup.en').forEach(function(s){ if(s.classList.contains('fn')) s.textContent = ++a; else s.textContent = '(' + (++b) + ')'; }); }
function noteDialog(kind, el){
  var title = kind === 'fn' ? 'הערת שוליים' : 'הערת סיום';
  dlg(el ? 'עריכת ' + title : title, function(body){ var t = field(body, 'טקסט ההערה', $('textarea')); t.value = el ? el.getAttribute('data-t') || '' : ''; body._t = t; if(el){ var d = $('button', 'rb-chip', 'מחק הערה'); d.type = 'button'; d.onclick = function(){ el.remove(); renumber(); A.changed(); body.closest('.ne-cfg').remove(); }; body.appendChild(d); } },
    'אישור', function(body){
      var v = body._t.value.trim(); if(!v) return false;
      if(el){ el.setAttribute('data-t', v); A.changed(); return; }
      var sp = D.createElement('sup'); sp.className = kind; sp.setAttribute('data-t', v); sp.setAttribute('contenteditable', 'false'); sp.textContent = '0'; insNode(sp); renumber(); A.changed();
    });
}
function linkDialog(){
  var s = g.getSelection(), txt = s ? s.toString() : '', a = curEl() && curEl().closest ? curEl().closest('a') : null;
  dlg('קישור', function(body){ body._t = field(body, 'טקסט להצגה', input('text', a ? a.textContent : txt)); body._u = field(body, 'כתובת (https://…)', input('text', a ? a.getAttribute('href') : '')); body._u.dir = 'ltr'; },
    'הוסף', function(body){
      var u = body._u.value.trim(); if(!u) return false;
      if(!/^(https?:|mailto:|tel:)/i.test(u)) u = /@/.test(u) && !/\//.test(u) ? 'mailto:' + u : 'https://' + u;
      var t = body._t.value.trim() || u; A.restoreSel();
      if(a){ a.setAttribute('href', u); if(t !== a.textContent) a.textContent = t; A.changed(); return; }
      if(txt && t === txt){ D.execCommand('createLink', false, u); A.changed(); return; }
      D.execCommand('insertHTML', false, '<a href="' + esc(u) + '">' + esc(t) + '</a>&#8203;'); A.changed();
    });
}
function commentDialog(el){
  A.saveSel(); var s = g.getSelection(), ok = s && s.rangeCount && ed.contains(s.anchorNode);
  dlg(el ? 'עריכת הערה' : 'הערה חדשה', function(body){ body._t = field(body, 'ההערה', $('textarea')); body._t.value = el ? el.getAttribute('data-t') || '' : '';
      if(el){ var d = $('button', 'rb-chip', 'מחק הערה'); d.type = 'button'; d.onclick = function(){ unwrap(el); A.changed(); body.closest('.ne-cfg').remove(); }; body.appendChild(d); } },
    'אישור', function(body){
      var v = body._t.value.trim(); if(!v) return false;
      if(el){ el.setAttribute('data-t', v); A.changed(); return; }
      if(!ok) return toast('הצב את הסמן במסמך');
      A.restoreSel(); var r = g.getSelection().getRangeAt(0), a = esc(R.meta.author || 'אני');
      var inner = ''; var same = blockOf(r.startContainer.nodeType === 3 ? r.startContainer.parentNode : r.startContainer) === blockOf(r.endContainer.nodeType === 3 ? r.endContainer.parentNode : r.endContainer);
      if(!r.collapsed && same){ var d = D.createElement('div'); d.appendChild(r.cloneContents()); inner = d.innerHTML; }
      if(inner) D.execCommand('insertHTML', false, '<span class="cm" data-t="' + esc(v) + '" data-a="' + a + '">' + inner + '</span>');
      else { var mk = D.createElement('span'); mk.className = 'cm'; mk.setAttribute('data-m', '1'); mk.setAttribute('data-t', v); mk.setAttribute('data-a', R.meta.author || 'אני'); mk.textContent = '\u200b'; insNode(mk); }
      A.changed();
    });
}
function insNode(el){
  A.restoreSel(); var sl = g.getSelection(); if(!sl.rangeCount) return;
  var r = sl.getRangeAt(0); r.deleteContents(); var z = D.createTextNode('\u200b'); r.insertNode(z); r.insertNode(el);
  var n = D.createRange(); n.setStartAfter(z); n.collapse(true); sl.removeAllRanges(); sl.addRange(n);
}
function unwrap(el){ var p = el.parentNode; while(el.firstChild) p.insertBefore(el.firstChild, el); el.remove(); }
function commentsList(){
  var close = dlg('הערות במסמך', function(body){
    var all = ed.querySelectorAll('span.cm'); if(!all.length) body.appendChild($('div', 'ne-chint', 'אין הערות במסמך'));
    var list = $('div', 'rb-list'); body.appendChild(list);
    all.forEach(function(c){
      var li = $('div', 'rb-li'); li.innerHTML = '<b>' + esc(c.getAttribute('data-a') || '') + '</b> · ' + esc((c.textContent || '').replace(/\u200b/g, '').slice(0, 40)) + '<div>' + esc(c.getAttribute('data-t')) + '</div>';
      var a = $('div', 'a'); [['עבור', function(){ close(); c.scrollIntoView({ block: 'center' }); }], ['ערוך', function(){ close(); commentDialog(c); }], ['מחק', function(){ unwrap(c); A.changed(); li.remove(); }]].forEach(function(x){ var b = $('button', '', x[0]); b.type = 'button'; b.onclick = x[1]; a.appendChild(b); });
      li.appendChild(a); list.appendChild(li);
    });
  }, false);
}
function hfDialog(){
  dlg('כותרת עליונה ותחתונה', function(body){
    body._h = field(body, 'כותרת עליונה', input('text', R.meta.header)); body._f = field(body, 'כותרת תחתונה', input('text', R.meta.footer));
    body._p = field(body, 'מספר עמוד', sel([['none', 'ללא'], ['b-c', 'למטה במרכז'], ['b-r', 'למטה בימין'], ['b-l', 'למטה בשמאל'], ['t-c', 'למעלה במרכז'], ['t-r', 'למעלה בימין'], ['t-l', 'למעלה בשמאל']], R.meta.pn));
  }, 'אישור', function(body){ R.meta.header = body._h.value.trim(); R.meta.footer = body._f.value.trim(); R.meta.pn = body._p.value; applyMeta(); A.changed(); });
}
function eqDialog(){
  var SYM = ['±','×','÷','√','π','∑','∫','∞','≠','≤','≥','≈','²','³','½','¼','α','β','γ','Δ','θ','λ','μ','σ','Ω','→','⇒','∈','∪','∩','°','‰'];
  dlg('משוואה', function(body){
    body._t = field(body, 'ביטוי', input('text', '')); body._t.dir = 'ltr';
    var c = $('div', 'rb-chips'); body.appendChild(c);
    SYM.forEach(function(s){ var b = $('button', 'rb-chip', s); b.type = 'button'; b.onclick = function(){ body._t.value += s; body._t.focus(); }; c.appendChild(b); });
    body.appendChild($('div', 'ne-chint', 'תבניות'));
    var t = $('div', 'rb-chips'); body.appendChild(t);
    [['a² + b² = c²', 'פיתגורס'], ['x = (−b ± √(b²−4ac)) / 2a', 'נוסחת השורשים'], ['E = mc²', 'E=mc²'], ['a/b', 'שבר']].forEach(function(x){ var b = $('button', 'rb-chip', x[1]); b.type = 'button'; b.onclick = function(){ body._t.value = x[0]; }; t.appendChild(b); });
  }, 'הוסף', function(body){ var v = body._t.value.trim(); if(!v) return false; A.restoreSel(); D.execCommand('insertHTML', false, '<i style="font-family:Cambria Math,serif">' + esc(v) + '</i>&nbsp;'); A.changed(); });
}
function insertPanel(P){
  P.appendChild(row('📄', 'עמוד ריק', function(){ ins('<hr class="pb"><p><br></p>'); }));
  P.appendChild(row('📷', 'סרוק מסמך', function(){ act('scan'); }));
  P.appendChild(sub('▦', 'טבלה', function(b){
    var rs = 3, cs = 3, hd = false;
    var t = $('div', 'two'); t.style.display = 'flex'; t.style.gap = '8px';
    function num(lbl, get, set){ var d = $('div'); d.style.flex = '1'; d.appendChild($('div', 'ne-chint', lbl)); var i = input('number', get()); i.min = 1; i.max = 30; i.style.cssText = 'width:100%;font-size:17px;padding:8px;border:1px solid #0004;border-radius:10px;background:transparent;color:inherit;box-sizing:border-box'; i.oninput = function(){ set(Math.max(1, Math.min(30, parseInt(i.value, 10) || 1))); }; d.appendChild(i); t.appendChild(d); }
    num('שורות', function(){ return rs; }, function(v){ rs = v; }); num('עמודות', function(){ return cs; }, function(v){ cs = v; }); b.appendChild(t);
    b.appendChild(row('☐', 'שורת כותרת', function(r){ hd = !hd; }, { sw: function(){ return hd; } }));
    b.appendChild(row('▦', 'הוסף טבלה', function(){ ins(tbHtml(rs, cs, hd)); }));
    b.appendChild($('div', 'ne-chint', 'עריכת טבלה (כשהסמן בתוכה)')); tableTools(b);
  }));
  P.appendChild(sub('🖼', 'תמונות', function(b, close){
    b.appendChild(row('🖼', 'מהגלריה', function(){ A.pickImage(); close(); }));
    b.appendChild(row('📸', 'צלם תמונה', function(){ act('camera'); close(); }));
    b.appendChild(row('＋', 'הגדל תמונה נבחרת', function(){ resizeImg(10); }));
    b.appendChild(row('－', 'הקטן תמונה נבחרת', function(){ resizeImg(-10); }));
    b.appendChild(row('🗑', 'מחק תמונה נבחרת', function(){ A.delImage(); }));
  }));
  P.appendChild(sub('◇', 'צורות', function(b, close){
    b.appendChild($('div', 'ne-chint', 'צבע מילוי')); b.appendChild(palette(function(c){ R.shape.fill = c || 'rgba(0,0,0,0)'; }, 'ללא מילוי'));
    b.appendChild($('div', 'ne-chint', 'צבע קו')); b.appendChild(palette(function(c){ R.shape.line = c || '#000000'; }));
    var c = $('div', 'rb-chips'); b.appendChild(c);
    [['rect', '▭ מלבן'], ['round', '▢ מעוגל'], ['ellipse', '◯ אליפסה'], ['tri', '△ משולש'], ['diamond', '◇ מעוין'], ['arrow', '➡ חץ'], ['star', '☆ כוכב'], ['heart', '♡ לב'], ['line', '╱ קו']].forEach(function(s){
      var bt = $('button', 'rb-chip', s[1]); bt.type = 'button'; bt.addEventListener('pointerdown', function(e){ e.preventDefault(); });
      bt.onclick = function(){ A.putImage(shapeUrl(s[0], R.shape.fill, R.shape.line)); close(); }; c.appendChild(bt);
    });
  }));
  P.appendChild(row('🅰', 'תיבת טקסט', function(){ ins('<table data-tb="1"><tbody><tr><td><p>טקסט</p></td></tr></tbody></table><p><br></p>'); }));
  P.appendChild(sub('🔗', 'קישור', function(b, close){
    b.appendChild(row('🔗', 'הוסף / ערוך קישור', function(){ close(); linkDialog(); }));
    b.appendChild(row('⛓', 'הסר קישור', function(){ fx(); A.cmd('unlink'); close(); }));
  }));
  P.appendChild(row('💬', 'הערה', function(){ commentDialog(); }));
  P.appendChild(row('🗒', 'כותרת עליונה וכותרת תחתונה', hfDialog));
  P.appendChild(sub('#', 'מספר עמוד', function(b, close){
    [['none', 'ללא'], ['b-c', 'למטה במרכז'], ['b-r', 'למטה בימין'], ['b-l', 'למטה בשמאל'], ['t-c', 'למעלה במרכז'], ['t-r', 'למעלה בימין'], ['t-l', 'למעלה בשמאל']].forEach(function(o){
      b.appendChild(row(R.meta.pn === o[0] ? '✓' : '', o[1], function(){ R.meta.pn = o[0]; applyMeta(); A.changed(); close(); }));
    });
  }));
  P.appendChild(row('π', 'משוואה', eqDialog));
  P.appendChild(row('ab¹', 'הערת שוליים', function(){ noteDialog('fn'); }));
  P.appendChild(row('[i]', 'הערת סיום', function(){ noteDialog('en'); }));
}

/* ---- draw ---- */
function snapShape(pts){
  var mnx = 1e9, mny = 1e9, mxx = -1e9, mxy = -1e9; pts.forEach(function(p){ mnx = Math.min(mnx, p[0]); mny = Math.min(mny, p[1]); mxx = Math.max(mxx, p[0]); mxy = Math.max(mxy, p[1]); });
  var w = mxx - mnx, h = mxy - mny, diag = Math.sqrt(w * w + h * h); if(diag < 30) return null;
  var a = pts[0], b = pts[pts.length - 1], L = Math.hypot(b[0] - a[0], b[1] - a[1]);
  if(L > diag * 0.85){ var dev = 0; pts.forEach(function(p){ dev = Math.max(dev, Math.abs((b[1] - a[1]) * p[0] - (b[0] - a[0]) * p[1] + b[0] * a[1] - b[1] * a[0]) / L); }); if(dev < L * 0.08) return { t: 'line', a: a, b: b }; }
  if(L < diag * 0.3 && w > 20 && h > 20){
    var cx = (mnx + mxx) / 2, cy = (mny + mxy) / 2, ee = 0, er = 0;
    pts.forEach(function(p){ var nx = (p[0] - cx) / (w / 2), ny = (p[1] - cy) / (h / 2); ee += Math.abs(Math.sqrt(nx * nx + ny * ny) - 1); er += Math.abs(Math.max(Math.abs(nx), Math.abs(ny)) - 1); });
    ee /= pts.length; er /= pts.length;
    if(Math.min(ee, er) < 0.2) return { t: er < ee ? 'rect' : 'ellipse', x: mnx, y: mny, w: w, h: h };
  }
  return null;
}
function openInk(){
  A.saveSel();
  var ov = $('div', 'ne-draw'), top = $('div', 'ne-dtop'), cv = $('canvas', 'ne-dcv'); ov.appendChild(top); ov.appendChild(cv); root.appendChild(ov);
  var dpr = Math.min(g.devicePixelRatio || 1, 2), x = cv.getContext('2d'), I = R.ink, hist = [], redo = [], drawing = false, pts = [], dirty = false, btns = {};
  function snap(){ hist.push(x.getImageData(0, 0, cv.width, cv.height)); if(hist.length > 20) hist.shift(); redo = []; }
  function mk(label, fn, cls, key){ var b = $('button', cls || '', label); b.type = 'button'; b.onclick = function(e){ e.preventDefault(); fn(b); mark(); }; top.appendChild(b); if(key) btns[key] = b; return b; }
  mk('✓', function(){
    if(!dirty){ ov.remove(); return; }
    var im = x.getImageData(0, 0, cv.width, cv.height), d = im.data, mnx = cv.width, mny = cv.height, mxx = 0, mxy = 0;
    for(var yy = 0; yy < cv.height; yy += 2) for(var xx = 0; xx < cv.width; xx += 2) if(d[(yy * cv.width + xx) * 4 + 3] > 8){ mnx = Math.min(mnx, xx); mny = Math.min(mny, yy); mxx = Math.max(mxx, xx); mxy = Math.max(mxy, yy); }
    if(mxx <= mnx){ ov.remove(); return; }
    var pad = 8 * dpr; mnx = Math.max(0, mnx - pad); mny = Math.max(0, mny - pad); mxx = Math.min(cv.width, mxx + pad); mxy = Math.min(cv.height, mxy + pad);
    var o = D.createElement('canvas'); o.width = mxx - mnx; o.height = mxy - mny; o.getContext('2d').drawImage(cv, mnx, mny, o.width, o.height, 0, 0, o.width, o.height);
    A.shrink(o.toDataURL('image/png'), 1000, 'image/png', 1, function(u){ ov.remove(); A.putImage(u); });
  }, 'ok'); mk('✕', function(){ ov.remove(); });
  mk('✏️', function(){ I.tool = 'pen'; }, '', 'pen'); mk('🖍', function(){ I.tool = 'hl'; }, '', 'hl'); mk('🧽', function(){ I.tool = 'erase'; }, '', 'erase');
  ['#14161f', '#d93025', '#e8710a', '#188038', '#1a73e8', '#9334e6'].forEach(function(c){ var b = mk('', function(){ I.color = c; if(I.tool === 'erase') I.tool = 'pen'; }, 'sw'); b.style.background = c; b._c = c; });
  [2, 4, 8, 14].forEach(function(z){ var b = mk(z <= 2 ? '•' : z <= 4 ? '●' : z <= 8 ? '⬤' : '⬤⬤', function(){ I.size = z; }); b._z = z; });
  mk('◇', function(){ I.snap = !I.snap; }, '', 'snap');
  mk('↶', function(){ var h = hist.pop(); if(h){ redo.push(x.getImageData(0, 0, cv.width, cv.height)); x.putImageData(h, 0, 0); } });
  mk('↷', function(){ var h = redo.pop(); if(h){ hist.push(x.getImageData(0, 0, cv.width, cv.height)); x.putImageData(h, 0, 0); } });
  mk('🗑', function(){ snap(); x.clearRect(0, 0, cv.width, cv.height); dirty = true; });
  function mark(){
    ['pen', 'hl', 'erase'].forEach(function(k){ btns[k].classList.toggle('on', I.tool === k); }); btns.snap.classList.toggle('on', I.snap);
    Array.prototype.forEach.call(top.children, function(b){ if(b._c) b.classList.toggle('on', I.tool !== 'erase' && b._c === I.color); if(b._z) b.classList.toggle('on', b._z === I.size); });
  }
  mark(); top.title = '◇ = המרת דיו לצורות';
  var Wd = Math.min(g.innerWidth, 900), H = Math.max(200, g.innerHeight - top.offsetHeight - 12);
  cv.width = Math.round(Wd * dpr); cv.height = Math.round(H * dpr); cv.style.width = Wd + 'px'; cv.style.height = H + 'px'; x.lineCap = 'round'; x.lineJoin = 'round';
  function pos(e){ var r = cv.getBoundingClientRect(); return [(e.clientX - r.left) * cv.width / r.width, (e.clientY - r.top) * cv.height / r.height]; }
  function style(){
    x.globalCompositeOperation = I.tool === 'erase' ? 'destination-out' : 'source-over'; x.globalAlpha = I.tool === 'hl' ? 0.4 : 1;
    x.strokeStyle = x.fillStyle = I.color; x.lineWidth = (I.tool === 'erase' ? I.size * 4 : I.tool === 'hl' ? I.size * 3 : I.size) * dpr;
  }
  cv.addEventListener('pointerdown', function(e){ e.preventDefault(); snap(); drawing = true; dirty = true; try { cv.setPointerCapture(e.pointerId); } catch(_){} pts = [pos(e)]; style(); x.beginPath(); x.arc(pts[0][0], pts[0][1], x.lineWidth / 2, 0, 6.2832); x.fill(); });
  cv.addEventListener('pointermove', function(e){ if(!drawing) return; e.preventDefault(); var p = pos(e), l = pts[pts.length - 1]; pts.push(p); style(); x.beginPath(); x.moveTo(l[0], l[1]); x.lineTo(p[0], p[1]); x.stroke(); });
  function end(){
    if(!drawing) return; drawing = false;
    if(I.snap && I.tool !== 'erase' && pts.length > 8){
      var s = snapShape(pts);
      if(s){ var h = hist[hist.length - 1]; if(h) x.putImageData(h, 0, 0); style(); x.beginPath();
        if(s.t === 'line'){ x.moveTo(s.a[0], s.a[1]); x.lineTo(s.b[0], s.b[1]); } else if(s.t === 'rect') x.rect(s.x, s.y, s.w, s.h); else x.ellipse(s.x + s.w / 2, s.y + s.h / 2, s.w / 2, s.h / 2, 0, 0, 6.2832);
        x.stroke(); }
    }
    x.globalCompositeOperation = 'source-over'; x.globalAlpha = 1;
  }
  cv.addEventListener('pointerup', end); cv.addEventListener('pointercancel', end);
}
/* live ink: draw straight on the page (a transparent layer over the document); finishing turns it into a floating picture */
var LI = null;
function liveRatio(){ var er = ed.getBoundingClientRect(); return root.classList.contains('page') ? (er.width / 794 || 1) : 1; }
function startLive(){
  if(LI){ LI.mark(); return; }
  var I = R.ink, body = A.body, dpr = Math.min(g.devicePixelRatio || 1, 2), strokes = [], cur = null, scrollMode = false;
  var cv = $('canvas', 'ne-live'), bar = $('div', 'ne-livebar'), x = cv.getContext('2d'), btns = {};
  root.appendChild(cv); root.appendChild(bar);
  function place(){
    var r = body.getBoundingClientRect();
    cv.style.left = r.left + 'px'; cv.style.top = r.top + 'px'; cv.style.width = r.width + 'px'; cv.style.height = r.height + 'px';
    cv.width = Math.round(r.width * dpr); cv.height = Math.round(r.height * dpr);
    bar.style.left = (r.left + 8) + 'px'; bar.style.top = (r.top + 8) + 'px'; redraw();
  }
  function toLocal(e){ var er = ed.getBoundingClientRect(), k = liveRatio(); return [(e.clientX - er.left) / k, (e.clientY - er.top) / k]; }
  function stroke(st, k, er, cr, ctx, ox, oy, sc){
    ctx.save(); ctx.lineCap = 'round'; ctx.lineJoin = 'round';
    ctx.globalAlpha = st.tool === 'hl' ? 0.4 : 1; ctx.strokeStyle = ctx.fillStyle = st.color; ctx.lineWidth = st.w * sc;
    function P(q){ return [(q[0] - ox) * sc, (q[1] - oy) * sc]; }
    var a = P(st.pts[0]);
    if(st.pts.length === 1){ ctx.beginPath(); ctx.arc(a[0], a[1], ctx.lineWidth / 2, 0, 6.2832); ctx.fill(); }
    else { ctx.beginPath(); ctx.moveTo(a[0], a[1]); for(var n = 1; n < st.pts.length; n++){ var b = P(st.pts[n]); ctx.lineTo(b[0], b[1]); } ctx.stroke(); }
    ctx.restore();
  }
  function redraw(){
    x.clearRect(0, 0, cv.width, cv.height);
    var er = ed.getBoundingClientRect(), cr = cv.getBoundingClientRect(), k = liveRatio();
    // doc point -> canvas px: (er.left + p*k - cr.left) * dpr
    var ox = -(er.left - cr.left) / k, oy = -(er.top - cr.top) / k;
    strokes.forEach(function(st){ stroke(st, k, er, cr, x, ox, oy, k * dpr); });
  }
  function mark(){
    ['pen', 'hl', 'erase'].forEach(function(t){ if(btns[t]) btns[t].classList.toggle('on', !scrollMode && I.tool === t); });
    btns.scroll.classList.toggle('on', scrollMode); cv.style.pointerEvents = scrollMode ? 'none' : 'auto';
  }
  function mk(label, key, fn){ var b = $('button', '', label); b.type = 'button'; b.addEventListener('pointerdown', function(e){ e.preventDefault(); }); b.onclick = function(e){ e.preventDefault(); fn(); mark(); }; bar.appendChild(b); btns[key] = b; return b; }
  mk('✓', 'ok', function(){ finish(); });
  mk('✏️', 'pen', function(){ I.tool = 'pen'; scrollMode = false; refresh(); });
  mk('🖍', 'hl', function(){ I.tool = 'hl'; scrollMode = false; refresh(); });
  mk('🧽', 'erase', function(){ I.tool = 'erase'; scrollMode = false; refresh(); });
  mk('↕', 'scroll', function(){ scrollMode = !scrollMode; });
  mk('↶', 'undo', function(){ strokes.pop(); redraw(); });
  mk('✕', 'cancel', function(){ strokes = []; teardown(); });
  btns.ok.classList.add('ok');
  function teardown(){ cv.remove(); bar.remove(); body.removeEventListener('scroll', redraw); g.removeEventListener('resize', place); LI = null; }
  function finish(){
    if(!strokes.length){ teardown(); return; }
    var mnx = 1e9, mny = 1e9, mxx = -1e9, mxy = -1e9;
    strokes.forEach(function(st){ var pad = st.w; st.pts.forEach(function(q){ mnx = Math.min(mnx, q[0] - pad); mny = Math.min(mny, q[1] - pad); mxx = Math.max(mxx, q[0] + pad); mxy = Math.max(mxy, q[1] + pad); }); });
    mnx = Math.max(0, mnx); mny = Math.max(0, mny);
    var w = Math.ceil(mxx - mnx), h = Math.ceil(mxy - mny), sc = Math.min(2, 2400 / Math.max(w, h));
    var o = D.createElement('canvas'); o.width = Math.max(1, Math.round(w * sc)); o.height = Math.max(1, Math.round(h * sc)); var oc = o.getContext('2d');
    strokes.forEach(function(st){ stroke(st, 1, null, null, oc, mnx, mny, sc); });
    var first = strokes[0].client, url = o.toDataURL('image/png');
    A.shrink(url, 2400, 'image/png', 1, function(u){
      var im = D.createElement('img'); im.src = u; im.setAttribute('data-ink', '1'); im.setAttribute('width', w); im.setAttribute('height', h);
      im.style.cssText = 'position:absolute;left:' + Math.round(mnx) + 'px;top:' + Math.round(mny) + 'px;width:' + w + 'px;height:' + h + 'px;max-width:none;margin:0;border-radius:0;pointer-events:none;display:block';
      var host = null; try { var el = D.elementFromPoint(first[0], first[1]); host = el && el.closest && el.closest('p,li,td,th,h1,h2,h3,h4,h5,h6,div'); } catch(_){}
      if(!host || !ed.contains(host) || host === ed) host = ed.lastElementChild && ed.lastElementChild.tagName !== 'HR' ? ed.lastElementChild : ed;
      host.appendChild(im); A.changed(); teardown();
    });
  }
  cv.addEventListener('pointerdown', function(e){
    e.preventDefault(); try { cv.setPointerCapture(e.pointerId); } catch(_){}
    var k = liveRatio(), q = toLocal(e);
    if(I.tool === 'erase'){ cur = { erase: true }; eraseAt(q, k); return; }
    cur = { tool: I.tool, color: I.color, w: (I.tool === 'hl' ? I.size * 3 : I.size) / k, pts: [q], client: [e.clientX, e.clientY] };
    strokes.push(cur); redraw();
  });
  function eraseAt(q, k){ var r = 14 / k; strokes = strokes.filter(function(st){ return !st.pts.some(function(p){ return Math.hypot(p[0] - q[0], p[1] - q[1]) < r + st.w; }); }); redraw(); }
  cv.addEventListener('pointermove', function(e){
    if(!cur) return; e.preventDefault(); var k = liveRatio(), q = toLocal(e);
    if(cur.erase){ eraseAt(q, k); return; }
    var l = cur.pts[cur.pts.length - 1]; cur.pts.push(q);
    var er = ed.getBoundingClientRect(), cr = cv.getBoundingClientRect(), ox = -(er.left - cr.left) / k, oy = -(er.top - cr.top) / k;
    stroke({ tool: cur.tool, color: cur.color, w: cur.w, pts: [l, q] }, k, er, cr, x, ox, oy, k * dpr);
  });
  function up(){ cur = null; }
  cv.addEventListener('pointerup', up); cv.addEventListener('pointercancel', up);
  body.addEventListener('scroll', redraw, { passive: true }); g.addEventListener('resize', place);
  LI = { mark: mark }; place(); mark();
}
function drawPanel(P){
  var I = R.ink;
  function pick(t){ return function(){ I.tool = t; startLive(); refresh(); }; }
  P.appendChild(row('✏️', 'צייר על העמוד', function(){ startLive(); }));
  P.appendChild(row('🖊', 'עט', pick('pen'), { sw: function(){ return I.tool === 'pen'; } }));
  P.appendChild(row('🖍', 'עט סימון', pick('hl'), { sw: function(){ return I.tool === 'hl'; } }));
  P.appendChild(row('🧽', 'מחק (משיכות שציירת עכשיו)', pick('erase'), { sw: function(){ return I.tool === 'erase'; } }));
  P.appendChild(chips([[2, '•'], [4, '●'], [8, '⬤'], [14, '⬤⬤']], function(z){ return I.size === z; }, function(z){ I.size = z; }));
  var cw = $('div', 'rb-sw'); cw.style.gridTemplateColumns = 'repeat(6,1fr)';
  ['#14161f', '#d93025', '#e8710a', '#188038', '#1a73e8', '#9334e6'].forEach(function(c){
    var b = $('button'); b.type = 'button'; b.style.background = c; if(I.color === c) b.style.boxShadow = '0 0 0 3px #4f46e5';
    b.addEventListener('pointerdown', function(e){ e.preventDefault(); });
    b.addEventListener('click', function(e){ e.preventDefault(); I.color = c; if(I.tool === 'erase') I.tool = 'pen'; startLive(); refresh(); });
    cw.appendChild(b);
  });
  P.appendChild(cw);
  P.appendChild(sub('🎨', 'עוד צבעים', function(b){ b.appendChild(palette(function(c){ I.color = c || '#14161f'; if(I.tool === 'erase') I.tool = 'pen'; startLive(); refresh(); })); }));
  P.appendChild(row('🗑', 'מחק את כל הציורים במסמך', function(){ var n = ed.querySelectorAll('img[data-ink]'); Array.prototype.forEach.call(n, function(m){ m.remove(); }); if(n.length) A.changed(); }));
  P.appendChild(row('🖼', 'לוח ציור נפרד (מוסיף תמונה)', openInk));
  P.appendChild($('div', 'ne-chint', 'מציירים ישר על העמוד. ↕ מאפשר לגלול, ✓ מסיים והציור נשאר צף מעל הטקסט.'));
}

/* ---- layout ---- */
function cmToPx(c){ return c * 37.8; }
var PG = { A4: [794, 1123], A5: [559, 794], Letter: [816, 1056], Legal: [816, 1344] };
function applyMeta(){
  var m = R.meta, pg = m.page, d = PG[pg.size] || PG.A4, w = d[0], h = d[1]; if(pg.orient === 'l'){ var t = w; w = h; h = t; }
  var s = root.style; s.setProperty('--pw', w + 'px'); s.setProperty('--ph', h + 'px');
  s.setProperty('--pt', cmToPx(pg.m[0]) + 'px'); s.setProperty('--pr', cmToPx(pg.m[1]) + 'px'); s.setProperty('--pb', cmToPx(pg.m[2]) + 'px'); s.setProperty('--pl', cmToPx(pg.m[3]) + 'px'); s.setProperty('--cols', m.cols || 1);
  s.setProperty('--df', m.defFont || 'Arial');
  if(m.header) ed.setAttribute('data-hh', m.header + (m.pn[0] === 't' ? '   ·   עמוד 1' : '')); else if(m.pn[0] === 't') ed.setAttribute('data-hh', 'עמוד 1'); else ed.removeAttribute('data-hh');
  if(m.footer || m.pn[0] === 'b') ed.setAttribute('data-hf', (m.footer || '') + (m.pn[0] === 'b' ? (m.footer ? '   ·   ' : '') + 'עמוד 1' : '')); else ed.removeAttribute('data-hf');
  if(root.classList.contains('page') && A.refit) A.refit();
}
function layoutPanel(P){
  var m = R.meta, pg = m.page;
  P.appendChild(sub('▥', 'שוליים', function(b, close){
    [[[2.54, 2.54, 2.54, 2.54], 'רגילים (2.54 ס״מ)'], [[1.27, 1.27, 1.27, 1.27], 'צרים (1.27 ס״מ)'], [[2.54, 1.91, 2.54, 1.91], 'בינוניים'], [[2.54, 5.08, 2.54, 5.08], 'רחבים (5.08 ס״מ בצדדים)']].forEach(function(o){
      b.appendChild(row(pg.m.join() === o[0].join() ? '✓' : '', o[1], function(){ pg.m = o[0].slice(); applyMeta(); A.changed(); close(); }));
    });
  }));
  P.appendChild(sub('⟳', 'כיוון', function(b, close){
    [['p', 'לאורך'], ['l', 'לרוחב']].forEach(function(o){ b.appendChild(row(pg.orient === o[0] ? '✓' : '', o[1], function(){ pg.orient = o[0]; applyMeta(); A.changed(); close(); })); });
  }));
  P.appendChild(sub('▯', 'גודל', function(b, close){
    [['A4', 'A4'], ['A5', 'A5'], ['Letter', 'Letter'], ['Legal', 'Legal']].forEach(function(o){ b.appendChild(row(pg.size === o[0] ? '✓' : '', o[1], function(){ pg.size = o[0]; applyMeta(); A.changed(); close(); })); });
  }));
  P.appendChild(sub('☰', 'טורים', function(b, close){
    [[1, 'טור אחד'], [2, 'שני טורים'], [3, 'שלושה טורים']].forEach(function(o){ b.appendChild(row(m.cols === o[0] ? '✓' : '', o[1], function(){ m.cols = o[0]; applyMeta(); A.changed(); close(); })); });
  }));
  P.appendChild(sub('⤓', 'מעברים', function(b, close){
    b.appendChild(row('📄', 'מעבר עמוד', function(){ ins('<hr class="pb"><p><br></p>'); close(); }));
    b.appendChild(row('☰', 'מעבר עמודה', function(){ ins('<hr class="cb"><p><br></p>'); close(); }));
  }));
}

/* ---- review ---- */
function stats(){
  var t = ed.innerText.replace(/\u200b/g, ''), words = (t.match(/\S+/g) || []).length, ch = t.replace(/\n/g, '').length, nsp = t.replace(/\s/g, '').length;
  var par = ed.querySelectorAll('p,li,h1,h2,h3,h4,h5,h6').length;
  dlg('ספירת מילים', function(body){ [['מילים', words], ['תווים (כולל רווחים)', ch], ['תווים (ללא רווחים)', nsp], ['פסקאות', par], ['עמודים (הערכה)', Math.max(1, Math.ceil(nsp / 2200))]].forEach(function(x){ var d = $('div', 'rb-li'); d.innerHTML = esc(x[0]) + ': <b>' + x[1] + '</b>'; body.appendChild(d); }); }, false);
}
function langDialog(){
  dlg('שפת הגהה', function(body){ body._s = field(body, 'שפה', sel([['he', 'עברית'], ['en', 'English'], ['ar', 'العربية'], ['ru', 'Русский'], ['fr', 'Français']], ed.lang || 'he')); }, 'אישור', function(body){ ed.lang = body._s.value; ed.spellcheck = false; setTimeout(function(){ ed.spellcheck = true; }, 50); });
}
/* tracked changes: paragraph-level diff of the top-level blocks against a baseline taken when tracking was switched on */
function topBlocks(){
  var cur = null, s = g.getSelection(), an = s && s.anchorNode, ao = s && s.anchorOffset, fo = s && s.focusNode, ff = s && s.focusOffset, moved = false;
  Array.prototype.slice.call(ed.childNodes).forEach(function(n){
    var blk = n.nodeType === 1 && /^(P|DIV|H[1-6]|UL|OL|TABLE|BLOCKQUOTE|PRE|HR)$/.test(n.tagName);
    if(blk || (n.nodeType === 3 && !n.nodeValue.trim())){ cur = null; return; }
    if(!cur){ cur = D.createElement('p'); ed.insertBefore(cur, n); } cur.appendChild(n); moved = true;
  });
  if(moved && an && ed.contains(an) && fo && ed.contains(fo)){ try { s.setBaseAndExtent(an, ao, fo, ff); } catch(e){} }
  return Array.prototype.filter.call(ed.children, function(c){ return !c.classList.contains('trk-del'); });
}
function sig(e){ return e.tagName + '|' + e.textContent.replace(/\s+/g, ' ').trim(); }
function stripEl(e){ var c = e.cloneNode(true); c.removeAttribute('data-trk'); c.querySelectorAll('[data-trk]').forEach(function(x){ x.removeAttribute('data-trk'); }); return c.outerHTML; }
function snapBase(){ return topBlocks().map(function(e){ return { s: sig(e), h: stripEl(e) }; }); }
function diffOps(){
  var B = R.tracking, C = topBlocks(), n = B.length, m = C.length, cs = C.map(sig), i, j;
  var T = new Uint16Array((n + 1) * (m + 1)), W = m + 1;
  for(i = n - 1; i >= 0; i--) for(j = m - 1; j >= 0; j--) T[i * W + j] = B[i].s === cs[j] ? T[(i + 1) * W + j + 1] + 1 : Math.max(T[(i + 1) * W + j], T[i * W + j + 1]);
  var ops = [], dels = [], inss = [], eq = []; i = 0; j = 0;
  function flushGrp(anchor){
    var k = Math.min(dels.length, inss.length), q;
    for(q = 0; q < k; q++){ ops.push({ t: 'rep', bi: dels[q], ci: inss[q] }); eq[inss[q]] = dels[q]; }
    for(q = k; q < dels.length; q++) ops.push({ t: 'del', bi: dels[q], anchor: anchor });
    for(q = k; q < inss.length; q++) ops.push({ t: 'ins', ci: inss[q] });
    dels = []; inss = [];
  }
  while(i < n || j < m){
    if(i < n && j < m && B[i].s === cs[j]){ flushGrp(j); eq[j] = i; i++; j++; }
    else if(j < m && (i >= n || T[i * W + j + 1] >= T[(i + 1) * W + j])){ inss.push(j); j++; }
    else { dels.push(i); i++; }
  }
  flushGrp(m);
  return { ops: ops, C: C, eq: eq };
}
function decorate(){
  if(!R.tracking) return;
  ed.querySelectorAll('.trk-del').forEach(function(x){ x.remove(); }); ed.querySelectorAll('[data-trk]').forEach(function(x){ x.removeAttribute('data-trk'); });
  var d = diffOps(), C = d.C;
  function ghost(h, before){ var gh = D.createElement('div'); gh.className = 'trk-del'; gh.setAttribute('contenteditable', 'false'); gh.innerHTML = h; if(before) ed.insertBefore(gh, before); else ed.appendChild(gh); }
  d.ops.forEach(function(o){
    if(o.t === 'ins') C[o.ci].setAttribute('data-trk', 'ins');
    else if(o.t === 'rep'){ ghost(R.tracking[o.bi].h, C[o.ci]); C[o.ci].setAttribute('data-trk', 'ins'); }
    else ghost(R.tracking[o.bi].h, C[o.anchor] || null);
  });
  return d.ops;
}
function pendingCount(){ if(!R.tracking) return 0; var d = diffOps(); return d.ops.length; }
function trackToggle(){
  if(R.tracking){
    if(pendingCount()){ toast('יש שינויים ממתינים – קבל או דחה אותם לפני כיבוי המעקב'); return; }
    R.tracking = null; ed.querySelectorAll('.trk-del').forEach(function(x){ x.remove(); }); toast('מעקב שינויים כבוי'); return;
  }
  R.tracking = snapBase(); toast('מעקב שינויים פעיל – הוספות ומחיקות של פסקאות יסומנו');
}
var trkT = null;
function trkSchedule(){ if(!R.tracking) return; clearTimeout(trkT); trkT = setTimeout(function(){ decorate(); }, 900); }
function changesDialog(startAt){
  if(!R.tracking) return toast('הפעל קודם "עקוב אחר שינויים"');
  var close = dlg('שינויים במסמך', function(body){ body._list = $('div', 'rb-list'); body.appendChild(body._list); paint(body._list); }, false);
  function wordDiff(a, b){
    var x = a.split(/(\s+)/), y = b.split(/(\s+)/), n = x.length, m = y.length, T = [], i, j, out = '';
    if(n * m > 40000) return '<del>' + esc(a) + '</del> <ins>' + esc(b) + '</ins>';
    for(i = 0; i <= n; i++) T.push(new Array(m + 1).fill(0));
    for(i = n - 1; i >= 0; i--) for(j = m - 1; j >= 0; j--) T[i][j] = x[i] === y[j] ? T[i + 1][j + 1] + 1 : Math.max(T[i + 1][j], T[i][j + 1]);
    i = 0; j = 0; while(i < n || j < m){ if(i < n && j < m && x[i] === y[j]){ out += esc(x[i]); i++; j++; } else if(j < m && (i >= n || T[i][j + 1] >= T[i + 1][j])){ out += '<ins>' + esc(y[j]) + '</ins>'; j++; } else { out += '<del>' + esc(x[i]) + '</del>'; i++; } }
    return out;
  }
  function paint(list){
    list.innerHTML = ''; var d = diffOps(), ops = d.ops, C = d.C;
    if(!ops.length){ list.appendChild($('div', 'ne-chint', 'אין שינויים ממתינים')); return; }
    var all = $('div', 'rb-li'), ab = $('div', 'a'); [['קבל הכל', acceptAll], ['דחה הכל', rejectAll]].forEach(function(x){ var b = $('button', '', x[0]); b.type = 'button'; b.onclick = x[1]; ab.appendChild(b); }); all.appendChild(ab); list.appendChild(all);
    ops.forEach(function(o){
      var li = $('div', 'rb-li'), tx = function(h){ var t = D.createElement('div'); t.innerHTML = h; return t.textContent; };
      li.innerHTML = '<b>' + (o.t === 'ins' ? 'הוספה' : o.t === 'del' ? 'מחיקה' : 'שינוי') + '</b><div>' +
        (o.t === 'ins' ? '<ins>' + esc(C[o.ci].textContent.slice(0, 160)) + '</ins>' : o.t === 'del' ? '<del>' + esc(tx(R.tracking[o.bi].h).slice(0, 160)) + '</del>' : wordDiff(tx(R.tracking[o.bi].h).slice(0, 300), C[o.ci].textContent.slice(0, 300))) + '</div>';
      var a = $('div', 'a'); [['קבל', function(){ accept(o, d); paint(list); }], ['דחה', function(){ reject(o, C); paint(list); }], ['עבור', function(){ close(); var t = C[o.ci != null ? o.ci : o.anchor] || ed.lastElementChild; if(t) t.scrollIntoView({ block: 'center' }); }]].forEach(function(x){ var b = $('button', '', x[0]); b.type = 'button'; b.onclick = x[1]; a.appendChild(b); });
      li.appendChild(a); list.appendChild(li);
    });
  }
  function accept(o, d){
    var B = R.tracking, C = d.C;
    if(o.t === 'ins'){ var pos = 0; for(var k = o.ci - 1; k >= 0; k--) if(d.eq[k] != null){ pos = d.eq[k] + 1; break; } B.splice(pos, 0, { s: sig(C[o.ci]), h: stripEl(C[o.ci]) }); }
    else if(o.t === 'del') B.splice(o.bi, 1);
    else B[o.bi] = { s: sig(C[o.ci]), h: stripEl(C[o.ci]) };
    decorate(); A.changed();
  }
  function reject(o, C){
    var B = R.tracking;
    function mk(h){ var t = D.createElement('div'); t.innerHTML = h; return t.firstElementChild; }
    if(o.t === 'ins') C[o.ci].remove();
    else if(o.t === 'del') ed.insertBefore(mk(B[o.bi].h), C[o.anchor] || null);
    else C[o.ci].replaceWith(mk(B[o.bi].h));
    decorate(); A.changed();
  }
  function acceptAll(){ R.tracking = snapBase(); decorate(); A.changed(); paint(body0()); }
  function rejectAll(){ ed.innerHTML = R.tracking.map(function(b){ return b.h; }).join(''); decorate(); A.changed(); paint(body0()); }
  function body0(){ return D.querySelector('.ne-cfg .rb-list'); }
}
function gotoChange(dir){
  if(!R.tracking) return toast('הפעל קודם "עקוב אחר שינויים"');
  decorate(); var els = Array.prototype.slice.call(ed.querySelectorAll('[data-trk],.trk-del')); if(!els.length) return toast('אין שינויים');
  var y = ed.getBoundingClientRect().top + 0, best = null, mid = g.innerHeight / 3;
  els = els.sort(function(a, b){ return a.getBoundingClientRect().top - b.getBoundingClientRect().top; });
  if(dir > 0) best = els.filter(function(e){ return e.getBoundingClientRect().top > mid + 20; })[0] || els[0]; else best = els.filter(function(e){ return e.getBoundingClientRect().top < mid - 20; }).pop() || els[els.length - 1];
  best.scrollIntoView({ block: 'center' });
}
function reviewPanel(P){
  P.appendChild(row('abc✓', 'בדיקת איות', function(){ ed.spellcheck = !ed.spellcheck; ed.blur(); ed.focus(); }, { sw: function(){ return ed.spellcheck; } }));
  P.appendChild(row('🌐', 'הגהה ושפה', langDialog, { sub: true }));
  P.appendChild(row('🔊', 'קרא בקול רם', function(){ act('read'); }));
  P.appendChild(row('123', 'ספירת מילים', stats, { sub: true }));
  P.appendChild(row('💬', 'הערה חדשה', function(){ commentDialog(); }));
  P.appendChild(row('📋', 'כל ההערות', commentsList, { sub: true }));
  P.appendChild(row('✎', 'עקוב אחר שינויים', function(){ trackToggle(); decorate(); }, { sw: function(){ return !!R.tracking; } }));
  P.appendChild(sub('👁', 'הצג לשם סקירה', function(b, close){
    [['all', 'כל הסימונים'], ['simple', 'סימון פשוט'], ['none', 'ללא סימון'], ['orig', 'מקור']].forEach(function(o){ b.appendChild(row(R.show === o[0] ? '✓' : '', o[1], function(){ R.show = o[0]; ['all', 'simple', 'none', 'orig'].forEach(function(k){ root.classList.toggle('trk-' + k, k === o[0]); }); close(); })); });
  }));
  P.appendChild(row('✓', 'קבל / דחה שינויים…', function(){ changesDialog(); }, { sub: true }));
  P.appendChild(grp([['⟵', 'השינוי הקודם', function(){ gotoChange(-1); }], ['⟶', 'השינוי הבא', function(){ gotoChange(1); }]]));
}

/* ---- view ---- */
function outline(){
  var hs = ed.querySelectorAll('h1,h2,h3,h4');
  dlg('כותרות', function(body){
    if(!hs.length){ body.appendChild($('div', 'ne-chint', 'אין כותרות במסמך. סגנון "כותרת 1/2/3" נמצא בלשונית בית › סגנונות')); return; }
    var l = $('div', 'rb-list'); body.appendChild(l);
    hs.forEach(function(h){ var li = $('div', 'rb-li', esc(h.textContent.trim() || '(ללא טקסט)')); li.style.paddingInlineStart = (parseInt(h.tagName[1], 10) - 1) * 18 + 4 + 'px'; li.style.fontWeight = h.tagName === 'H1' ? '700' : '400'; li.onclick = function(){ li.closest('.ne-cfg').remove(); h.scrollIntoView({ block: 'start' }); var r = D.createRange(); r.selectNodeContents(h); r.collapse(true); var s = g.getSelection(); s.removeAllRanges(); s.addRange(r); }; l.appendChild(li); });
  }, false);
}
function zoom(f){
  if(root.classList.contains('page')) A.pageZoom(f);
  else { var fs = Math.max(11, Math.min(44, (parseFloat(ed.style.fontSize) || 18) * f)); ed.style.fontSize = fs + 'px'; try { localStorage.setItem('neDocFs', String(fs)); } catch(_){} }
}
function viewPanel(P){
  P.appendChild(row('📱', 'תצוגה ניידת', function(){ act('view:phone'); setTimeout(refresh, 500); }, { sw: function(){ return !root.classList.contains('page'); } }));
  P.appendChild(row('📄', 'תצוגת הדפסה', function(){ act('view:page'); setTimeout(refresh, 500); }, { sw: function(){ return root.classList.contains('page'); } }));
  P.appendChild(row('☰', 'כותרות', outline));
  P.appendChild(row('＋', 'הגדלה', function(){ zoom(1.2); }));
  P.appendChild(row('－', 'הקטנה', function(){ zoom(0.83); }));
}

/* ---- settings ---- */
function settingsDialog(){
  dlg('הגדרות עורך', function(body){
    body._f = field(body, 'גופן ברירת מחדל', sel(FONTS.map(function(f){ return [f, f]; }), R.meta.defFont));
    body._s = field(body, 'גודל ברירת מחדל (נק׳)', sel([10, 11, 12, 13, 14, 16].map(function(z){ return [z, z]; }), R.meta.defSize));
    body._sp = field(body, 'בדיקת איות', sel([['1', 'פעילה'], ['0', 'כבויה']], ed.spellcheck ? '1' : '0'));
    body._a = field(body, 'שם מחבר להערות ולשינויים', input('text', R.meta.author));
  }, 'שמור', function(body){
    R.meta.defFont = body._f.value; R.meta.defSize = parseInt(body._s.value, 10); ed.spellcheck = body._sp.value === '1'; R.meta.author = body._a.value.trim() || 'אני';
    try { localStorage.setItem('neDocSet', JSON.stringify({ f: R.meta.defFont, s: R.meta.defSize, sp: ed.spellcheck, a: R.meta.author })); } catch(_){}
    applyMeta(); A.changed();
  });
}

/* ---------------- frame: strip + tab list + panel ---------------- */
var TABS = [['home', 'בית', homePanel], ['insert', 'הוספה', insertPanel], ['draw', 'ציור', drawPanel], ['layout', 'פריסה', layoutPanel], ['review', 'סקירה', reviewPanel], ['view', 'תצוגה', viewPanel]];
function tabName(k){ return TABS.filter(function(t){ return t[0] === k; })[0][1]; }
function build(P, k){
  upd = []; P.innerHTML = '';
  try { TABS.filter(function(t){ return t[0] === k; })[0][2](P); upd.forEach(function(u){ try { u(); } catch(_){} }); }
  catch(e){ var m = 'שגיאה בתפריט: ' + (e && e.message ? e.message : e); P.innerHTML = ''; var x = $('div', 'rb-r', esc(m)); x.style.color = '#c00'; P.appendChild(x); try { A.toast(m); } catch(_){} }
}
function refresh(){ if(R.open) build(panel, R.tab); }
function setOpen(o){ R.open = o; var vh = (root && root.clientHeight) || g.innerHeight || 600; panel.style.maxHeight = Math.max(160, Math.min(340, Math.round(vh * 0.42))) + 'px'; panel.classList.toggle('hide', !o); toggleB.textContent = o ? '▾' : '▴'; if(o) build(panel, R.tab); }
var toggleB;
function mount(api){
  if(R.mounted) return; R.mounted = true; A = api; ed = A.ed; root = A.root;
  try { D.execCommand('defaultParagraphSeparator', false, 'p'); } catch(_){}
  try { var sv = JSON.parse(localStorage.getItem('neDocSet') || 'null'); if(sv){ R.meta.defFont = sv.f || R.meta.defFont; R.meta.defSize = sv.s || 12; R.meta.author = sv.a || R.meta.author; ed.spellcheck = sv.sp !== false; } } catch(_){}
  var old = root.querySelector('.ne-bar'); old.querySelector('.ne-row:not(.ne-pal)').classList.add('hide'); old.querySelector('.ne-pal').classList.add('hide');
  var rb = $('div', 'rb'); panel = $('div', 'rb-panel hide'); strip = $('div', 'rb-strip'); rb.appendChild(panel); rb.appendChild(strip); old.appendChild(rb);
  toggleB = mkBtn('▴', 'הצג / הסתר תפריט', function(){ setOpen(!R.open); });
  tabBtn = $('button', 'rb-b rb-tab'); tabBtn.type = 'button'; tabBtn.innerHTML = '<span>' + tabName(R.tab) + '</span><span>⌃⌄</span>';
  tabBtn.addEventListener('pointerdown', function(e){ e.preventDefault(); });
  tabBtn.addEventListener('click', function(e){
    e.preventDefault(); var ex = strip.querySelector('.rb-tabs'); if(ex){ ex.remove(); return; }
    var l = $('div', 'rb-tabs'); TABS.forEach(function(t){ var d = $('div', t[0] === R.tab ? 'cur' : '', t[1]); d.addEventListener('pointerdown', function(ev){ ev.preventDefault(); }); d.onclick = function(){ R.tab = t[0]; tabBtn.firstChild.textContent = t[1]; l.remove(); setOpen(true); }; l.appendChild(d); });
    strip.style.position = 'relative'; strip.appendChild(l);
  });
  strip.appendChild(tabBtn);
  strip.appendChild($('span', 'sp'));
  strip.appendChild(mkBtn('💡', 'מה תרצה לעשות?', cmdSearch));
  strip.appendChild(mkBtn('↷', 'שחזור', function(){ A.cmd('redo'); }));
  strip.appendChild(mkBtn('↶', 'ביטול', function(){ A.cmd('undo'); }));
  strip.appendChild(toggleB);
  /* harvest the command list for the search box */
  R.collect = true; R.reg = []; TABS.forEach(function(t){ t[2]($('div')); }); R.collect = false; upd = [];
  D.addEventListener('selectionchange', function(){ if(R.open && ed.contains((g.getSelection() || {}).anchorNode)){ upd.forEach(function(u){ try { u(); } catch(e){} }); } });
  ed.addEventListener('input', function(){
    ed.querySelectorAll('font[size="7"]').forEach(function(f){ f.removeAttribute('size'); f.style.fontSize = (R.pendingPx || 16) + 'px'; });
    trkSchedule();
  });
  ed.addEventListener('click', function(e){
    var t = e.target && e.target.closest ? e.target : null; if(!t) return;
    var n = t.closest('sup.fn,sup.en'); if(n){ e.preventDefault(); noteDialog(n.classList.contains('fn') ? 'fn' : 'en', n); return; }
    var c = t.closest('span.cm'); if(c){ e.preventDefault(); commentDialog(c); }
  });
  applyMeta();
}
function cmdSearch(){
  dlg('מה תרצה לעשות?', function(body){
    var q = input('text', ''); q.placeholder = 'חפש פקודה…'; body.appendChild(q); var l = $('div', 'rb-list'); body.appendChild(l);
    function paint(){ l.innerHTML = ''; var v = q.value.trim().toLowerCase(); R.reg.filter(function(c){ return !v || c.l.toLowerCase().indexOf(v) >= 0; }).slice(0, 40).forEach(function(c){ var li = $('div', 'rb-li', esc(c.l)); li.onclick = function(){ li.closest('.ne-cfg').remove(); A.restoreSel(); c.f(li); }; l.appendChild(li); }); }
    q.oninput = paint; paint();
  }, false);
}

g.DocRibbon = {
  mount: mount,
  getMeta: function(){ return JSON.parse(JSON.stringify(R.meta)); },
  setMeta: function(m){ var d = defMeta(); m = m || {}; Object.keys(m).forEach(function(k){ d[k] = m[k]; }); d.defFont = R.meta.defFont || d.defFont; d.defSize = R.meta.defSize || d.defSize; d.author = R.meta.author || d.author; R.meta = d; if(R.mounted) applyMeta(); },
  afterLoad: function(){ renumber(); R.tracking = null; },
  /* the editor's own HTML for the autosave / notes (no review markup) */
  cleanHtml: function(h){
    if(!R.tracking) return h;
    var c = D.createElement('div'); c.innerHTML = h; c.querySelectorAll('.trk-del').forEach(function(x){ x.remove(); }); c.querySelectorAll('[data-trk]').forEach(function(x){ x.removeAttribute('data-trk'); }); return c.innerHTML;
  },
  /* HTML handed to the docx converter: review markup is kept so it becomes real tracked changes */
  htmlForSave: function(){ renumber(); if(R.tracking){ decorate(); return ed.innerHTML; } return A.getHtml(); },
  outline: outline, settings: settingsDialog, newComment: function(){ commentDialog(); }, changes: function(){ changesDialog(); },
  openTab: function(k){ R.tab = k; if(tabBtn) tabBtn.firstChild.textContent = tabName(k); setOpen(true); },
  zoom: zoom, wordCount: stats, photo: function(url, enhance){
    var im = new Image();
    im.onload = function(){
      var k = Math.min(1, 1280 / Math.max(im.naturalWidth, im.naturalHeight)), c = D.createElement('canvas'); c.width = Math.round(im.naturalWidth * k); c.height = Math.round(im.naturalHeight * k);
      var x = c.getContext('2d'); if(enhance) x.filter = 'grayscale(1) contrast(1.7) brightness(1.12)'; x.drawImage(im, 0, 0, c.width, c.height);
      A.putImage(c.toDataURL('image/jpeg', 0.8));
    };
    im.onerror = function(){ toast('התמונה לא נטענה'); }; im.src = url;
  }
};
})(window);
