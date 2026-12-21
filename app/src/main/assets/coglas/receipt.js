/*
 * Окно «Оприходование» (позиции с количеством, сроком годности, грузовой единицей и типом).
 * Когда окно открылось, в каждой строке:
 *  - сначала «Грузовая единица» ставится на A («A (neu)»), затем «Тип» — на EURO (работает и на немецком, и на русском сайте);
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

  var done = new WeakMap();   // строка -> состояние
  var RX_A = /^[a\u0430](\s*\(.*\))?$/;   // «A» или «A (neu)»
  var RX_EURO = /^(euro|евро)$/;
  function selText(s){ var o = s.options && s.options[s.selectedIndex]; return o ? norm(o.text) : ''; }

  // Как человек: сначала «Ladeeinheit» = A, после ответа сайта «Typ» = EURO. true — выбрали что-то в этой строке.
  function pickStep(r, st){
    if (st.ready) return false;
    var now = Date.now();
    if (now - st.at < 1200) return true;          // ждём, пока сайт обновит строку
    if (st.tries > 8 || !r.unit) { st.ready = true; return false; }
    if (!RX_A.test(selText(r.unit))) {
      var uo = pickOption(r.unit, RX_A);
      st.tries++; st.at = now;
      if (uo) setSelect(r.unit, uo);
      return true;
    }
    if (!r.type) { st.ready = true; return false; }
    if (RX_EURO.test(selText(r.type))) {
      // проверяем дважды: сайт может сбросить «Typ» после выбора A
      if (++st.ok >= 2) { st.ready = true; return false; }
      st.at = now;
      return true;
    }
    st.ok = 0; st.tries++; st.at = now;
    var to = pickOption(r.type, RX_EURO);
    if (to && !r.type.disabled) setSelect(r.type, to);
    return true;
  }

  function tick(){
    try {
      if (document.visibilityState === 'hidden') return;
      if (window.__cgRecvActive) return;
      try { if (window.WmsBridge.autoRunning && window.WmsBridge.autoRunning()) return; } catch (x) {}
      if (openManual()) return;
      if (!document.querySelector('select')) return;
      var rows = collectRows();
      if (!rows.some(function(r){ return r.unit; })) return;   // это не окно «Оприходование»
      loadCounts();
      var perArticle = {};
      rows.forEach(function(r){ var k = norm(r.article); perArticle[k] = (perArticle[k] || 0) + 1; });
      var busyRow = false;
      rows.forEach(function(r){
        var st = done.get(r.el);
        if (!st) {
          st = { at: 0, tries: 0, ok: 0, ready: false };
          done.set(r.el, st);
          // разделённые строки не трогаем: общее количество в одну из них не вписываем
          if (r.qty && perArticle[norm(r.article)] === 1) {
            var e = entryFor(r);
            if (e && e.count > 0) setQty(r.qty, e.count);
          }
        }
        if (!busyRow) busyRow = pickStep(r, st);   // по одной строке за раз
      });
    } catch (x) {}
  }

  /* После того как человек сам нажал «Lieferschein hinzufügen», на странице накладной
   * отмечаем все позиции
   * и нажимаем «Manuelle Vereinnahmung (Pos) offener Menge». */
  var KEY = '__cgOpenManual';
  var RX_SUBMIT = /^добавить (товарн\S*\s+)?накладн\S*$|^lieferschein (hinzufügen|anlegen|erstellen)$/;
  var RX_CANCEL = /^отмена$|^abbrechen$/;
  var RX_POS = /^manuelle vereinnahmung\s*\(\s*pos|^ручное оприходование\s*\(\s*поз/;

  function buttons(){
    return all('button,a.btn,[role=button],input[type=submit]').filter(function(b){
      return vis(b) && !b.disabled && !b.classList.contains('disabled') && !/dropdown-toggle/.test(String(b.className));
    });
  }
  function findBtn(rx){ return buttons().filter(function(b){ return rx.test(txt(b)); })[0] || null; }
  function pending(){ try { return JSON.parse(sessionStorage.getItem(KEY)); } catch (x) { return null; } }
  function setPending(v){ try { if (v) sessionStorage.setItem(KEY, JSON.stringify(v)); else sessionStorage.removeItem(KEY); } catch (x) {} }

  document.addEventListener('click', function(ev){
    if (!ev.isTrusted) return;   // нажатия самой автоматики приложения не считаются
    var b = ev.target && ev.target.closest && ev.target.closest('button,a.btn,[role=button],input[type=submit]');
    if (!b) return;
    // на списке накладных есть кнопка с тем же названием: считаем только форму, где рядом есть «Abbrechen»
    if (RX_SUBMIT.test(txt(b)) && findBtn(RX_CANCEL)) setPending({ at: Date.now(), seen: 0 });
    else if (pending()) setPending(null);   // человек нажал что-то другое — не вмешиваемся
  }, true);

  function openManual(){
    var p = pending();
    if (!p) return false;
    if (Date.now() - p.at > 30000) { setPending(null); return false; }
    if (findBtn(RX_SUBMIT) && findBtn(RX_CANCEL)) return true;   // форма ещё открыта
    if (++p.seen < 2) { setPending(p); return true; }            // даём странице догрузиться
    var text = norm(document.body.innerText || document.body.textContent);
    var sel = /(\d+)\s*(ausgewählt|выбрано)/.exec(text);
    var sum = /(?:von|из)\s*(\d+)\s*(?:ergebnis|результат)/.exec(text);
    var selected = sel ? +sel[1] : 0, total = sum ? +sum[1] : 0;
    var all50 = findBtn(/^alle auswählen auf aktueller seite|^выбрать все на (этой|текущей) странице/);
    // 1) позиций больше, чем показано: включаем «50»
    if (!p.big && total > 10 && selected < total) {
      var b50 = all('button,a,li,span').filter(function(e){ return vis(e) && e.children.length === 0 && txt(e) === '50'; })[0];
      p.big = 1; setPending(p);
      if (b50) { b50.click(); return true; }
    }
    // 2) отмечаем все позиции
    if (!p.picked && all50 && (!total || selected < total)) {
      p.picked = 1; p.seen = 1; setPending(p);
      all50.click();
      return true;
    }
    // 3) «Manuelle Vereinnahmung (Pos) offener Menge»; отмечено не всё (больше 50) — не нажимаем, выбор за человеком
    var btn = findBtn(RX_POS);
    if (!btn || (sel && !selected)) { setPending(p); return true; }
    setPending(null);
    if (total && selected < total) return true;
    btn.click();
    return true;
  }

  setInterval(tick, 900);
})();
