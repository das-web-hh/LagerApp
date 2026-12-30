/*
 * Две кнопки в окне палеты / коробки (LE-Details, после Infoscan):
 * «Всё на полку» начинает с «Gesamten Bestand umlagern», «Отмеченное на полку» — с «Gewählten Bestand umlagern».
 * Дальше одинаково: «LE hinzufügen» → значок штрихкода у поля «Barcode»
 * → Ladehilfsmittel «Karton bzw. Einzelner Artikel» → «Klicken für Start Scan». Дальше человек сканирует полку сам.
 * «Auf neue LE umlagern» и «NVE Etikett drucken» скрипт не нажимает.
 */
;(function(){
  if (window.__cgShelf) return;
  window.__cgShelf = true;

  var run = null;   // { step, t0, at, tries, before }
  var RX_TOTAL = /^(gesamten bestand umlagern|(переместить|перенести|переложить) (весь|всё|все) .{0,20})$/;
  var RX_SEL = /^(gewählten bestand umlagern|(переместить|перенести|переложить) (выбранн|отмеченн)\S* (запас|остат|товар)\S*|(выбранн|отмеченн)\S* (запас|остат|товар)\S* (переместить|перенести|переложить))$/;
  var RX_ADD = /^(le hinzufügen|добавить (le|ле|складскую единицу|ед.{0,20}))$/;
  var RX_KARTON = /karton bzw\.? ?einzelner artikel|картон\S* .{0,6}(отдельн|штучн)\S* (артикул|товар)/;
  var RX_READY = /bereit (zum|zur|für) scan|готов\S* к сканир/;
  var RX_SCAN = /klicken für start ?scan|(нажмите|клик)\S*.{0,30}скан/;

  function norm(s){ return String(s || '').replace(/[\u00AD\u200B]/g, '').replace(/\s+/g, ' ').trim().toLowerCase(); }
  // исходный (немецкий) текст, даже если приложение перевело надписи
  function src(e){
    if (e.__cgSrc) return String(e.__cgSrc);
    var s = '';
    for (var i = 0; i < e.childNodes.length; i++) {
      var c = e.childNodes[i];
      s += c.nodeType === 3 ? c.nodeValue : c.nodeType === 1 ? src(c) + ' ' : '';
    }
    return s;
  }
  function is(e, rx){ return rx.test(norm(src(e))) || rx.test(norm(e.textContent)); }
  function vis(e){ var r = e.getBoundingClientRect(); if (r.width <= 0 || r.height <= 0) return false; var cs = getComputedStyle(e); return cs.visibility !== 'hidden' && cs.display !== 'none'; }
  function all(sel){ return [].slice.call(document.querySelectorAll(sel)).filter(function(e){ return !e.closest('.navbar,.topbar,#__cgShelfBar') && vis(e); }); }
  function button(rx){ return all('button,a.btn,[role=button]').filter(function(b){ return !b.disabled && is(b, rx); })[0]; }
  function label(rx){ return all('label,span,div,td,dt,b,strong').filter(function(e){ return e.children.length === 0 && is(e, rx); })[0]; }
  // первый видимый элемент после a (по порядку на странице)
  function after(a, sel){ return a && all(sel).filter(function(e){ return a !== e && !a.contains(e) && (a.compareDocumentPosition(e) & 4); })[0]; }

  function tap(e){
    try { e.scrollIntoView({ block: 'center' }); } catch (x) {}
    ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(t){
      try { e.dispatchEvent(/^pointer/.test(t) ? new PointerEvent(t, { bubbles: true, cancelable: true, pointerType: 'touch', isPrimary: true }) : new MouseEvent(t, { bubbles: true, cancelable: true, view: window })); } catch (x) {}
    });
    try { e.click(); } catch (x) {}
  }
  // касание, как пальцем: поле сканера не реагирует на программное нажатие
  function finger(e){
    try {
      var r = e.getBoundingClientRect(), vv = window.visualViewport;
      var x = r.left + r.width * 0.35 - (vv ? vv.offsetLeft : 0), y = r.top + r.height / 2 - (vv ? vv.offsetTop : 0);
      return !!(window.WmsBridge && WmsBridge.realTap && WmsBridge.realTap(x, y, vv ? vv.width : window.innerWidth));
    } catch (x) { return false; }
  }

  function barcodeInput(){ return after(label(/^(barcode|штрихкод|штрих-код)$/), 'input:not([type=hidden]):not([type=checkbox])'); }
  function carrierField(){ return after(label(/^(ladehilfsmittel|погрузочное средство|грузовое средство|тара)$/), '.select2-container,.select2-selection,select,[role=combobox]'); }
  // строка «Karton bzw. …» в открытом списке (не в самом поле и не в «Quelllagereinheit» ниже)
  function kartonOption(){
    return all('.select2-results li,.select2-results__option,[role=option],.dropdown-menu li').filter(function(e){ return is(e, RX_KARTON); })[0];
  }
  function scanField(rx){
    var i = all('input,textarea').filter(function(e){ return rx.test(norm((e.getAttribute('placeholder') || '') + ' ' + (e.value || ''))); })[0];
    return i || all('span,div,p,a,label,button').filter(function(e){ return e.children.length === 0 && is(e, rx); })[0];
  }

  function next(step){ run.step = step; run.t0 = Date.now(); run.at = 0; run.tries = 0; }
  // нажать не чаще чем раз в gap мс и не больше max раз
  function once(el, gap, max, how){
    if (!el || run.tries >= max || Date.now() - run.at < gap) return;
    run.at = Date.now(); run.tries++;
    (how || tap)(el);
  }

  var STEPS = {
    total: { err: 'нет кнопки «Gesamten Bestand umlagern»', go: function(){
      if (button(RX_ADD)) return next('add');
      once(button(run.start), 4000, 2);
    } },
    add: { err: 'не открылось окно после «LE hinzufügen»', go: function(){
      if (label(/quell-?barcode|исходн\S* штрих/) && barcodeInput()) return next('code');
      once(button(RX_ADD), 6000, 1);
    } },
    code: { err: 'значок штрихкода не заполнил поле «Barcode»', go: function(){
      var i = barcodeInput();
      if (i && i.value.trim().length >= 5) return next('carrier');
      once(after(i, 'button,a.btn,[role=button]'), 8000, 1);
    } },
    carrier: { err: 'не выбрался Ladehilfsmittel «Karton bzw. Einzelner Artikel»', go: function(){
      var f = carrierField();
      if (!f) return;
      var opt = kartonOption();
      if (opt) { once(opt.querySelector('.select2-result-label') || opt, 1500, 30); return; }
      if (is(f, RX_KARTON)) { if (document.activeElement) document.activeElement.blur(); return next('scan'); }
      if (f.tagName === 'SELECT') {
        var o = [].filter.call(f.options, function(o){ return RX_KARTON.test(norm(o.textContent)); })[0];
        if (o) { f.value = o.value; f.dispatchEvent(new Event('change', { bubbles: true })); }
        return;
      }
      var q = all('.select2-drop input,.select2-search input,.select2-search__field')[0];
      if (q) {   // список открыт, но нужной строки ещё нет — ищем по слову
        if (q.value !== 'Einzelner' && Date.now() - run.at > 800) {
          q.value = 'Einzelner';
          ['input', 'keyup', 'change'].forEach(function(t){ q.dispatchEvent(new Event(t, { bubbles: true })); });
        }
        return;
      }
      once(f.querySelector('.select2-choice,.select2-selection') || f, 1500, 6);
    } },
    scan: { err: 'нажмите «Klicken für Start Scan» сами', go: function(){
      if (scanField(RX_READY)) return stop('Готово — сканируйте полку', true);
      var f = scanField(RX_SCAN);
      if (!f || Date.now() - run.at < 2000) return;
      if (run.shown !== f) { run.shown = f; f.scrollIntoView({ block: 'center' }); return; }   // нажмём на следующем шаге, после прокрутки
      run.at = Date.now();
      window.__cgNoCam = true; window.__wmsAllowFocus = true;   // камеру не открываем
      if (run.tries++ % 2 !== 0 || !finger(f)) tap(f);
      setTimeout(function(){ window.__cgNoCam = false; window.__wmsAllowFocus = false; }, 4000);
    } }
  };

  function note(text, stopBtn){
    var bar = document.getElementById('__cgShelfBar');
    if (bar) bar.remove();
    if (!text) return;
    bar = document.createElement('div'); bar.id = '__cgShelfBar';
    bar.style.cssText = 'position:fixed;left:8px;right:8px;bottom:8px;z-index:2147483600;background:#222;color:#fff;border-radius:10px;padding:10px 14px;font-size:15px;display:flex;align-items:center;gap:10px';
    var s = document.createElement('span'); s.style.flex = '1'; s.textContent = text; bar.appendChild(s);
    if (stopBtn) {
      var b = document.createElement('button'); b.type = 'button'; b.textContent = 'Стоп';
      b.style.cssText = 'border:0;border-radius:8px;padding:6px 14px;background:#d9534f;color:#fff';
      b.onclick = function(){ stop('Остановлено', true); };
      bar.appendChild(b);
    }
    document.body.appendChild(bar);
  }
  function stop(text){
    run = null;
    note(text, false);
    setTimeout(function(){ if (!run) note(''); }, 5000);
  }
  function tick(){
    if (!run) return;
    try { STEPS[run.step].go(); } catch (x) {}
    if (!run) return;
    if (Date.now() - run.t0 > 15000) return stop('Остановился: ' + STEPS[run.step].err);
    setTimeout(tick, 250);
  }

  // сколько позиций отмечено: счётчик сайта «… – N ausgewählt»; -1 — счётчика нет
  function selected(){
    var m = norm(src(document.body)).match(/(\d+) ausgewählt/) || norm(document.body.innerText).match(/(\d+) выбран|выбрано:? (\d+)/);
    return m ? +(m[1] || m[2]) : -1;
  }
  function begin(rx){
    if (run) return;
    if (rx === RX_SEL && selected() === 0) return stop('Сначала отметьте товар галочкой');
    run = { start: rx }; next('total');
    note('Перемещаю на полку…', true);
    tick();
  }
  function make(id, text, color, rx){
    var b = document.createElement('button'); b.type = 'button'; b.id = id; b.textContent = text;
    b.style.cssText = 'flex:1;padding:14px 8px;border:0;border-radius:8px;color:#fff;font-size:17px;font-weight:bold;background:' + color;
    b.addEventListener('click', function(ev){ ev.preventDefault(); ev.stopPropagation(); begin(rx); });
    return b;
  }
  // две кнопки — там, где есть «Gesamten Bestand umlagern» (окно LE-Details)
  function place(){
    var mine = document.getElementById('__cgShelfBtns');
    var total = button(RX_TOTAL);
    if (!total) { if (mine) mine.remove(); return; }
    if (mine) return;
    mine = document.createElement('div'); mine.id = '__cgShelfBtns';
    mine.style.cssText = 'display:flex;gap:8px;width:100%;margin:8px 0;clear:both';
    mine.appendChild(make('__cgShelfBtn', '📥 Всё на полку', '#f0920f', RX_TOTAL));
    mine.appendChild(make('__cgShelfSel', '☑ Отмеченное на полку', '#2e8b57', RX_SEL));
    var row = total.parentElement;
    row.parentElement.insertBefore(mine, row);
  }
  setInterval(function(){ try { if (document.body) place(); } catch (x) {} }, 500);
})();
