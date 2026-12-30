// 1) кнопка «→» приложения нажимает «Lieferschein mit offener Bestellmenge hinzufügen (Pos)»
//    или «Manuelle Vereinnahmung (Pos) offener Menge» — что есть на странице,
//    или «Verarbeiten»; в вопросе про неотсканированные штрихкоды — «Bestätigen»
// 2) страница, уехавшая под шапку или недорисованная до низа, возвращается на место
(function(){
  if (window.__cgFit) return;
  window.__cgFit = 1;
  var RX = /(lieferschein|delivery note).*(offener bestellmenge|open order).*\(pos/i, sent = null, sentAt = 0;
  function source(e){
    var t = String(e.textContent || '');
    if (e.__cgSrc) t += ' ' + e.__cgSrc;
    var k = e.querySelectorAll('*');
    for (var i = 0; i < k.length; i++) if (k[i].__cgSrc) t += ' ' + k[i].__cgSrc;
    return t.replace(/\s+/g, ' ');
  }
  function find(){
    var b = document.querySelectorAll('button,a.btn,[role=button]');
    for (var i = 0; i < b.length; i++) {
      var e = b[i];
      // скрытые вкладки сайта не считаются; спрятанная при прокрутке шапка — считается
      if (RX.test(source(e)) && (e.getClientRects().length || e.closest('[data-cghd]'))) return e;
    }
    return null;
  }
  // форма нового Lieferschein: видны поле «Ext. Nummer» и кнопка «Lieferschein hinzufügen»
  function shown(e){ return e.getClientRects().length > 0; }
  function formButton(){
    var lab = [].filter.call(document.querySelectorAll('label,span,div,td,th,dt,b,strong,p'), function(e){
      return !e.children.length && /^(ext\.? ?nummer|внешн\S* номер)\s*[*:]?$/i.test(String(e.textContent || '').trim()) && shown(e);
    })[0];
    if (!lab) return null;
    var root = lab.closest('.modal,[role=dialog]') || document;
    var b = [].filter.call(root.querySelectorAll('button,a.btn,[role=button],input[type=submit]'), shown);
    function pick(rx){
      return b.filter(function(e){
        var t = (source(e) + ' ' + (e.value || '')).trim();
        // «…mit offener Bestellmenge hinzufügen» — это кнопки заказа, а не формы
        return rx.test(t) && !/\(pos|offener bestellmenge|open order|открыт|остав/i.test(t);
      }).pop() || null;
    }
    return pick(/(lieferschein|delivery note|накладн).*(hinzufügen|add|добав)|(add|добавить).*(delivery note|накладн)/i)
      || pick(/^(hinzufügen|add|добавить)$/i);
  }
  // «Manuelle Vereinnahmung (Pos) offener Menge»: сама кнопка, не «▼» у её края
  var RX_MAN = /(manuelle vereinnahmung|ручное оприходование)\s*\(\s*(pos|поз)/i;
  function manual(){
    var b = document.querySelectorAll('button,a.btn,[role=button]');
    // открыто окно поверх страницы: кнопку под ним не нажимаем
    var modal = [].filter.call(document.querySelectorAll('.modal,[role=dialog]'), shown)[0];
    for (var i = 0; i < b.length; i++) {
      var e = b[i];
      if (/dropdown-toggle/.test(String(e.className)) || !RX_MAN.test(source(e))) continue;
      if (modal && !modal.contains(e)) continue;
      if (e.getClientRects().length || e.closest('[data-cghd]')) return e;
    }
    return null;
  }
  // «Verarbeiten» (с переводом — «Обработать»); если открыто окно поверх страницы, только в нём
  var RX_PROC = /(^|\s)(verarbeiten|обработать)(\s|$)/i, procSince = 0, procAt = 0;
  function proc(){
    if (window.__cgRecvActive) return null;   // идёт автоприёмка приложения
    var b = document.querySelectorAll('button,a.btn,[role=button],input[type=submit],input[type=button]');
    var modal = [].filter.call(document.querySelectorAll('.modal,[role=dialog]'), shown)[0];
    for (var i = 0; i < b.length; i++) {
      var e = b[i];
      if (/dropdown-toggle/.test(String(e.className)) || !RX_PROC.test(source(e) + ' ' + (e.value || ''))) continue;
      if (modal && !modal.contains(e)) continue;
      if (shown(e)) return e;
    }
    return null;
  }
  // вопрос после «Verarbeiten»: «Mindestens ein Barcode wurde nicht gescannt. Fehlende Barcodes werden generiert.»
  // Ищем «Bestätigen» только в этом окне — другие вопросы сайта стрелка не подтверждает.
  var RX_OK = /(^|\s)(bestätigen|подтвердить)(\s|$)/i;
  var RX_ASK = /(barcode|штрих).*(nicht gescannt|werden generiert|не (был\S* )?(от)?сканирован|сгенерир)/i;
  function confirmOk(){
    if (window.__cgRecvActive) return null;
    var b = document.querySelectorAll('button,a.btn,[role=button],input[type=submit],input[type=button]');
    for (var i = 0; i < b.length; i++) {
      var e = b[i];
      if (!shown(e) || !RX_OK.test(source(e) + ' ' + (e.value || ''))) continue;
      for (var p = e.parentElement; p && p !== document.body; p = p.parentElement) if (RX_ASK.test(source(p))) return e;
    }
    return null;
  }
  var pressedAt = 0;
  window.__cgAddDn = function(){
    // открыт вопрос про штрихкоды: повторная «→» нажимает «Bestätigen» (защита только от случайного двойного тапа)
    var ok = confirmOk();
    if (ok) { if (!ok.disabled && Date.now() - procAt >= 700) ok.click(); return; }
    // на странице заказа нажимаем только «… hinzufügen (Pos)»
    var d = find(), f = d ? null : formButton(), v = d || f ? null : proc(), e = d || f || v || manual();
    if (!e || e.disabled || /(^|\s)disabled(\s|$)/.test(String(e.className))) return;
    // двойное нажатие на форме не должно создать две накладные
    if (f) {
      if (Date.now() - pressedAt < 3000) return; pressedAt = Date.now();
      if (window.__cgArmOpenManual) window.__cgArmOpenManual();
    }
    // стрелка стоит на том же месте, что и для прошлой кнопки: двойной тап не должен сразу «Verarbeiten»,
    // и повторно в течение 3 секунд не нажимаем
    if (v) { if (!procSince || Date.now() - procSince < 1000 || Date.now() - procAt < 3000) return; procAt = Date.now(); }
    e.click();
  };

  function fit(){
    var H = window.innerHeight, W = window.innerWidth;
    var a = document.activeElement;
    if (a && /^(INPUT|TEXTAREA|SELECT)$/.test(a.tagName)) return;   // открыта клавиатура
    var els = [document.getElementById('page-wrapper'), document.body].concat([].slice.call(document.querySelectorAll('div,section,main')));
    for (var i = 0; i < els.length; i++) {
      var e = els[i];
      if (!e || e.clientWidth < W * 0.6 || e.clientHeight < 200) continue;
      if (e.scrollHeight <= e.clientHeight + 8) continue;
      if (e.closest('.modal,.dropdown-menu,.collapsing')) continue;
      var o = getComputedStyle(e).overflowY;
      if (o !== 'hidden' && o !== 'auto' && o !== 'scroll') continue;
      // пальцем такой блок не прокрутить: если его сдвинула программа, возвращаем наверх
      if (o === 'hidden' && e.scrollTop > 0) e.scrollTop = 0;
      var r = e.getBoundingClientRect();
      var need = Math.round(H - r.top);
      // содержимое обрезано, а под блоком пусто: дотягиваем до низа экрана
      if (r.top >= 0 && r.top < H / 2 && H - r.bottom > 80) {
        e.style.setProperty('height', need + 'px', 'important');
        e.style.setProperty('max-height', 'none', 'important');
      }
    }
  }
  setInterval(function(){
    try {
      var v = proc();
      if (!v) procSince = 0; else if (!procSince) procSince = Date.now();
      var on = !!(confirmOk() || v || formButton() || find() || manual());
      // повторяем раз в несколько секунд: приложение могло перезапустить окно
      if (on !== sent || Date.now() - sentAt > 3000) { sent = on; sentAt = Date.now(); window.WmsBridge.dnPresent(on); }
    } catch (x) {}
  }, 700);
})();
