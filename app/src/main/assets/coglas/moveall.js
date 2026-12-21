/*
 * «Переместить всё»: после «Buchen» по шагам открывает на сайте перемещение всего содержимого палеты.
 * Приложение зовёт window.__cgMove(шаг) и повторяет вызов, пока не вернётся 'ok' (страница сайта открывается не мгновенно).
 *   pallet — нажать ссылку с номером палеты (NVE) в списке позиций прихода;
 *   move   — на странице палеты нажать «Gesamten Bestand umlagern»;
 *   form   — проверить, что открылась форма перемещения («Quelllagereinheit» / «Ziellagereinheit»).
 * «Buchen» и «Umlagern» скрипт не нажимает: остаётся только отсканировать код цели.
 */
(function(){
  if (window.__cgMoveVer === 2) return;
  window.__cgMoveVer = 2;
  var tappedAt = 0;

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
      if (step === 'ready') {
        // поле кода цели: нажимаем по надписи «Klicken für Start Scan», пока не станет «Bereit zum scannen». Камера не нужна.
        var RX_ON = /bereit\s+(zum|zur|für)\s+scan|готов\S*\s+к\s+сканир/;
        var RX_OFF = /klicken\s+für\s+start\s*scan|нажмите\S*.{0,30}скан/;
        var label = function(e){ return ((e.getAttribute('placeholder') || '') + ' ' + (e.value || '') + ' ' + (e.children.length ? '' : e.textContent || '')).toLowerCase(); };
        var els = [].slice.call(document.querySelectorAll('input,textarea,div,span,button,a,label,p')).filter(vis);
        if (els.some(function(e){ return RX_ON.test(label(e)); })) return 'ok';
        var f = els.filter(function(e){ return RX_OFF.test(label(e)); })[0];
        // повторно не нажимаем сразу: сайту нужно время сменить надпись
        if (f && Date.now() - tappedAt > 2500) {
          tappedAt = Date.now();
          window.__cgNoCam = true;
          window.__wmsAllowFocus = true;
          try { f.focus(); } catch (x) {}
          tap(f);
          setTimeout(function(){ window.__cgNoCam = false; window.__wmsAllowFocus = false; }, 4000);
        }
        return 'wait';
      }
      if (step === 'form') {
        return RX_FORM.test(txt(document.body || document.documentElement)) ? 'ok' : 'wait';
      }
    } catch (x) { return 'error ' + x; }
    return 'wait';
  };
})();
