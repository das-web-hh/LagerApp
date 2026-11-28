(function(){
  if (window.__cgPin) return;
  window.__cgPin = true;

  // Шапка сайта остаётся такой, как её рисует сайт (размер, вкладки, кнопки не меняются).
  // Вертикальный экран: шапка закреплена наверху видимой части экрана и не уезжает при прокрутке и масштабировании.
  // Горизонтальный экран: шапка обычная и уезжает вверх вместе со страницей.
  var bar = null;

  function vis(e){ try { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; } catch (x) { return false; } }

  function addStyle(){
    if (document.getElementById('__cgPinCss')) return;
    var s = document.createElement('style');
    s.id = '__cgPinCss';
    s.textContent = '[data-cgpin]{position:fixed!important;top:0!important;left:0!important;right:0!important;margin:0!important;' +
      'z-index:2147483000!important;transform-origin:0 0!important;transition:none!important;}';
    (document.head || document.documentElement).appendChild(s);
  }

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

  function release(){
    if (!bar) return;
    try { bar.removeAttribute('data-cgpin'); bar.style.removeProperty('transform'); } catch (x) {}
  }

  function place(){
    if (!bar || !bar.isConnected) {
      bar = findBar();
      if (!bar) return;
    }
    var L = false;
    try { L = !!window.WmsBridge.isLand(); } catch (x) {}
    if (L) { release(); return; }
    addStyle();
    bar.setAttribute('data-cgpin', '1');
    var vv = window.visualViewport;
    var lw = document.documentElement.clientWidth || window.innerWidth;
    var vw = vv ? vv.width : lw;
    var ox = vv ? vv.offsetLeft : 0, oy = vv ? vv.offsetTop : 0;
    var k = vw / lw;
    bar.style.setProperty('transform', 'translate(' + ox + 'px,' + oy + 'px) scale(' + k + ')', 'important');
  }

  var raf = 0;
  function sched(){ if (raf) return; raf = requestAnimationFrame(function(){ raf = 0; place(); }); }
  try {
    window.addEventListener('scroll', sched, true);
    window.addEventListener('resize', sched);
    if (window.visualViewport) {
      window.visualViewport.addEventListener('scroll', sched);
      window.visualViewport.addEventListener('resize', sched);
    }
  } catch (x) {}
  // сайт одностраничный: шапка может пересоздаться — раз в секунду проверяем
  setInterval(function(){ try { place(); } catch (x) {} }, 1000);
  try { place(); } catch (x) {}

  window.__cgBarPlace = function(){ try { place(); } catch (x) {} };
})();
