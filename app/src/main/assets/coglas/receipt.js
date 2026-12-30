/*
 * Окно «Оприходование» (позиции с количеством, сроком годности, грузовой единицей и типом).
 * Когда окно открылось, в каждой строке:
 *  - сначала «Грузовая единица» ставится на A («A (neu)»), затем «Тип» — на тот, что человек выбирал в прошлый раз
 *    (ещё не выбирал — на EURO); работает и на немецком, и на русском сайте;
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
  var RX_TYPE = /^(тип|typ|type)$/;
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
  function rowOfLabel(lab, leaves){
    var a = lab, last = lab;
    while (a.parentElement && a.parentElement !== document.body) {
      var n = 0;
      for (var i = 0; i < leaves.length && n < 2; i++) if (a.parentElement.contains(leaves[i])) n++;
      if (n > 1) break;
      a = a.parentElement; last = a;
    }
    return last;
  }
  function collectRows(){
    var leaves = all('*').filter(function(e){ return e.children.length === 0 && RX_ART.test(txt(e)); });
    var labs = leaves.filter(function(e){ return /^(label|div|span|td|th|b|strong|p)$/i.test(e.tagName) && vis(e); });
    var rows = [];
    labs.forEach(function(l){
      var el = rowOfLabel(l, leaves);
      var m = /(?:артикул|artikel)\s*:?\s*([A-Za-z0-9._\-]+)/i.exec(el.innerText || '');
      var unitLab = labelEl(RX_UNIT, el), typeLab = labelEl(RX_TYPE, el), qtyLab = labelEl(RX_QTY, el);
      var qty = qtyLab ? nextAfter(qtyLab, INPUT, el) : null;
      rows.push({
        el: el, article: m ? m[1] : '', text: txt(el),
        qty: qty,
        unit: unitLab ? nextAfter(unitLab, 'select', el) : null,
        type: typeLab ? nextAfter(typeLab, 'select', el) : null
      });
      // на планшете разметка другая: если поле по подписи не нашлось, берём следующий за «A» список, где есть EURO
      var row = rows[rows.length - 1];
      if (row.unit && (!row.type || row.type === row.unit)) {
        row.type = all('select', el).filter(function(s){
          return s !== row.unit && (row.unit.compareDocumentPosition(s) & 4) && vis(s) && pickOption(s, RX_EURO);
        })[0] || null;
      }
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
    setting = true;
    try { sel.focus({ preventScroll: true }); } catch (x) {}
    try { Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value').set.call(sel, opt.value); } catch (x) { sel.value = opt.value; }
    opt.selected = true;
    fire(sel, ['input', 'change']);
    // сайт мог не услышать обычное событие: сообщаем ещё и через его библиотеки
    try { if (window.angular) window.angular.element(sel).triggerHandler('change'); } catch (x) {}
    try { if (window.jQuery) window.jQuery(sel).trigger('change'); } catch (x) {}
    try { sel.blur(); } catch (x) {}
    setting = false;
    setTimeout(function(){ window.__wmsAllowFocus = false; }, 500);
  }

  // «Typ» выбираем как человек: касание по списку, затем по нужной строке (до 3 раз, потом прежним способом)
  var pickUntil = 0;
  function tapType(sel, opt, st){
    if ((st.taps || 0) >= 3 || !window.WmsBridge || !window.WmsBridge.pickSelect) { setSelect(sel, opt); return; }
    st.taps = (st.taps || 0) + 1;
    pickUntil = Date.now() + 3000;
    try { sel.scrollIntoView({ block: 'center', behavior: 'instant' }); } catch (x) {}
    setTimeout(function(){
      var b = sel.getBoundingClientRect(), ok = false, vv = window.visualViewport;
      try { ok = window.WmsBridge.pickSelect(b.left + b.width / 2 - (vv ? vv.offsetLeft : 0), b.top + b.height / 2 - (vv ? vv.offsetTop : 0), vv ? vv.width : window.innerWidth, String(opt.text).trim()); } catch (x) {}
      if (!ok) setSelect(sel, opt);
    }, 300);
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
  // «+» и «−» бывают текстом, значком (класс plus / minus) или пустой кнопкой слева / справа от поля
  var STEP = 'button,a.btn,[role=button],.btn,.input-group-addon';
  function stepSign(b){
    var t = txt(b);
    if (/^\+$/.test(t)) return 1;
    if (/^[\u2212\u2013\u2014-]$/.test(t)) return -1;
    var c = [b].concat(all('*', b)).map(function(e){ return String(e.getAttribute('class') || '') + ' ' + String(e.getAttribute('data-icon') || ''); }).join(' ');
    if (/(^|[\s_-])plus($|[\s_-])/i.test(c)) return 1;
    if (/(^|[\s_-])minus($|[\s_-])/i.test(c)) return -1;
    return 0;
  }
  function qtyButtons(inp){
    var box = inp.parentElement, plus = null, minus = null;
    for (var up = 0; up < 3 && box && !(plus && minus); up++, box = box.parentElement) {
      var list = all(STEP, box);
      list.forEach(function(b){
        var s = stepSign(b);
        if (!plus && s > 0) plus = b;
        if (!minus && s < 0) minus = b;
      });
      if (!plus && !minus && up < 2 && list.length === 2 &&
          (list[0].compareDocumentPosition(inp) & 4) && (inp.compareDocumentPosition(list[1]) & 4)) { minus = list[0]; plus = list[1]; }
    }
    return { plus: plus, minus: minus };
  }
  // нажата кнопка «+» / «−»: какое поле количества она меняет (null — это другая кнопка)
  function stepInput(btn){
    var box = btn.parentElement;
    for (var up = 0; up < 3 && box; up++, box = box.parentElement) {
      var inp = all(INPUT, box);
      if (inp.length > 1) return null;
      if (inp.length === 1) { var q = qtyButtons(inp[0]); return q.plus === btn || q.minus === btn ? inp[0] : null; }
    }
    return null;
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
    if (passing || !e.isTrusted || !unconfirmed || !e.target.closest) return;
    var b = e.target.closest('button,a.btn,[role=button]');
    if (!b || !/verarbeiten|обработать/.test(txt(b))) return;
    var r = unconfirmed.r, st = unconfirmed.st;
    if (!r.el.isConnected || qtyOf(r.qty) === st.count || qtyOf(r.qty) === st.okQty) return;
    e.preventDefault(); e.stopImmediatePropagation();
    ask(r, st);
  }, true);
  // «Verarbeiten»: запоминаем количества такими, какими они стоят на сайте (их мог изменить человек).
  // Обработчик стоит после вопроса выше: пока число не подтверждено, сюда нажатие не доходит.
  var RX_MHD = /^(mhd|mindesthaltbarkeit(sdatum)?|срок годности)$/;
  document.addEventListener('click', function(e){
    try {
      if ((!e.isTrusted && !passing) || !e.target.closest) return;
      var b = e.target.closest('button,a.btn,[role=button],input[type=submit]');
      if (!b || !/verarbeiten|обработать/.test(txt(b))) return;
      var m = /(?:nummer|номер)\s*:?\s*(eb\d{7}(?:-\d{2,3})?)/i.exec(document.body.innerText || '');
      if (!m) return;
      var out = [];
      collectRows().forEach(function(r){
        if (!r.unit || !r.qty || !r.article) return;
        var lab = labelEl(RX_MHD, r.el), mhd = lab ? nextAfter(lab, INPUT, r.el) : null;
        out.push({ article: r.article, qty: String(r.qty.value), expiry: mhd && mhd !== r.qty ? String(mhd.value) : '' });
      });
      if (out.length) window.WmsBridge.processed(m[1].toUpperCase(), JSON.stringify(out));
    } catch (x) {}
  }, true);
  ['change', 'input', 'click'].forEach(function(t){
    document.addEventListener(t, function(e){
      if (!e.isTrusted || !e.target || !e.target.closest) return;
      var el = e.target.closest('select,input,' + STEP);
      if (!el) return;
      if (el.tagName === 'SELECT' || el.tagName === 'INPUT') { if (t !== 'click') { touched.set(el, true); touchedAt = Date.now(); } else if (el.tagName === 'INPUT') touched.set(el, true); return; }
      if (t !== 'click') return;
      var inp = stepInput(el);
      if (inp) { touched.set(el, true); touched.set(inp, true); touchedAt = Date.now(); closeAsk(); }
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
  // Быстрый режим: за одну проверку меняется до BATCH строк. Если сайт вернул хоть одно значение назад
  // (не успевает), до закрытия окна — по одной строке, как раньше.
  var TICK = 300, BATCH = 10, careful = false;
  function noWindow(){ if (++absent >= 9) { hand = {}; states = {}; done = new WeakMap(); careful = false; hideProg(); } }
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
  // Тип по умолчанию — последний выбранный человеком (хранит приложение), пока не выбирал — EURO.
  // У строки он берётся один раз, когда окно открылось: выбор в одной строке не переделывает уже заполненные соседние.
  function lastType(){ try { return norm(window.WmsBridge.lastType()); } catch (x) { return ''; } }
  function saveLastType(t){ try { window.WmsBridge.saveLastType(t); } catch (x) {} }
  function defOf(r){ var s = states[r.key]; return (s && s.def) || ''; }
  // какой вариант списка ставить самим; если запомненного типа в этом списке нет — EURO
  function defOption(r){ var d = defOf(r); return (d && exact(r.type, d)) || pickOption(r.type, RX_EURO); }
  function isDef(r){
    var t = selText(r.type), d = defOf(r);
    return d && exact(r.type, d) ? t === d : RX_EURO.test(t);
  }
  function typeName(r){ var o = r.type && defOption(r); return o ? String(o.text).trim() : 'EURO'; }
  var setting = false;        // список меняет само приложение: это не нажатие человека
  // пока человек открыл список и выбирает, приложение в эту строку не вмешивается
  var holdUntil = 0;
  ['pointerdown', 'touchstart', 'mousedown', 'focusin'].forEach(function(t){
    document.addEventListener(t, function(e){
      if (Date.now() > pickUntil && !setting && e.isTrusted && e.target && e.target.tagName === 'SELECT') holdUntil = Date.now() + 8000;
    }, true);
  });
  ['input', 'change'].forEach(function(t){
    document.addEventListener(t, function(e){
      if (Date.now() < pickUntil || !e.isTrusted || !e.target || e.target.tagName !== 'SELECT') return;
      holdUntil = Date.now() + 1000;
      var hit = rowOfSelect(e.target);
      if (!hit) {
        if (pickOption(e.target, RX_EURO) && !RX_PH.test(selText(e.target))) saveLastType(selText(e.target));
        return;
      }
      var h = hand[hit.r.key] || (hand[hit.r.key] = {});
      h[hit.field] = selText(e.target);
      if (hit.field === 'type' && !RX_PH.test(h.type)) saveLastType(h.type);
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
  function pickStep(r, st, act){
    if (!r.unit) return false;
    var now = Date.now();
    if (now < holdUntil || now < (window.__cgErfUntil || 0)) return true;
    if (now - st.at < 800) return true;           // ждём, пока сайт обновит строку
    var h = hand[r.key] || {};
    var cur = selText(r.unit);
    var uo = null;
    if (h.unit !== undefined) {                   // выбрано человеком
      if (!RX_PH.test(h.unit) && cur !== h.unit) uo = exact(r.unit, h.unit);
    } else if (!RX_A.test(cur) && (!r.split || RX_PH.test(cur))) {
      uo = exact(r.unit, 'a') || pickOption(r.unit, RX_A);              // в разделённой строке букву, назначенную сайтом, не меняем
    }
    if (uo) {
      if (st.unitTries >= 10) return false;
      st.stable = 0;
      if (!act.left) return true;                 // очередь этой проверки занята
      if (st.setU) careful = true;                // уже ставили, а сайт вернул назад
      act.left--; st.setU = true; st.unitTries++; st.at = now;
      setSelect(r.unit, uo);
      return true;
    }
    if (!r.type) return false;
    if (h.type !== undefined && RX_PH.test(h.type)) return false;
    var ok = function(){ var t = selText(r.type); return h.type !== undefined ? t === h.type : isDef(r); };
    if (r.type.disabled) {
      // заблокированное «EURO» ещё не значит, что выбрано: сайт может открыть поле пустым. Ждём до ~8 с
      st.stable = 0;
      if (ok()) return ++st.locked < 27;
      return ++st.off < 90;                       // так и не открылось (~27 с): идём дальше, строка останется в «проверьте»
    }
    st.off = 0;
    if (ok()) return ++st.stable < 3;
    st.stable = 0;
    var to = h.type !== undefined ? exact(r.type, h.type) : defOption(r);
    if (!to) return ++st.wait < 45;
    if (st.typeTries >= 10) {                     // сайт упорно очищает «Typ»: пауза и снова, насовсем не бросаем
      if (now - st.at < 15000) return false;
      st.typeTries = 0;
    }
    if (!act.left) return true;
    if (st.setT) careful = true;
    act.left--; st.setT = true; st.typeTries++; st.at = now + 2500;   // список открывается и закрывается не мгновенно
    holdUntil = now + 2500;
    tapType(r.type, to, st);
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
        if (!asking && Date.now() - touchedAt > 1000) ask(r, st);   // дождались, пока закончат менять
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

  // ---- ход работы: кольцо с процентами, в конце — сообщение ----
  var prog = null;            // { phase: 'run' | 'done', total, failed, pct, t0, ok0, box }
  var RING = 188.5;           // длина окружности r = 30

  function hideProg(){ if (prog && prog.box) prog.box.remove(); prog = null; }
  function progBox(){
    if (prog.box && prog.box.isConnected) return prog.box;
    if (!document.getElementById('__cgProgCss')) {
      var css = document.createElement('style');
      css.id = '__cgProgCss';
      css.textContent = '@keyframes __cgSpin{to{transform:rotate(360deg)}}'
        + '#__cgProg{position:fixed;left:12px;right:12px;top:64px;z-index:2147483600;background:#fff;color:#111;border-radius:16px;'
        + 'box-shadow:0 4px 24px rgba(0,0,0,.35);padding:14px;display:flex;align-items:center;gap:14px;font-size:16px;line-height:1.35}'
        + '#__cgProg svg{flex:0 0 72px}#__cgProg .spin{transform-origin:36px 36px;animation:__cgSpin 1.2s linear infinite}'
        + '#__cgProg .arc{transition:stroke-dashoffset .6s}'
        + '#__cgProg button{margin-left:auto;border:0;border-radius:8px;padding:10px 18px;font-size:16px;color:#fff;background:#0099d0;pointer-events:auto}';
      document.head.appendChild(css);
    }
    var box = document.createElement('div');
    box.id = '__cgProg';
    box.innerHTML = '<svg width="72" height="72" viewBox="0 0 72 72">'
      + '<circle cx="36" cy="36" r="30" fill="none" stroke="#e3e6ea" stroke-width="7"/>'
      + '<circle class="arc" cx="36" cy="36" r="30" fill="none" stroke="#0099d0" stroke-width="7" stroke-dasharray="' + RING + '" stroke-dashoffset="' + RING + '" transform="rotate(-90 36 36)"/>'
      + '<circle class="spin" cx="36" cy="36" r="22" fill="none" stroke="#f5a623" stroke-width="3" stroke-dasharray="30 110"/>'
      + '<text x="36" y="41" text-anchor="middle" font-size="15" font-weight="700" fill="#111"></text></svg>'
      + '<div><b></b><br><small></small></div><button type="button">OK</button>';
    box.querySelector('button').onclick = function(ev){ ev.preventDefault(); ev.stopPropagation(); box.style.display = 'none'; };
    document.body.appendChild(box);
    prog.box = box;
    return box;
  }
  function put(el, text){ if (el.textContent !== text) el.textContent = text; }
  function paint(pct, color, mark, title, note, finished){
    var box = progBox(), arc = box.querySelector('.arc');
    arc.style.strokeDashoffset = String(RING * (1 - pct / 100));
    arc.setAttribute('stroke', color);
    box.querySelector('.spin').style.display = finished ? 'none' : '';
    box.querySelector('button').style.display = finished ? '' : 'none';
    // пока идёт работа, нажатия проходят сквозь карточку: можно вводить срок годности
    box.style.pointerEvents = finished ? 'auto' : 'none';
    put(box.querySelector('text'), mark);
    put(box.querySelector('b'), title);
    put(box.querySelector('small'), note);
  }
  function timeLeft(sec){
    return sec < 60 ? 'Осталось примерно ' + Math.max(5, Math.ceil(sec / 5) * 5) + ' сек.' : 'Осталось примерно ' + Math.ceil(sec / 60) + ' мин.';
  }
  // ok — строки, где всё стоит; settled — из них уже перепроверенные; working — приложение ещё что-то делает
  function showProg(total, ok, settled, working, why, type){
    var now = Date.now(), failed = total - ok;
    if (prog && prog.phase === 'done') {
      // после сообщения показываем ход снова только если появились новые незаполненные строки
      if (total === prog.total && failed <= prog.failed) return;
      hideProg();
    }
    if (!prog || prog.total !== total) {
      var old = prog && prog.box;
      prog = { phase: 'run', total: total, failed: 0, pct: 0, t0: now, ok0: settled, box: old };
    }
    if (working) {
      prog.pct = Math.max(prog.pct, Math.min(99, Math.floor(settled * 100 / total)));
      var made = settled - prog.ok0;
      paint(prog.pct, '#0099d0', prog.pct + '%', 'Заполняю A / ' + type + '…',
        'Готово ' + settled + ' из ' + total + '. ' + (made > 0 ? timeLeft((total - settled) * (now - prog.t0) / made / 1000) : 'Считаю время…'), false);
      return;
    }
    prog.phase = 'done'; prog.failed = failed;
    progBox().style.display = '';
    if (failed) paint(Math.floor(ok * 100 / total), '#f5a623', '!', 'Закончено, но не всё',
      'Заполнено ' + ok + ' из ' + total + '. Проверьте вручную: ' + failed + '. ' + (why || ''), true);
    else paint(100, '#2e9e44', '\u2713', 'Готово!', 'A / ' + type + ' заполнены: ' + total + '. Количество из сканов: ' + scanned + ' из ' + total + '.', true);
  }
  // что сейчас стоит в строке: то ли это, что должно быть
  function selectsOk(r){
    var h = hand[r.key] || {}, u = selText(r.unit);
    if (h.unit !== undefined ? !(RX_PH.test(h.unit) || u === h.unit) : !(RX_A.test(u) || (r.split && !RX_PH.test(u)))) return false;
    if (!r.type) return true;
    var t = selText(r.type);
    return h.type !== undefined ? (RX_PH.test(h.type) || t === h.type) : isDef(r);
  }

  // ---- значок у каждого «Menge», счётчик внизу и проверка перед проведением ----
  var scanned = 0, badges = [], passing = false, jumpAt = -1;
  var LOOK = { ok: '#2e9e44', wait: '#e69500', bad: '#d32f2f', none: '#8a9099' };
  function rowStates(rows){
    var per = {}, sum = {};
    rows.forEach(function(r){ var a = norm(r.article); per[a] = (per[a] || 0) + 1; sum[a] = (sum[a] || 0) + (r.qty ? qtyOf(r.qty) : 0); });
    return rows.filter(function(r){ return r.unit && r.qty; }).map(function(r){
      var a = norm(r.article), e = entryFor(r), cur = qtyOf(r.qty), st = done.get(r.qty), k, t;
      if (!e || !(e.count > 0)) { k = 'none'; t = '○ не сканирован'; }
      else if (per[a] > 1) {
        k = sum[a] === e.count ? 'ok' : 'bad';
        t = k === 'ok' ? '✓ всего ' + e.count : '! всего ' + sum[a] + ' / сканов ' + e.count;
      } else if (byHand(r.qty)) {
        if (cur === e.count) { k = 'ok'; t = '✓ ' + cur; }
        else if (st && st.okQty === cur) { k = 'ok'; t = '✓ вручную ' + cur + ' (сканов ' + e.count + ')'; }
        else { k = 'bad'; t = '! сайт ' + cur + ' / сканов ' + e.count; }
      } else {
        var fresh = st && Date.now() - (st.qtyAt || 0) < 2500;
        if (cur === e.count && !fresh) { k = 'ok'; t = '✓ ' + cur; }
        else if (fresh || !st || st.qtyTries < 3) { k = 'wait'; t = '⏳ ' + e.count; }
        else { k = 'bad'; t = '! сайт ' + cur + ' / сканов ' + e.count; }
      }
      return { r: r, k: k, t: t };
    });
  }
  // значок живёт в shadow DOM: его текст не попадает в innerText строки и не мешает читать сайт
  function chip(host){
    if (!host.shadowRoot) host.attachShadow({ mode: 'open' }).appendChild(document.createElement('span'));
    return host.shadowRoot.firstChild;
  }
  function paintChip(el, color, text){
    if (el.textContent === text && el.getAttribute('data-c') === color) return;
    el.textContent = text; el.setAttribute('data-c', color);
    el.style.cssText = 'display:inline-block;margin:6px 0;padding:5px 12px;border-radius:14px;font:700 16px/1.3 sans-serif;color:#fff;background:' + color;
  }
  function qtyBox(inp){
    var b = qtyButtons(inp), box = inp.parentElement;
    while (box && box.parentElement && ((b.plus && !box.contains(b.plus)) || (b.minus && !box.contains(b.minus)))) box = box.parentElement;
    return box || inp;
  }
  var bar = null;
  function removeBadges(){
    badges.forEach(function(b){ b.host.remove(); }); badges = [];
    if (bar) bar.remove(); bar = null;
  }
  // штрихкод в той же строке, что и артикул: только стилем, текст страницы не меняется
  function showBarcodes(rows){
    if (!document.getElementById('__cgBcCss')) {
      var css = document.createElement('style'); css.id = '__cgBcCss';
      css.textContent = '[data-cgbc]::after{content:"  ·  ШК " attr(data-cgbc);font-weight:700;white-space:nowrap;user-select:text}';
      document.head.appendChild(css);
    }
    rows.forEach(function(r){
      var leaf = [].filter.call(r.el.querySelectorAll('*'), function(e){ return !e.children.length && RX_ART.test(txt(e)); })[0]
        || (!r.el.children.length ? r.el : null);
      if (!leaf) return;
      var code = '';
      try { code = String(window.WmsBridge.barcodeFor(r.article) || ''); } catch (x) {}
      if (!code) { var e = entryFor(r); if (e && /^\d{8,14}$/.test(e.code || '')) code = e.code; }
      if (!code) leaf.removeAttribute('data-cgbc');
      else if (leaf.getAttribute('data-cgbc') !== code) leaf.setAttribute('data-cgbc', code);
    });
  }
  function drawBadges(rows){
    var list = rowStates(rows), keep = [], n = { ok: 0, wait: 0, bad: 0, none: 0 };
    list.forEach(function(x){
      n[x.k]++;
      var b = badges.filter(function(y){ return y.inp === x.r.qty; })[0];
      if (!b) b = { inp: x.r.qty, host: document.createElement('span') };
      if (!b.host.isConnected) {
        var box = qtyBox(x.r.qty);
        b.host.style.cssText = 'display:block;pointer-events:none';
        box.parentNode.insertBefore(b.host, box.nextSibling);
      }
      paintChip(chip(b.host), LOOK[x.k], x.t);
      keep.push(b);
    });
    badges.forEach(function(b){ if (keep.indexOf(b) < 0) b.host.remove(); });
    badges = keep;
    if (!bar || !bar.isConnected) {
      bar = document.createElement('div');
      bar.style.cssText = 'position:fixed;left:12px;bottom:12px;z-index:2147483500';
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.style.cssText = 'border:0;border-radius:20px;padding:10px 16px;font:700 17px sans-serif;color:#fff;box-shadow:0 3px 14px rgba(0,0,0,.35)';
      btn.onclick = function(ev){
        ev.preventDefault(); ev.stopPropagation();
        var bad = rowStates(setKeys(collectRows())).filter(function(x){ return x.k === 'bad'; });
        if (!bad.length) return;
        jumpAt = (jumpAt + 1) % bad.length;
        bad[jumpAt].r.el.scrollIntoView({ block: 'center' });
      };
      bar.appendChild(btn);
      document.body.appendChild(bar);
    }
    var b0 = bar.firstChild, text = '✓ ' + n.ok + ' · ⏳ ' + n.wait + ' · ! ' + n.bad + ' · ○ ' + n.none;
    if (b0.textContent !== text) b0.textContent = text;
    b0.style.background = n.bad ? LOOK.bad : n.wait ? LOOK.wait : '#37474f';
  }
  function stopDialog(list, go){
    closeAsk();
    var box = document.createElement('div');
    box.style.cssText = 'position:fixed;left:0;top:0;right:0;bottom:0;background:rgba(0,0,0,.55);z-index:2147483647;display:flex;align-items:center;justify-content:center';
    var card = document.createElement('div');
    card.style.cssText = 'background:#fff;color:#111;border-radius:14px;padding:18px;width:86%;max-width:380px;max-height:80vh;overflow:auto;font:16px/1.4 sans-serif';
    var head = document.createElement('b');
    head.textContent = 'Проверьте количество: ' + list.length;
    card.appendChild(head);
    list.forEach(function(x){
      var line = document.createElement('div');
      line.style.marginTop = '10px';
      line.textContent = x.r.article + ': ' + (x.k === 'none' ? 'не сканирован, на сайте ' + qtyOf(x.r.qty) : x.k === 'wait' ? 'ещё ставится, сканов ' + entryFor(x.r).count : x.t.replace('! ', ''));
      card.appendChild(line);
    });
    [['Исправить', '#0099d0'], ['Продолжить с этими числами', '#667']].forEach(function(o, i){
      var b = document.createElement('button');
      b.type = 'button'; b.textContent = o[0];
      b.style.cssText = 'display:block;width:100%;margin-top:12px;padding:12px;font-size:17px;border:0;border-radius:8px;color:#fff;background:' + o[1];
      b.onclick = function(ev){
        ev.preventDefault(); ev.stopPropagation(); box.remove();
        if (i === 1) go(); else if (list[0].r.el.isConnected) list[0].r.el.scrollIntoView({ block: 'center' });
      };
      card.appendChild(b);
    });
    box.appendChild(card);
    document.body.appendChild(box);
  }
  // на window, чтобы сработать раньше остальных обработчиков (журнал проведения не должен записать отменённое нажатие);
  // копия кнопки «Buchen» сверху нажимает сайт скриптом, поэтому isTrusted здесь не проверяется
  window.addEventListener('click', function(e){
    try {
      if (passing || window.__cgRecvActive || (window.WmsBridge.autoRunning && window.WmsBridge.autoRunning())) return;
      var b = e.target && e.target.closest && e.target.closest('button,a.btn,[role=button],input[type=submit]');
      if (!b || !/verarbeiten|обработать|buchen|провести/.test(txt(b) || norm(b.value))) return;
      loadCounts();
      var wrong = rowStates(setKeys(collectRows())).filter(function(x){ return x.k === 'bad' || x.k === 'wait' || (x.k === 'none' && !byHand(x.r.qty) && qtyOf(x.r.qty) !== 1); });   // не сканирован, но на сайте 1 шт. — не спрашиваем
      if (!wrong.length) return;
      e.preventDefault(); e.stopImmediatePropagation();
      stopDialog(wrong, function(){ passing = true; try { b.click(); } finally { passing = false; } });
    } catch (x) {}
  }, true);

  // ---- обновление зависшей страницы (долгое нажатие «←»): введённое на окне «Оприходование» не теряется ----
  // Пока окно открыто, выбор в списках, своё количество и срок годности запоминаются; после обновления ставятся назад.
  var SNAP = '__cgSnap', back = null;
  function readSnap(){ try { return JSON.parse(sessionStorage.getItem(SNAP)) || {}; } catch (x) { return {}; } }
  try { if (window.WmsBridge.restoring()) back = readSnap(); } catch (x) {}
  function mhdInput(r){
    var lab = labelEl(RX_MHD, r.el), m = lab ? nextAfter(lab, INPUT, r.el) : null;
    return m !== r.qty ? m : null;
  }
  function saveSnap(rows){
    var s = readSnap();
    rows.forEach(function(r){
      if (!r.unit || (back && back[r.key])) return;   // ещё не восстановлено: старое не затираем
      var e = {}, h = hand[r.key], m = mhdInput(r);
      if (h) { e.unit = h.unit; e.type = h.type; }
      if (r.qty && byHand(r.qty)) {
        var st = done.get(r.qty);
        e.qty = qtyOf(r.qty);
        if (st && st.okQty === e.qty) e.ok = true;
      }
      if (m && m.value) e.mhd = m.value;
      if (Object.keys(e).length) s[r.key] = e; else delete s[r.key];
    });
    try { sessionStorage.setItem(SNAP, JSON.stringify(s)); } catch (x) {}
  }
  // строка готова (A / EURO стоят): возвращаем срок годности и своё количество
  function restoreRow(r, st){
    var e = back[r.key], m = mhdInput(r);
    delete back[r.key];
    if (e.mhd && m && !m.value) typeQty(m, e.mhd);
    if (e.qty !== undefined && r.qty) {
      var c = entryFor(r);
      touched.set(r.qty, true);
      st.count = c && c.count > 0 ? c.count : undefined;
      st.okQty = e.ok ? e.qty : undefined;
      setQty(r.qty, e.qty);
    }
  }

  var manualAt = 0;
  function tick(){
    try {
      if (document.visibilityState === 'hidden') return;
      if (window.__cgRecvActive) { hideProg(); removeBadges(); return; }
      try { if (window.WmsBridge.autoRunning && window.WmsBridge.autoRunning()) { hideProg(); removeBadges(); return; } } catch (x) {}
      // открытие «Manuelle Vereinnahmung» идёт в прежнем темпе
      if (pending()) {
        if (Date.now() - manualAt < 900) return;
        manualAt = Date.now();
        if (openManual()) return;
      }
      if (asking && !document.querySelector('select')) closeAsk();
      // окно «Оприходование» закрыто — забываем всё: в следующей накладной ставится заново
      if (!document.querySelector('select')) { removeBadges(); noWindow(); return; }
      var rows = collectRows();
      if (!rows.some(function(r){ return r.unit; })) { removeBadges(); noWindow(); return; }   // это не окно «Оприходование»
      absent = 0;
      setKeys(rows);
      loadCounts();
      showBarcodes(rows);
      var perArticle = {};
      rows.forEach(function(r){ var k = norm(r.article); perArticle[k] = (perArticle[k] || 0) + 1; });
      // Пока ни в одной строке «A» не закрепилось, идём по одной: иначе сайт может завести несколько грузовых единиц.
      var aReady = rows.some(function(r){ var p = states[r.key]; return r.unit && p && p.stable >= 5 && RX_A.test(selText(r.unit)); });
      var one = careful || !aReady;
      var busy = [], act = { left: one ? 1 : BATCH }, qtyLeft = 1;
      rows.forEach(function(r){
        var pk = states[r.key] || (states[r.key] = { at: 0, unitTries: 0, typeTries: 0, stable: 0, locked: 0, wait: 0, off: 0, def: lastType() });
        // сайт построил список заново — попытки считаем с нуля (выбор человека при этом помнится в hand)
        if (pk.sel !== r.type) { pk.sel = r.type; pk.unitTries = 0; pk.typeTries = 0; pk.stable = 0; pk.locked = 0; pk.wait = 0; pk.off = 0; }
        var qk = r.qty || r.el;                   // счётчики количества — на само поле
        var st = done.get(qk);
        if (!st || st.article !== r.article) { st = { article: r.article, qtyTries: 0, qtyAt: 0 }; done.set(qk, st); }
        // изменено рукой: спросить вовремя, даже пока в строке ещё выбираются «A / EURO»
        var b = back && back[r.key];
        if (b && !hand[r.key] && (b.unit !== undefined || b.type !== undefined)) hand[r.key] = { unit: b.unit, type: b.type };
        if (!b && perArticle[norm(r.article)] === 1 && byHand(r.qty)) qtyStep(r, st);
        if (one && busy.length) return;           // по одной строке за раз
        if (pickStep(r, pk, act)) { busy.push(r); return; }
        if (back && back[r.key]) {                // восстановление: тоже по одной строке за проверку
          if (qtyLeft) { restoreRow(r, st); qtyLeft = 0; }
          return;
        }
        // разделённые строки не трогаем: общее количество в одну из них не вписываем
        // количество — не больше одной строки за проверку: каждое поле сайт сохраняет отдельно
        if (qtyLeft && perArticle[norm(r.article)] === 1) {
          var was = st.qtyTries;
          qtyStep(r, st);
          if (st.qtyTries > was) qtyLeft = 0;
        }
      });
      var total = 0, ok = 0, settled = 0, working = busy.length > 0;
      rows.forEach(function(r){
        if (!r.unit) return;
        total++;
        var good = selectsOk(r);
        var e = r.qty && perArticle[norm(r.article)] === 1 && !byHand(r.qty) ? entryFor(r) : null;
        if (e && e.count > 0) {
          var st = done.get(r.qty);
          var fresh = st && Date.now() - (st.qtyAt || 0) < 2500;   // число только что вписано: сайт может его вернуть
          if (qtyOf(r.qty) !== e.count) { good = false; if (!st || st.qtyTries < 3 || fresh) working = true; }
          else if (fresh) working = true;
        }
        if (good) { ok++; if (busy.indexOf(r) < 0) settled++; }
      });
      var why = '';
      if (!working && ok < total) why = rows.filter(function(r){ return r.unit && !selectsOk(r); }).slice(0, 3).map(function(r){
        var t = r.type;
        return r.article + ': ' + (!RX_A.test(selText(r.unit)) ? 'не выбрана «A»' : t.disabled ? 'поле Typ заблокировано сайтом' :
          !defOption(r) ? 'в списке Typ нет EURO' : 'сайт не сохранил ' + typeName(r));
      }).join('; ');
      scanned = rows.filter(function(r){ var e = r.unit && entryFor(r); return e && e.count > 0; }).length;
      var first = rows.filter(function(r){ return r.unit && r.type; })[0];
      showProg(total, ok, settled, working, why, first ? typeName(first) : 'EURO');
      drawBadges(rows);
      saveSnap(rows);
    } catch (x) {}
  }

  /* После того как человек сам нажал «Lieferschein hinzufügen», на странице накладной
   * отмечаем только посчитанные (отсканированные) товары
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

  // строки позиций накладной: галочка + артикул «Nr. …» / «№ …»
  function posRows(){
    var out = [];
    all('input[type=checkbox],[role=checkbox]').forEach(function(cb){
      var a = cb, found = null;
      for (var i = 0; i < 8 && a; i++, a = a.parentElement) {
        if (/(?:№|\bnr\.?)\s*:?\s*[A-Za-z0-9]/i.test(a.innerText || '')) { found = a; break; }
      }
      // скрытые старые страницы не считаем; в строке ровно одна галочка (иначе это весь список)
      if (!found || !vis(found) || all('input[type=checkbox],[role=checkbox]', found).length !== 1) return;
      var t = txt(found);
      if (t.length > 700 || !/stck|mhd|шт/.test(t)) return;
      var m = /(?:№|\bnr\.?)\s*:?\s*([A-Za-z0-9._\-]+)/i.exec(found.innerText || '');
      out.push({ cb: cb, article: m ? m[1] : '', text: t, done: /выполнено|erledigt|abgeschlossen/.test(t) });
    });
    return out;
  }
  function isOn(cb){ return cb.tagName === 'INPUT' ? !!cb.checked : cb.getAttribute('aria-checked') === 'true'; }
  function tell(msg){ try { window.WmsBridge.toast(msg); } catch (x) {} }
  // стрелка «→» приложения нажимает «Lieferschein hinzufügen» за человека — дальше всё так же, как после пальца
  window.__cgArmOpenManual = function(){ setPending({ at: Date.now(), seen: 0, arrow: 1 }); };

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
    // 1) позиций больше, чем показано: включаем «50»
    if (!p.big && total > 10 && posRows().length < total) {
      var b50 = all('button,a,li,span').filter(function(e){ return vis(e) && e.children.length === 0 && txt(e) === '50'; })[0];
      p.big = 1; setPending(p);
      if (b50) { b50.click(); return true; }
    }
    // 2) отмечаем только посчитанные товары, с остальных галочки снимаем
    loadCounts();
    var rows = posRows();
    var want = rows.filter(function(r){ var e = !r.done && entryFor(r); return !!e && e.count > 0; });
    // стрелка «→»: посчитанных нет — после ожидания отмечаем все невыполненные и идём дальше
    if (!want.length && p.arrow && p.seen >= 6) want = rows.filter(function(r){ return !r.done; });
    if (!want.length) {
      // список и сканы накладной подгружаются не сразу
      if (p.seen < 10) { setPending(p); return true; }
      setPending(null);
      tell('Посчитанных товаров в накладной не нашёл: отметьте нужные сами.');
      return true;
    }
    var wrong = rows.filter(function(r){ return isOn(r.cb) !== (want.indexOf(r) >= 0); });
    if (wrong.length && (p.tries || 0) < 3) {
      p.tries = (p.tries || 0) + 1; setPending(p);
      wrong.forEach(function(r){ r.cb.click(); });
      return true;
    }
    // 3) «Manuelle Vereinnahmung (Pos) offener Menge» — только если отмечено ровно то, что посчитано
    if (wrong.length || (sel && selected !== want.length) || (total && rows.length < total)) {
      setPending(null);
      tell('Проверьте галочки и нажмите «Manuelle Vereinnahmung (Pos)» сами' + (total && rows.length < total ? ': видны не все позиции.' : '.'));
      return true;
    }
    var btn = findBtn(RX_POS);
    if (!btn) { setPending(p); return true; }
    setPending(null);
    btn.click();
    return true;
  }

  setInterval(tick, TICK);
})();
