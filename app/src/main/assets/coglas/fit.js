// 1) кнопка «→» приложения нажимает «Lieferschein mit offener Bestellmenge hinzufügen (Pos)»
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
  window.__cgAddDn = function(){ var e = find(); if (e && !e.disabled) e.click(); };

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
      var on = !!find();
      // повторяем раз в несколько секунд: приложение могло перезапустить окно
      if (on !== sent || Date.now() - sentAt > 3000) { sent = on; sentAt = Date.now(); window.WmsBridge.dnPresent(on); }
      fit();
    } catch (x) {}
  }, 700);
})();
