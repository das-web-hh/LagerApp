/*
 * Окно «Vereinnahmung» (Ladeeinheit / Typ): отсканированный код вводится через «Erfassen».
 * Приложение: open() нажимает значок штрих-кода -> ready() панель открылась -> печатает код как внешний сканер
 * -> done() код появился; не появился -> manual() (клавиатура -> поле -> галочка, scanctx.js).
 */
(function(){
  if (window.__cgErf) return;
  function vis(e){ try { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; } catch (x) { return false; } }
  function txt(e){ return String(e.innerText || e.textContent || e.value || '').replace(/[\u00AD\u200B\u00A0]/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase(); }
  function list(s){ return [].slice.call(document.querySelectorAll(s)).filter(vis); }
  // значки «Erfassen» всех позиций: первая кнопка после подписи
  function buttons(){
    var b = list('button,a.btn,[role=button]');
    return list('label,div,span,td,th,b,strong,p').filter(function(e){ return !e.children.length && /^(erfassen|ввод):?$/.test(txt(e)); })
      .map(function(l){ return b.filter(function(x){ return l.compareDocumentPosition(x) & 4; })[0]; })
      .filter(Boolean);
  }
  function isWindow(){
    return list('button,a.btn,input[type=submit]').some(function(b){ return /^(verarbeiten|обработать)$/.test(txt(b)); }) && buttons().length > 0;
  }
  function panel(){
    return /bereit\s+(zum|zur|für)\s+scan|готов\S*\s+к\s+сканир/i.test(document.body.innerText || '') || list('.codepicker-manual-input input').length > 0;
  }
  // сколько раз код есть на странице (штрих-код товара уже написан в строке, поэтому сравниваем «было / стало»)
  function count(code){
    var t = String(document.body.innerText || '');
    list('input').forEach(function(i){ if (!i.closest('.codepicker-manual-input')) t += ' ' + i.value; });
    return t.split(code).length - 1;
  }
  var cur = null, before = 0, used = {};
  function key(i){ var m = /EB\d{7}(-\d+)?/.exec(document.body.innerText || ''); return (m ? m[0] : '') + '#' + i; }
  function press(real){
    var b = buttons()[cur]; if (!b) return;
    window.__cgNoCam = true; setTimeout(function(){ window.__cgNoCam = false; }, 6000);
    var e = b.querySelector('i,svg') || b;
    if (real) {
      try {
        e.scrollIntoView({ block: 'center' });
        var r = e.getBoundingClientRect();
        if (window.WmsBridge.realTap(r.left + r.width / 2, r.top + r.height / 2, window.innerWidth)) return;
      } catch (x) {}
    }
    b.click();
  }
  window.__cgErfWindow = isWindow;
  // Enter от сканера не должен «нажимать» кнопку под фокусом (из-за этого окно уходило на главную)
  ['keydown', 'keypress', 'keyup'].forEach(function(t){
    window.addEventListener(t, function(ev){
      var el = ev.target;
      if (ev.key === 'Enter' && !(el && /^(INPUT|TEXTAREA)$/.test(el.tagName)) && isWindow()) ev.preventDefault();
    }, true);
  });
  window.__cgErf = {
    open: function(code){
      if (window.__cgRecvActive || !isWindow()) return 'no';
      var b = buttons();
      // включённая позиция (галочка вместо штрих-кода) -> первая ещё не заполненная -> последняя
      var on = -1, free = -1;
      b.forEach(function(x, i){
        if (on < 0 && panel() && /check/i.test(x.innerHTML)) on = i;
        if (free < 0 && !used[key(i)]) free = i;
      });
      cur = on >= 0 ? on : (free >= 0 ? free : b.length - 1);
      before = count(code);
      window.__cgErfUntil = Date.now() + 12000;   // пока вводится код, «A / Typ» не заполняются
      if (!panel()) press(false);
      return 'ok';
    },
    ready: function(){ return panel() ? 'yes' : 'no'; },
    blur: function(){ var a = document.activeElement; if (a && a !== document.body && a.blur) a.blur(); return 'ok'; },
    again: function(){ if (!panel()) press(true); return 'ok'; },
    done: function(code){
      if (count(code) <= before) return 'no';
      used[key(cur)] = true;
      window.__cgErfUntil = 0;
      return 'yes';
    },
    manual: function(code){ return window.__cgPanelScan ? window.__cgPanelScan(code) : 'no'; }
  };
})();
