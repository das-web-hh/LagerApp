/*
 * «Автоматика заказов», этапы 4 и 5: окно «Оприходование» (GoodsInCollection), сводка «Приход товара» (GoodsInReceipt)
 * и форма «Изменить позицию» (GoodsInReceiptPosition).
 * Kotlin зовёт window.__cgRecv(команда, jsonАргументов) и получает JSON-строку. За один вызов делается одно действие.
 * Кнопку «Провести» (Buchen / Register) скрипт сам не нажимает никогда: единственное место — команда book,
 * её Kotlin зовёт только после тапа пользователя по кнопке «Провести» в приложении и подтверждения. Один вызов = одно нажатие.
 * Подписи ищутся на немецком и русском, плюс по структуре страницы (порядок элементов после подписи).
 */
(function(){
  if (window.__cgRecvVer === 4) return;
  window.__cgRecvVer = 4;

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
  function click(e){ try { e.scrollIntoView({ block: 'center' }); } catch (x) {} e.click(); }
  function buttons(root){
    return all('button,a.btn,[role=button],input[type=button],input[type=submit]', root).filter(function(b){
      return vis(b) && !b.disabled && !(b.classList && b.classList.contains('disabled'));
    });
  }
  function findBtn(rx, root){
    var b = buttons(root);
    for (var i = 0; i < b.length; i++) if (rx.test(txt(b[i]))) return b[i];
    return null;
  }
  function setValue(el, v){
    window.__wmsAllowFocus = true;
    try { el.focus(); } catch (x) {}
    try {
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, String(v));
    } catch (x) { el.value = String(v); }
    fire(el, ['input', 'change', 'keyup']);
    try { el.blur(); } catch (x) {}
    fire(el, ['blur']);
    setTimeout(function(){ window.__wmsAllowFocus = false; }, 600);
  }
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
  var INPUT = 'input:not([type=checkbox]):not([type=radio]):not([type=hidden]):not([type=button]):not([type=submit]),textarea';
  var BTN = 'button,a.btn,[role=button]';

  var RX_ART = /^(артикул|artikel)$/;
  var RX_POS = /^(поз\.?|pos\.?|position)$/;
  var RX_QTY = /^(количество|menge|anzahl|кол-во|кол\.)\s*(\(.*\))?\s*[:*]*$/;
  var RX_UNIT = /^(грузовая единица|ladeeinheit|lagereinheit)$/;
  var RX_TYPE = /^(тип|typ)$/;
  var RX_MHD = /^(срок годности( \(mhd\))?|mhd)$/;
  var RX_SPLIT = /^(разделить|aufteilen)$/;
  var RX_ENTER = /^(ввод|erfassen)$/;
  var RX_GEW = /^(вес|gewicht)$/;
  var RX_NUM = /^(номер|nummer)$/;
  var RX_PROCESS = /^обработать$|^verarbeit/;
  var RX_RESET = /^сбросить$|^zurücksetzen$/;
  var RX_BOOK = /^провести$|^buchen$/;
  var RX_UPDATE = /^(wareneingangsposition aktualisieren|обновить позицию приёмки|обновить позицию приемки)$/;
  var RX_CANCEL = /^(abbrechen|отмена)$/;
  var RX_EURO = /^(euro|евро)$/;
  var RX_PH = /bitte w|выберите|^$/;

  // для определения страницы подходят и неактивные кнопки (сайт может блокировать «Обработать», пока данные неполные)
  function anyBtn(rx){
    var b = all('button,a.btn,[role=button],input[type=button],input[type=submit]').filter(vis);
    for (var i = 0; i < b.length; i++) if (rx.test(txt(b[i]))) return b[i];
    return null;
  }
  function kind(){
    if (anyBtn(RX_UPDATE)) return 'position';
    if (anyBtn(RX_PROCESS) && anyBtn(RX_RESET)) return 'collect';
    if (anyBtn(RX_BOOK)) return 'receipt';
    return 'other';
  }
  function docNumber(){
    var lab = labelEl(RX_NUM);
    if (!lab) return '';
    var n = nextAfter(lab, 'div,span,td,p,input', null);
    // значение — ближайший следующий листовой элемент с текстом
    var all2 = all('div,span,td,p,a'), i;
    for (i = 0; i < all2.length; i++) {
      var e = all2[i];
      if (e !== lab && (lab.compareDocumentPosition(e) & 4) && e.children.length === 0) {
        var t = (e.innerText || '').trim();
        if (t && !RX_NUM.test(norm(t))) return t;
      }
    }
    return n && n.value ? n.value : '';
  }

  // ---------- окно «Оприходование» ----------
  function rowOfLabel(lab){
    var a = lab, last = lab;
    while (a.parentElement && a.parentElement !== document.body) {
      var n = 0;
      all('*', a.parentElement).forEach(function(e){ if (e.children.length === 0 && RX_ART.test(txt(e))) n++; });
      if (n > 1) break;
      // единственная позиция: не поднимаемся до всей страницы (шапка, «Verarbeiten», «Zurücksetzen» уже не строка)
      if (anyBtn(RX_PROCESS) && a.parentElement.contains(anyBtn(RX_PROCESS))) break;
      if (anyBtn(RX_RESET) && a.parentElement.contains(anyBtn(RX_RESET))) break;
      a = a.parentElement; last = a;
    }
    return last;
  }
  function posLabels(){ return all('label,div,span,td,th,b,strong,p').filter(function(e){ return vis(e) && e.children.length === 0 && RX_POS.test(txt(e)); }); }
  function posNumberFor(artLab, labs){
    var best = null;
    labs.forEach(function(p){ if (p.compareDocumentPosition(artLab) & 4) best = p; });   // последняя подпись «Поз.» перед «Артикул»
    if (!best) return '';
    var v = nextAfter(best, 'div,span,td,p', null), all2 = all('div,span,td,p'), i;
    for (i = 0; i < all2.length; i++) {
      var e = all2[i];
      if (e !== best && (best.compareDocumentPosition(e) & 4) && e.children.length === 0) {
        var t = (e.innerText || '').trim();
        if (/^\d+$/.test(t)) return t;
        if (t) break;
      }
    }
    return '';
  }
  // запасной поиск поля «Количество»: подпись не совпала — берём числовое поле в строке рядом с кнопками «−/+»,
  // иначе единственное числовое поле, которое не дата, не штрихкод и не поле высоты/веса
  function qtyFallback(el, skip){
    var inps = all(INPUT, el).filter(function(e){
      try {
        if (!vis(e) || e.disabled || skip.indexOf(e) >= 0) return false;
        if (!/^(text|number|tel|)$/i.test(e.type || '')) return false;
        if (e.closest('.select2-container,.select2-dropdown,[class*=select2],[class*=codepicker]')) return false;
        return true;
      } catch (x) { return false; }
    });
    var withBtn = inps.filter(function(e){ var b = qtyButtons(e); return b.plus || b.minus; });
    if (withBtn.length) return withBtn[0];
    var nums = inps.filter(function(e){ return /^\d{1,6}$/.test(String(e.value || '').trim()); });
    return nums.length === 1 ? nums[0] : null;
  }
  // сколько штук сайт показывает текстом («9 Stck»), если поля для ввода у строки нет
  function shownQty(el){
    try {
      var raw = (el.innerText || '').replace(/\s+/g, ' ');
      var m = /(\d+)\s*(?:stck|st\.|шт)/i.exec(raw);
      return m ? m[1] : '';
    } catch (x) { return ''; }
  }
  // что есть в строке: подписи, поля, кнопки (для сообщения об ошибке — по нему видно, чего не хватает)
  function rowDump(el){
    try {
      var ins = all('input,textarea,select', el).map(function(e){
        return e.tagName.toLowerCase() + (e.type ? ':' + e.type : '') + (vis(e) ? '' : '(скрыт)') + (e.readOnly ? '(ro)' : '') + '=' + String(e.tagName === 'SELECT' ? selText(e) : e.value).slice(0, 12);
      });
      var bs = all(BTN, el).filter(vis).map(function(b){ return (txt(b) || compactHtml(b.innerHTML, 40)); });
      return 'поля: ' + (ins.join(', ') || 'нет') + '; кнопки: ' + (bs.join(' | ') || 'нет') + '; текст: «' + String(el.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 160) + '»';
    } catch (x) { return ''; }
  }
  function compactHtml(h, n){ return String(h || '').replace(/<!--[\s\S]*?-->/g, '').replace(/\s+/g, ' ').trim().slice(0, n); }
  function collectRows(){
    var labs = all('label,div,span,td,th,b,strong,p').filter(function(e){ return vis(e) && e.children.length === 0 && RX_ART.test(txt(e)); });
    var pl = posLabels();
    var rows = [];
    labs.forEach(function(l){
      var el = rowOfLabel(l);
      var raw = (el.innerText || '').replace(/\r/g, '');
      var lines = raw.split('\n').map(function(s){ return s.trim(); }).filter(Boolean);
      var m = /(?:артикул|artikel)\s*:?\s*([A-Za-z0-9._\-]+)/i.exec(raw);
      var ai = -1, k;
      for (k = 0; k < lines.length; k++) if (RX_ART.test(norm(lines[k]))) { ai = k; break; }
      var name = ai >= 0 && lines[ai + 2] ? lines[ai + 2] : '';
      var unitLab = labelEl(RX_UNIT, el), typeLab = labelEl(RX_TYPE, el), qtyLab = labelEl(RX_QTY, el);
      var mhdLab = labelEl(RX_MHD, el), splitLab = labelEl(RX_SPLIT, el), enterLab = labelEl(RX_ENTER, el), gewLab = labelEl(RX_GEW, el);
      var ent = enterLab ? all(BTN, el).filter(function(b){ return vis(b) && (enterLab.compareDocumentPosition(b) & 4); }) : [];
      rows.push({
        el: el, article: m ? m[1] : '', name: name, pos: posNumberFor(l, pl), text: raw,
        qty: null,
        date: mhdLab ? nextAfter(mhdLab, INPUT, el) : null,
        unit: unitLab ? nextAfter(unitLab, 'select', el) : null,
        type: typeLab ? nextAfter(typeLab, 'select', el) : null,
        split: splitLab ? nextAfter(splitLab, BTN, el) : null,
        bcBtn: ent.length ? ent[0] : null,
        enterLab: enterLab,
        gewLab: gewLab,
        qtyLab: qtyLab
      });
    });
    rows.forEach(function(r){
      var q = r.qtyLab ? nextAfter(r.qtyLab, INPUT, r.el) : null;
      if (q && r.date && q === r.date) q = null;
      if (!q) q = qtyFallback(r.el, [r.date]);
      r.qty = q;
    });
    return rows;
  }
  function selText(sel){ try { var o = sel.options[sel.selectedIndex]; return o ? (o.text || '').replace(/\s+/g, ' ').trim() : ''; } catch (x) { return ''; } }
  function heightOf(r){
    var m = /(?:höhe|высота)\s*:?\s*([0-9]+(?:[.,][0-9]+)?)\s*m/i.exec(r.text);
    return m ? m[1].replace('.', ',') : '';
  }
  function hasToken(text, code){
    if (!code) return false;
    var c = norm(code), toks = norm(text).split(/[\s,;:]+/);
    for (var i = 0; i < toks.length; i++) if (toks[i] === c) return true;
    return false;
  }
  function codeIn(r, all){
    for (var k = 0; k < (all || []).length; k++) if (hasToken(r.text, all[k])) return all[k];
    return '';
  }
  // у уже разделённой строки на месте «Aufteilen» стоит кнопка-корзина (удалить разделение)
  function isTrash(b){
    try {
      var h = ((b.outerHTML || '') + ' ' + (b.getAttribute('title') || '') + ' ' + (b.getAttribute('aria-label') || '')).toLowerCase();
      return /trash|delete|remove|papierkorb|löschen|loeschen|entfernen|удал/.test(h);
    } catch (x) { return false; }
  }
  function rowView(r, i, codes){
    return {
      i: i, pos: r.pos, article: r.article, name: r.name,
      qty: r.qty ? r.qty.value : null, hasQty: !!r.qty, qtyShown: shownQty(r.el),
      hasMhd: !!r.date, mhd: r.date ? r.date.value : '',
      unit: r.unit ? selText(r.unit) : '', unitSet: !!(r.unit && r.unit.value && !RX_PH.test(norm(selText(r.unit)))),
      type: r.type ? selText(r.type) : '',
      height: heightOf(r),
      canScan: !!r.bcBtn, canSplit: !!r.split && !isTrash(r.split), canUnsplit: !!r.split && isTrash(r.split),
      code: codeIn(r, codes)
    };
  }
  function rowAt(i, article){
    var rows = collectRows();
    var r = rows[i];
    if (!r) return { err: 'Строка ' + (i + 1) + ' пропала со страницы сайта.' };
    if (article && norm(r.article) !== norm(article)) return { err: 'На сайте строка ' + (i + 1) + ' теперь другая (артикул ' + r.article + ', ждали ' + article + '). Ничего не вписано.' };
    return { r: r, rows: rows };
  }
  function qtyOf(inp){ var n = parseInt(String(inp.value).replace(/[^\d\-]/g, ''), 10); return isNaN(n) ? 0 : n; }
  function qtyButtons(inp){
    var box = inp.parentElement, plus = null, minus = null;
    for (var up = 0; up < 3 && box && !(plus && minus); up++, box = box.parentElement) {
      all(BTN, box).forEach(function(b){
        var t = txt(b);
        if (!plus && /^\+$/.test(t)) plus = b;
        if (!minus && /^[\u2212\u2013\u2014-]$/.test(t)) minus = b;
      });
    }
    return { plus: plus, minus: minus };
  }
  function pickOpt(sel, rx){
    var o = [].slice.call(sel.options || []);
    for (var i = 0; i < o.length; i++) { var t = norm(o[i].text); if (t && rx.test(t)) return o[i]; }
    return null;
  }
  function setSel(sel, opt){
    window.__wmsAllowFocus = true;
    sel.value = opt.value;
    fire(sel, ['input', 'change']);
    setTimeout(function(){ window.__wmsAllowFocus = false; }, 500);
  }
  function modalRoot(){
    var l = all('.modal.show,.modal.in,[role=dialog],.swal2-popup,.bootbox').filter(vis);
    return l.length ? l[0] : null;
  }
  function modalInput(){
    var l = all('.modal.show input,.modal.in input,[role=dialog] input,.swal2-popup input,.bootbox input').filter(function(e){
      return vis(e) && /^(text|search|number|tel|)$/i.test(e.type || '');
    });
    return l.length ? l[0] : null;
  }
  var RX_DATE = /^\s*\d{1,2}[.\/-]\d{1,2}[.\/-]\d{2,4}\s*$/;

  var CMD = {};

  CMD.kind = function(){ return { kind: kind() }; };

  // состояние окна «Оприходование»: a.codes — известные приложению штрихкоды палет; в каждой строке code — какой из них в ней найден
  CMD.read = function(a){
    if (kind() !== 'collect') return { kind: kind(), rows: [] };
    var rows = collectRows(), codes = (a && a.codes) || [];
    return { kind: 'collect', number: docNumber(), rows: rows.map(function(r, i){ return rowView(r, i, codes); }) };
  };

  CMD.setQty = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    var r = g.r;
    var v = parseInt(a.value, 10); if (isNaN(v) || v < 1) return { ok: false, msg: 'Количество должно быть числом больше нуля.' };
    if (!r.qty) {
      // у палеты на сайте нет поля ввода: количество показано текстом («9 Stck»), пока товар в одной палете
      var sh = parseInt(shownQty(r.el), 10);
      if (!isNaN(sh) && sh === v) return { ok: true, noField: true };
      return { ok: false, msg: 'У строки ' + (a.i + 1) + ' «' + r.name + '» на сайте нет поля «Количество»' +
        (!isNaN(sh) ? ' (сайт показывает ' + sh + ', нужно ' + v + '). Если принимаете меньше — нажмите «Разделить на палеты» и задайте количество у каждой палеты.' : '.') +
        ' [' + rowDump(r.el) + ']' };
    }
    if (qtyOf(r.qty) !== v) {
      window.__wmsAllowFocus = true;
      try { r.qty.focus(); } catch (x) {}
      try { Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(r.qty, String(v)); } catch (x) { r.qty.value = String(v); }
      fire(r.qty, ['input', 'change', 'keyup']);
      try { r.qty.blur(); } catch (x) {}
      fire(r.qty, ['blur']);
      tapEmpty();
      setTimeout(function(){ window.__wmsAllowFocus = false; }, 700);
    }
    return { ok: true };
  };
  // если сайт вернул прежнее число — «+» / «−» нужное число раз (до 200)
  CMD.fixQty = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    var inp = g.r.qty;
    if (!inp) {
      var sh2 = parseInt(shownQty(g.r.el), 10), v2 = parseInt(a.value, 10);
      if (!isNaN(sh2) && sh2 === v2) return { ok: true, noField: true };
      return { ok: false, msg: 'У строки ' + (a.i + 1) + ' на сайте нет поля «Количество». [' + rowDump(g.r.el) + ']' };
    }
    var cur = qtyOf(inp), v = parseInt(a.value, 10), b = qtyButtons(inp);
    var step = cur < v ? b.plus : b.minus, n = Math.abs(v - cur);
    if (!n) return { ok: true };
    if (!step || n > 200) return { ok: false, msg: 'Не удалось выставить количество кнопками «+/−».' };
    var k = 0;
    (function go(){
      if (k++ >= n) { setTimeout(tapEmpty, 150); return; }
      try { step.click(); } catch (x) {}
      setTimeout(go, 90);
    })();
    return { ok: true, clicks: n };
  };

  CMD.setMhd = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    if (!g.r.date) return { ok: true, skipped: true };       // товар без срока годности: нормально
    if (!/^\d{2}\.\d{2}\.\d{4}$/.test(a.value || '')) return { ok: false, msg: 'Дата должна быть в виде ДД.ММ.ГГГГ.' };
    setValue(g.r.date, a.value);
    return { ok: true };
  };

  // грузовая единица (только если не выбрана: буквы назначает сайт) и тип EURO
  CMD.prep = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    var r = g.r, msg = [];
    if (r.unit) {
      var cur = norm(selText(r.unit));
      if (!r.unit.value || RX_PH.test(cur)) {
        var used = {};
        g.rows.forEach(function(o, k){ if (k !== a.i && norm(o.article) === norm(r.article) && o.unit && o.unit.value) used[norm(selText(o.unit)).charAt(0)] = 1; });
        var opts = [].slice.call(r.unit.options || []), pick = null, j;
        for (j = 0; j < opts.length && !pick; j++) {
          var t = norm(opts[j].text);
          if (!opts[j].value || RX_PH.test(t)) continue;
          if (!used[t.charAt(0)]) pick = opts[j];
        }
        if (pick) setSel(r.unit, pick); else msg.push('Не нашёл свободную грузовую единицу в строке ' + (a.i + 1) + '.');
      }
    } else msg.push('Нет списка «Грузовая единица» в строке ' + (a.i + 1) + '.');
    if (r.type) {
      // тип выбран человеком вручную (кнопка «Тип палеты» в приложении): не трогаем
      if (!a.manualType && !RX_EURO.test(norm(selText(r.type)))) {
        var to = pickOpt(r.type, RX_EURO) || pickEuroLoose(r.type);
        if (to) setSel(r.type, to); else msg.push('В списке «Тип» нет EURO (строка ' + (a.i + 1) + '). Выберите тип кнопкой.');
      }
    } else msg.push('Нет списка «Тип» в строке ' + (a.i + 1) + '.');
    return { ok: msg.length === 0, msg: msg.join(' ') };
  };

  // запасной поиск EURO: «EURO-Palette», «Europalette» и т.п. — только если такой вариант в списке один
  function pickEuroLoose(sel){
    var o = [].slice.call(sel.options || []), hit = [], i;
    for (i = 0; i < o.length; i++) {
      var t = norm(o[i].text);
      if (!t || !o[i].value || RX_PH.test(t) || /einweg|одноразов/.test(t)) continue;
      if (/^(euro|евро)|europal|euro[- ]?pal|\beur\b/.test(t)) hit.push(o[i]);
    }
    return hit.length === 1 ? hit[0] : null;
  }

  // список типов палеты из выпадающего списка «Тип» этой строки (без пункта «Bitte wählen…»)
  CMD.typeOpts = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    var r = g.r;
    if (!r.type) return { ok: false, msg: 'Нет списка «Тип» в строке ' + (a.i + 1) + '.' };
    var out = [], o = [].slice.call(r.type.options || []), i;
    for (i = 0; i < o.length; i++) {
      var t = (o[i].text || '').replace(/\s+/g, ' ').trim();
      if (!t || !o[i].value || RX_PH.test(norm(t))) continue;
      out.push(t);
    }
    return { ok: true, current: selText(r.type), options: out };
  };

  // выбрать тип по точному тексту пункта
  CMD.setType = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    var r = g.r;
    if (!r.type) return { ok: false, msg: 'Нет списка «Тип» в строке ' + (a.i + 1) + '.' };
    var want = norm(a.value), o = [].slice.call(r.type.options || []), i;
    for (i = 0; i < o.length; i++) {
      if (o[i].value && norm(o[i].text) === want) { setSel(r.type, o[i]); return { ok: true }; }
    }
    return { ok: false, msg: 'В списке «Тип» нет пункта «' + a.value + '».' };
  };

  CMD.split = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    if (!g.r.split) return { ok: false, msg: 'Не нашёл кнопку «Разделить» у «' + g.r.name + '».' };
    if (isTrash(g.r.split)) return { ok: false, msg: 'В этой строке на сайте кнопка удаления, а не «Разделить». Ничего не нажато.' };
    click(g.r.split);
    return { ok: true, before: g.rows.length };
  };

  // удалить разделение: нажать корзину в строке (сайт сам возвращает количество в первую палету)
  CMD.unsplit = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    if (!g.r.split || !isTrash(g.r.split)) return { ok: false, msg: 'В строке ' + (a.i + 1) + ' нет кнопки удаления разделения. Ничего не нажато.' };
    click(g.r.split);
    return { ok: true, before: g.rows.length };
  };

  // высота 1,4 м: меняется только если значение другое (карандаш рядом с «Вес», поля, кнопка-галочка)
  CMD.height = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    var r = g.r, h = heightOf(r);
    if (h === '1,4' && !a.force) return { ok: true, same: true };
    var st = a.stage || 0;
    if (st === 0) {
      if (!r.gewLab) return { ok: false, msg: 'Не нашёл «Вес» и карандаш для высоты.' };
      var pen = nextAfter(r.gewLab, BTN, r.el);
      if (!pen) return { ok: false, msg: 'Не нашёл карандаш рядом с «Вес».' };
      click(pen);
      return { ok: true, next: 1 };
    }
    // этап 1: поля открыты
    var hl = labelEl(/^(высота|höhe)$/, r.el);
    var inp = hl ? nextAfter(hl, INPUT, r.el) : null;
    if (!inp) return { ok: true, wait: true };
    setValue(inp, '1,4');
    // кнопка-галочка: в том же блоке, где поля; ищем по значку, запасной вариант — первая безымянная кнопка перед «×»
    var cand = all(BTN, r.el).filter(vis), ok = null, k;
    for (k = 0; k < cand.length; k++) if (/check|ok|галоч|apply|confirm|accept/i.test((cand[k].innerHTML || '') + ' ' + (cand[k].className || ''))) { ok = cand[k]; break; }
    if (!ok) { var blank = cand.filter(function(b){ return !txt(b); }); if (blank.length >= 2) ok = blank[0]; }
    if (!ok) return { ok: false, msg: 'Не нашёл кнопку-галочку для подтверждения высоты.' };
    setTimeout(function(){ try { ok.click(); } catch (x) {} }, 250);
    return { ok: true, done: true };
  };

  // штрихкод палеты: нажимаем значок сканера «Ввод» именно в этой строке (как делает человек); дальше сканер приложения
  // и вставка кода идут обычным путём (hook.js: __cgScanResult). Проверку, что код попал в строку, делает Kotlin через read.
  CMD.bcClick = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    if (!g.r.bcBtn) return { ok: false, msg: 'Нет значка сканера «Ввод» в строке ' + (a.i + 1) + '.' };
    window.__cgSimScan = true;
    setTimeout(function(){ window.__cgSimScan = false; }, 2500);
    if (a.noCam) { window.__cgNoCam = true; setTimeout(function(){ window.__cgNoCam = false; }, 3000); }
    tapReal(g.r.bcBtn);
    return { ok: true };
  };

  // ---------- ручной ввод штрихкода палеты, как это делает человек ----------
  // 1) значок штрихкода в строке (bcClick): он меняется на галочку, а внизу страницы появляется панель «Bereit zum scannen»
  //    со значками «клавиатура» (слева) и «сканер» (справа); 2) значок клавиатуры -> внизу появляется поле;
  // 3) в поле набирают номер; 4) под полем стоит синяя галочка: по ней код встаёт в строку сайта (под «Ladeeinheit»).
  // Панель, поле и галочка находятся ВНЕ строки палеты, поэтому ищем их по всей странице.
  var RX_KBD = /keyboard|tastatur|клавиатур|keypad/i;
  var RX_CHECK = /check|tick|\bok\b|галоч|apply|confirm|accept|done|übernehm|bestät/i;
  var RX_READY2 = /bereit\s+(zum|zur|für|fuer)\s+scan|готов\S*\s+к\s+сканир|ready\s+(to|for)\s+scan/i;
  var CLICKABLE2 = 'button,[role=button],a,mat-icon,i,svg,img,span[class*=icon],div[class*=icon],[class*=btn],[class*=button]';
  function sigOf(e){
    try {
      var cls = typeof e.className === 'string' ? e.className : ((e.className && e.className.baseVal) || '');
      return String((e.outerHTML || '').slice(0, 500) + ' ' + cls + ' ' + (e.getAttribute('title') || '') + ' ' + (e.getAttribute('aria-label') || '') + ' ' + (e.getAttribute('alt') || '')).toLowerCase();
    } catch (x) { return ''; }
  }
  function tgtOf(e){ return e.closest ? (e.closest('button,[role=button],a') || e) : e; }
  // панель «Bereit zum scannen»: элемент с этой надписью (подпись или поле)
  function readyAnchor(){
    var inps = all('input,textarea').filter(function(e){ return vis(e) && RX_READY2.test((e.placeholder || '') + ' ' + (e.getAttribute('aria-label') || '') + ' ' + (e.value || '')); });
    if (inps.length) return inps[0];
    var tw = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null), tn;
    while ((tn = tw.nextNode())) {
      var tv = tn.nodeValue || '';
      if (tv.length < 120 && RX_READY2.test(tv) && tn.parentElement && vis(tn.parentElement)) return tn.parentElement;
    }
    return null;
  }
  // поле для ручного ввода кода (после значка клавиатуры): видимое текстовое поле вне количества и даты строк
  function bcInput(){
    var mi = all('.codepicker-manual-input input,.codepicker input').filter(function(e){ return vis(e) && !e.disabled && !e.readOnly && !RX_READY2.test((e.placeholder || '') + ' ' + (e.value || '')); });
    if (mi.length) return mi[mi.length - 1];
    var skip = [];
    collectRows().forEach(function(r){ if (r.qty) skip.push(r.qty); if (r.date) skip.push(r.date); });
    var l = all(INPUT).filter(function(e){
      try {
        if (!vis(e) || e.disabled || e.readOnly || skip.indexOf(e) >= 0) return false;
        if (!/^(text|search|tel|number|)$/i.test(e.type || '')) return false;
        if (RX_READY2.test((e.placeholder || '') + ' ' + (e.getAttribute('aria-label') || '') + ' ' + (e.value || ''))) return false;
        if (e.closest('header,nav,.navbar,.topbar,.navbar-mobile,.select2-container,.select2-dropdown,[class*=select2]')) return false;
        return true;
      } catch (x) { return false; }
    });
    var nl = l.filter(function(e){ return (window.__cgBcInps || []).indexOf(e) < 0; });
    var pick = nl.length ? nl : l;
    return pick.length ? pick[pick.length - 1] : null;
  }
  // нажатие «как пальцем»: полная цепочка событий (часть значков сайта слушает не click, а pointer/mouse)
  function tap(e){
    try { e.scrollIntoView({ block: 'center' }); } catch (x) {}
    ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(t){
      try {
        e.dispatchEvent(/^pointer/.test(t)
          ? new PointerEvent(t, { bubbles: true, cancelable: true, pointerType: 'touch', isPrimary: true, view: window })
          : new MouseEvent(t, { bubbles: true, cancelable: true, view: window, button: 0 }));
      } catch (x) {}
    });
    try { e.click(); } catch (x) {}
  }
  function codepicker(){
    var l = all('codepicker,.codepicker,[class*=codepicker]').filter(vis);
    return l.length ? l[0] : null;
  }
  // есть ли на странице хоть что-то от панели ввода (даже скрытое)
  function panelAny(){
    return all('codepicker,[class*=codepicker]').length > 0 || !!readyAnchor();
  }
  // нажатие «пальцем»: полная цепочка touch + pointer + mouse + click, сначала по значку внутри кнопки, затем по самой кнопке
  // настоящее касание (через приложение) — только для цепочки «Erfassen → клавиатура → поле → галочка»
  function tapReal(e){
    try {
      e.scrollIntoView({ block: 'center', behavior: 'instant' });
      var r = e.getBoundingClientRect();
      if (r.width > 0 && r.height > 0 && window.WmsBridge && window.WmsBridge.realTap) {
        var ok = window.WmsBridge.realTap(r.left + r.width / 2, r.top + r.height / 2, window.innerWidth || 0);
        window.__cgRealTaps = (window.__cgRealTaps || 0) + 1;
        if (ok) return;
      }
    } catch (x) {}
    tap(e);
  }
  function tapHard(b){
    try { b.scrollIntoView({ block: 'center' }); } catch (x) {}
    var r = b.getBoundingClientRect(), cx = r.left + r.width / 2, cy = r.top + r.height / 2;
    var tg = [b.querySelector('i,svg,span') || b, b];
    tg.forEach(function(e){
      try { e.dispatchEvent(new TouchEvent('touchstart', { bubbles: true, cancelable: true, view: window })); } catch (x) {}
      ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'].forEach(function(t){
        try {
          e.dispatchEvent(/^pointer/.test(t)
            ? new PointerEvent(t, { bubbles: true, cancelable: true, pointerType: 'touch', isPrimary: true, view: window, clientX: cx, clientY: cy })
            : new MouseEvent(t, { bubbles: true, cancelable: true, view: window, button: 0, clientX: cx, clientY: cy }));
        } catch (x) {}
      });
      try { e.dispatchEvent(new TouchEvent('touchend', { bubbles: true, cancelable: true, view: window })); } catch (x) {}
    });
  }
  function compact(h, n){ return String(h || '').replace(/<!--[\s\S]*?-->/g, '').replace(/\s+/g, ' ').trim().slice(n < 0 ? n : 0, n < 0 ? undefined : n); }
  // Все видимые кликабельные элементы страницы (без повторов): по ним сравниваем «до» и «после» нажатия значка.
  function clk(){
    var seen = [];
    all(CLICKABLE2).forEach(function(e){ if (!vis(e)) return; var t = tgtOf(e); if (seen.indexOf(t) < 0) seen.push(t); });
    return seen;
  }
  function brief(e){
    try { var c = typeof e.className === 'string' ? e.className : ((e.className && e.className.baseVal) || ''); return e.tagName.toLowerCase() + (c ? '.' + String(c).trim().split(/\s+/).slice(0, 3).join('.') : ''); } catch (x) { return '?'; }
  }
  // значок штрихкода в состоянии «включено»: на нём галочка вместо штрихкода
  function bcOn(b){ return !!b && !/barcode/i.test(b.innerHTML || '') && /<i|<svg|<img/i.test(b.innerHTML || ''); }
  // новые элементы панели ввода: появились после нажатия значка и лежат не выше него
  function freshIcons(r){
    var snap = window.__cgBcSnap || [], top = r.bcBtn ? r.bcBtn.getBoundingClientRect().top - 4 : 0;
    return clk().filter(function(e){
      if (snap.indexOf(e) >= 0 || e === r.bcBtn || (r.bcBtn && r.bcBtn.contains(e))) return false;
      return e.getBoundingClientRect().top >= top;
    });
  }
  function bcDiag(r){
    var all1 = all('codepicker,.codepicker');
    var any1 = all('[class*=codepicker]');
    var d = 'codepicker: ' + all1.length + ' (любых классов codepicker: ' + any1.length + ', видимых ' + any1.filter(vis).length + '); панель «Bereit»: ' + (readyAnchor() ? 'есть' : 'нет') + '; значок «Erfassen»: ' + (r.bcBtn ? (bcOn(r.bcBtn) ? 'ВКЛ ' : 'выкл ') + compact(r.bcBtn.innerHTML, 70) : 'нет');
    try { d += '; камера: заглушка ' + (window.__cgGumNative || 0) + ' из ' + (window.__cgGum || 0) + ' запросов, патч ' + (navigator.mediaDevices && navigator.mediaDevices.__cgPatched ? 'есть' : 'НЕТ'); } catch (x) {}
    try { d += '; касаний пальцем: ' + (window.__cgRealTaps || 0); } catch (x) {}
    try { d += '; список камер запрошен ' + (window.__cgEnumN || 0) + ' раз'; } catch (x) {}
    try { d += '; ошибки страницы: ' + ((window.__cgErr || []).slice(-3).join(' | ') || 'нет'); } catch (x) {}
    try {
      var tt = all('.toast,.toast-message,.alert,.noty_body,.notifyjs-corner,.notification,[class*=toastr],[class*=notif]').filter(vis).map(function(e){ return txt(e).slice(0, 90); }).filter(Boolean);
      d += '; сообщения сайта: ' + (tt.slice(0, 2).join(' | ') || 'нет');
    } catch (x) {}
    var f = freshIcons(r);
    d += '; новых элементов: ' + f.length + (f.length ? ' [' + f.slice(0, 5).map(brief).join(', ') + ']' : '');
    try { d += '; текст в конце строки: «' + String(r.el.innerText || '').replace(/\s+/g, ' ').trim().slice(-150) + '»'; } catch (x) {}
    if (f.length) { try { d += '; код первого: ' + compact(f[0].parentElement ? f[0].parentElement.outerHTML : f[0].outerHTML, 220); } catch (x) {} }
    return d;
  }
  // открыть панель ввода (значок штрихкода — переключатель): запоминаем страницу ДО нажатия, чтобы потом найти, что появилось
  CMD.bcOpen = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    var b = g.r.bcBtn;
    if (!b) return { ok: false, msg: 'Нет значка штрихкода в строке ' + (a.i + 1) + '.' };
    window.__cgSimScan = true; setTimeout(function(){ window.__cgSimScan = false; }, 4000);
    window.__cgNoCam = true; setTimeout(function(){ window.__cgNoCam = false; }, 5000);
    window.__cgBcInps = all(INPUT).filter(vis);
    if (bcOn(b)) {
      // уже включено (осталось от прошлой попытки): выключаем, запоминаем страницу и включаем снова
      tapReal(b);
      setTimeout(function(){
        window.__cgBcSnap = clk(); window.__cgBcInps = all(INPUT).filter(vis);
        var g2 = rowAt(a.i, a.article); if (!g2.err && g2.r.bcBtn) tapReal(g2.r.bcBtn);
      }, 700);
      return { ok: true, reopened: true };
    }
    window.__cgBcSnap = clk();
    tapReal(b);
    return { ok: true };
  };
  CMD.bcKbd = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    if (bcInput()) return { ok: true, state: 'input' };
    var r = g.r, kb = null, k;
    // 1) по именам сайта и по надписи (если они есть)
    var pn = codepicker(), anc = readyAnchor();
    if (pn) {
      var ks = all('[class*=keyboard]', pn).filter(vis);
      if (ks.length) kb = tgtOf(ks[0]);
    }
    if (!kb && anc) {
      var p = anc, i, list = [];
      for (i = 0; i < 5 && p && p !== document.body && !list.length; i++, p = p.parentElement) {
        var seen = [];
        all(CLICKABLE2, p).forEach(function(e){
          if (!vis(e)) return;
          var t = tgtOf(e);
          if (t === anc || (t.contains && t.contains(anc)) || seen.indexOf(t) >= 0) return;
          seen.push(t);
        });
        list = seen;
      }
      for (k = 0; k < list.length; k++) if (RX_KBD.test(sigOf(list[k]))) { kb = list[k]; break; }
      if (!kb && list.length >= 2) { list.sort(function(x, y){ return x.getBoundingClientRect().left - y.getBoundingClientRect().left; }); kb = list[0]; }
    }
    // 2) по структуре: что появилось на странице после нажатия значка (клавиатура слева, сканер справа)
    if (!kb) {
      var fr = freshIcons(r);
      var named = fr.filter(function(e){ return RX_KBD.test(sigOf(e)); });
      if (named.length) kb = named[0];
      else if (fr.length >= 2 || (fr.length === 1 && a.fallback)) {
        fr.sort(function(x, y){ return x.getBoundingClientRect().left - y.getBoundingClientRect().left; });
        kb = fr[0];
      }
    }
    if (!kb) {
      // панели нет совсем (ни видимой, ни скрытой) и значок не включился: нажатие не дошло до сайта — повторяем более «настоящим» нажатием
      var n = a.n || 0;
      if (r.bcBtn && !bcOn(r.bcBtn) && !panelAny() && (n === 4)) {
        window.__cgBcSnap = clk(); window.__cgSimScan = true; window.__cgNoCam = true;
        setTimeout(function(){ window.__cgSimScan = false; window.__cgNoCam = false; }, 4000);
        tapReal(r.bcBtn);
        return { ok: true, wait: true, dbg: 'значок штрихкода нажат повторно (способ ' + (n === 2 ? 1 : n === 5 ? 2 : 3) + ')' };
      }
      // значок штрихкода выключен и панели нет: мог переключиться обратно — нажимаем ещё раз (один раз)
      if (a.retoggle && r.bcBtn && !bcOn(r.bcBtn) && !panelAny()) { window.__cgBcSnap = clk(); tap(r.bcBtn); return { ok: true, wait: true, dbg: 'значок штрихкода нажат повторно' }; }
      return { ok: true, wait: true, dbg: bcDiag(r) };
    }
    window.__cgBcSnap2 = clk();
    tapReal(kb);
    return { ok: true, state: 'kbd' };
  };
  CMD.bcType = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    var v = String(a.value == null ? '' : a.value).trim();
    if (!v || RX_DATE.test(v)) return { ok: false, msg: 'Это не штрихкод (пусто или похоже на дату). Ничего не вписано.' };
    var inp = bcInput();
    if (!inp) return { ok: true, wait: true };
    window.__wmsAllowFocus = true;
    try { inp.focus(); } catch (x) {}
    try { Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(inp, v); } catch (x) { inp.value = v; }
    fire(inp, ['input', 'change', 'keyup']);
    setTimeout(function(){ window.__wmsAllowFocus = false; }, 1500);
    return { ok: true, done: true, value: inp.value };
  };
  // синяя галочка стоит ПОД полем (значок сканера у самого поля и галочка у «Erfassen» не подходят)
  CMD.bcConfirm = function(a){
    var g = rowAt(a.i, a.article); if (g.err) return { ok: false, msg: g.err };
    var inp = bcInput();
    if (!inp) return { ok: true, wait: true };
    var own = all('.codepicker-manual-submit-btn button,.codepicker-manual-submit-btn a,button.codepicker-manual-submit-btn,a.codepicker-manual-submit-btn,.codepicker .fa-check').filter(vis)[0];
    if (own) { tapReal(tgtOf(own)); return { ok: true, done: true, via: 'site-check' }; }
    var ir = inp.getBoundingClientRect();
    var cand = all(CLICKABLE2).map(tgtOf).filter(function(b, i, arr){
      if (arr.indexOf(b) !== i || !vis(b) || b.disabled || b === inp || b.contains(inp)) return false;
      var br = b.getBoundingClientRect();
      return br.top >= ir.bottom - 6 && br.top - ir.bottom < 220 && !RX_KBD.test(sigOf(b));
    });
    var sn2 = window.__cgBcSnap2 || [];
    var cn = cand.filter(function(b){ return sn2.indexOf(b) < 0; });
    if (cn.length) cand = cn;
    var ok = null, i;
    for (i = 0; i < cand.length; i++) if (RX_CHECK.test(sigOf(cand[i]))) { ok = cand[i]; break; }
    if (!ok) {
      var blank = cand.filter(function(b){ return !txt(b); });
      blank.sort(function(x, y){ return x.getBoundingClientRect().top - y.getBoundingClientRect().top; });
      ok = blank[0] || null;
    }
    if (!ok) {
      if (!a.fallback) return { ok: true, wait: true };
      // галочки нет: подтверждаем клавишей Enter в поле
      try { inp.focus(); } catch (x) {}
      ['keydown', 'keypress', 'keyup'].forEach(function(t){ try { inp.dispatchEvent(new KeyboardEvent(t, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true })); } catch (x) {} });
      return { ok: true, done: true, via: 'enter' };
    }
    tapReal(ok);
    return { ok: true, done: true, via: 'check' };
  };
  CMD.closeModal = function(){
    var mr = modalRoot();
    if (mr) { var b = findBtn(/^(ok|закрыть|готово|schließen)$/, mr); if (b) { click(b); return { ok: true, closed: true }; } }
    return { ok: true };
  };

  // «Обработать» — единственная кнопка, которую нажимает этап 4. «Провести» тут не нажимается никогда.
  CMD.process = function(){
    if (kind() !== 'collect') return { ok: false, msg: 'Окно оприходования не открыто.' };
    if (modalRoot()) return { ok: false, msg: 'На сайте открыт диалог. Закройте его.' };
    var b = findBtn(RX_PROCESS);
    if (!b) return { ok: false, msg: 'Кнопка «Обработать» недоступна: сайт считает данные неполными. Проверьте количество, срок годности и штрихкоды на вкладке «Сайт».' };
    click(b);
    return { ok: true };
  };

  // ---------- сводка «Приход товара» ----------
  function cards(){
    var leaves = all('div,span,td,p,a,b,strong').filter(function(e){ return vis(e) && e.children.length === 0 && /^(nr|№|no|нр)\s*\.?\s*:?$/.test(txt(e)); });
    var out = [];
    leaves.forEach(function(l){
      var a = l, last = l;
      while (a.parentElement && a.parentElement !== document.body) {
        var n = 0;
        all('*', a.parentElement).forEach(function(e){ if (e.children.length === 0 && /^(nr|№|no|нр)\s*\.?\s*:?$/.test(txt(e))) n++; });
        if (n > 1) break;
        a = a.parentElement; last = a;
      }
      if (out.indexOf(last) < 0) out.push(last);
    });
    return out;
  }
  function parseCard(el, i){
    var raw = (el.innerText || '').replace(/\r/g, '');
    var lines = raw.split('\n').map(function(s){ return s.trim(); }).filter(Boolean);
    var m = /(?:nr|№|no|нр)\s*\.?\s*:?\s*([0-9A-Za-z._\-]+)\s*,?\s*([^\n]*)/i.exec(raw);
    var name = m ? (m[2] || '').trim() : '';
    if (m && !name) {
      for (var k = 0; k < lines.length; k++) if (lines[k].indexOf(m[1]) >= 0 && lines[k + 1]) { name = lines[k + 1]; break; }
    }
    var q = /(\d+(?:[.,]\d+)?)\s*(?:stck|шт|st\b)/i.exec(raw);
    var d = /(?:mhd|срок[^:]*)\s*:?\s*(\d{2}\.\d{2}\.\d{4})/i.exec(raw);
    var bc = '', ty = '';
    for (var j = 0; j < lines.length; j++) {
      if (/^\d{3,}$/.test(lines[j]) && lines[j + 1] && /palette|паллет|euro|евро|karton|короб|ladehilf/i.test(lines[j + 1])) { bc = lines[j]; ty = lines[j + 1]; break; }
    }
    return { idx: i, article: m ? m[1] : '', name: name, qty: q ? q[1] : '', mhd: d ? d[1] : '', barcode: bc, type: ty };
  }
  CMD.receiptRead = function(){
    var k = kind();
    if (k !== 'receipt') return { kind: k, items: [] };
    var cs = cards();
    return { kind: 'receipt', number: docNumber(), items: cs.map(parseCard) };
  };
  CMD.openPos = function(a){
    var cs = cards(), el = cs[a.idx];
    if (!el) return { ok: false, msg: 'Позиция пропала со страницы сайта.' };
    var p = parseCard(el, a.idx);
    if (a.article && norm(p.article) !== norm(a.article)) return { ok: false, msg: 'На сайте позиция теперь другая (артикул ' + p.article + '). Ничего не нажато.' };
    var cand = all(BTN, el).filter(function(b){ return vis(b) && !txt(b); }), pick = null, i;
    for (i = 0; i < cand.length; i++) if (/arrow|right|chevron|angle|→|long-arrow/i.test((cand[i].innerHTML || '') + ' ' + (cand[i].className || ''))) { pick = cand[i]; break; }
    if (!pick && cand.length >= 2) pick = cand[1];
    if (!pick) return { ok: false, msg: 'Не нашёл стрелку справа у позиции.' };
    click(pick);
    return { ok: true };
  };

  // ---------- форма «Изменить позицию» ----------
  function posField(rx){
    var lab = labelEl(rx);
    return lab ? { lab: lab, inp: nextAfter(lab, INPUT, null) } : null;
  }
  CMD.posRead = function(){
    if (kind() !== 'position') return { kind: kind() };
    var bc = posField(/^barcode$|^штрихкод$|^штрих-код$/), h = posField(/^(höhe|высота)$/), mhd = posField(/^(mhd|срок годности( \(mhd\))?)$/), q = posField(/^(menge|количество)$/);
    var tl = labelEl(/^(ladehilfsmittel|погрузочное средство|грузовое средство|тара)$/), tv = '';
    if (tl) {
      var all2 = all('div,span,td,p'), i;
      for (i = 0; i < all2.length; i++) { var e = all2[i]; if (e !== tl && (tl.compareDocumentPosition(e) & 4) && e.children.length === 0 && (e.innerText || '').trim()) { tv = (e.innerText || '').trim(); break; } }
    }
    var art = labelEl(/^(artikel|артикул)$/), av = '';
    if (art) { var a2 = all('div,span,td,p'), k; for (k = 0; k < a2.length; k++) { var e2 = a2[k]; if (e2 !== art && (art.compareDocumentPosition(e2) & 4) && e2.children.length === 0 && /\d/.test(e2.innerText || '')) { av = (e2.innerText || '').trim(); break; } } }
    return {
      kind: 'position',
      barcode: bc && bc.inp ? bc.inp.value : '', barcodeField: !!(bc && bc.inp),
      height: h && h.inp ? h.inp.value : '', hasMhd: !!(mhd && mhd.inp), mhd: mhd && mhd.inp ? mhd.inp.value : '',
      qty: q && q.inp ? q.inp.value : '', type: tv, euro: /euro|европал|eur\b/i.test(tv), article: av
    };
  };
  CMD.posSet = function(a){
    if (kind() !== 'position') return { ok: false, msg: 'Форма позиции не открыта.' };
    var f = a.field, v = String(a.value == null ? '' : a.value).trim(), fld;
    if (f === 'barcode') {
      if (!v || RX_DATE.test(v)) return { ok: false, msg: 'Это не штрихкод (пусто или похоже на дату). Ничего не вписано.' };
      fld = posField(/^barcode$|^штрихкод$|^штрих-код$/);
      if (!fld) return { ok: false, msg: 'Не нашёл поле «Barcode».' };
      var inp = fld.inp;
      if (!inp || !vis(inp) || inp.disabled || inp.readOnly) {
        // поле открывается значком клавиатуры рядом
        var kb = null, box = fld.lab.parentElement, up;
        for (up = 0; up < 3 && box && !kb; up++, box = box.parentElement) {
          all('button,a,i,span,mat-icon,svg', box).forEach(function(b){ if (!kb && vis(b) && /keyboard|tastatur|клавиатур|keypad/i.test((b.innerHTML || '') + ' ' + (b.className && b.className.baseVal != null ? b.className.baseVal : b.className || '') + ' ' + (b.getAttribute('title') || ''))) kb = b; });
        }
        if (kb && !a.tried) { click(kb.closest ? (kb.closest('button,[role=button],a') || kb) : kb); return { ok: true, wait: true, tried: 1 }; }
        if (!inp || inp.disabled || inp.readOnly) return { ok: true, wait: true };
      }
      setValue(inp, v);
      try { inp.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
      return { ok: true, done: true };
    }
    if (f === 'height') fld = posField(/^(höhe|высота)$/);
    else if (f === 'mhd') fld = posField(/^(mhd|срок годности( \(mhd\))?)$/);
    else if (f === 'qty') fld = posField(/^(menge|количество)$/);
    if (!fld || !fld.inp) return { ok: f === 'mhd' ? true : false, skipped: f === 'mhd', msg: 'Не нашёл поле «' + f + '».' };
    setValue(fld.inp, v);
    if (f === 'qty') tapEmpty();
    return { ok: true, done: true };
  };
  // тип (Ladehilfsmittel): шаг 0 — значок лупы, шаг 1 — выбрать EURO в открывшемся окне
  CMD.posType = function(a){
    if (kind() !== 'position' && !modalRoot()) return { ok: false, msg: 'Форма позиции не открыта.' };
    if (!a.stage) {
      var tl = labelEl(/^(ladehilfsmittel|погрузочное средство|грузовое средство|тара)$/);
      if (!tl) return { ok: false, msg: 'Не нашёл «Ladehilfsmittel».' };
      var lupe = nextAfter(tl, BTN, null);
      if (!lupe) return { ok: false, msg: 'Не нашёл значок лупы у «Ladehilfsmittel».' };
      click(lupe);
      return { ok: true, next: 1 };
    }
    var mr = modalRoot() || document.body;
    var si = all('input', mr).filter(function(e){ return vis(e) && /^(text|search|)$/i.test(e.type || ''); })[0];
    if (si && !a.typed) { setValue(si, 'EURO'); return { ok: true, wait: true, typed: 1 }; }
    var leaves = all('td,div,span,li,a,label,option', mr).filter(function(e){ return vis(e) && e.children.length === 0 && RX_EURO.test(txt(e)); });
    if (!leaves.length) return { ok: true, wait: true, seen: txt(mr).slice(0, 120) };
    click(leaves[0]);
    var okb = findBtn(/^(ok|выбрать|übernehmen|auswählen|применить|готово)$/, modalRoot() || document.body);
    if (okb) setTimeout(function(){ try { okb.click(); } catch (x) {} }, 300);
    return { ok: true, done: true };
  };
  CMD.posUpdate = function(){
    var b = findBtn(RX_UPDATE);
    if (!b) return { ok: false, msg: 'Не нашёл кнопку «Обновить позицию приёмки».' };
    click(b);
    return { ok: true };
  };
  CMD.posCancel = function(){
    var b = findBtn(RX_CANCEL);
    if (!b) return { ok: false, msg: 'Не нашёл кнопку «Отмена».' };
    click(b);
    return { ok: true };
  };
  // ---------- «Провести» (Buchen): только по тапу пользователя в приложении ----------
  var TOAST_SEL = '.toast,.toastr,.toast-message,.snackbar,.snack-bar,.notification,.notify,.noty,.noty_body,.growl,.alert,[role=alert],[role=status],[aria-live=polite],[aria-live=assertive],[class*=toast],[class*=Toast],[class*=notification],[class*=snackbar]';
  function toastEls(){ return all(TOAST_SEL).filter(function(e){ return e.isConnected; }); }
  function toastText(e){ return String(e.textContent || '').replace(/\s+/g, ' ').trim().replace(/^[×✕✖\s]+|[×✕✖\s]+$/g, ''); }
  function toastKind(e, t){
    var p = e, i;
    for (i = 0; i < 4 && p && p.nodeType === 1; i++, p = p.parentElement) {
      var c = '';
      try { c = getComputedStyle(p).backgroundColor || ''; } catch (x) {}
      var m = c.match(/rgba?\(\s*(\d+)[ ,]+(\d+)[ ,]+(\d+)(?:[ ,\/]+([\d.]+))?/);
      if (m && !(m[4] !== undefined && parseFloat(m[4]) < 0.3)) {
        var r = +m[1], g = +m[2], b = +m[3];
        if (g > r + 20 && g > b + 10) return 'ok';
        if (r > 150 && g < 110 && b < 110) return 'err';
        break;
      }
    }
    var cl = '';
    try { cl = String(e.className || '') + ' ' + String((e.parentElement && e.parentElement.className) || ''); } catch (x) {}
    if (/danger|error|red/i.test(cl)) return 'err';
    if (/success|green/i.test(cl)) return 'ok';
    var tx = String(t || '').toLowerCase();
    if (/fehler|error|ошибк|не удалось|nicht|невозможн|недопустим|failed/.test(tx)) return 'err';
    if (/gebucht|проведен|erfolgreich|успешно|posted|booked|verarbeitet|обработан/.test(tx)) return 'ok';
    return '';
  }
  CMD.book = function(){
    if (kind() !== 'receipt') return { ok: false, msg: 'На сайте не страница «Приход товара». «Провести» не нажато.' };
    var now = Date.now();
    if (window.__cgBookAt && now - window.__cgBookAt < 90000) return { ok: false, msg: '«Провести» уже нажималось меньше минуты назад. Повторно не нажимаю: проверьте результат на вкладке «Сайт».' };
    var all0 = all('button,a.btn,[role=button],input[type=button],input[type=submit]').filter(function(b){ return vis(b) && RX_BOOK.test(txt(b)); });
    if (all0.length !== 1) return { ok: false, msg: all0.length ? 'На странице несколько кнопок «Провести» (' + all0.length + '). Не нажато.' : 'Кнопка «Провести» на странице не найдена. Не нажато.' };
    var b = all0[0];
    if (b.disabled || (b.classList && b.classList.contains('disabled'))) return { ok: false, msg: 'Кнопка «Провести» на сайте сейчас неактивна. Не нажато.' };
    window.__cgBookBase = toastEls().map(function(e){ return { e: e, t: toastText(e) }; });
    window.__cgBookSeen = { ok: [], err: [] };
    window.__cgBookAt = now;
    click(b);
    return { ok: true };
  };
  // что сайт ответил после «Провести»: новые зелёные/красные уведомления, открытое окно подтверждения, текущая страница
  CMD.bookState = function(){
    var base = window.__cgBookBase || [];
    var seen = window.__cgBookSeen || (window.__cgBookSeen = { ok: [], err: [] });
    toastEls().forEach(function(e){
      var t = toastText(e);
      if (!t || t.length > 300) return;
      for (var i = 0; i < base.length; i++) if (base[i].e === e && base[i].t === t) return;
      var k = toastKind(e, t);
      if (k === 'ok' && seen.ok.indexOf(t) < 0) seen.ok.push(t);
      else if (k === 'err' && seen.err.indexOf(t) < 0) seen.err.push(t);
    });
    var modal = '';
    all('.modal.show,.modal.in,[role=dialog],.swal2-popup,.bootbox').forEach(function(e){
      if (!modal && vis(e)) { var t = (e.innerText || '').replace(/\s+/g, ' ').trim(); if (t) modal = t.slice(0, 200); }
    });
    return { kind: kind(), ok: seen.ok.slice(0, 3), err: seen.err.slice(0, 3), modal: modal };
  };
  CMD.alerts = function(){
    var out = [];
    all('.alert-danger,.alert-warning,.toast,[role=alert],.modal.show,.modal.in,[role=dialog],.swal2-popup,.bootbox').forEach(function(e){
      if (vis(e)) { var t = (e.innerText || '').replace(/\s+/g, ' ').trim(); if (t) out.push(t.slice(0, 160)); }
    });
    return { text: out.slice(0, 3).join(' | ') };
  };

  window.__cgRecv = function(cmd, argsJson){
    try {
      var a = {};
      try { a = argsJson ? JSON.parse(argsJson) : {}; } catch (x) {}
      // чтение для «Ожидания» (passive) — не автоматика: не мешает заполнению «Ext. Nummer» и переносу скана
      if (!a.passive) window.__cgAutoLast = Date.now();
      var f = CMD[cmd];
      if (!f) return JSON.stringify({ ok: false, msg: 'неизвестная команда ' + cmd });
      return JSON.stringify(f(a));
    } catch (e) {
      return JSON.stringify({ ok: false, msg: 'сбой скрипта: ' + (e && e.message ? e.message : e) });
    }
  };
})();
