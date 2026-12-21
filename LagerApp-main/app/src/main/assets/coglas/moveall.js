/*
 * «Переместить всё»: после «Buchen» по шагам открывает на сайте перемещение всего содержимого палеты.
 * Приложение зовёт window.__cgMove(шаг) и повторяет вызов, пока не вернётся 'ok' (страница сайта открывается не мгновенно).
 *   pallet — нажать ссылку с номером палеты (NVE) в списке позиций прихода;
 *   move   — на странице палеты нажать «Gesamten Bestand umlagern»;
 *   form   — проверить, что открылась форма перемещения («Quelllagereinheit» / «Ziellagereinheit»).
 * «Buchen» и «Umlagern» скрипт не нажимает: остаётся только отсканировать код цели.
 */
(function(){
  if (window.__cgMoveVer === 3) return;
  window.__cgMoveVer = 3;
  var tappedAt = 0, tries = 0, shown = null;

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

  // надпись на странице: текст поля (placeholder / value) или любой кусок текста, даже если рядом с ним в том же блоке значки
  function find(rx){
    var l = document.querySelectorAll('input,textarea');
    for (var i = 0; i < l.length; i++) {
      var e = l[i];
      if (vis(e) && rx.test((e.getAttribute('placeholder') || '') + ' ' + (e.value || ''))) return { el: e, rect: e.getBoundingClientRect() };
    }
    var w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null), n;
    while ((n = w.nextNode())) {
      var p = n.parentElement;
      if (!p || !rx.test(String(n.nodeValue || '').replace(/[\u00AD\u200B\u00A0]/g, ' ')) || !vis(p)) continue;
      var g = document.createRange();
      g.selectNodeContents(n);
      return { el: p, rect: g.getBoundingClientRect() };
    }
    return null;
  }
  // касание, как пальцем, в середину надписи (координаты видимой части страницы)
  function finger(f){
    try {
      var r = f.el.tagName === 'INPUT' || f.el.tagName === 'TEXTAREA' ? f.el.getBoundingClientRect() : f.rect;
      var vv = window.visualViewport;
      var x = r.left + r.width * (f.el.tagName === 'INPUT' ? 0.35 : 0.5) - (vv ? vv.offsetLeft : 0);
      var y = r.top + r.height / 2 - (vv ? vv.offsetTop : 0);
      return !!(window.WmsBridge && window.WmsBridge.realTap && window.WmsBridge.realTap(x, y, vv ? vv.width : window.innerWidth));
    } catch (x) { return false; }
  }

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
        if (find(/bereit\s+(zum|zur|für)\s+scan|готов\S*\s+к\s+сканир/i)) return 'ok';
        var f = find(/klicken\s+für\s+start\s*scan|(нажмите|клик)\S*.{0,30}скан/i);
        // повторно не нажимаем сразу: сайту нужно время сменить надпись
        if (!f || Date.now() - tappedAt < 2000) return 'wait';
        // сначала показываем надпись на экране, нажимаем на следующем опросе (когда прокрутка закончилась)
        if (shown !== f.el) { shown = f.el; try { f.el.scrollIntoView({ block: 'center', behavior: 'instant' }); } catch (x) {} return 'wait'; }
        tappedAt = Date.now();
        window.__cgNoCam = true;
        window.__wmsAllowFocus = true;
        // по очереди: настоящее касание пальцем по самой надписи, затем нажатие из скрипта
        if (tries++ % 2 !== 0 || !finger(f)) tap(f.el);
        setTimeout(function(){ window.__cgNoCam = false; window.__wmsAllowFocus = false; }, 4000);
        return 'wait';
      }
      if (step === 'form') {
        return RX_FORM.test(txt(document.body || document.documentElement)) ? 'ok' : 'wait';
      }
    } catch (x) { return 'error ' + x; }
    return 'wait';
  };
})();
