/*
 * Поисковик сайта («Suche» / «Поиск») на самом верху окна сайта, шапка сайта — сразу под ним.
 * Кроме заказов (Bestellungen) и накладных (Lieferscheine): там всё остаётся как настроено.
 * Поле не переносится и не копируется: это то же поле сайта, только закреплённое наверху.
 */
(function(){
  if (window.__cgSearchTop) return;
  window.__cgSearchTop = true;

  // окна сайта, которые не трогаем
  var SKIP = /^(GoodsInOrder\.Forms\.|DeliveryNote\.Forms\.)/;

  // какое окно сайта открыто: по его запросам (адрес страницы у сайта всегда один)
  var form = '', seq = 0, seen = 0;
  function note(url){
    try {
      var u = String(url);
      var m = /[?&](?:formKey|actionKey)=([A-Za-z0-9_.]+)/.exec(u);
      if (!m) return;
      var f = m[1].split('.LayoutItems')[0];
      if (f !== form) { form = f; seq++; sched(); }
    } catch (e) {}
  }
  try {
    var xo = XMLHttpRequest.prototype.open, xs = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(m, u){ this.__cgSU = u; return xo.apply(this, arguments); };
    // свои запросы приложения (__cgOwn) окно сайта не меняют
    XMLHttpRequest.prototype.send = function(){ if (!this.__cgOwn) note(this.__cgSU); return xs.apply(this, arguments); };
    var of = window.fetch;
    if (of) window.fetch = function(i){ note(i && i.url ? i.url : i); return of.apply(this, arguments); };
  } catch (e) {}

  var box = null, padded = false, oldPad = '';
  var PROPS = ['position','top','left','width','max-width','margin','z-index','transform','transform-origin','background','box-sizing','padding','transition'];

  function vis(e){ try { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; } catch (x) { return false; } }
  function isSearch(e){
    var p = (e.getAttribute('placeholder') || e.getAttribute('aria-label') || '').trim();
    return /^(suche|search|поиск)/i.test(p) && /^(text|search|)$/i.test(e.getAttribute('type') || '');
  }
  function find(){
    var l = document.querySelectorAll('input');
    for (var i = 0; i < l.length; i++) {
      var e = l[i];
      if (!isSearch(e) || !vis(e)) continue;
      if (e.closest('.modal,.dropdown-menu,.datepicker,[class*=select2],nav,.navbar,.topbar')) continue;
      return e;
    }
    return null;
  }
  function modalOpen(){
    var l = document.querySelectorAll('.modal,[role=dialog]');
    for (var i = 0; i < l.length; i++) if (vis(l[i])) return true;
    return false;
  }
  function set(el, k, v){ el.style.setProperty(k, v, 'important'); }

  function release(){
    if (box) {
      var b = box; box = null;
      try {
        PROPS.forEach(function(k){ b.style.removeProperty(k); });
        if (b.__cgStyle !== null && b.__cgStyle !== undefined) b.setAttribute('style', b.__cgStyle);
        b.removeAttribute('data-cgsearch');
      } catch (x) {}
    }
    if (padded && document.body) { document.body.style.paddingTop = oldPad; padded = false; }
    if (window.__cgSearchH) { window.__cgSearchH = 0; if (window.__cgBarPlace) window.__cgBarPlace(); }
  }

  function place(){
    var inp = find();
    if (!inp) { release(); return; }
    // к какому окну относится поле: запоминаем на самом поле (вкладки сайта могут открываться без новых запросов)
    if (seen !== seq || inp.__cgForm === undefined) { inp.__cgForm = form; seen = seq; }
    var order = '';
    try { order = window.__cgScanCtx ? window.__cgScanCtx() : ''; } catch (x) {}
    if (SKIP.test(inp.__cgForm) || order || modalOpen()) { release(); return; }

    // вместе с полем поднимаются и его кнопки (лупа, очистка), если они в одной группе
    var b = inp.closest('.input-group') || inp;
    if (box !== b) {
      release();
      box = b;
      b.__cgStyle = b.getAttribute('style');
      b.setAttribute('data-cgsearch', '1');
    }
    var vv = window.visualViewport;
    var lw = document.documentElement.clientWidth || window.innerWidth;
    var k = (vv ? vv.width : lw) / lw;
    var ox = vv ? vv.offsetLeft : 0, oy = vv ? vv.offsetTop : 0;
    set(b, 'transition', 'none'); set(b, 'position', 'fixed'); set(b, 'top', '0'); set(b, 'left', '0');
    set(b, 'width', lw + 'px'); set(b, 'max-width', 'none'); set(b, 'margin', '0'); set(b, 'box-sizing', 'border-box');
    set(b, 'z-index', '2147483000'); set(b, 'transform-origin', '0 0'); set(b, 'background', '#fff');
    if (b !== inp) set(b, 'padding', '4px 6px');
    // у блоков сайта бывает своя система координат (transform): меряем, где поле оказалось, и сдвигаем к верху экрана
    set(b, 'transform', 'scale(' + k + ')');
    var r = b.getBoundingClientRect();
    set(b, 'transform', 'translate(' + (ox - r.left) + 'px,' + (oy - r.top) + 'px) scale(' + k + ')');

    var h = b.offsetHeight;
    if (!padded) { oldPad = document.body.style.paddingTop; padded = true; b.__cgBase = parseFloat(getComputedStyle(document.body).paddingTop) || 0; }
    // страница опускается на высоту поля, чтобы шапка и поле не закрывали начало списка
    var pad = ((b.__cgBase || 0) + h) + 'px';
    if (document.body.style.paddingTop !== pad) document.body.style.paddingTop = pad;
    if (window.__cgSearchH !== h) { window.__cgSearchH = h; if (window.__cgBarPlace) window.__cgBarPlace(); }
  }

  var raf = 0;
  function sched(){ if (raf) return; raf = requestAnimationFrame(function(){ raf = 0; try { place(); } catch (x) {} }); }
  try {
    window.addEventListener('scroll', sched, true);
    window.addEventListener('resize', sched);
    if (window.visualViewport) {
      window.visualViewport.addEventListener('scroll', sched);
      window.visualViewport.addEventListener('resize', sched);
    }
    document.addEventListener('click', function(){ setTimeout(sched, 60); setTimeout(sched, 400); }, true);
  } catch (x) {}
  setInterval(function(){ try { place(); } catch (x) {} }, 500);
})();
