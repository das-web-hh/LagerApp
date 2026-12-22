(function(){
  if (window.__cgScanHdr) return;
  window.__cgScanHdr = true;

  // Жёлто-оранжевая кнопка «Скан» в шапке самого сайта (слева от гамбургера). Только вертикальный экран:
  // в горизонтальном положении кнопка скрыта, там работают плавающие кнопки приложения.
  // Шапку сайта скрипт не переделывает: добавляется одна кнопка поверх свободного места.
  var bar = null, btn = null;

  function vis(e){ try { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; } catch (x) { return false; } }
  function report(v){ try { window.WmsBridge.barFound(!!v); } catch (x) {} }

  function findBar(){
    var n = document.querySelector('header.topbar nav.navbar, .topbar nav.navbar, nav.navbar-fixed-top');
    if (n && vis(n)) return n;
    var W = window.innerWidth || document.documentElement.clientWidth;
    var seeds = [].slice.call(document.querySelectorAll('a.navbar-tab-link,a.profile-link,#dropdownProfile,.topbar-menu'));
    for (var i = 0; i < seeds.length; i++) {
      var p = seeds[i], best = null;
      if (!vis(p)) continue;
      while (p && p !== document.body && p !== document.documentElement) {
        var r = p.getBoundingClientRect();
        if (r.height > 170) break;
        if (r.width >= W * 0.85 && r.height >= 24 && r.top + (window.scrollY || 0) < 200) best = p;
        p = p.parentElement;
      }
      if (best) return best;
    }
    return null;
  }

  function addStyle(){
    if (document.getElementById('__cgScanCss')) return;
    var s = document.createElement('style');
    s.id = '__cgScanCss';
    s.textContent =
      '#__cgScanBtn{position:absolute!important;top:50%!important;transform:translateY(-50%)!important;margin:0!important;' +
      'width:46px!important;height:80%!important;max-height:44px!important;min-height:28px!important;border:0!important;border-radius:8px!important;' +
      'background:#FFA000!important;box-shadow:0 1px 4px rgba(0,0,0,.35)!important;display:flex!important;align-items:center!important;' +
      'justify-content:center!important;padding:0!important;cursor:pointer!important;z-index:2147483001!important;' +
      'user-select:none!important;-webkit-user-select:none!important;-webkit-touch-callout:none!important;touch-action:none!important;}' +
      '#__cgScanBtn svg{width:26px!important;height:26px!important;fill:none!important;stroke:#212121!important;stroke-width:2!important;stroke-linecap:round!important;}';
    (document.head || document.documentElement).appendChild(s);
  }

  function hamburger(){
    var h = bar.querySelector('#dropdownProfile,.topbar-menu-link,.topbar-menu');
    if (h && vis(h)) return h;
    var br = bar.getBoundingClientRect(), best = null, bx = -1e9;
    [].slice.call(bar.querySelectorAll('a,button,[role=button]')).forEach(function(e){
      if (e.id === '__cgScanBtn') return;
      var r = e.getBoundingClientRect();
      if (r.width < 8 || r.height < 8 || r.width > br.width * 0.4) return;
      if (r.right > bx + 1) { bx = r.right; best = e; }
    });
    return best;
  }

  function ensureBtn(){
    if (btn && btn.parentNode === bar) return;
    addStyle();
    btn = document.createElement('button');
    btn.id = '__cgScanBtn';
    btn.type = 'button';
    btn.setAttribute('aria-label', 'Скан');
    btn.innerHTML = '<svg viewBox="0 0 24 24"><path d="M3 8V5a2 2 0 0 1 2-2h3M16 3h3a2 2 0 0 1 2 2v3M21 16v3a2 2 0 0 1-2 2h-3M8 21H5a2 2 0 0 1-2-2v-3M7 8v8M11 8v8M15 8v8M18 8v8"/></svg>';
    // короткое нажатие — сканер кода, долгое (0,6 с) — сканер документа дня
    var last = 0, hold = null, held = false, sx = 0, sy = 0;
    var stop = function(e){ try { e.preventDefault(); e.stopPropagation(); } catch (x) {} };
    var cancel = function(){ clearTimeout(hold); hold = null; };
    var go = function(e){
      stop(e);
      cancel();
      if (held) return;           // это отпустили палец после долгого нажатия
      var now = Date.now();
      if (now - last < 600) return;   // click после touchend не открывает сканер второй раз
      last = now;
      try { if (window.WmsBridge.scanBtn) window.WmsBridge.scanBtn(); else window.WmsBridge.scan(); } catch (x) {}
    };
    btn.addEventListener('touchstart', function(e){
      cancel();
      held = false;
      var p = e.touches[0]; sx = p.clientX; sy = p.clientY;
      hold = setTimeout(function(){
        held = true;
        try { window.WmsBridge.scanDoc(); } catch (x) {}
      }, 600);
    }, true);
    btn.addEventListener('touchmove', function(e){
      var p = e.touches[0];
      if (Math.abs(p.clientX - sx) > 14 || Math.abs(p.clientY - sy) > 14) cancel();
    }, true);
    btn.addEventListener('touchcancel', cancel, true);
    btn.addEventListener('contextmenu', stop, true);
    btn.addEventListener('click', go, true);
    btn.addEventListener('touchend', go, true);
    bar.appendChild(btn);
  }

  function place(){
    var L = false;
    try { L = !!window.WmsBridge.isLand(); } catch (x) {}
    if (!bar || !bar.isConnected) { bar = findBar(); btn = null; }
    if (!bar) { report(false); return; }
    ensureBtn();
    if (L) { btn.style.setProperty('display', 'none', 'important'); report(false); return; }
    btn.style.removeProperty('display');
    // шапка может быть уменьшена transform (закреплена на экране): переводим экранные размеры в размеры страницы
    var br = bar.getBoundingClientRect();
    var k = bar.offsetWidth > 0 ? br.width / bar.offsetWidth : 1;
    if (!(k > 0.05)) k = 1;
    var right = 60;
    var h = hamburger();
    if (h) {
      var hr = h.getBoundingClientRect();
      if (hr.width > 4) right = Math.max(10, (br.right - hr.left) / k + 8);
    }
    btn.style.setProperty('right', Math.round(right) + 'px', 'important');
    report(true);
  }

  var raf = 0;
  function sched(){ if (raf) return; raf = requestAnimationFrame(function(){ raf = 0; try { place(); } catch (x) {} }); }
  try {
    window.addEventListener('resize', sched);
    window.addEventListener('orientationchange', sched);
  } catch (x) {}
  // сайт одностраничный: шапка может пересоздаться — проверяем раз в секунду
  setInterval(function(){ try { place(); } catch (x) {} }, 1000);
  try { place(); } catch (x) {}
})();
