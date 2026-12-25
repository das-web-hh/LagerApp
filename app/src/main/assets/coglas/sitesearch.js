/*
 * Поле поиска сайта: как только поле появилось, окно сразу показывается от него так, чтобы поиск встал под синей шапкой.
 * Поле не переносится и не закрепляется, шапка остаётся сайтовой. Нет поиска — ничего не трогаем.
 */
(function(){
  if (window.__cgSearchTop) return;
  window.__cgSearchTop = true;

  var touched = false, space = null;

  function vis(e){ try { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; } catch (x) { return false; } }
  function all(q, root){ return [].slice.call((root || document).querySelectorAll(q)); }
  function isSearch(e){
    var p = (e.getAttribute('placeholder') || e.getAttribute('aria-label') || '').trim();
    return /^(suche|search|поиск)/i.test(p) && /^(text|search|)$/i.test(e.getAttribute('type') || '');
  }
  function modal(){ return all('.modal,[role=dialog]').filter(vis).pop() || null; }
  function find(m){
    return all('input', m || document).filter(function(e){
      return isSearch(e) && vis(e) && !e.closest('.dropdown-menu,.datepicker,[class*=select2],nav,.navbar,.topbar');
    })[0] || null;
  }
  function header(){ return all('[data-cgpin], header.topbar nav.navbar, .topbar nav.navbar, nav.navbar-fixed-top').filter(vis)[0] || null; }
  // окно: название в шапке, номер записи, всплывающее окно
  var lastRec = '';
  function key(m){
    var h = header(), rec = '';
    try { rec = window.__cgRec ? window.__cgRec() : ''; } catch (x) {}
    if (rec) lastRec = rec;                      // пустой номер во время дорисовки не считается новым окном
    return [h ? (h.innerText || '').trim().split('\n')[0] : '', lastRec, m ? 'm' : ''].join('|');
  }
  function scroller(e){
    for (var p = e.parentElement; p && p !== document.body && p !== document.documentElement; p = p.parentElement) {
      if (/auto|scroll/.test(getComputedStyle(p).overflowY) && p.scrollHeight > p.clientHeight + 8) return p;
    }
    return null;   // прокручивается сама страница
  }

  var cur = '', until = 0, started = 0, lostAt = 0, frame = 0;
  ['touchstart', 'wheel'].forEach(function(t){ document.addEventListener(t, function(){ touched = true; }, { capture: true, passive: true }); });

  function run(){
    frame = 0;
    try {
      var m = modal(), inp = find(m), now = Date.now();
      if (!inp) {
        // поиска нет: через пару секунд убираем пустое место
        if (!lostAt) lostAt = now;
        else if (now - lostAt > 2000) { if (space) { space.remove(); space = null; } cur = ''; }
        return;
      }
      lostAt = 0;
      var k = key(m);
      // новое окно: другое название или номер, либо поле нарисовано заново и в нём не печатают
      if (k !== cur || (!inp.__cgSeen && document.activeElement !== inp)) { cur = k; started = now; until = now + 2500; touched = false; }
      inp.__cgSeen = true;
      if (touched || now > until) return;
      sched();                                     // подправляем на каждом кадре: анимации сайта не меняют разметку
      var box = scroller(inp), parent = box || m || document.body;
      if (!space || space.parentNode !== parent) {
        if (space) space.remove();
        space = document.createElement('div');     // пустое место внизу: поиск не сползает, когда результатов мало
        space.style.cssText = 'height:' + window.innerHeight + 'px;width:1px;pointer-events:none';
        parent.appendChild(space);
        box = scroller(inp);
      }
      var h = m ? null : header();
      var under = h && h.getBoundingClientRect().top <= 5 ? h.getBoundingClientRect().bottom : 0;
      if (box) under = Math.max(under, box.getBoundingClientRect().top);
      var delta = inp.getBoundingClientRect().top - under - 8;
      if (Math.abs(delta) > 1) { if (box) box.scrollTop += delta; else window.scrollBy(0, delta); }
    } catch (x) {}
  }
  // сразу после изменения страницы, ещё до показа кадра
  function sched(){ if (!frame) frame = requestAnimationFrame(run); }
  function changed(){
    var now = Date.now();
    // пока сайт дорисовывает окно, держим поиск дальше (не дольше 6 секунд)
    if (!touched && now <= until) until = Math.max(until, Math.min(started + 6000, now + 1500));
    sched();
  }
  // следим за страницей только когда переключатель включён
  var obs = null, iv = 0;
  window.__cgSetSearchTop = function(on){
    if (obs) { obs.disconnect(); obs = null; }
    clearInterval(iv);
    if (frame) { cancelAnimationFrame(frame); frame = 0; }
    if (space) { space.remove(); space = null; }
    cur = ''; touched = false;
    if (!on) return;
    obs = new MutationObserver(changed);
    obs.observe(document, { childList: true, subtree: true });
    iv = setInterval(sched, 300);
    sched();
  };
  try { if (window.WmsBridge && window.WmsBridge.searchTopOn()) window.__cgSetSearchTop(true); } catch (e) {}
})();
