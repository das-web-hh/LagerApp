/*
 * Что открыто на сайте: заказ ('order') или накладная ('note') — только там сканы считаются партией.
 * Приложение вызывает window.__cgScanCtx() при каждом скане.
 */
(function(){
  if (window.__cgScanCtx) return;
  function vis(e){ try { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; } catch (x) { return false; } }
  function txt(e){ return String((e.innerText || e.textContent || e.value || '')).replace(/[\u00AD\u200B\u00A0]/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase(); }
  var RX_ORDER = /накладн\S*\s+с\s+открыт\S*\s+количеств\S*\s+заказа|lieferschein.*offen/;
  var RX_NOTE = /оприходование\s*\(\s*поз|(авт|ручное)\.?\s*оприходование.*\(\s*поз|manuelle.*\(\s*pos|automatische.*\(\s*pos/;
  // EB-номер и номер накладной, видимые на странице: '#EB1234567|номер накладной' (для документа «ненайденные штрих-коды»)
  window.__cgScanRef = function(){
    try {
      var t = String((document.body && document.body.innerText) || '').replace(/[\u00AD\u200B\u00A0]/g, ' ').slice(0, 40000);
      var eb = '', wb = '';
      var m = /(?:^|[^A-Za-z0-9])[EЕ][BВ]\s?(\d{7})(?!\d)/i.exec(t);
      if (m) eb = 'EB' + m[1];
      var n = /(?:lieferschein(?:nummer)?|накладн\S*)\s*(?:nr\.?|№|#|номер)?\s*[:：]?\s*((?=[A-Za-z0-9\-\/.]*\d)[A-Za-z0-9][A-Za-z0-9\-\/.]{3,30})/i.exec(t);
      if (n) wb = n[1];
      return '#' + eb + '|' + wb;
    } catch (e) { return ''; }
  };
  window.__cgScanCtx = function(){
    try {
      var b = [].slice.call(document.querySelectorAll('button,a.btn,[role=button],input[type=button],input[type=submit]')).filter(vis);
      var order = false, note = false;
      for (var i = 0; i < b.length; i++) {
        var t = txt(b[i]);
        if (RX_NOTE.test(t)) note = true;
        else if (RX_ORDER.test(t)) order = true;
      }
      if (note || order) return note ? 'note' : 'order';
      // страница Wareneingang (в том числе сразу после «Buchen»): сканы тоже считаем
      var we = [].slice.call(document.querySelectorAll('a,span,div,h3,h4,li,button')).some(function(e){
        return !e.children.length && /^(wareneingangspositionen|позиции (поступлени|приход)\S*)$/i.test(txt(e)) && vis(e);
      });
      return we ? 'we' : '';
    } catch (e) { return ''; }
  };

  // Открыли заказ или накладную: один раз ставим строку «Suche» на удобную высоту
  // (в заказе над ней остаются только кнопка «Lieferschein … hinzufügen (Pos)» и фильтр GTIN).
  var doneFor = null, seen = null, ticks = 0, touched = 0;
  ['touchstart', 'wheel', 'mousedown'].forEach(function(t){
    document.addEventListener(t, function(e){ if (e.isTrusted) touched = Date.now(); }, true);
  });
  function search(){
    return [].slice.call(document.querySelectorAll('input')).filter(function(e){
      return /^(suche|поиск)/i.test(e.getAttribute('placeholder') || '') && vis(e);
    })[0] || null;
  }
  function place(si){
    // высота как на скриншоте: треть ширины экрана от верха страницы
    var top = Math.round(Math.min(window.innerWidth, window.innerHeight) * 0.333);
    si.style.scrollMarginTop = top + 'px';
    si.scrollIntoView({ block: 'start' });
    // короткая страница не прокручивается до конца: добавляем место снизу
    if (si.getBoundingClientRect().top > top + 4 && !document.getElementById('__cgTopPad')) {
      var pad = document.createElement('div');
      pad.id = '__cgTopPad';
      pad.style.cssText = 'height:70vh;pointer-events:none';
      (document.getElementById('page-wrapper') || document.body).appendChild(pad);
      si.scrollIntoView({ block: 'start' });
    }
  }
  setInterval(function(){
    try {
      var si = window.__cgScanCtx() ? search() : null;
      if (!si) {
        doneFor = null; seen = null;
        var old = document.getElementById('__cgTopPad');
        if (old) old.remove();
        return;
      }
      if (si === doneFor) return;
      if (si !== seen) { seen = si; ticks = 0; touched = 0; return; }
      if (touched) { doneFor = si; return; }     // человек уже листает сам
      place(si);
      if (++ticks >= 4) doneFor = si;            // список догружается: поправляем ещё пару секунд
    } catch (e) {}
  }, 500);

  // Форма перемещения («Ziellagereinheit Code»): код со сканера приложения или внешнего сканера вводится как руками:
  // значок клавиатуры (не сканера) -> поле -> вставить код -> галочка. «LE hinzufügen» и «Umlagern» не нажимаются.
  var RX_PANEL = /bereit\s+(zum|zur|für)\s+scan|klicken\s+für\s+start\s*scan|готов\S*\s+к\s+сканир|нажмите\S*.{0,30}скан/i;
  var ICONS = 'button,[role=button],a,mat-icon,i,svg,img,[class*=icon]';
  function list(sel, root){ return [].slice.call((root || document).querySelectorAll(sel)).filter(vis); }
  function sig(e){ return String((e.outerHTML || '').slice(0, 400)).toLowerCase(); }
  function outer(a){ return a.filter(function(e){ return !a.some(function(o){ return o !== e && o.contains(e); }); }); }
  function labelled(e){ return RX_PANEL.test((e.getAttribute('placeholder') || '') + ' ' + (e.value || '') + ' ' + (e.children.length ? '' : e.textContent || '')); }
  function panel(){
    var a = list('input,textarea,div,span,p,label,button,a').filter(labelled)[0];
    if (a) return a;
    // надпись может стоять в одном блоке со значками: ищем сам кусок текста
    var w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null), n;
    while ((n = w.nextNode())) { var p = n.parentElement; if (p && RX_PANEL.test(n.nodeValue || '') && vis(p)) return p; }
    return null;
  }
  // окно подсчёта («Оприходование») с открытой внизу панелью «Bereit zum scannen»: код ждёт именно эта панель
  function palletPanel(){
    try { return !window.__cgRecvActive && !!window.__cgReceiptOpen && window.__cgReceiptOpen() && !!panel(); } catch (x) { return false; }
  }
  var told = false;
  setInterval(function(){
    var on = palletPanel() || !!(window.__cgErfWindow && window.__cgErfWindow());
    if (on !== told) { told = on; try { window.WmsBridge.codePanel(on); } catch (x) {} }
  }, 500);
  // касание значка «как пальцем»
  function finger(e){
    try {
      var r = e.getBoundingClientRect(), vv = window.visualViewport;
      return !!window.WmsBridge.realTap(r.left + r.width / 2 - (vv ? vv.offsetLeft : 0), r.top + r.height / 2 - (vv ? vv.offsetTop : 0), vv ? vv.width : window.innerWidth);
    } catch (x) { return false; }
  }
  window.__cgTransferForm = function(){
    return /ziellagereinheit|целев\S*\s+склад/i.test(document.body.innerText || document.body.textContent || '') && !!panel();
  };
  function tap(e){
    ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(t){
      try { e.dispatchEvent(new MouseEvent(t, { bubbles: true, cancelable: true, view: window })); } catch (x) {}
    });
    if (e.click) e.click(); else e.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
  }
  function keyboardIcon(anchor){
    for (var p = anchor, i = 0; i < 5 && p && p !== document.body; i++, p = p.parentElement) {
      var c = outer(list(ICONS, p).filter(function(e){ return e !== anchor && !e.contains(anchor); }));
      var named = c.filter(function(e){ return /keyboard|tastatur|клавиатур|keypad/.test(sig(e)); });
      if (named.length) return named[0];
      // без имени: из двух значков клавиатура слева, сканер справа
      if (c.length >= 2) return c.sort(function(a, b){ return a.getBoundingClientRect().left - b.getBoundingClientRect().left; })[0];
    }
    return null;
  }
  var queueBusy = false;
  function say(m){ try { window.WmsBridge.toast(m); } catch (x) {} }
  window.__cgTransferScan = function(code){
    if (!window.__cgTransferForm()) return false;
    return typeCode(code);
  };
  // внешний сканер в окне подсчёта: код вводится в панель так же, как руками; 'no' — панели нет, код идёт обычным путём
  window.__cgPanelScan = function(code){
    if (!palletPanel()) return 'no';
    if (!queueBusy && !keyboardIcon(panel()) && !list('.codepicker-manual-input input').length) return 'no';
    typeCode(code);
    return 'ok';
  };
  function typeCode(code){
    if (queueBusy) { say('Ещё вводится предыдущий код, повторите скан.'); return true; }
    var anchor = panel(), kb = keyboardIcon(anchor);
    // поле ручного ввода уже открыто (значок клавиатуры нажат раньше): сразу пишем в него
    var opened = list('.codepicker-manual-input input').filter(function(e){ return !e.disabled && !e.readOnly && !labelled(e); })[0];
    if (!kb && !opened) { say('Не нашёл значок клавиатуры. Код: ' + code); return true; }
    var textInputs = function(){ return list('input,textarea').filter(function(e){
      return !e.disabled && !e.readOnly && /^(text|search|tel|number|textarea|)$/i.test(e.type || '') && !labelled(e) && !e.closest('header,nav,.navbar,.topbar'); }); };
    var before = textInputs(), iconsBefore = list(ICONS), step = 0, inp = null, n = 0;
    queueBusy = true;
    window.__cgNoCam = true;
    window.__wmsAllowFocus = true;
    if (!opened) tap(kb);
    var iv = setInterval(function(){
      var fail = '';
      if (step === 0) {
        inp = opened || textInputs().filter(function(e){ return before.indexOf(e) < 0; })[0] || list('.codepicker-manual-input input').filter(function(e){ return !labelled(e); })[0];
        if (inp) {
          var proto = inp.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
          Object.getOwnPropertyDescriptor(proto, 'value').set.call(inp, String(code));
          ['input', 'change', 'keyup'].forEach(function(t){ inp.dispatchEvent(new Event(t, { bubbles: true })); });
          step = 1; n = 0;
          return;
        }
        if (n === 5 && kb) finger(kb);   // программное нажатие не подействовало
        if (++n > 16) fail = 'Поле для ввода не открылось. Код: ' + code;
      } else {
        var ok = null;
        for (var p = inp.parentElement, i = 0; i < 6 && p && p !== document.body && !ok; i++, p = p.parentElement) {
          var c = outer(list(ICONS + ',[class*=check]', p).filter(function(e){
            return e.type !== 'checkbox' && String(e.textContent || '').trim().length <= 3 && /fa-check|glyphicon-ok|icon-check|mdi-check|[">\s-]check[<"\s-]|✓|✔/.test(sig(e)); }));
          // сначала появившаяся после нажатия клавиатуры
          ok = c.filter(function(e){ return iconsBefore.indexOf(e) < 0; })[0] || c[0] || null;
        }
        if (ok) tap(ok.closest('button,[role=button],a') || ok);
        else if (++n <= 12) return;
        else fail = 'Код вставлен, но галочку не нашёл: нажмите её сами.';
      }
      if (step === 0 && !fail) return;
      clearInterval(iv);
      queueBusy = false; window.__cgNoCam = false; window.__wmsAllowFocus = false;
      if (fail) say(fail);
    }, 250);
    return true;
  }

  // Какая запись открыта: 'EB1234567[-01]' по строке «Nummer»; '-' — закрыта (в шапке нет «назад»); '' — неизвестно.
  function notes(){ try { return JSON.parse(localStorage.getItem('__cgNotes')) || {}; } catch (e) { return {}; } }
  // значение поля рядом с подписью в форме
  function field(rx){
    var els = document.querySelectorAll('label,span,div,td,th,dt,b,strong,p');
    for (var i = 0; i < els.length; i++) {
      var e = els[i];
      if (e.children.length || !rx.test(txt(e)) || !vis(e)) continue;
      var x = e.parentElement;
      for (var k = 0; k < 3 && x; k++, x = x.parentElement) {
        var inp = x.querySelectorAll('input');
        if (inp.length === 1) return String(inp[0].value || '').trim();
        if (inp.length > 1) break;
      }
    }
    return '';
  }
  var noteSent = '';
  setInterval(function(){
    try {
      var order = field(/^(ext\.? ?nummer|внешн\S* номер):?$/).toUpperCase();
      if (!/^EB\d{7}$/.test(order)) return;
      var note = field(/^(nummer|номер):?$/).toUpperCase();
      if (note.length < 2 || note === order || note + order === noteSent) return;
      var map = notes();
      Object.keys(map).forEach(function(k){ if (map[k] === order) delete map[k]; });
      map[note.toLowerCase()] = order;
      localStorage.setItem('__cgNotes', JSON.stringify(map));
      window.WmsBridge.newNote(order, note);
      noteSent = note + order;
    } catch (e) {}
  }, 500);
  window.__cgRec = function(){
    try {
      // накладная со своим номером (не EB…): тоже запись, её подсчёт запоминается
      var plain = '', isNote = window.__cgScanCtx() === 'note';
      var els = document.querySelectorAll('label,span,div,td,th,dt,b,strong,p');
      for (var i = 0; i < els.length; i++) {
        var e = els[i];
        if (e.children.length || !/^(nummer|номер):?$/.test(txt(e)) || !vis(e)) continue;
        var x = e.parentElement;
        for (var k = 0; k < 3 && x; k++, x = x.parentElement) {
          var m = /^(?:nummer|номер):? ?(eb\d{7}(?:-\d{2})?)$/.exec(txt(x));
          if (m) return m[1].toUpperCase();
          // номер Lieferschein, который человек изменил в форме создания
          var own = /^(?:nummer|номер):? ?(.+)$/.exec(txt(x));
          if (own && notes()[own[1]]) return own[1].toUpperCase();
          if (own && isNote && !plain && /^(?=.*\d)[a-z0-9][a-z0-9\-\/_.]{2,30}$/.test(own[1])) plain = own[1].toUpperCase();
        }
      }
      if (plain) return plain;
      // на экране позиции заказа / накладной — запись точно открыта, даже если её номер сейчас не виден
      var ctx = window.__cgScanCtx();
      if (ctx === 'order' || ctx === 'note') return '';
      var back = [].slice.call(document.querySelectorAll('.btn-back')).some(vis);
      // список заказов: номеров несколько, поля «Nummer» нет — запись закрыта, даже если есть кнопка «Назад»
      var nums = {};
      for (var j = 0; j < els.length; j++) {
        var n = !els[j].children.length && /^(eb\d{7})(-\d{2})?$/.exec(txt(els[j]));
        if (n && vis(els[j])) nums[n[1]] = 1;
      }
      if (Object.keys(nums).length >= 3) return '-';
      return back ? '' : '-';
    } catch (err) { return ''; }
  };
  var recSent = null, closedTicks = 0, leftAt = 0;
  // «Назад» из открытой записи (кнопка сайта или телефона): сразу считаем запись закрытой
  document.addEventListener('click', function(e){
    try {
      if (!e.target.closest || !e.target.closest('.btn-back')) return;
      if (window.__cgReceiptOpen && window.__cgReceiptOpen()) return;
      var r = window.__cgRec();
      if (!r || r === '-') return;
      window.WmsBridge.recordState('-'); recSent = '-'; leftAt = Date.now();
    } catch (err) {}
  }, true);
  setInterval(function(){
    if (Date.now() - leftAt < 1500) return;   // старая страница ещё на экране
    var r = window.__cgRec();
    // закрытие подтверждаем дважды: во время загрузки страница бывает пустой
    closedTicks = r === '-' ? closedTicks + 1 : 0;
    if (!r || r === recSent || (r === '-' && closedTicks < 3)) return;
    try { window.WmsBridge.recordState(r); recSent = r; } catch (err) {}
  }, 500);
})();
