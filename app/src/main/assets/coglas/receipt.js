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
    var l = all(selector, root).filter(function(e){ return e !== lab && (lab.compareDocumentPosition(e) & 4); });
    // на широком экране в разметке может быть скрытая копия списка: берём видимый
    if (selector === 'select') { var v = l.filter(vis); if (v.length) return v[0]; }
    return l[0] || null;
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

  // Человек сам поменял список или количество в этой строке — дальше её не трогаем.
  var touched = new WeakMap();
  var touchedAt = 0, asking = null, unconfirmed = null;

  // Своё количество вместо числа сканов — только после подтверждения.
  function closeAsk(){ if (asking) { asking.remove(); asking = null; } }
  function ask(r, st){
    var auto = st.count, mine = qtyOf(r.qty);
    closeAsk();
    var box = document.createElement('div');
    box.id = '__cgAsk';
    box.style.cssText = 'position:fixed;left:0;top:0;right:0;bottom:0;background:rgba(0,0,0,.55);z-index:2147483647;display:flex;align-items:center;justify-content:center';
    var card = document.createElement('div');
    card.style.cssText = 'background:#fff;color:#111;border-radius:14px;padding:20px;width:80%;max-width:340px;font-size:18px;text-align:center';
    var text = document.createElement('div');
    text.textContent = 'Отсканировано: ' + auto + '. Изменить количество на ' + mine + '?';
    card.appendChild(text);
    [['Да, изменить', true], ['Нет, оставить ' + auto, false]].forEach(function(o){
      var b = document.createElement('button');
      b.type = 'button';
      b.textContent = o[0];
      b.style.cssText = 'display:block;width:100%;margin-top:12px;padding:12px;font-size:17px;border:0;border-radius:8px;color:#fff;background:' + (o[1] ? '#0099d0' : '#667');
      b.onclick = function(ev){
        ev.preventDefault(); ev.stopPropagation();
        closeAsk(); unconfirmed = null;
        if (o[1]) { st.okQty = mine; return; }
        var q = qtyButtons(r.qty);
        [r.qty, q.plus, q.minus].forEach(function(el){ if (el) touched.delete(el); });
        st.okQty = undefined; st.qtyTries = 1; st.qtyAt = Date.now();
        setQty(r.qty, auto);
      };
      card.appendChild(b);
    });
    box.appendChild(card);
    document.body.appendChild(box);
    asking = box;
  }
  // «Verarbeiten» с неподтверждённым количеством не проходит: сначала вопрос
  document.addEventListener('click', function(e){
    if (!e.isTrusted || !unconfirmed || !e.target.closest) return;
    var b = e.target.closest('button,a.btn,[role=button]');
    if (!b || !/verarbeiten|обработать/.test(txt(b))) return;
    var r = unconfirmed.r, st = unconfirmed.st;
    if (!r.el.isConnected || qtyOf(r.qty) === st.count || qtyOf(r.qty) === st.okQty) return;
    e.preventDefault(); e.stopImmediatePropagation();
    ask(r, st);
  }, true);
  ['change', 'input', 'click'].forEach(function(t){
    document.addEventListener(t, function(e){
      if (!e.isTrusted || !e.target || !e.target.closest) return;
      var el = e.target.closest('select,input,button,a.btn');
      if (el && (t !== 'click' || /^([+\u2212\u2013-])$/.test(txt(el)))) { touched.set(el, true); touchedAt = Date.now(); }
    }, true);
  });
  function byHand(el){
    if (!el) return false;
    if (touched.get(el)) return true;
    var b = el.tagName === 'INPUT' ? qtyButtons(el) : {};
    return !!((b.plus && touched.get(b.plus)) || (b.minus && touched.get(b.minus)));
  }

  // Приложение ставит «Ladeeinheit» = A и «Typ» = EURO само. Что человек выбрал в списке сам — то и остаётся:
  // выбор запоминается по накладной и артикулу (а не по элементу страницы: сайт может перерисовать строку и вернуть A).
  var hand = {};              // ключ строки -> { unit: 'b', type: 'karton' }
  var states = {};            // ключ строки -> счётчики попыток
  var absent = 0;             // сколько проверок подряд окна «Оприходование» нет
  function noWindow(){ if (++absent >= 3) { hand = {}; states = {}; done = new WeakMap(); } }
  function setKeys(rows){
    var m = /(?:nummer|номер)\s*:?\s*([a-z0-9][a-z0-9\-\/_.]{4,})/i.exec((document.body && document.body.innerText) || '');
    var doc = m ? m[1] : '', total = {}, seen = {};
    rows.forEach(function(r){ var a = norm(r.article); total[a] = (total[a] || 0) + 1; });
    rows.forEach(function(r){
      var a = norm(r.article); seen[a] = (seen[a] || 0) + 1;
      r.split = total[a] > 1;
      // после «Разделить» строк становится больше — это уже новые строки
      r.key = doc + '|' + a + '#' + seen[a] + '/' + total[a];
    });
    return rows;
  }
  function rowOfSelect(sel){
    var rows = setKeys(collectRows());
    for (var i = 0; i < rows.length; i++) {
      if (rows[i].unit === sel) return { r: rows[i], field: 'unit' };
      if (rows[i].type === sel) return { r: rows[i], field: 'type' };
    }
    return null;
  }
  // пока человек открыл список и выбирает, приложение в эту строку не вмешивается
  var holdUntil = 0;
  ['pointerdown', 'touchstart', 'mousedown', 'focusin'].forEach(function(t){
    document.addEventListener(t, function(e){
      if (e.isTrusted && e.target && e.target.tagName === 'SELECT') holdUntil = Date.now() + 8000;
    }, true);
  });
  ['input', 'change'].forEach(function(t){
    document.addEventListener(t, function(e){
      if (!e.isTrusted || !e.target || e.target.tagName !== 'SELECT') return;
      holdUntil = Date.now() + 1000;
      var hit = rowOfSelect(e.target);
      if (!hit) return;
      var h = hand[hit.r.key] || (hand[hit.r.key] = {});
      h[hit.field] = selText(e.target);
      states[hit.r.key] = null;
    }, true);
  });
  function exact(sel, text){
    var o = [].slice.call(sel.options || []);
    for (var i = 0; i < o.length; i++) if (norm(o[i].text) === text) return o[i];
    return null;
  }
  var RX_PH = /bitte w|выберите|^$/;

  // Сначала «Ladeeinheit», когда сайт откроет «Typ» — тип. true — строка ещё не готова.
  function pickStep(r, st){
    if (!r.unit) return false;
    var now = Date.now();
    if (now < holdUntil) return true;
    if (now - st.at < 1200) return true;          // ждём, пока сайт обновит строку
    var h = hand[r.key] || {};
    var cur = selText(r.unit);
    var uo = null;
    if (h.unit !== undefined) {                   // выбрано человеком
      if (!RX_PH.test(h.unit) && cur !== h.unit) uo = exact(r.unit, h.unit);
    } else if (!RX_A.test(cur) && (!r.split || RX_PH.test(cur))) {
      uo = pickOption(r.unit, RX_A);              // в разделённой строке букву, назначенную сайтом, не меняем
    }
    if (uo) {
      if (st.unitTries >= 10) return false;
      st.unitTries++; st.at = now; st.stable = 0;
      setSelect(r.unit, uo);
      return true;
    }
    if (!r.type) return false;
    if (h.type !== undefined && RX_PH.test(h.type)) return false;
    var ok = function(){ var t = selText(r.type); return h.type !== undefined ? t === h.type : RX_EURO.test(t); };
    if (r.type.disabled) {
      // заблокированное «EURO» ещё не значит, что выбрано: сайт может открыть поле пустым. Ждём до ~8 с
      st.stable = 0;
      return !(ok() && ++st.locked >= 9);
    }
    if (ok()) return ++st.stable < 3;
    st.stable = 0;
    var to = h.type !== undefined ? exact(r.type, h.type) : pickOption(r.type, RX_EURO);
    if (!to) return ++st.wait < 15;
    if (st.typeTries >= 10) {                     // сайт упорно очищает «Typ»: пауза и снова, насовсем не бросаем
      if (now - st.at < 15000) return false;
      st.typeTries = 0;
    }
    st.typeTries++; st.at = now;
    setSelect(r.type, to);
    return true;
  }

  // Количество = число сканов. Меняется при каждом новом скане; поставленное рукой держится до следующего скана.
  function qtyStep(r, st){
    if (!r.qty) return;
    var e = entryFor(r);
    if (!e || !(e.count > 0)) return;
    if (e.count !== st.count) {
      if (st.count !== undefined) {   // новый скан этого товара
        var b = qtyButtons(r.qty);
        [r.qty, b.plus, b.minus].forEach(function(el){ if (el) touched.delete(el); });
      }
      st.count = e.count; st.qtyTries = 0; st.qtyAt = 0; st.okQty = undefined;
      closeAsk(); unconfirmed = null;
    }
    if (byHand(r.qty)) {
      var now = qtyOf(r.qty);
      if (now !== null && now !== st.count && now !== st.okQty) {
        unconfirmed = { r: r, st: st };
        if (!asking && Date.now() - touchedAt > 1500) ask(r, st);   // дождались, пока закончат менять
      }
      return;
    }
    if (st.qtyTries >= 3 || Date.now() - st.qtyAt < 2500 || qtyOf(r.qty) === e.count) return;
    st.qtyTries++; st.qtyAt = Date.now();
    setQty(r.qty, e.count);
  }

  // открыто окно подсчёта и есть ли в нём этот артикул (для скана прямо на этом окне)
  window.__cgReceiptOpen = function(){ return !!document.querySelector('select') && collectRows().some(function(r){ return r.unit; }); };
  window.__cgReceiptHas = function(article){
    return collectRows().some(function(r){ return norm(r.article) === norm(article); }) ? 'yes' : 'no';
  };

  function tick(){
    try {
      if (document.visibilityState === 'hidden') return;
      if (window.__cgRecvActive) return;
      try { if (window.WmsBridge.autoRunning && window.WmsBridge.autoRunning()) return; } catch (x) {}
      if (openManual()) return;
      if (asking && !document.querySelector('select')) closeAsk();
      // окно «Оприходование» закрыто — забываем всё: в следующей накладной ставится заново
      if (!document.querySelector('select')) { noWindow(); return; }
      var rows = collectRows();
      if (!rows.some(function(r){ return r.unit; })) { noWindow(); return; }   // это не окно «Оприходование»
      absent = 0;
      setKeys(rows);
      loadCounts();
      var perArticle = {};
      rows.forEach(function(r){ var k = norm(r.article); perArticle[k] = (perArticle[k] || 0) + 1; });
      var busyRow = false;
      rows.forEach(function(r){
        var pk = states[r.key] || (states[r.key] = { at: 0, unitTries: 0, typeTries: 0, stable: 0, locked: 0, wait: 0 });
        // сайт построил список заново — попытки считаем с нуля (выбор человека при этом помнится в hand)
        if (pk.sel !== r.type) { pk.sel = r.type; pk.unitTries = 0; pk.typeTries = 0; pk.stable = 0; pk.locked = 0; pk.wait = 0; }
        var qk = r.qty || r.el;                   // счётчики количества — на само поле
        var st = done.get(qk);
        if (!st || st.article !== r.article) { st = { article: r.article, qtyTries: 0, qtyAt: 0 }; done.set(qk, st); }
        if (busyRow) return;                      // по одной строке за раз
        busyRow = pickStep(r, pk);
        // разделённые строки не трогаем: общее количество в одну из них не вписываем
        if (!busyRow && perArticle[norm(r.article)] === 1) qtyStep(r, st);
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
