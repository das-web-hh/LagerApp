/*
 * «Переместить всё»: после «Buchen» по шагам открывает на сайте перемещение всего содержимого палеты.
 * Приложение зовёт window.__cgMove(шаг) и повторяет вызов, пока не вернётся 'ok' (страница сайта открывается не мгновенно).
 *   pallet — нажать ссылку с номером палеты (NVE) в списке позиций прихода;
 *   move   — на странице палеты нажать «Gesamten Bestand umlagern»;
 *   form   — проверить, что открылась форма перемещения («Quelllagereinheit» / «Ziellagereinheit»).
 * «Buchen» и «Umlagern» скрипт не нажимает: остаётся только отсканировать код цели.
 */
(function(){
  if (window.__cgMoveVer === 1) return;
  window.__cgMoveVer = 1;

  function vis(e){ try { var r = e.getBoundingClientRect(); if (r.width <= 0 || r.height <= 0) return false; var cs = getComputedStyle(e); return cs.visibility !== 'hidden' && cs.display !== 'none'; } catch (x) { return false; } }
  function txt(e){ return String((e.innerText || e.textContent || e.value || '')).replace(/[\u00AD\u200B\u00A0]/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase(); }
  function tap(e){
    try { e.scrollIntoView({ block: 'center' }); } catch (x) {}
    ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(t){
      try { e.dispatchEvent(/^pointer/.test(t) ? new PointerEvent(t, { bubbles: true, cancelable: true, pointerType: 'touch', isPrimary: true, view: window }) : new MouseEvent(t, { bubbles: true, cancelable: true, view: window })); } catch (x) {}
    });
    try { e.click(); } catch (x) {}
  }
  var RX_MOVE = /gesamten\s+bestand\s+umlagern|(переместить|перенести|переложить)\s+(весь|всё|все|целиком)|весь\s+(запас|остаток)\S*\s+(переместить|перенести)/;
  var RX_FORM = /quelllagereinheit|ziellagereinheit|исходн\S*\s+склад\S*\s+единиц|целев\S*\s+склад\S*\s+единиц/;

  window.__cgMove = function(step){
    try {
      if (step === 'pallet') {
        var c = [].slice.call(document.querySelectorAll('a,span,td,div,b,label')).filter(function(e){
          return vis(e) && e.children.length === 0 && /^\d{15,20}$/.test(String(e.textContent || '').trim()) && !e.closest('header,nav,.navbar,.topbar');
        });
        for (var i = 0; i < c.length; i++) {
          var a = c[i].closest('a') || c[i];
          var pointer = a.tagName === 'A' || (function(){ try { return getComputedStyle(a).cursor === 'pointer'; } catch (x) { return false; } })();
          if (pointer) { tap(a); return 'ok'; }
        }
        return 'wait';
      }
      if (step === 'move') {
        var bs = [].slice.call(document.querySelectorAll('button,a.btn,[role=button]')).filter(function(b){ return vis(b) && !b.disabled && RX_MOVE.test(txt(b)); });
        if (!bs.length) return 'wait';
        tap(bs[0]);
        return 'ok';
      }
      if (step === 'form') {
        return RX_FORM.test(txt(document.body || document.documentElement)) ? 'ok' : 'wait';
      }
    } catch (x) { return 'error ' + x; }
    return 'wait';
  };
})();
