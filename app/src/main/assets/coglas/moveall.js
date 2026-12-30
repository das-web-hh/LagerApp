/*
 * «Переместить всё»: после «Buchen» по шагам открывает на сайте перемещение всего содержимого палеты.
 * Приложение зовёт window.__cgMove(шаг) и повторяет вызов, пока не вернётся 'ok' (страница сайта открывается не мгновенно).
 *   pallet — нажать ссылку с номером палеты (NVE) в списке позиций прихода;
 *   move   — на странице палеты нажать «Gesamten Bestand umlagern»;
 *   form   — проверить, что открылась форма перемещения («Quelllagereinheit» / «Ziellagereinheit»).
 *   arm    — запомнить форму до сканирования кода цели;
 *   finish — после скана нажать «Umlagern», когда кнопка появилась (или стала активной).
 * «Buchen» скрипт не нажимает.
 */
(function(){
  if (window.__cgMoveVer === 5) return;
  window.__cgMoveVer = 5;
  var tappedAt = 0, tries = 0, shown = null, armed = null;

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

  // только сама «Umlagern» (не «Gesamten Bestand umlagern» и не пункты меню)
  var RX_UML = /^(umlagern|переместить|переложить|перенести)$/;
  function umlButton(){
    var b = document.querySelectorAll('button,a.btn,[role=button],input[type=submit]');
    for (var i = 0; i < b.length; i++) {
      var e = b[i], src = String(e.__cgSrc || (e.firstElementChild && e.firstElementChild.__cgSrc) || '').trim().toLowerCase();
      if (!vis(e) || (!RX_UML.test(txt(e)) && !RX_UML.test(src))) continue;
      if (e.disabled || /(^|\s)disabled(\s|$)/.test(String(e.className)) || e.getAttribute('aria-disabled') === 'true') continue;
      if (e.closest('nav,.navbar,.topbar,.sidebar')) continue;
      return e;
    }
    return null;
  }
  // что изменит скан: значения полей и длинные коды на странице (перевод надписей на это не влияет)
  function signature(){
    var v = [].slice.call(document.querySelectorAll('input:not([type=hidden]),textarea,select')).filter(vis).map(function(e){ return e.value; });
    return v.join('|') + '#' + (String(document.body.innerText || '').match(/\d{15,20}/g) || []).join(',');
  }

  window.__cgMove = function(step){
    try {
      if (step === 'pallet') {
        // номер палеты — синяя ссылка: длинный NVE или короткий номер вида 04833
        var c = [].slice.call(document.querySelectorAll('a,span,td,div,b,label')).filter(function(e){
          return vis(e) && e.children.length === 0 && /^\d{4,20}$/.test(String(e.textContent || '').trim()) && !e.closest('header,nav,.navbar,.topbar');
        }).filter(function(e){
          var a = e.closest('a') || e;
          if (a.tagName === 'A') return true;
          try { return getComputedStyle(a).cursor === 'pointer'; } catch (x) { return false; }
        });
        if (!c.length) return 'wait';
        // сначала длинный номер, затем с нулём впереди (04833), затем первый по порядку
        var num = function(e){ return String(e.textContent || '').trim(); };
        var best = c.filter(function(e){ return num(e).length >= 15; })[0] || c.filter(function(e){ return /^0\d{3,}$/.test(num(e)); })[0] || c[0];
        tap(best.closest('a') || best);
        return 'ok';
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
      if (step === 'arm') {
        armed = { had: !!umlButton(), sig: signature(), seen: 0 };
        return 'ok';
      }
      if (step === 'finish') {
        if (!armed || !RX_FORM.test(txt(document.body || document.documentElement))) return 'noform';
        var u = umlButton();
        if (!u) { armed.had = false; armed.seen = 0; return 'wait'; }
        // кнопка была ещё до скана: ждём, пока скан что-то изменит в форме
        if (armed.had && signature() === armed.sig) return 'wait';
        // три опроса подряд: сайт успевает дописать форму после скана
        if (++armed.seen < 3) return 'wait';
        armed = null;
        tap(u);
        return 'ok';
      }
      if (step === 'form') {
        return RX_FORM.test(txt(document.body || document.documentElement)) ? 'ok' : 'wait';
      }
    } catch (x) { return 'error ' + x; }
    return 'wait';
  };
})();
