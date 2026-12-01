/*
 * Окно «Оприходование» (позиции с количеством, сроком годности, грузовой единицей и типом).
 * Когда окно открылось, в каждой строке:
 *  - «Грузовая единица» ставится на латинскую A, «Тип» — на EURO (работает и на немецком, и на русском сайте);
 *  - количество = сколько раз товар отсканировали в этой партии (по артикулу строки): число вписывается в поле,
 *    потом одно нажатие на пустое место страницы, чтобы сайт сам сохранил цифру; если не вышло — кнопки «+» / «−».
 * Срок годности (MHD) и остальные кнопки (Разделить, Ввод и т.д.) НЕ трогаются.
 * Каждая строка обрабатывается один раз: что человек поменял потом, не перезаписывается.
 * Пока идёт автоприём (ИИ), скрипт ничего не делает.
 */
(function(){
  if (window.__cgReceipt) return;
  window.__cgReceipt = true;
  // пока идёт «Автоматика заказов» (окно приложения «Оприходование»), скрипт ничего не делает: палетами управляет приложение

  function norm(s){ return String(s == null ? '' : s).replace(/[\u00AD\u200B\u00A0]/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase(); }
  function txt(e){ try { return norm(e.innerText || e.textContent || e.value || ''); } catch (x) { return ''; } }
  function vis(e){
    try {
      var r = e.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) return false;
      var cs = getComputedStyle(e);
      return cs.visibility !== 'hidden' && cs.display !== 'none';
    } catch (x) { return false; }
  }
  function all(sel, root){ try { return [].slice.call((root || document).querySelectorAll(sel)); } catch (x) { return []; } }
  function fire(el, types){ types.forEach(function(t){ try { el.dispatchEvent(new Event(t, { bubbles: true })); } catch (x) {} }); }

  var RX_ART = /^(артикул|artikel)$/;
  var RX_QTY = /^(количество|menge)$/;
  var RX_UNIT = /^(грузовая единица|ladeeinheit|lagereinheit|ladungsträger|ladungstraeger)$/;
  var RX_TYPE = /^(тип|typ)$/;
  var INPUT = 'input:not([type=checkbox]):not([type=radio]):not([type=hidden]):not([type=button]):not([type=submit]),textarea';

  function nextAfter(lab, selector, root){
    var l = all(selector, root);
    for (var i = 0; i < l.length; i++) {
      var e = l[i];
      if (e !== lab && (lab.compareDocumentPosition(e) & 4)) return e;
    }
    return null;
  }
  function labelEl(rx, root){
    var c = all('label,div,span,td,th,dt,p,b,strong,h5,h6', root).filter(function(e){
      if (!vis(e)) return false;
      var t = txt(e);
      if (!t || t.length > 60 || !rx.test(t)) return false;
      for (var i = 0; i < e.children.length; i++) if (rx.test(txt(e.children[i]))) return false;
      return true;
    });
    return c.length ? c[0] : null;
  }
  function rowOfLabel(lab){
    var a = lab, last = lab;
    while (a.parentElement && a.parentElement !== document.body) {
      var n = 0;
      all('*', a.parentElement).forEach(function(e){ if (RX_ART.test(txt(e)) && e.children.length === 0) n++; });
      if (n > 1) break;
      a = a.parentElement; last = a;
    }
    return last;
  }
  function collectRows(){
    var labs = all('label,div,span,td,th,b,strong,p').filter(function(e){ return vis(e) && e.children.length === 0 && RX_ART.test(txt(e)); });
    var rows = [];
    labs.forEach(function(l){
      var el = rowOfLabel(l);
      var m = /(?:артикул|artikel)\s*:?\s*([A-Za-z0-9._\-]+)/i.exec(el.innerText || '');
      var unitLab = labelEl(RX_UNIT, el), typeLab = labelEl(RX_TYPE, el), qtyLab = labelEl(RX_QTY, el);
      var qty = qtyLab ? nextAfter(qtyLab, INPUT, el) : null;
      rows.push({
        el: el, article: m ? m[1] : '', text: txt(el),
        qty: qty,
        unit: unitLab ? nextAfter(unitLab, 'select', el) : null,
        type: typeLab ? nextAfter(typeLab, 'select', el) : null
      });
    });
    return rows;
  }

  function pickOption(sel, rx){
    var opts = [].slice.call(sel.options || []);
    for (var i = 0; i < opts.length; i++) {
      var t = norm(opts[i].text);
      if (t && rx.test(t)) return opts[i];
    }
    return null;
  }
  function setSelect(sel, opt){
    if (sel.value === opt.value) return;
    window.__wmsAllowFocus = true;
    sel.value = opt.value;
    fire(sel, ['input', 'change']);
    setTimeout(function(){ window.__wmsAllowFocus = false; }, 500);
  }

  // одно нажатие на пустое место страницы: поле теряет фокус, сайт сохраняет число
  function tapEmpty(){
    var el = document.getElementById('page-wrapper') || document.body;
    ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'].forEach(function(t){
      try {
        el.dispatchEvent(/^pointer/.test(t)
          ? new PointerEvent(t, { bubbles: true, cancelable: true, pointerType: 'touch', isPrimary: true, view: window })
          : new MouseEvent(t, { bubbles: true, cancelable: true, view: window, button: 0 }));
      } catch (x) {}
    });
  }
  function typeQty(inp, v){
    window.__wmsAllowFocus = true;
    try { inp.focus(); } catch (x) {}
    try { Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(inp, String(v)); } catch (x) { inp.value = String(v); }
    fire(inp, ['input', 'change', 'keyup']);
    try { inp.blur(); } catch (x) {}
    fire(inp, ['blur']);
    tapEmpty();
    setTimeout(function(){ window.__wmsAllowFocus = false; }, 700);
  }
  function qtyButtons(inp){
    var box = inp.parentElement, plus = null, minus = null;
    for (var up = 0; up < 3 && box && !(plus && minus); up++, box = box.parentElement) {
      all('button,a.btn,[role=button]', box).forEach(function(b){
        var t = txt(b);
        if (!plus && /^\+$/.test(t)) plus = b;
        if (!minus && /^[\u2212\u2013\u2014-]$/.test(t)) minus = b;
      });
    }
    return { plus: plus, minus: minus };
  }
  function qtyOf(inp){ var n = parseInt(String(inp.value).replace(/[^\d\-]/g, ''), 10); return isNaN(n) ? 0 : n; }
  function setQty(inp, target){
    if (qtyOf(inp) === target) return;
    typeQty(inp, target);
    // проверка: сайт мог вернуть прежнее число — тогда нажимаем «+» / «−» нужное число раз
    setTimeout(function(){
      var cur = qtyOf(inp);
      if (cur === target) return;
      var b = qtyButtons(inp), step = cur < target ? b.plus : b.minus, n = Math.abs(target - cur);
      if (!step || n > 200) return;
      var i = 0;
      (function go(){
        if (i++ >= n) { setTimeout(tapEmpty, 150); return; }
        try { step.click(); } catch (x) {}
        setTimeout(go, 90);
      })();
    }, 700);
  }

  var counts = [];
  function loadCounts(){
    try { counts = JSON.parse(window.WmsBridge.scanCounts()) || []; } catch (x) { counts = []; }
  }
  function entryFor(row){
    var a = norm(row.article);
    if (a) {
      for (var i = 0; i < counts.length; i++) if (norm(counts[i].article) === a) return counts[i];
    }
    // запасной вариант: название найденного товара есть в тексте строки (только если такой один)
    var hit = null, n = 0;
    counts.forEach(function(c){
      var nm = norm(c.name).slice(0, 30);
      if (nm.length >= 6 && row.text.indexOf(nm) >= 0) { hit = c; n++; }
    });
    return n === 1 ? hit : null;
  }

  var done = new WeakMap();   // строка -> число попыток
  function tick(){
    try {
      if (document.visibilityState === 'hidden') return;
      if (window.__cgRecvActive) return;
      if (!document.querySelector('select')) return;
      try { if (window.WmsBridge.autoRunning && window.WmsBridge.autoRunning()) return; } catch (x) {}
      var rows = collectRows();
      if (!rows.length) return;
      var win = rows.filter(function(r){ return r.unit; });
      if (!win.length) return;        // это не окно «Оприходование»
      loadCounts();
      var seen = {};
      rows.forEach(function(r){
        var key = norm(r.article);
        var first = !key || !seen[key];
        if (key) seen[key] = 1;
        var tries = done.get(r.el) || 0;
        if (tries === -1) return;
        var ok = true;
        if (r.unit) {
          var uo = pickOption(r.unit, /^a$|^\u0430$/);   // латинская A (запасной вариант — кириллическая)
          if (uo) setSelect(r.unit, uo); else ok = false;
        }
        if (r.type) {
          var to = pickOption(r.type, /^(euro|евро)$/);
          if (to) setSelect(r.type, to); else ok = false;
        }
        if (first && r.qty) {
          var e = entryFor(r);
          if (e && e.count > 0) setQty(r.qty, e.count);
        }
        // списки могут подгружаться с задержкой: пробуем ещё до 15 раз, потом оставляем строку
        if (ok || tries >= 15) done.set(r.el, -1); else done.set(r.el, tries + 1);
      });
    } catch (x) {}
  }
  setInterval(tick, 900);
})();
