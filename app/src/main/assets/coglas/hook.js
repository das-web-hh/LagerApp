(function(){
  if (window.__wmsHook) return;
  window.__wmsHook = true;

  // Клавиатура только по касанию: сайт не может сам поставить курсор в поле (autofocus, el.focus() без нажатия пользователя).
  (function(){
    var last = 0;
    function mark(){ last = Date.now(); }
    ['touchstart', 'touchend', 'pointerdown', 'mousedown', 'click', 'keydown'].forEach(function(t){
      document.addEventListener(t, mark, true);
    });
    function isText(e){
      return !!e && (e.tagName === 'TEXTAREA' || e.isContentEditable ||
        (e.tagName === 'INPUT' && /^(text|search|number|tel|email|url|password|)$/i.test(e.type || '')));
    }
    function userRecent(){ return window.__wmsAllowFocus === true || Date.now() - last < 800; }
    try {
      var origFocus = HTMLElement.prototype.focus;
      HTMLElement.prototype.focus = function(){
        if (isText(this) && !userRecent()) return;
        return origFocus.apply(this, arguments);
      };
    } catch (x) {}
    document.addEventListener('focusin', function(e){
      try {
        var t = e.target;
        if (!isText(t) || userRecent()) return;
        if (e.relatedTarget && isText(e.relatedTarget)) return; // переход между полями кнопкой «Далее» на клавиатуре
        t.blur();
      } catch (x) {}
    }, true);
    // ---- Клавиатура: одно касание поля её НЕ открывает (код может приходить от сканера/«клавиатуры»).
    // Открывается двойным, тройным и более нажатием на поле или долгим удержанием.
    var kbEl = null, tapEl = null, tapAt = 0, tapN = 0, holdT = null, holdX = 0, holdY = 0;
    function setNone(el){
      try {
        if (!el || el === kbEl) return;
        if (el.__kbSaved === undefined) el.__kbSaved = el.hasAttribute('inputmode') ? el.getAttribute('inputmode') : null;
        el.setAttribute('inputmode', 'none');
      } catch (x) {}
    }
    function unNone(el){
      try {
        if (!el || el.__kbSaved === undefined) return;
        if (el.__kbSaved === null) el.removeAttribute('inputmode'); else el.setAttribute('inputmode', el.__kbSaved);
        delete el.__kbSaved;
      } catch (x) {}
    }
    function armAll(root){
      try {
        var l = (root && root.querySelectorAll ? root : document).querySelectorAll('input,textarea');
        for (var i = 0; i < l.length; i++) if (isText(l[i])) setNone(l[i]);
        if (root && root.nodeType === 1 && isText(root)) setNone(root);
      } catch (x) {}
    }
    function allowKb(el){
      if (!el || !isText(el)) return;
      kbEl = el;
      unNone(el);
      window.__wmsAllowFocus = true;
      try { el.blur(); } catch (x) {}
      setTimeout(function(){
        try {
          el.focus();
          if (window.WmsBridge && WmsBridge.showKb) WmsBridge.showKb();
        } catch (x) {}
        setTimeout(function(){ window.__wmsAllowFocus = false; }, 600);
      }, 40);
    }
    function textTarget(e){
      var t = e.target;
      if (t && t.nodeType === 3) t = t.parentElement;
      return isText(t) ? t : null;
    }
    document.addEventListener('touchstart', function(e){
      var t = textTarget(e);
      if (!t) return;
      if (t !== kbEl) setNone(t);
      var p = e.touches && e.touches[0];
      holdX = p ? p.clientX : 0; holdY = p ? p.clientY : 0;
      clearTimeout(holdT);
      holdT = setTimeout(function(){ allowKb(t); }, 550); // удержание
    }, true);
    document.addEventListener('touchmove', function(e){
      var p = e.touches && e.touches[0];
      if (p && (Math.abs(p.clientX - holdX) > 12 || Math.abs(p.clientY - holdY) > 12)) clearTimeout(holdT);
    }, true);
    ['touchend', 'touchcancel'].forEach(function(n){
      document.addEventListener(n, function(e){
        clearTimeout(holdT);
        if (n !== 'touchend') return;
        var t = textTarget(e);
        if (!t) return;
        var now = Date.now();
        if (t === tapEl && now - tapAt < 500) tapN++; else tapN = 1;
        tapEl = t; tapAt = now;
        if (tapN >= 2) allowKb(t); // двойное, тройное и больше
      }, true);
    });
    document.addEventListener('mousedown', function(e){ var t = textTarget(e); if (t && t !== kbEl) setNone(t); }, true);
    document.addEventListener('dblclick', function(e){ var t = textTarget(e); if (t) allowKb(t); }, true);
    document.addEventListener('contextmenu', function(e){ var t = textTarget(e); if (t) allowKb(t); }, true);
    // ввод с клавиатуры-сканера идёт в поле и без экранной клавиатуры; снова «замыкаем» поле, когда курсор ушёл
    document.addEventListener('focusin', function(e){
      var t = e.target;
      if (!isText(t)) return;
      if (t !== kbEl) setNone(t);
    }, true);
    // Клавиатура не должна закрывать результаты: пока она открыта (по двойному нажатию), снизу временно добавляется пустое место,
    // и поле прокручивается к верху видимой области. После выхода из поля всё возвращается как было.
    var padEl = null;
    function addPad(){
      if (padEl && padEl.isConnected) return;
      padEl = document.createElement('div');
      padEl.id = '__wmsPad';
      padEl.style.cssText = 'height:60vh;width:1px;pointer-events:none';
      (document.body || document.documentElement).appendChild(padEl);
    }
    function dropPad(){ if (padEl) { try { padEl.remove(); } catch (x) {} padEl = null; } }
    document.addEventListener('focusin', function(e){
      var t = e.target;
      if (!isText(t) || document.activeElement !== t) return;
      window.__wmsLast = t;
      window.__wmsLastAt = Date.now();
      if (t !== kbEl) return; // без клавиатуры ничего не двигаем
      addPad();
      setTimeout(function(){
        try {
          if (document.activeElement !== t) return;
          t.style.scrollMarginTop = '80px';
          t.scrollIntoView({ block: 'start', behavior: 'smooth' });
        } catch (x) {}
      }, 350);
    }, true);
    document.addEventListener('focusout', function(e){
      var t = e.target;
      setTimeout(function(){
        if (document.activeElement !== t && kbEl === t) { kbEl = null; setNone(t); }
        if (!isText(document.activeElement)) dropPad();
      }, 400);
    }, true);
    try {
      var st = document.createElement('style');
      st.textContent = 'input,textarea{touch-action:manipulation}';
      (document.head || document.documentElement).appendChild(st);
      document.addEventListener('DOMContentLoaded', function(){ armAll(document); });
      new MutationObserver(function(ms){
        for (var i = 0; i < ms.length; i++) {
          var n = ms[i].addedNodes;
          for (var j = 0; j < n.length; j++) if (n[j].nodeType === 1) armAll(n[j]);
        }
      }).observe(document.documentElement, { childList: true, subtree: true });
    } catch (x) {}
    function strip(){
      try {
        [].forEach.call(document.querySelectorAll('[autofocus]'), function(e){ e.removeAttribute('autofocus'); });
        var a = document.activeElement;
        if (isText(a) && !userRecent()) a.blur();
      } catch (x) {}
    }
    try {
      document.addEventListener('DOMContentLoaded', strip);
      window.addEventListener('load', function(){ strip(); setTimeout(strip, 500); setTimeout(strip, 1500); });
      new MutationObserver(function(ms){
        for (var i = 0; i < ms.length; i++) {
          var n = ms[i].addedNodes;
          for (var j = 0; j < n.length; j++) {
            var el = n[j];
            if (el && el.nodeType === 1) {
              if (el.hasAttribute && el.hasAttribute('autofocus')) el.removeAttribute('autofocus');
              if (el.querySelectorAll) [].forEach.call(el.querySelectorAll('[autofocus]'), function(x){ x.removeAttribute('autofocus'); });
            }
          }
        }
      }).observe(document.documentElement, { childList: true, subtree: true });
    } catch (x) {}
  })();
  var cap = window.__wmsHdr = {};
  function capture(k, v){ try { if (/^(x-csrf|x-requested-with)/i.test(k)) cap[k] = v; } catch (e) {} }
  function hc(h){
    try {
      if (!h) return;
      if (Array.isArray(h)) { h.forEach(function(p){ capture(p[0], p[1]); }); }
      else if (typeof h.forEach === 'function') { h.forEach(function(v, k){ capture(k, v); }); }
      else { Object.keys(h).forEach(function(k){ capture(k, h[k]); }); }
    } catch (e) {}
  }
  // Сайт открыл заказ (Bestellung) или накладную (Lieferschein): первый запрос позиций несёт ParentId записи.
  // Приложение читает все позиции записи само (по 100 штук), список страниц по 50 ему не нужен.
  var RX_REC = /actionKey=(GoodsInOrder|DeliveryNote)\.Forms\.\1\.LayoutItems\.Positions\.Actions\.Search/;
  function cgRec(url, body, own){
    try {
      if (own || !window.WmsBridge || !window.WmsBridge.recordOpen) return;
      var m = RX_REC.exec(String(url));
      if (!m) return;
      var pid = /"ParentId"\s*:\s*"?(\d+)/.exec(body || '');
      if (!pid) return;
      window.WmsBridge.recordOpen(m[1] === 'GoodsInOrder' ? 'orders' : 'notes', pid[1]);
    } catch (e) {}
  }
  window.__wmsCall = function(id, method, url, body){
    try {
      var x = new XMLHttpRequest();
      x.__cgOwn = true;   // свой запрос приложения: не считается «окном, открытым на сайте»
      x.open(method, url, true);
      x.setRequestHeader('Content-Type', 'application/json');
      x.setRequestHeader('Accept', 'application/json, text/plain, */*');
      for (var k in cap) { x.setRequestHeader(k, cap[k]); }
      x.onload = function(){ window.WmsBridge.result(id, x.status, x.responseText || ''); };
      x.onerror = function(){ window.WmsBridge.result(id, 0, ''); };
      x.send(body);
    } catch (e) { window.WmsBridge.result(id, -1, String(e)); }
  };
  var sens = /login|logon|auth|token|password|signin|session/i;
  var noise = /GetStatisticsUpdate|GetDashboardMessage|GetSystemMessage|\.(js|css|png|jpg|gif|svg|ico|woff2?|ttf|map)(\?|$)|coglas-cloud\.com/i;
  function clip(s, n){ if (s == null) return ''; s = String(s).replace(/\s+/g,' '); return s.length > n ? s.slice(0, n) + '...' : s; }
  function mask(u){ return String(u).replace(/(access_token|token|password|secret|api_key)=[^&]*/ig, function(m, a){ return a + '=***'; }); }
  function hn(h){
    try {
      if (!h) return '';
      if (Array.isArray(h)) return h.map(function(p){ return p[0]; }).join(',');
      if (typeof h.forEach === 'function') { var a = []; h.forEach(function(v, k){ a.push(k); }); return a.join(','); }
      return Object.keys(h).join(',');
    } catch (e) { return ''; }
  }
  function send(method, url, status, req, res, hdrs){
    try {
      if (noise.test(url)) return;
      var hide = sens.test(url);
      var line = new Date().toTimeString().slice(0,8) + ' ' + method + ' ' + status + ' ' + mask(url)
        + (hdrs ? ' | HDR: ' + hdrs : '')
        + (req && !hide ? ' | REQ: ' + clip(req, 1500) : '')
        + (res && !hide ? ' | RES: ' + clip(res, 1500) : '');
      if (window.WmsBridge) window.WmsBridge.log(line);
    } catch (e) {}
  }
  var of = window.fetch;
  if (of) {
    window.fetch = function(input, init){
      var url = (typeof input === 'string') ? input : ((input && input.url) || '');
      var method = (init && init.method) || (input && input.method) || 'GET';
      var body = (init && typeof init.body === 'string') ? init.body : '';
      var hd = hn(init && init.headers);
      hc(init && init.headers);
      cgRec(url, body, false);
      return of.apply(this, arguments).then(function(r){
        try {
          r.clone().text().then(function(t){ send(method, url, r.status, body, t, hd); })
            .catch(function(){ send(method, url, r.status, body, '', hd); });
        } catch (e) {}
        return r;
      });
    };
  }
  var xo = XMLHttpRequest.prototype.open, xs = XMLHttpRequest.prototype.send, xh = XMLHttpRequest.prototype.setRequestHeader;
  XMLHttpRequest.prototype.open = function(m, u){ this.__m = m; this.__u = u; return xo.apply(this, arguments); };
  XMLHttpRequest.prototype.setRequestHeader = function(k, v){ (this.__h = this.__h || []).push(k); capture(k, v); return xh.apply(this, arguments); };
  XMLHttpRequest.prototype.send = function(b){
    var x = this; var body = (typeof b === 'string') ? b : '';
    cgRec(x.__u, body, x.__cgOwn);
    x.addEventListener('loadend', function(){
      var t = '';
      try { if (x.responseType === '' || x.responseType === 'text') t = x.responseText; } catch (e) {}
      send(x.__m || 'GET', x.__u || '', x.status, body, t, (x.__h || []).join(','));
    });
    return xs.apply(this, arguments);
  };

  // ---------- сканер: камера сайта заменяется сканером приложения ----------
  // Сайт просит камеру (getUserMedia) -> открывается сканер приложения (ML Kit + ИИ), а сайту отдаётся «пустой» поток.
  // Прочитанный код приложение подставляет в поле страницы через __cgScanResult.
  try {
    var md = navigator.mediaDevices;
    if (md && md.getUserMedia && !md.__cgPatched) {
      md.__cgPatched = true;
      var ogum = md.getUserMedia.bind(md);
      var blank = function(){
        var c = document.createElement('canvas');
        c.width = 640; c.height = 480;
        var g = c.getContext('2d');
        g.fillStyle = '#000'; g.fillRect(0, 0, 640, 480);
        // кадры должны идти постоянно, иначе <video> сайта не «оживает» и панель «Bereit zum scannen» не появляется
        var k = 0, iv = setInterval(function(){ try { g.fillStyle = (k++ % 2) ? '#000' : '#010101'; g.fillRect(0, 0, 640, 480); } catch (e) {} }, 200);
        setTimeout(function(){ clearInterval(iv); }, 600000);
        return c.captureStream ? c.captureStream(5) : null;
      };
      md.getUserMedia = function(cons){
        var useNative = false;
        try { useNative = !!(cons && cons.video && window.WmsBridge && window.WmsBridge.scanOn()); } catch (e) {}
        // нажатие имитирует приложение (скан / ввод с клавиатуры): настоящую камеру WebView не просим никогда
        if (cons && cons.video && (window.__cgSimScan || window.__cgNoCam)) useNative = true;
        window.__cgGum = (window.__cgGum || 0) + 1; window.__cgGumNative = (window.__cgGumNative || 0) + (useNative ? 1 : 0);
        if (!useNative) return ogum(cons);
        var st = blank();
        if (!st) return ogum(cons);
        // открываем сканер только по нажатию человека, а не при фоновой проверке камеры
        var act = true;
        try { if (navigator.userActivation) act = navigator.userActivation.isActive; } catch (e) {}
        if (window.__cgSimScan) act = true; // нажатие имитировало приложение по кнопке сканера
        if (window.__cgNoCam) act = false; // код вводится с клавиатуры приложения: камеру не открываем
        if (act) { try { window.WmsBridge.scan(); } catch (e) {} }
        return Promise.resolve(st);
      };
    }
  } catch (e) {}

  // ---------- сайт перед включением сканера проверяет, есть ли камера (список устройств / разрешение) ----------
  // В WebView без выданного разрешения список пуст, и сайт молча не включает режим «Erfassen» (панель «Bereit zum scannen»).
  // Поэтому в списке всегда есть «камера», а разрешение камеры считается выданным; сам видеопоток подменяется выше.
  try {
    var md3 = navigator.mediaDevices;
    if (md3 && md3.enumerateDevices && !md3.__cgEnum) {
      md3.__cgEnum = true;
      var oen = md3.enumerateDevices.bind(md3);
      md3.enumerateDevices = function(){
        window.__cgEnumN = (window.__cgEnumN || 0) + 1;
        return oen().catch(function(){ return []; }).then(function(l){
          l = (l || []).slice();
          var has = false;
          for (var i = 0; i < l.length; i++) if (l[i].kind === 'videoinput') has = true;
          if (!has) l.push({ kind: 'videoinput', deviceId: 'cg-cam', label: 'Camera', groupId: 'cg', toJSON: function(){ return { kind: 'videoinput', deviceId: 'cg-cam', label: 'Camera', groupId: 'cg' }; } });
          return l;
        });
      };
    }
    var pm = navigator.permissions;
    if (pm && pm.query && !pm.__cgPerm) {
      pm.__cgPerm = true;
      var opq = pm.query.bind(pm);
      pm.query = function(d){
        try {
          if (d && d.name === 'camera') {
            window.__cgPermN = (window.__cgPermN || 0) + 1;
            return Promise.resolve({ state: 'granted', onchange: null, addEventListener: function(){}, removeEventListener: function(){} });
          }
        } catch (e) {}
        return opq(d);
      };
    }
  } catch (e) {}
  // последние ошибки страницы (для сообщения об ошибке в приложении)
  try {
    if (!window.__cgErr) {
      window.__cgErr = [];
      var pushErr = function(m){ try { window.__cgErr.push(String(m).slice(0, 140)); if (window.__cgErr.length > 6) window.__cgErr.shift(); } catch (x) {} };
      window.addEventListener('error', function(e){ pushErr('err: ' + (e && e.message)); });
      window.addEventListener('unhandledrejection', function(e){ pushErr('rej: ' + (e && e.reason && (e.reason.message || e.reason.name) || e.reason)); });
      ['error', 'warn'].forEach(function(k){
        var o = console[k];
        console[k] = function(){ try { pushErr(k + ': ' + [].slice.call(arguments).map(String).join(' ')); } catch (x) {} return o.apply(console, arguments); };
      });
    }
  } catch (e) {}

  // ---------- сканер в заказе: код -> фильтр «Артикул GTIN» -> галочка у найденной позиции ----------
  (function(){
    var q = [], busy = false;
    // curId != null — скан запущен приложением (окна «Заказы»/«Накладные»): итог уходит в приложение, сайт не шумит
    var curId = null, lastRes = {};
    function sleep(ms){ return new Promise(function(r){ setTimeout(r, ms); }); }
    function vis(e){ try { return !!e && e.isConnected && e.getClientRects().length > 0; } catch (x) { return false; } }
    function txt(e){ return ((e && (e.innerText || e.textContent)) || '').replace(/\s+/g, ' ').trim(); }
    function toast(m){ if (curId != null) return; try { window.WmsBridge.toast(m); } catch (x) {} }
    function waitFor(fn, ms, step){
      var t0 = Date.now();
      return new Promise(function(res){
        (function tick(){
          var v = null;
          try { v = fn(); } catch (x) {}
          if (v) return res(v);
          if (Date.now() - t0 >= ms) return res(null);
          setTimeout(tick, step || 100);
        })();
      });
    }
    function fire(el, types){
      types.forEach(function(t){
        try {
          var ev = /^pointer/.test(t)
            ? new PointerEvent(t, { bubbles: true, cancelable: true, pointerType: 'touch', isPrimary: true, view: window })
            : new MouseEvent(t, { bubbles: true, cancelable: true, view: window, button: 0 });
          el.dispatchEvent(ev);
        } catch (x) {}
      });
    }
    function tap(el){ fire(el, ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click']); }
    function inDrop(e){ try { return !!e.closest('.select2-container,.select2-dropdown,.select2-search,[class*=select2],[class*=chosen],[role=listbox],.dropdown-menu,.mat-select-panel,.cdk-overlay-pane'); } catch (x) { return false; } }
    function labelOf(e){
      var p = e, t = '';
      for (var i = 0; i < 4; i++) {
        p = p.parentElement;
        if (!p || p === document.body) break;
        var s = txt(p);
        if (s.length > 100) break;
        t = s;
      }
      return t;
    }
    function setVal(el, v){
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, v);
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
      try { el.dispatchEvent(new KeyboardEvent('keyup', { key: v ? v.slice(-1) : 'Backspace', bubbles: true })); } catch (x) {}
    }
    function pressEnter(el){
      ['keydown', 'keypress', 'keyup'].forEach(function(t){
        try { el.dispatchEvent(new KeyboardEvent(t, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true })); } catch (x) {}
      });
    }

    // окно заказа с позициями: есть расширенный поиск, «Выбрать все на текущей странице» и заголовок заказа
    window.__cgIsOrder = function(){
      // на странице уже есть строка «Артикул: GTIN» — код идёт именно в неё
      try { if (gtinInput()) return true; } catch (x) {}
      var t = (document.body && document.body.innerText) || '';
      return /Расширенный поиск|Erweiterte Suche|Advanced search/i.test(t) &&
        /(Выбрать все|Снять выбор со всех)[^\n]{0,40}страниц|Alle auf der aktuellen|Auswahl[^\n]{0,30}aufheben|Select all|Deselect all/i.test(t) &&
        /Заголовок|Kopf|Header/i.test(t);
    };

    function gtinInput(){
      function textInput(e){
        try { return !e.disabled && vis(e) && !inDrop(e) && /^(text|search|tel|number|)$/i.test(e.type || ''); } catch (x) { return false; }
      }
      var inputs = [].slice.call(document.querySelectorAll('input,textarea')).filter(textInput);
      if (!inputs.length) return null;
      // 1) по подписи строки: надпись «Артикул: GTIN» (короткий текст), поле — в той же строке справа от неё
      var found = [];
      try {
        var tw = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null), tn;
        while ((tn = tw.nextNode())) {
          var tv = (tn.nodeValue || '').replace(/\s+/g, ' ').trim();
          if (!tv || tv.length > 40 || !/gtin/i.test(tv)) continue;
          var pe = tn.parentElement;
          if (!pe || !vis(pe) || inDrop(pe) || pe.closest('select,option,button')) continue;
          var lr = pe.getBoundingClientRect();
          var lc = lr.top + lr.height / 2;
          var best = null, bd = 1e9;
          inputs.forEach(function(e){
            var r = e.getBoundingClientRect();
            var ec = r.top + r.height / 2;
            if (Math.abs(ec - lc) > Math.max(r.height, lr.height) * 0.9) return;
            if (r.left < lr.right - 6) return;
            var d = r.left - lr.right;
            if (d < bd) { bd = d; best = e; }
          });
          if (best) found.push(best);
        }
      } catch (x) {}
      if (found.length) return found.filter(function(e){ return !e.readOnly; })[0] || found[0];
      // 2) запасной путь: подпись в ближайших родителях
      var list = inputs.filter(function(e){ return /gtin/i.test(labelOf(e)); });
      return list.filter(function(e){ return !e.readOnly; })[0] || list[0] || null;
    }
    function total(){
      var t = (document.body && document.body.innerText) || '';
      var m = t.match(/(\d+)\s*(?:von|из|of)\s*(\d+)\s*(?:Ergebnis|результат|result)/i);
      if (m) return parseInt(m[2], 10);
      if (/(Ergebnisse|результат\S*|results?)\s*:?\s*0\b|нет\s+результат|keine\s+ergebnis/i.test(t)) return 0;
      return null;
    }

    // открыть фильтр «Артикул GTIN» (выпадающий список рядом с кнопками +, карандаш, корзина) как человек
    async function openFilter(){
      var boxes = [].slice.call(document.querySelectorAll('.select2-container,[class*=select2-container],mat-select,.mat-select'))
        .filter(function(c){ return vis(c) && !/gespeichert|suchfilter|saved|сохран/i.test(txt(c)); });
      var cand = boxes.filter(function(c){ return /gtin/i.test(txt(c)); })[0] || boxes[0];
      if (!cand) return false;
      var trg = cand.querySelector('.select2-selection,.select2-choice,.select2-selection--single,.mat-select-trigger') || cand;
      var OPT = '.select2-results__option,.select2-result,.select2-result-label,[role=option],mat-option,.dropdown-menu li';
      function gtinOpt(){
        return [].slice.call(document.querySelectorAll(OPT)).filter(function(e){ return vis(e) && txt(e).length < 60 && /gtin/i.test(txt(e)); })[0] || null;
      }
      function anyList(){
        return [].slice.call(document.querySelectorAll('.select2-results,.select2-drop,.select2-dropdown,[role=listbox],.mat-select-panel')).some(vis);
      }
      tap(trg);
      // список открылся, а пункта GTIN в нём нет (например, в «Накладных»): закрываем и сдаёмся быстро
      var opt = await waitFor(function(){ var o = gtinOpt(); if (o) return o; return null; }, 1200, 100);
      if (!opt) {
        try {
          var act = document.activeElement || document;
          ['keydown', 'keyup'].forEach(function(t){ try { act.dispatchEvent(new KeyboardEvent(t, { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true })); } catch (x) {} });
          if (anyList()) fire(document.body, ['mousedown', 'mouseup']);
        } catch (x) {}
        await sleep(150);
        return false;
      }
      tap(opt);
      try { opt.click(); } catch (x) {}
      return true;
    }

    // строка поиска окна (если фильтра «Артикул GTIN» на странице нет)
    function searchInput(){
      var list = [].slice.call(document.querySelectorAll('input,textarea')).filter(function(e){
        try {
          if (e.disabled || !vis(e) || inDrop(e)) return false;
          if (!/^(text|search|)$/i.test(e.type || '')) return false;
          return /^(поиск|suche|search)/i.test((e.placeholder || '').trim()) || /^(поиск|suche|search)/i.test((e.getAttribute('aria-label') || '').trim());
        } catch (x) { return false; }
      });
      return list[0] || null;
    }

    function rowChecks(){
      var anchorY = 0;
      var els = [].slice.call(document.querySelectorAll('button,[role=button],a,div,span'));
      for (var i = 0; i < els.length; i++) {
        var e = els[i];
        if (!vis(e)) continue;
        var s = txt(e);
        if (s.length < 70 && /(выбрать все|снять выбор со всех|alle\s+(ab|aus)wählen|auswahl.*aufheben|select all|deselect all)/i.test(s) && e.tagName !== 'LABEL') {
          anchorY = Math.max(anchorY, e.getBoundingClientRect().bottom + window.scrollY);
        }
      }
      var cbs = [].slice.call(document.querySelectorAll('input[type=checkbox],[role=checkbox],mat-checkbox'));
      var ok = cbs.filter(function(c){
        var host = vis(c) ? c : (c.closest('label') || c.parentElement);
        if (!vis(host)) return false;
        if (/всегда выбирать|immer.*(auswählen|wählen)|always select|деактивирован|deaktiviert|требуется проверка|prüfung/i.test(labelOf(c) + ' ' + txt(host))) return false;
        return host.getBoundingClientRect().top + window.scrollY > anchorY;
      });
      ok.sort(function(a, b){
        var ha = vis(a) ? a : (a.closest('label') || a.parentElement), hb = vis(b) ? b : (b.closest('label') || b.parentElement);
        return ha.getBoundingClientRect().top - hb.getBoundingClientRect().top;
      });
      return ok;
    }
    function rowCheck(){ return rowChecks()[0] || null; }
    function isChecked(c){
      if (c.tagName === 'MAT-CHECKBOX') { var i = c.querySelector('input'); return !!(i && i.checked); }
      return c.checked === true || c.getAttribute('aria-checked') === 'true';
    }

    // одно нажатие на строку, как пальцем: сайт делает поле активным (без этого в него нельзя писать)
    async function tapField(el){
      window.__wmsAllowFocus = true;
      try { el.scrollIntoView({ block: 'nearest' }); } catch (x) {}
      fire(el, ['pointerdown', 'mousedown']);
      try { el.focus(); } catch (x) {}
      fire(el, ['pointerup', 'mouseup', 'click']);
      await sleep(100);
    }
    // кнопка «очистить» (ластик) в строке поля: появляется, только когда в поле что-то написано
    function clearBtn(el){
      try {
        var er = el.getBoundingClientRect(), cy = er.top + er.height / 2;
        var p = el.parentElement;
        for (var i = 0; i < 5 && p && p !== document.body; i++, p = p.parentElement) {
          var bs = [].slice.call(p.querySelectorAll('button,[role=button],a,.btn')).filter(function(b){
            if (!vis(b) || b === el || b.contains(el)) return false;
            var r = b.getBoundingClientRect();
            return r.left >= er.right - 4 && Math.abs((r.top + r.height / 2) - cy) < Math.max(er.height, 40);
          });
          if (!bs.length) continue;
          var named = bs.filter(function(b){
            var sg = (b.className && b.className.baseVal !== undefined ? b.className.baseVal : (b.className || '')) + ' ' + (b.innerHTML || '').slice(0, 400) + ' ' + (b.getAttribute('title') || '') + ' ' + (b.getAttribute('aria-label') || '');
            return /eraser|clear|reset|trash-?can|löschen|loeschen|очист|сброс/i.test(sg);
          });
          if (named.length) return named[named.length - 1];
          if (bs.length >= 2) { bs.sort(function(a, b){ return b.getBoundingClientRect().left - a.getBoundingClientRect().left; }); return bs[0]; }
        }
      } catch (x) {}
      return null;
    }
    // вставка кода одним действием, как вставка из буфера: сайт ищет один раз по полному коду, а не по каждой цифре
    async function typeInto(el, code){
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      var set = Object.getOwnPropertyDescriptor(proto, 'value').set;
      set.call(el, '');
      set.call(el, code);
      try { el.dispatchEvent(new InputEvent('input', { bubbles: true, data: code, inputType: 'insertFromPaste' })); } catch (x) { el.dispatchEvent(new Event('input', { bubbles: true })); }
      el.dispatchEvent(new Event('change', { bubbles: true }));
    }


    function selectedCount(){
      var m = /(\d+)\s*(?:ausgewählt|выбрано|selected)/i.exec((document.body && document.body.innerText) || '');
      return m ? parseInt(m[1], 10) : null;
    }
    var RX_NR = /(?:№|\bNr\.?)\s*:?\s*[A-Za-z0-9]/i;
    // карточка позиции: номер артикула, название, GTIN, признак «уже принята»
    function cardInfo(cb){
      var out = { article: '', name: '', gtin: '', done: false };
      try {
        var anc = cb, row = null;
        for (var q = 0; q < 10 && anc && anc !== document.body; q++, anc = anc.parentElement) {
          var raw = anc.innerText || '';
          if (raw.length > 900) break;
          if (RX_NR.test(raw)) { row = anc; break; }
        }
        if (!row) return out;
        var best = row, p = row.parentElement;
        for (var i = 0; i < 4 && p && p !== document.body; i++, p = p.parentElement) {
          var r2 = p.innerText || '';
          if (r2.length > 900) break;
          if ((r2.match(/(?:№|\bNr\.?)\s*:?\s*[A-Za-z0-9]/gi) || []).length > 1) break;
          best = p;
        }
        var t = best.innerText || '';
        var m = /(?:№|\bNr\.?)\s*:?\s*([A-Za-z0-9._\-]+)\s*,?\s*([^\n]*)/i.exec(t);
        if (m) { out.article = m[1]; out.name = (m[2] || '').trim().slice(0, 120); }
        var g = /\b(\d{8,14})\b/.exec(t);
        if (g) out.gtin = g[1];
        out.done = /(^|\n)\s*(erledigt|выполнено)\s*(\n|$)/i.test(t);
      } catch (x) {}
      return out;
    }
    // текст карточки позиции вокруг галочки (та же логика, что в cardInfo)
    function cardText(cb){
      try {
        var anc = cb, row = null;
        for (var q = 0; q < 10 && anc && anc !== document.body; q++, anc = anc.parentElement) {
          var raw = anc.innerText || '';
          if (raw.length > 900) break;
          if (RX_NR.test(raw)) { row = anc; break; }
        }
        if (!row) return '';
        var best = row, p = row.parentElement;
        for (var i = 0; i < 4 && p && p !== document.body; i++, p = p.parentElement) {
          var r2 = p.innerText || '';
          if (r2.length > 900) break;
          if ((r2.match(/(?:№|\bNr\.?)\s*:?\s*[A-Za-z0-9]/gi) || []).length > 1) break;
          best = p;
        }
        return best.innerText || '';
      } catch (x) { return ''; }
    }
    // позиции, которые УЖЕ видны в списке страницы: по GTIN в карточке (ведущие нули не важны), а если так не нашлось — по артикулу (Nr).
    // Возвращает массив только когда позиция ровно одна; иначе пусто (дальше работает обычный поиск через фильтр сайта).
    function localMatches(code, art, bySearch){
      var wantG = (!bySearch && /^\d{8,14}$/.test(String(code))) ? String(code).replace(/^0+/, '') : '';
      var wantA = String(bySearch ? code : (art || '')).trim().toLowerCase();
      if (!wantG && !wantA) return [];
      var byG = [], byA = [];
      rowChecks().forEach(function(cb){
        var t = cardText(cb);
        if (!t) return;
        if (wantG) {
          var nums = (t.match(/\d{8,14}/g) || []).map(function(x){ return x.replace(/^0+/, ''); });
          if (nums.indexOf(wantG) >= 0) byG.push(cb);
        }
        if (wantA) {
          var m = /(?:№|\bNr\.?)\s*:?\s*([A-Za-z0-9._\-]+)/i.exec(t);
          if (m && m[1].toLowerCase() === wantA) byA.push(cb);
        }
      });
      if (byG.length === 1) return byG;
      if (!byG.length && byA.length === 1) return byA;
      return [];
    }
    async function expandAdvanced(){
      var el = [].slice.call(document.querySelectorAll('a,button,div,span,h4,h5,h6,[role=button]')).filter(function(e){
        return vis(e) && e.children.length <= 3 && /^(расширенный поиск|erweiterte suche)(\s*\(\d+\))?$/i.test(txt(e));
      })[0];
      if (!el) return false;
      try { el.click(); } catch (x) { return false; }
      await sleep(400);
      return true;
    }
    function report(id){
      try {
        var r = {};
        for (var k in lastRes) r[k] = lastRes[k];
        r.id = id;
        window.WmsBridge.gtinResult(JSON.stringify(r));
      } catch (x) {}
    }
    async function pickRow(idx){
      var cb = rowChecks()[idx];
      if (!cb) return { v: 'nopick' };
      try { (vis(cb) ? cb : (cb.closest('label') || cb)).scrollIntoView({ block: 'center' }); } catch (x) {}
      if (!isChecked(cb)) {
        var host = vis(cb) ? cb : (cb.closest('label') || cb.parentElement);
        try { host.click(); } catch (x) { tap(host); }
        await sleep(350);
        if (!isChecked(cb)) { tap(host); await sleep(350); }
      }
      if (!isChecked(cb)) return { v: 'nocheck' };
      var ci = cardInfo(cb);
      return { v: 'ok', article: ci.article, name: ci.name, gtin: ci.gtin, done: ci.done, selected: selectedCount() };
    }

    // сайт код не обработал (таймаут, нет поля, нет галочки): приложение забывает, что код «уже отправлен», и следующий скан снова идёт на сайт
    function retryCode(code){
      try { if (curId == null && window.WmsBridge.scanRetry) window.WmsBridge.scanRetry(String(code).replace(/^@A:/, '')); } catch (x) {}
    }
    // позиция уже была в списке страницы и отмечена без набора в фильтр: теперь код ставится и в фильтр — на экране остаётся только этот товар
    // (отметка при этом сохраняется; поле очищается лишь следующим сканом, который ставит туда новый код)
    async function showOnlyFiltered(code, bySearch){
      try {
        var inp = bySearch ? searchInput() : gtinInput();
        if (!inp && !bySearch) {
          var opened = await openFilter();
          if (opened) inp = await waitFor(gtinInput, 3000, 100);
        }
        if (!inp) inp = searchInput();
        if (!inp) return;
        if (String(inp.value || '').trim() === String(code)) return;
        // чужой фильтр (строка поиска вместе с GTIN) мешает — очищаем
        var other = (inp === searchInput()) ? gtinInput() : searchInput();
        if (other && other !== inp && other.value) {
          var ocb = clearBtn(other);
          if (ocb) { try { ocb.click(); } catch (x) { tap(ocb); } await sleep(150); }
          if (other.value) { setVal(other, ''); pressEnter(other); }
          await sleep(250);
        }
        if (inp.value) {
          var cb0 = clearBtn(inp);
          if (cb0) { try { cb0.click(); } catch (x) { tap(cb0); } await sleep(120); }
          if (inp.value) { setVal(inp, ''); pressEnter(inp); }
          await sleep(300);
          inp = bySearch ? (searchInput() || inp) : (gtinInput() || searchInput() || inp);
        }
        await tapField(inp);
        await typeInto(inp, String(code));
        pressEnter(inp);
        try { inp.blur(); } catch (x) {}
        window.__wmsAllowFocus = false;
        var t0 = Date.now(), last = '', since = Date.now();
        while (Date.now() - t0 < 12000) {
          await sleep(100);
          var sig = String(total());
          if (sig !== last) { last = sig; since = Date.now(); continue; }
          if (Date.now() - since >= 700) break;
        }
      } catch (x) {}
    }
    async function run(code, art, useFilter){
      window.__wmsAllowFocus = false;
      // «@A:артикул» — у товара нет штрихкода: ищем его по артикулу в общей строке поиска окна
      var bySearch = false;
      if (typeof code === 'string' && code.indexOf('@A:') === 0) { bySearch = true; code = code.slice(3); }
      // сначала ищем среди позиций, которые уже показаны на странице (GTIN или артикул): фильтр сайта не нужен
      var cb = null, verdict = '', localHit = false;
      function tryLocal(){
        var l = localMatches(code, art, bySearch);
        if (l.length === 1) { cb = l[0]; verdict = 'one'; localHit = true; }
        return localHit;
      }
      // До 50 позиций: приложение находит строку само, код на сайт не вводится.
      // Больше 50 — код идёт в строку фильтра «Artikel GTIN».
      async function trySmall(){
        var t = total();
        if (t === null || t > 50) return;
        if (rowChecks().length < t) {
          // на странице показаны не все позиции: включаем «50»
          var b50 = [].slice.call(document.querySelectorAll('button,a,li,span')).filter(function(e){
            return vis(e) && e.children.length === 0 && txt(e) === '50';
          })[0];
          if (!b50) return;
          b50.click();
          await waitFor(function(){ return rowChecks().length >= t; }, 5000, 100);
        }
        tryLocal();
      }
      var g0 = gtinInput(), s0 = searchInput();
      if (!(g0 && g0.value) && !(s0 && s0.value)) await trySmall();
      if (!localHit) {
      // прошлый поиск другого вида мешает новому (фильтр GTIN и строка поиска действуют вместе): очищаем «чужое» поле
      try {
        var other = bySearch ? gtinInput() : searchInput();
        if (other && other.value) {
          var ocb = clearBtn(other);
          if (ocb) { try { ocb.click(); } catch (x) { tap(ocb); } await sleep(150); }
          if (other.value) { setVal(other, ''); pressEnter(other); }
          await sleep(250);
        }
      } catch (x) {}
      var inp = bySearch ? searchInput() : (gtinInput() || (useFilter ? null : searchInput()));
      if (!inp && !bySearch) {
        var opened = await openFilter();
        if (opened) inp = await waitFor(gtinInput, 3000, 100);
      }
      // панель «Расширенный поиск» могла быть свёрнута
      if (!inp && curId != null && await expandAdvanced()) {
        var op2 = await openFilter();
        if (op2) inp = await waitFor(gtinInput, 3000, 100);
      }
      // фильтра «Артикул GTIN» на странице нет (например, окно «Накладные»): работаем через строку поиска
      if (!inp) inp = searchInput();
      if (!inp) { lastRes = { v: 'noinput' }; retryCode(code); toast('Не нашёл ни фильтр «Артикул GTIN», ни строку поиска.'); return false; }

      // очистить прошлый код: нажимаем кнопку «очистить» рядом со строкой (она есть, только когда в поле что-то написано);
      // сайт покажет весь список (с отмеченными и неотмеченными)
      if (inp.value) {
        var before = total();
        var cb0 = clearBtn(inp);
        if (cb0) { try { cb0.click(); } catch (x) { tap(cb0); } await sleep(120); }
        if (inp.value) { setVal(inp, ''); pressEnter(inp); }
        await waitFor(function(){ var t = total(); return t !== null && t !== before; }, 5000, 80);
        await sleep(150);
        inp = bySearch ? (searchInput() || inp) : (gtinInput() || searchInput() || inp);
      }
      var base = total();
      await trySmall();   // после очистки фильтра виден весь список
      // если позиция с этим кодом уже есть в списке на странице (в заказе мало позиций) — отмечаем её сразу, без набора в фильтр:
      // так находится и товар, у которого сайт не находит код через фильтр «Artikel GTIN»
      if (!localHit) {
      // одно нажатие на строку, потом набор кода
      await tapField(inp);
      await typeInto(inp, String(code));
      pressEnter(inp);
      try { inp.blur(); } catch (x) {}
      window.__wmsAllowFocus = false;
      // сайт ищет сам. Галочку ставим только когда список СТАЛ из одной позиции и так стоит без изменений (не раньше, чем сайт нашёл товар)
      // ждём ответ сайта до 30 секунд. Опрос лёгкий: на каждом шаге читается только счётчик «N из M»;
      // галочки (тяжёлый разбор страницы) ищутся один раз, когда счётчик уже не меняется
      var t0 = Date.now(), last = '', since = Date.now();
      while (Date.now() - t0 < 30000) {
        await sleep(100);
        var n = total();
        var sig = String(n);
        if (sig !== last) { last = sig; since = Date.now(); continue; }
        if (Date.now() - since < 600) continue;       // список ещё меняется
        if (n === null) continue;
        if (n === base && base !== 1) continue;        // список так и не отфильтровался
        if (n === 0) { verdict = 'zero'; break; }
        if (n > 1) { verdict = 'many'; break; }
        if (n === 1) {
          var cbs = rowChecks();
          if (cbs.length >= 1) { cb = cbs[0]; verdict = 'one'; break; }
          since = Date.now();                          // позиция ещё рисуется
        }
      }
      }
      }
      if (verdict === 'zero' && !localHit && /^\d{8,14}$/.test(String(code)) && typeof inp !== 'undefined' && inp) {
        // сайт по этому коду ничего не нашёл — снимаем фильтр и смотрим среди показанных позиций (запасной путь, до 50 строк)
        try {
          var bf = total();
          var cbz = clearBtn(inp);
          if (cbz) { try { cbz.click(); } catch (x) { tap(cbz); } await sleep(120); }
          if (inp.value) { setVal(inp, ''); pressEnter(inp); }
          await waitFor(function(){ var t = total(); return t !== null && t !== bf; }, 5000, 80);
          await sleep(300);
          tryLocal();
        } catch (x) {}
      }
      if (verdict === 'zero' && !localHit && !useFilter && !bySearch && inp && inp === searchInput()) {
        return await run(code, art, true);
      }
      if (verdict === 'zero') {
        lastRes = { v: 'zero' };
        if (curId == null) { try { window.WmsBridge.scanVerdict(String(code), false); } catch (x) {} toast('Товар с кодом ' + code + ' не найден'); }
        return false;
      }
      if (verdict === 'many') {
        var cands = rowChecks().slice(0, 12).map(function(c, i){ var ci = cardInfo(c); ci.idx = i; return ci; });
        lastRes = { v: 'many', total: total(), cands: cands };
        if (curId == null) { try { window.WmsBridge.scanVerdict(String(code), true); window.WmsBridge.scanMany(String(code), total() || cands.length); } catch (x) {} toast('По коду ' + code + ' найдено позиций: ' + total() + '. Галочка не поставлена.'); }
        return false;
      }
      if (!cb) { lastRes = { v: 'timeout' }; retryCode(code); toast('Сайт не успел найти товар по коду ' + code + ' за 30 секунд. Галочка не поставлена.'); return false; }
      try { (vis(cb) ? cb : (cb.closest('label') || cb)).scrollIntoView({ block: 'center' }); } catch (x) {}
      if (!isChecked(cb)) {
        var host = vis(cb) ? cb : (cb.closest('label') || cb.parentElement);
        try { host.click(); } catch (x) { tap(host); }
        await sleep(350);
        if (!isChecked(cb)) { tap(host); await sleep(350); }
      }
      // товар найден и отмечен
      if (isChecked(cb)) {
        var ci = cardInfo(cb);
        lastRes = { v: 'ok', article: ci.article, name: ci.name, gtin: ci.gtin, done: ci.done, selected: selectedCount() };
        if (curId == null) {
          // старый путь (вкладка «Сайт»): вибрация и большая галочка
          var ft = ci.article ? ci.article + (ci.name ? ', ' + ci.name.slice(0, 60) : '') : '';
          try { if (window.WmsBridge.foundText) window.WmsBridge.foundText(ft || String(code)); else window.WmsBridge.found(); } catch (x) {}
          try { window.WmsBridge.scanVerdict(String(code), true); } catch (x) {}
        }
      }
      else { lastRes = { v: 'nocheck' }; retryCode(code); toast('Не удалось поставить галочку у найденного товара (код ' + code + ').'); }
      return true;
    }

    // ---- поиск по просьбе приложения (вкладка App): текст вводится в строку поиска сайта, ответ сайта возвращается приложению
    var siteSearching = false;
    window.__cgOnPage = function(de, ru){
      try {
        function low(x){ return (x || '').replace(/\s+/g, ' ').trim().toLowerCase(); }
        var names = [];
        [].slice.call(document.querySelectorAll('.navbar-tab-item.active .navbar-tab-link-text,.navbar-tab-item.active,.page-heading-title,.navbar-mobile-title')).forEach(function(e){ names.push(low(e.textContent)); });
        de = low(de); ru = low(ru);
        var hit = names.some(function(n){ return n && ((de && n.indexOf(de) >= 0) || (ru && n.indexOf(ru) >= 0)); });
        return hit && !!searchInput() ? 'yes' : 'no';
      } catch (x) { return 'no'; }
    };
    window.__cgSiteSearch = function(id, text){
      if (siteSearching) return 'busy';
      siteSearching = true;
      (async function(){
        function done(ok, resp, body, err){
          siteSearching = false; window.__cgCap = null; autoBusy(false);
          try { window.WmsBridge.searchDone(id, !!ok, resp || '', body || '', err || ''); } catch (x) {}
        }
        autoBusy(true);
        try {
          var inp = searchInput();
          if (!inp) return done(false, '', '', 'На странице сайта нет строки поиска');
          text = String(text || '');
          if (!text) window.__cgCap = { since: Date.now(), res: null };
          if (inp.value) {
            var cb0 = clearBtn(inp);
            if (cb0) { try { cb0.click(); } catch (x) { tap(cb0); } await sleep(300); }
            if (inp.value) { setVal(inp, ''); pressEnter(inp); }
            await sleep(text ? 900 : 200);
          }
          if (text) {
            window.__cgCap = { since: Date.now(), res: null };
            await tapField(inp);
            await typeInto(inp, text);
            pressEnter(inp);
            try { inp.blur(); } catch (x) {}
            window.__wmsAllowFocus = false;
          }
          // ждём ответ сайта на поиск; берём последний, когда новых ответов больше нет
          var t0 = Date.now(), got = null;
          while (Date.now() - t0 < 30000) {
            await sleep(100);
            var c = window.__cgCap && window.__cgCap.res;
            if (c && Date.now() - c.t > 600) { got = c; break; }
          }
          if (!got) return done(false, '', '', 'Сайт не прислал результат поиска');
          return done(true, got.resp, got.body, '');
        } catch (e) { return done(false, '', '', 'Ошибка поиска: ' + e); }
      })();
      return 'started';
    };

    function autoBusy(on){ try { window.WmsBridge.busy('auto', on); } catch (x) {} }
    async function pump(){
      if (busy) return;
      busy = true;
      autoBusy(true);
      try {
        while (q.length) {
          var c = q.shift(), cid = null, ca = '';
          if (c && typeof c === 'object') { cid = c.id; ca = c.art || ''; c = c.code; }
          curId = cid;
          lastRes = { v: 'error', msg: 'нет итога' };
          try { await run(c, ca); } catch (e) { lastRes = { v: 'error', msg: String(e) }; retryCode(c); toast('Ошибка сканера GTIN: ' + e); }
          if (cid != null) report(cid);
          curId = null;
        }
      } finally { busy = false; autoBusy(false); }
    }
    window.__cgGtinFlow = function(code){ q.push(code); pump(); };
    // запуск из приложения (окна «Заказы»/«Накладные»): итог приходит в WmsBridge.gtinResult
    // ---- отметка по списку приложения. Листы не перелистываются ----
    // До 50 позиций строка ставится сразу на странице; больше 50 — false, и приложение отдаёт код поиску самого сайта.
    function tickHere(code, art){
      // ручная отметка одной из строк с одинаковым артикулом: «@A:артикул<разделитель>номер строки»
      var nth = /^@A:[^\u001F]*\u001F(\d+)$/.exec(String(code));
      if (nth) {
        var same = rowChecks().filter(function(c){ return cardInfo(c).article.toLowerCase() === String(art).toLowerCase(); });
        return same[+nth[1]] || null;
      }
      var l = localMatches(code, art, false);
      return l.filter(function(c){ return !isChecked(c); })[0] || l[0] || null;
    }
    async function markHere(code, art){
      var t = total();
      // строка с номером «какая по счёту» верна только при полном списке
      if (t !== null && t > 50 && String(code).indexOf('\u001F') >= 0) return false;
      var cb = tickHere(code, art);
      if (!cb && t !== null && t <= 50 && rowChecks().length < t) {
        var b50 = [].slice.call(document.querySelectorAll('button,a,li,span')).filter(function(e){ return vis(e) && e.children.length === 0 && txt(e) === '50'; })[0];
        if (b50) {
          b50.click();
          await waitFor(function(){ return rowChecks().length >= t; }, 5000, 100);
          cb = tickHere(code, art);
        }
      }
      if (!cb) return false;
      var host = vis(cb) ? cb : (cb.closest('label') || cb.parentElement);
      try { host.scrollIntoView({ block: 'nearest' }); } catch (x) {}
      if (!isChecked(cb)) {
        host.click(); await sleep(300);
        if (!isChecked(cb)) { tap(host); await sleep(350); }
      }
      return isChecked(cb);
    }
    window.__cgMark = function(id, code, art){
      if (busy || q.length) return 'busy';
      busy = true;
      (async function(){
        var ok = false;
        try { ok = await markHere(code, art); } catch (e) {}
        busy = false;
        try { window.WmsBridge.markDone(id, ok); } catch (x) {}
        pump();
      })();
      return 'started';
    };

    window.__cgGtinScan = function(id, code, art){
      if (busy || q.length) return 'busy';
      q.push({ id: id, code: String(code), art: String(art || '') });
      pump();
      return 'ok';
    };
    // выбор одной из найденных позиций (когда по коду нашлось несколько)
    window.__cgGtinPick = function(id, idx){
      if (busy) return 'busy';
      busy = true; curId = id;
      (async function(){
        var r;
        try { r = await pickRow(idx); } catch (e) { r = { v: 'error', msg: String(e) }; }
        lastRes = r; report(id); curId = null; busy = false;
      })();
      return 'ok';
    };

    // ---- галочки, поставленные пальцем: приложение запоминает их для «Продолжить подсчёт» ----
    // Отметки самих скриптов сюда не попадают: перед ними нет касания экрана.
    var touched = null;
    function sameArticle(art){
      return rowChecks().filter(function(c){ return cardInfo(c).article.toLowerCase() === String(art).toLowerCase(); });
    }
    function touchedRow(t){
      for (var x = t, k = 0; x && x !== document.body && k < 14; k++, x = x.parentElement) {
        var cbs = x.querySelectorAll('input[type=checkbox]');
        if (cbs.length > 1) return null;          // «выбрать все» и т.п.: это не одна строка
        if (cbs.length === 1 && RX_NR.test(x.innerText || '')) return { row: x, cb: cbs[0] };
      }
      return null;
    }
    window.addEventListener('pointerdown', function(e){
      try {
        if (!e.isTrusted) return;
        touched = touchedRow(e.target);
        if (touched) touched.was = isChecked(touched.cb);
      } catch (x) {}
    }, true);
    window.addEventListener('click', function(e){
      try {
        var t = touched;
        if (!e.isTrusted || !t || !t.row.contains(e.target)) return;
        setTimeout(function(){
          try {
            var cb = t.cb.isConnected ? t.cb : t.row.querySelector('input[type=checkbox]');
            if (!cb) return;
            var on = isChecked(cb);
            if (on === t.was) return;
            var ci = cardInfo(cb), art = ci.article;
            if (!art) return;
            // один артикул в нескольких строках: запоминаем, какая это по счёту строка
            var same = sameArticle(art), n = same.indexOf(cb);
            var key = same.length > 1 && n >= 0 ? art + '\u001F' + n : art;
            window.WmsBridge.manualMark((window.__cgRec && window.__cgRec()) || '', key, ci.name, on);
          } catch (x) {}
        }, 500);
      } catch (x) {}
    }, true);
  })();


  // ---------- кнопка сканера приложения: нажать значок сканера на странице сайта, как человек ----------
  // Возвращает 'clicked', если на странице нашёлся значок сканера (рядом с надписью «Готово к сканированию» и т.п.) и он нажат.
  window.__cgClickSiteScan = function(){
    // на форме перемещения значок сканера сайта не нажимаем: сразу открывается сканер приложения
    try { if (window.__cgTransferForm && window.__cgTransferForm()) return 'transfer'; } catch (e) {}
    try {
      function vis(e){ try { return !!e && e.isConnected && e.getClientRects().length > 0; } catch (x) { return false; } }
      function txt(e){ return ((e && (e.innerText || e.textContent)) || '').replace(/\s+/g, ' ').trim(); }
      var RX = /готов\S*\s+к\s+сканир|bereit\s+(zum|zur|für|fuer)\s+scan|ready\s+(to|for)\s+scan|отсканируйте\s+штрих|штрих-?код\S*\s+отсканир|barcode\s+(bitte\s+)?scann|bitte\S*\s.{0,25}scann|please\s+scan|можете\s+сканир|sie\s+können\s+scann|you\s+can\s+scan/i;
      var RX_KB = /keyboard|tastatur|клавиатур|keypad/i;
      var RX_SC = /scan|barcode|camera|kamera|qr|штрих|скан|камер/i;
      var CLICKABLE = 'button,[role=button],a,mat-icon,i,svg,img,span[class*=icon],div[class*=icon],[class*=btn],[class*=button]';
      function sig(e){
        try { return (e.id || '') + ' ' + (typeof e.className === 'string' ? e.className : (e.className && e.className.baseVal) || '') + ' ' + (e.getAttribute('aria-label') || '') + ' ' + (e.getAttribute('title') || '') + ' ' + (e.getAttribute('alt') || '') + ' ' + (e.getAttribute('data-icon') || '') + ' ' + (e.tagName === 'MAT-ICON' ? txt(e) : ''); } catch (x) { return ''; }
      }
      function inBar(e){ try { return !!e.closest('#__cgScanBtn,header,nav,.navbar,.topbar,.navbar-mobile'); } catch (x) { return false; } }
      function target(e){
        var t = e.closest ? (e.closest('button,[role=button],a') || e) : e;
        return t;
      }
      // 1) контейнер рядом с надписью о сканировании
      var anchors = [];
      [].slice.call(document.querySelectorAll('input,textarea')).forEach(function(e){
        try { if (vis(e) && RX.test((e.placeholder || '') + ' ' + (e.getAttribute('aria-label') || '') + ' ' + (e.value || ''))) anchors.push(e); } catch (x) {}
      });
      var tw = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null), tn;
      while ((tn = tw.nextNode())) {
        var tv = tn.nodeValue || '';
        if (tv.length < 120 && RX.test(tv) && tn.parentElement && vis(tn.parentElement)) anchors.push(tn.parentElement);
      }
      var pick = null;
      for (var ai = 0; ai < anchors.length && !pick; ai++) {
        var p = anchors[ai];
        for (var i = 0; i < 5 && p && p !== document.body && !pick; i++) {
          var c = [].slice.call(p.querySelectorAll(CLICKABLE)).filter(function(e){ return vis(e) && !inBar(e) && !RX_KB.test(sig(e)); });
          if (c.length) {
            // значок сканера: по имени, иначе самый правый (клавиатура слева, сканер справа)
            var named = c.filter(function(e){ return RX_SC.test(sig(e)); });
            if (named.length) pick = named[named.length - 1];
            else {
              c.sort(function(a, b){ return b.getBoundingClientRect().left - a.getBoundingClientRect().left; });
              pick = c[0];
            }
          }
          p = p.parentElement;
        }
      }
      // 2) без надписи: значок/кнопка сканера в самой странице (не в верхней панели)
      if (!pick) {
        var all = [].slice.call(document.querySelectorAll(CLICKABLE)).filter(function(e){ return vis(e) && !inBar(e) && RX_SC.test(sig(e)) && !RX_KB.test(sig(e)); });
        if (all.length === 1) pick = all[0];
      }
      if (!pick) return 'none';
      var el = target(pick);
      window.__cgSimScan = true;
      setTimeout(function(){ window.__cgSimScan = false; }, 2500);
      ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(t){
        try {
          el.dispatchEvent(/^pointer/.test(t)
            ? new PointerEvent(t, { bubbles: true, cancelable: true, pointerType: 'touch', isPrimary: true, view: window })
            : new MouseEvent(t, { bubbles: true, cancelable: true, view: window, button: 0 }));
        } catch (x) {}
      });
      try { el.click(); } catch (x) { el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window })); }
      return 'clicked';
    } catch (e) { return 'err:' + e; }
  };

  // Строка поиска на странице списка заказов (Bestellungen); на открытом заказе и других страницах — null
  function orderSearch(){
    try {
      if (window.__cgScanCtx && window.__cgScanCtx()) return null;
      var vis = function(e){ return e.getClientRects().length > 0; };
      var h = [].slice.call(document.querySelectorAll('.page-heading-title,.navbar-mobile-title,h1,h2,[role=heading]')).filter(vis)[0];
      if (!h || !/^(bestellungen|заказы)$/i.test((h.innerText || '').replace(/\s+/g, ' ').trim())) return null;
      return [].slice.call(document.querySelectorAll('input')).filter(function(e){
        return vis(e) && !e.disabled && !e.readOnly && /suche|поиск/i.test(e.getAttribute('placeholder') || '');
      })[0] || null;
    } catch (x) { return null; }
  }
  window.__cgOrderList = function(){ return !!orderSearch(); };

  window.__cgScanResult = function(code){
    // номер возврата с этикетки «(Y)AB26145184-PZ…»: на списке заказов в поиск идёт только AB + 8 цифр
    try {
      var ab = /AB\s?(\d{8})(?!\d)/i.exec(String(code));
      var box = ab && orderSearch();
      if (box) {
        Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(box, 'AB' + ab[1]);
        box.dispatchEvent(new Event('input', { bubbles: true }));
        box.dispatchEvent(new Event('change', { bubbles: true }));
        ['keydown', 'keypress', 'keyup'].forEach(function(t){
          box.dispatchEvent(new KeyboardEvent(t, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
        });
        return 'ok';
      }
    } catch (e) {}
    try { if (window.__cgListScan) window.__cgListScan(code); } catch (e) {}
    // форма перемещения: код вводится через значок клавиатуры и галочку (scanctx.js)
    try { if (window.__cgTransferScan && window.__cgTransferScan(code)) return 'ok'; } catch (e) {}
    try {
      if (!window.__cgRecvActive && window.WmsBridge && window.WmsBridge.gtinOn && window.WmsBridge.gtinOn() && window.__cgIsOrder && (window.__cgIsOrder() || (window.__cgScanCtx && window.__cgScanCtx() === 'note'))) {
        window.__cgGtinFlow(code);
        return 'ok';
      }
    } catch (e) {}
    try {
      function okInput(e){
        if (!e || e.disabled || e.readOnly) return false;
        if (e.tagName === 'TEXTAREA') return true;
        return e.tagName === 'INPUT' && /^(text|search|number|tel|)$/i.test(e.type || '');
      }
      function visible(e){ try { return e && e.isConnected && e.getClientRects().length > 0; } catch (x) { return false; } }
      function txt(e){ return ((e && (e.innerText || e.textContent)) || '').replace(/\s+/g, ' ').trim(); }
      // подпись поля: текст ближайших родителей, пока он короткий (строка «Артикул: GTIN | содержит | [поле]»)
      function labelOf(e){
        try {
          var p = e, t = '';
          for (var i = 0; i < 4; i++) {
            p = p.parentElement;
            if (!p || p === document.body) break;
            var s = (p.innerText || '').replace(/\s+/g, ' ').trim();
            if (s.length > 100) break;
            t = s;
          }
          return t;
        } catch (x) { return ''; }
      }
      function attrs(e){ return (e.name || '') + ' ' + (e.id || '') + ' ' + (e.placeholder || '') + ' ' + (e.getAttribute('aria-label') || ''); }
      // строка поиска ВНУТРИ выпадающего списка (select2: «Артикул GTIN ▲» → «Совпадений не найдено») — не поле для кода
      function inDropdown(e){
        try { return !!e.closest('.select2-container,.select2-dropdown,.select2-search,[class*=select2],[class*=chosen],[role=listbox],.dropdown-menu'); } catch (x) { return false; }
      }
      function good(e){ return e && okInput(e) && visible(e) && !inDropdown(e); }
      var all = [].slice.call(document.querySelectorAll('input,textarea')).filter(good);
      var el = null;
      var scanField = false;
      // 00) поле для сканера на сайте («Готово к сканированию» / «Bereit zum Scannen»): код сразу встаёт в него.
      // Такое поле часто только для чтения или с выключенной клавиатурой, поэтому ищем его отдельно от обычных полей.
      var RX_READY = /готов\S*\s+к\s+сканир|bereit\s+(zum|zur|für|fuer)\s+scan|ready\s+(to|for)\s+scan|отсканируйте\s+штрих|штрих-?код\S*\s+отсканир|barcode\s+(bitte\s+)?scann|bitte\S*\s.{0,25}scann|please\s+scan|можете\s+сканир|sie\s+können\s+scann|you\s+can\s+scan/i;
      var wedge = false;
      function textOk(e){ try { return !!e && RX_READY.test(txt0(e)); } catch (x) { return false; } }
      function txt0(e){ return ((e.placeholder || '') + ' ' + (e.getAttribute && (e.getAttribute('aria-label') || e.getAttribute('title') || '')) + ' ' + (e.value || '')); }
      function fieldOk(e){
        try {
          if (!e || e.disabled || inDropdown(e)) return false;
          if (e.isContentEditable && e.tagName !== 'INPUT') return true;
          return (e.tagName === 'TEXTAREA') || (e.tagName === 'INPUT' && /^(text|search|tel|number|)$/i.test(e.type || ''));
        } catch (x) { return false; }
      }
      // поле ищем рядом с надписью: поднимаемся вверх по родителям; поле может быть скрыто или «только чтение» — это нормально для сканера-«клавиатуры»
      function fieldNear(node){
        var p = node;
        for (var i = 0; i < 6 && p && p !== document.body; i++) {
          var c = [].slice.call(p.querySelectorAll('input,textarea,[contenteditable=""],[contenteditable=true]')).filter(fieldOk);
          if (c.length) return c.filter(visible)[0] || c[0];
          p = p.parentElement;
        }
        return null;
      }
      var anchors = [];
      try {
        [].slice.call(document.querySelectorAll('input,textarea')).forEach(function(e){ if (visible(e) && textOk(e)) anchors.push(e); });
        var tw = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null);
        var tn;
        while ((tn = tw.nextNode())) {
          var tv = tn.nodeValue || '';
          if (tv.length < 120 && RX_READY.test(tv) && tn.parentElement && visible(tn.parentElement)) anchors.push(tn.parentElement);
        }
      } catch (x) {}
      for (var ai = 0; ai < anchors.length && !el; ai++) {
        var an = anchors[ai];
        var f = fieldOk(an) ? an : fieldNear(an);
        if (f) { el = f; scanField = true; }
      }
      // надпись про сканирование есть, а поля нет: отдаём код «нажатиями клавиш» активному элементу страницы
      if (!el && anchors.length) wedge = true;
      // 0) открыто окно «Infoscan» сайта: код сразу встаёт в строку этого окна (нажимать на поле не нужно)
      function isInfoscan(){
        try {
          var t = [].slice.call(document.querySelectorAll('.navbar-tab-item.active,h1,h2,h3,.page-header,.page-title,.page-heading-title,.panel-title,.navbar-mobile-title'))
            .filter(visible).map(function(e){ return e.innerText || ''; }).join(' ');
          return /infoscan|инфоскан/i.test(t);
        } catch (x) { return false; }
      }
      if (!el && isInfoscan()) {
        // в окне Infoscan подходит и поле только для чтения
        var inPage = [].slice.call(document.querySelectorAll('input,textarea')).filter(function(e){
          try { return !e.disabled && visible(e) && !inDropdown(e) && /^(text|search|tel|number|)$/i.test(e.type || '') && !e.closest('header,.topbar,nav,.navbar'); } catch (x) { return false; }
        });
        var act0 = document.activeElement;
        el = (inPage.indexOf(act0) >= 0 ? act0 : null) || inPage.filter(function(e){ return !e.value; })[0] || inPage[0] || null;
        if (el) scanField = true;
      }
      // 1) поле, в котором стоит курсор (нажали на строку), или куда коснулись последним — код ставится туда
      var cur = document.activeElement;
      if (!el) {
        if (good(cur)) el = cur;
        else {
          var last = window.__wmsLast;
          if (good(last) && Date.now() - (window.__wmsLastAt || 0) < 90000) el = last;
        }
      }
      // 2) иначе поле в строке «Артикул: GTIN | содержит | [поле]» (пустое — раньше, иначе любое)
      if (!el) {
        var art = all.filter(function(e){ return /артикул|gtin|artikel|article/i.test(labelOf(e)) || /gtin|artikel|article/i.test(attrs(e)); });
        var row = art.filter(function(e){ return /gtin/i.test(labelOf(e)); });
        if (row.length) art = row;
        el = art.filter(function(e){ return !e.value; })[0] || art[0] || null;
      }
      // 3) нет такой строки в окне — строка поиска
      if (!el) {
        var srch = all.filter(function(e){ return e.type === 'search' || /поиск|search|suche/i.test(attrs(e)) || /^\s*(поиск|search|suche)\s*$/i.test(labelOf(e)); });
        el = srch[0] || null;
      }
      if (!el && wedge) {
        var tgt = document.activeElement && document.activeElement !== document.body ? document.activeElement : document.body;
        window.__wmsAllowFocus = true;
        String(code).split('').concat(['Enter']).forEach(function(ch){
          var en = ch === 'Enter';
          var kc = en ? 13 : ch.charCodeAt(0);
          [tgt, document].forEach(function(t){
            ['keydown', 'keypress', 'keyup'].forEach(function(ty){
              try { t.dispatchEvent(new KeyboardEvent(ty, { key: ch, code: en ? 'Enter' : '', keyCode: kc, which: kc, bubbles: true, cancelable: true })); } catch (x) {}
            });
          });
        });
        setTimeout(function(){ window.__wmsAllowFocus = false; }, 700);
        return 'ok';
      }
      if (!el) el = all[0];
      if (!el) return 'noinput';
      var isEd = el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA';
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      var setter = isEd ? function(v){ this.textContent = v; } : Object.getOwnPropertyDescriptor(proto, 'value').set;
      var codeS = String(code);
      if (scanField) {
        // поле сканера: сначала как будто «набрали» код клавишами сканера, потом значение и Enter —
        // так принимает и поле, которое читает нажатия клавиш, и поле, которое читает значение
        window.__wmsAllowFocus = true;
        try { el.focus(); } catch (x) {}
        codeS.split('').forEach(function(ch){
          ['keydown', 'keypress', 'keyup'].forEach(function(t){
            try { el.dispatchEvent(new KeyboardEvent(t, { key: ch, keyCode: ch.charCodeAt(0), which: ch.charCodeAt(0), bubbles: true, cancelable: true })); } catch (x) {}
          });
        });
        setTimeout(function(){ window.__wmsAllowFocus = false; }, 700);
      }
      setter.call(el, codeS);
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
      ['keydown', 'keypress', 'keyup'].forEach(function(t){
        el.dispatchEvent(new KeyboardEvent(t, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
      });
      return 'ok';
    } catch (e) { return 'err:' + e; }
  };

  // ---------- календарь приложения вместо календаря сайта ----------
  // Нажали на поле даты (или на значок календаря рядом) — сайт свой календарь не показывает, открывается календарь приложения.
  // Выбранная дата сама подставляется в это поле (в фоне), с событиями input/change, чтобы сайт её принял.
  try {
    var RX_DL = /дата|срок годности|datum|mhd|haltbar|ablauf|date/i;
    var dtLast = 0, dtx = 0, dty = 0, dtMoved = false;
    var ctxText = function(e){
      try {
        var p = e, t = '';
        for (var i = 0; i < 4; i++) {
          p = p.parentElement;
          if (!p || p === document.body) break;
          var s = (p.innerText || '').replace(/\s+/g, ' ').trim();
          if (s.length > 100) break;
          t = s;
        }
        return t;
      } catch (x) { return ''; }
    };
    var dateInputOf = function(t){
      try {
        if (!t || !t.closest) return null;
        var inp = null;
        if (t.tagName === 'INPUT') inp = t;
        else {
          var g = t.closest('.input-group,.date,[class*=datepicker],[class*=datetimepicker],[class*=date-picker],[class*=calendar]');
          if (g) { var c = g.querySelectorAll('input'); if (c.length === 1) inp = c[0]; }
        }
        if (!inp || inp.disabled || !/^(text|date|datetime-local|)$/i.test(inp.type || '')) return null;
        // поле Infoscan, сканера и поиска — это не дата: там набирают код или текст, календарь не нужен
        if (inp.closest('[class*=nfoscan],[id*=nfoscan],[class*=InfoScan]')) return null;
        if (/scan|barcode|such|search|infoscan|code|nummer|number|username|password/i.test((inp.id || '') + ' ' + (inp.name || '') + ' ' + (inp.placeholder || '') + ' ' + (inp.getAttribute('aria-label') || ''))) return null;
        if (inp.type === 'date' || inp.type === 'datetime-local') return inp;
        var ig = inp.closest('.input-group');
        var cls = (inp.className || '') + ' ' + ((inp.parentElement && inp.parentElement.className) || '') + ' ' + (inp.id || '') + ' ' + (inp.name || '');
        if (/date|datum|picker|calendar/i.test(cls)) return inp;
        if (ig && ig.querySelector('.fa-calendar,.fa-calendar-alt,.fa-calendar-days,.glyphicon-calendar,[class*=calendar]')) return inp;
        if (/^\d{2}\.\d{2}\.\d{4}/.test(inp.value || '')) return inp;
        // последний признак — подпись рядом с полем: только короткая, и слово «дата/срок годности» целиком
        var ctx = ctxText(inp);
        return ctx.length <= 40 && /(^|[^a-zа-яäöü])(дата|срок годности|datum|mhd|haltbarkeit|ablaufdatum|date)([^a-zа-яäöü]|$)/i.test(ctx) ? inp : null;
      } catch (x) { return null; }
    };
    var dateTap = function(e){
      try {
        if (!e.isTrusted) return;           // нажатия самого скрипта (автоприём) не трогаем
        var inp = dateInputOf(e.target);
        if (!inp) return;
        var now = Date.now();
        var m = /\d{2}\.\d{2}\.\d{4}/.exec(inp.value || '');
        var ok = false;
        if (now - dtLast > 400) {
          try { ok = !!window.WmsBridge.pickDate(m ? m[0] : '', ctxText(inp).slice(0, 40)); } catch (x) {}
        } else ok = true;
        dtLast = now;
        if (!ok) return;                    // приложение не может показать календарь — работает календарь сайта
        window.__cgDateEl = inp;
        try { e.preventDefault(); e.stopImmediatePropagation(); } catch (x) {}
        try { inp.blur(); } catch (x) {}
      } catch (x) {}
    };
    document.addEventListener('touchstart', function(e){ var t = e.touches && e.touches[0]; if (t) { dtx = t.clientX; dty = t.clientY; dtMoved = false; } }, true);
    document.addEventListener('touchmove', function(e){ var t = e.touches && e.touches[0]; if (t && (Math.abs(t.clientX - dtx) > 10 || Math.abs(t.clientY - dty) > 10)) dtMoved = true; }, true);
    document.addEventListener('touchend', function(e){ if (!dtMoved) dateTap(e); }, true);
    document.addEventListener('mousedown', dateTap, true);
    document.addEventListener('click', dateTap, true);
  } catch (e) {}

  // выбранная в приложении дата → в поле, на которое нажали.
  // Главный способ: приложение само «нажимает» в календаре сайта, как человек: открывает его, нажимает на заголовок
  // (дни → месяцы → годы), выбирает год, потом месяц (после месяца сайт сам открывает дни), потом день.
  // Тогда календарь сайта сам записывает дату в поле и в свою память (событие changeDate), и «Сохранить» её принимает.
  // Если нажатия не получились (другой вид календаря, день недоступен) — запасной путь: setDate календаря + значение «дд.мм.гггг» с событиями.
  window.__cgDateResult = function(v){
    try {
      var el = window.__cgDateEl;
      if (!el || !el.isConnected) return 'noinput';
      var s = String(v == null ? '' : v).trim();
      var m = /^(\d{2})\.(\d{2})\.(\d{4})$/.exec(s);
      var D = m ? +m[1] : 0, MO = m ? +m[2] : 0, Y = m ? +m[3] : 0;
      var $ = window.jQuery;
      var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
      var fire = function(){
        try { el.dispatchEvent(new Event('input', { bubbles: true })); } catch (x) {}
        try { el.dispatchEvent(new Event('change', { bubbles: true })); } catch (x) {}
        try { if ($) $(el).trigger('change'); } catch (x) {}
      };
      var done = function(res){ try { window.WmsBridge && WmsBridge.log && WmsBridge.log('date:' + res + ':' + s + '=>' + el.value); } catch (x) {} };
      var allow = function(on){ window.__wmsAllowFocus = !!on; };
      var vis = function(e){
        try { var r = e.getBoundingClientRect(); if (r.width <= 0 || r.height <= 0) return false;
          var cs = getComputedStyle(e); return cs.display !== 'none' && cs.visibility !== 'hidden'; } catch (x) { return false; }
      };
      var tap = function(e){
        try { e.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window })); return true; } catch (x) { return false; }
      };
      var hideCal = function(){
        try { var h = ($(el).data('datepicker') ? $(el) : $(el).closest('.date,.input-group,[data-provide=datepicker]')); h.datepicker('hide'); } catch (x) {}
        try { el.blur(); } catch (x) {}
      };

      // пустая строка («Очистить»)
      if (!m) {
        setter.call(el, '');
        try { if ($ && $.fn.datepicker) $(el).datepicker('clearDates'); } catch (x) {}
        fire();
        try { el.dispatchEvent(new Event('blur', { bubbles: true })); } catch (x) {}
        done('clear');
        return 'ok';
      }

      // значение в том виде, как его хранит поле: дата + прежнее время (если оно было), у type=date — гггг-мм-дд
      var tm = /\s\d{1,2}:\d{2}.*$/.exec(el.value || '');
      var strict = s + (tm ? tm[0] : '');
      if (el.type === 'date') strict = Y + '-' + s.slice(3, 5) + '-' + s.slice(0, 2);
      var has = function(){
        var n = ((el.value || '').match(/\d+/g) || []).map(Number);
        return n.indexOf(D) >= 0 && n.indexOf(MO) >= 0 && n.indexOf(Y) >= 0;
      };

      // запасной путь
      var fallback = function(){
        try {
          if ($ && $.fn.datepicker) {
            var h = ($(el).data('datepicker') ? $(el) : $(el).closest('.date,.input-group,[data-provide=datepicker]'));
            try { h.datepicker('setDate', new Date(Y, MO - 1, D)); } catch (x) {}
          }
        } catch (x) {}
        if (!has() || (el.type !== 'date' && !tm && el.value !== s)) setter.call(el, strict);
        fire();
        try { if ($ && $.fn.datepicker) { var h2 = ($(el).data('datepicker') ? $(el) : $(el).closest('.date,.input-group,[data-provide=datepicker]')); h2.datepicker('update', strict); } } catch (x) {}
        fire();
        if (el.value !== strict) { setter.call(el, strict); fire(); }
        hideCal();
        try { el.dispatchEvent(new Event('blur', { bubbles: true })); } catch (x) {}
        allow(false);
        done('fallback');
      };

      // нажатия в календаре сайта работают только для календаря bootstrap-datepicker (обычное поле даты, без времени)
      if (!$ || !$.fn || !$.fn.datepicker || el.type === 'date' || tm) { fallback(); return 'ok'; }

      var findCal = function(){
        var c = [].slice.call(document.querySelectorAll('.datepicker-dropdown,.datepicker.datepicker-inline,div.datepicker')).filter(vis);
        return c.length ? c[c.length - 1] : null;
      };
      var viewOf = function(dp){
        var n = ['days', 'months', 'years', 'decades', 'centuries'];
        for (var i = 0; i < n.length; i++) { var t = dp.querySelector('.datepicker-' + n[i]); if (t && vis(t)) return n[i]; }
        return '';
      };
      var open = function(){
        try {
          var h = ($(el).data('datepicker') ? $(el) : $(el).closest('.date,.input-group,[data-provide=datepicker]'));
          h.datepicker('show');
        } catch (x) {}
      };

      allow(true);
      var stage = 'up', tries = 0, guard = 0, lastYearFirst = null;
      var tick = function(){
        tries++;
        if (tries > 60) { fallback(); return; }
        var dp = findCal();
        if (!dp) { if (tries === 1 || tries % 8 === 0) open(); setTimeout(tick, 80); return; }
        var vw = viewOf(dp);
        if (stage === 'up') {
          if (vw === 'years') stage = 'year';
          else if (vw === 'days' || vw === 'months') { var sw = dp.querySelector('.datepicker-' + vw + ' .datepicker-switch'); if (sw) tap(sw); else { fallback(); return; } setTimeout(tick, 90); return; }
          else { fallback(); return; }
        }
        if (stage === 'year') {
          if (vw !== 'years') { setTimeout(tick, 80); return; }
          var ys = [].slice.call(dp.querySelectorAll('.datepicker-years span.year'));
          var hit = ys.filter(function(e){ return (e.textContent || '').trim() === String(Y); })[0];
          if (hit) {
            if (/disabled/.test(hit.className)) { fallback(); return; }
            tap(hit); stage = 'month'; setTimeout(tick, 90); return;
          }
          var first = parseInt((ys[0] && ys[0].textContent) || '0', 10);
          if (!first || ++guard > 14 || first === lastYearFirst) { fallback(); return; }
          lastYearFirst = first;
          var nav = dp.querySelector('.datepicker-years ' + (Y < first ? '.prev' : '.next'));
          if (!nav) { fallback(); return; }
          tap(nav); setTimeout(tick, 90); return;
        }
        if (stage === 'month') {
          if (vw !== 'months') { setTimeout(tick, 80); return; }
          var ms = dp.querySelectorAll('.datepicker-months span.month');
          var mm = ms[MO - 1];
          if (!mm || /disabled/.test(mm.className)) { fallback(); return; }
          tap(mm); stage = 'day'; setTimeout(tick, 90); return;
        }
        if (stage === 'day') {
          if (vw !== 'days') { setTimeout(tick, 80); return; }
          var ds = [].slice.call(dp.querySelectorAll('.datepicker-days td.day')).filter(function(e){
            return !/\b(old|new)\b/.test(e.className) && (e.textContent || '').trim() === String(D);
          });
          var dd = ds[0];
          if (!dd || /disabled/.test(dd.className)) { fallback(); return; }
          tap(dd); stage = 'check'; setTimeout(tick, 150); return;
        }
        if (stage === 'check') {
          if (has()) {
            // строго дд.мм.гггг с точками: если сайт записал в другом виде — переписываем
            if (el.value !== strict) { setter.call(el, strict); fire(); }
            hideCal();
            try { el.dispatchEvent(new Event('blur', { bubbles: true })); } catch (x) {}
            allow(false);
            done('clicks');
          } else fallback();
        }
      };
      tick();
      return 'ok';
    } catch (e) { return 'err:' + e; }
  };

  // ---------- вид списка позиций (Настройки → «Вид списков») ----------
  // 0 — как на сайте; 1 — компактная карточка (чекбокс, стрелка, номер и корзина в одну строку, маленькое фото, счётчики в строку);
  // 2 — одна строка на позицию (чекбокс + номер и название), остальное раскрывается нажатием на строку.
  // Строки списка ищутся по признакам, а не по названиям классов сайта: рядом одинаковые блоки, внутри чекбокс и картинка/ссылка/«Stck».
  (function(){
    var ID = '__cgListCss';
    // вид 1: вложенные блоки сайта «растворяются», а сами элементы строки встают в сетку (места задаёт layout):
    // название, штрихкод, фирма, стратегия — слева; ниже количества слева и фото справа; внизу в ряд галочка, «→», корзина, статус
    var P = 'html[data-cglv="1"] [data-cgrow][data-cgcard] ';
    var CARD =
      'html[data-cglv="1"] [data-cgrow][data-cgcard]{display:grid!important;align-items:center!important;column-gap:0!important;row-gap:1px!important;height:auto!important;min-height:0!important;padding:10px 10px 16px!important;border-bottom:2px solid #7d8590!important;line-height:1.3!important;}' +
      'html[data-cglv="1"] [data-cgrow][data-cgcard]::before,html[data-cglv="1"] [data-cgrow][data-cgcard]::after,' + P + '[data-cgflat]::before,' + P + '[data-cgflat]::after{content:none!important;}' +
      P + '[data-cgflat]:not([style*="display: none"]):not([style*="display:none"]){display:contents!important;}' +
      P + '[data-cgflat]>br{display:none!important;}' +
      P + '[data-cgp]{width:auto!important;max-width:100%!important;min-width:0!important;height:auto!important;min-height:0!important;margin:0!important;padding:0!important;position:static!important;float:none!important;justify-self:start!important;font-size:14px!important;line-height:1.3!important;}' +
      P + '[data-cgp="name"],' + P + '[data-cgp="txt"]{justify-self:stretch!important;}' +
      // нижний ряд: все предметы одной высоты; сверху 8px, снизу до линии 16px (1 : 2)
      P + '[data-cgp="cb"],' + P + '[data-cgp="btn"],' + P + '[data-cgp="end"],' + P + '[data-cgp="st"],' + P + '[data-cgp="pos"]{margin-top:8px!important;height:36px!important;box-sizing:border-box!important;}' +
      P + '[data-cgp="cb"] input[type=checkbox],' + P + 'input[data-cgp="cb"]{width:36px!important;height:36px!important;margin:0!important;position:static!important;}' +
      P + 'input[data-cgp="cb"]{margin-top:8px!important;}' +
      P + '[data-cgp="btn"],' + P + '[data-cgp="end"]{padding:0 13px!important;}' +
      P + '[data-cgp="st"],' + P + '[data-cgp="pos"]{display:inline-flex!important;align-items:center!important;justify-content:center!important;}' +
      P + '[data-cgp="st"]{padding:0 9px!important;}' +
      P + '[data-cgp="pos"]{width:36px!important;border:2px solid #7d8590!important;border-radius:50%!important;font-weight:600!important;}' +
      P + 'img[data-cgp="img"]{justify-self:end!important;max-width:72px!important;max-height:54px!important;}';
    var CSS = CARD +
      'html[data-cglv="2"] [data-cgrow]{display:flex!important;flex-wrap:wrap!important;align-items:center!important;gap:2px 6px!important;padding:4px 6px!important;min-height:0!important;height:auto!important;}' +
      'html[data-cglv="2"] [data-cgrow]>*{width:auto!important;max-width:100%!important;flex:0 1 auto!important;min-height:0!important;height:auto!important;margin:0!important;padding:0 2px!important;float:none!important;position:static!important;}' +
      'html[data-cglv="2"] [data-cgrow] input[type=checkbox]{margin:0!important;}' +
      'html[data-cglv="2"] [data-cgrow] img{max-height:44px!important;max-width:60px!important;width:auto!important;height:auto!important;}' +
      'html[data-cglv="2"] [data-cgrow] [data-cgname]{flex:1 1 55%!important;}' +
      'html[data-cglv="2"] [data-cgrow] [data-cgcnt],html[data-cglv="2"] [data-cgrow] [data-cgcnt] *{display:inline!important;font-size:12px!important;line-height:1.3!important;margin:0 6px 0 0!important;padding:0!important;}' +
      'html[data-cglv="2"] [data-cgrow] br{display:none!important;}' +
      'html[data-cglv="2"] [data-cgrow]:not([data-cgopen]) *:not([data-cgk]){display:none!important;}' +
      'html[data-cglv="2"] [data-cgrow]:not([data-cgopen]) [data-cgmain],html[data-cglv="2"] [data-cgrow]:not([data-cgopen]) [data-cgmain] *{font-size:15px!important;line-height:1.25!important;}' +
      'html[data-cglv="2"] [data-cgrow]{border-bottom:1px solid rgba(128,128,128,.35)!important;}' +
      // окно палеты (LE-Details): данные палеты и лишние кнопки скрыты, пока не нажата маленькая кнопка «Палета …»
      'html[data-cglv]:not([data-cgpal-open]) [data-cghide]{display:none!important;}' +
      'html[data-cglv] .cg-pal-toggle{display:inline-flex!important;align-items:center;gap:6px;margin:6px 0!important;padding:5px 12px!important;border:1px solid rgba(128,128,128,.5);border-radius:16px;background:rgba(128,128,128,.12);color:inherit;font-size:13px;line-height:1.2;cursor:pointer;max-width:100%;}';
    var mode = 0, timer = 0, obs = null;
    function css(on){
      var old = document.getElementById(ID);
      if (!on) { if (old) old.remove(); return; }
      if (old) return;
      var st = document.createElement('style'); st.id = ID; st.textContent = CSS;
      (document.head || document.documentElement).appendChild(st);
    }
    function mark(){
      try {
        var cbs = document.querySelectorAll('input[type=checkbox]');
        for (var i = 0; i < cbs.length; i++) {
          var cb = cbs[i];
          if (cb.closest('[data-cgrow]') || cb.closest('.navbar,.topbar,.modal,.datepicker')) continue;
          var p = cb.parentElement;
          for (var k = 0; k < 8 && p && p !== document.body; k++) {
            var par = p.parentElement; if (!par) break;
            var sibs = [].filter.call(par.children, function(c){ return c.tagName === p.tagName && (c.className === p.className || c.querySelector('input[type=checkbox]')); });
            if (sibs.length >= 2 && /Stck|№|MHD/.test(p.textContent || '') && p.querySelector('img,a,button')) {
              sibs.forEach(prep);
              break;
            }
            p = par;
          }
        }
      } catch (x) {}
    }
    // второй способ найти строки: по подписи «Nr:» / «№:» перед номером артикула (в каждой строке позиции она одна)
    function mark2(){
      try {
        var nrs = [], all = document.querySelectorAll('span,div,td,small,b,label,p');
        for (var i = 0; i < all.length; i++) {
          var e = all[i];
          if (e.closest('.navbar,.topbar,.modal,.datepicker,[data-cgrow="2"]')) continue;
          var t = '';
          for (var q = 0; q < e.childNodes.length; q++) if (e.childNodes[q].nodeType === 3) t += e.childNodes[q].nodeValue;
          t = t.replace(/\s+/g, ' ').replace(/[\s,]+$/, '').trim();
          if (t === 'Nr:' || t === '№:' || t === 'Nr.:' || t === 'No:' || t === 'Nr.' || t === 'Nr') nrs.push(e);
        }
        if (!nrs.length) return;
        function hasBox(x){ return !!x.querySelector('input[type=checkbox],[role=checkbox],.checkbox'); }
        nrs.forEach(function(nr){
          var x = nr, row = null;
          for (var k = 0; k < 12 && x.parentElement && x.parentElement !== document.body; k++) {
            var p = x.parentElement;
            // слишком высоко: внутри уже другая строка (другая подпись «Nr:») или вся шапка списка
            var cnt = 0; for (var j = 0; j < nrs.length; j++) if (p.contains(nrs[j])) cnt++;
            if (cnt > 1) break;
            if (p.getElementsByTagName('*').length > 500 || p.querySelector('input[type=search],input[placeholder="Suche"]')) break;   // уже не строка, а весь список
            x = p;
            if (hasBox(x) && x.querySelector('a')) row = x;
          }
          if (row && row.getAttribute('data-cgrow') !== '2') prep(row);
        });
      } catch (x) {}
    }
    var ST = /^(In Bearbeitung|Offen|Neu|Erledigt|Abgeschlossen|Gebucht|Storniert|Teilweise\s\S+|Teilerledigt)$/i;
    // «растворённый» блок не имеет своих размеров, и проверки «виден ли» в скриптах приложения (галочки, позиции)
    // считали бы его скрытым: размеры берём по его содержимому
    function boxed(el){
      if (el.__cgBoxed) return;
      el.__cgBoxed = true;
      function by(name){
        return function(){
          if (getComputedStyle(el).display !== 'contents') return Element.prototype[name].call(el);
          var r = document.createRange(); r.selectNodeContents(el); return r[name]();
        };
      }
      el.getBoundingClientRect = by('getBoundingClientRect');
      el.getClientRects = by('getClientRects');
    }
    // выбран другой вид: убираем всё, что проставил вид 1, — страница снова как на сайте
    function uncard(){
      [].forEach.call(document.querySelectorAll('[data-cgp],[data-cgflat],[data-cgcard]'), function(e){
        ['data-cgp', 'data-cgflat', 'data-cgcard'].forEach(function(a){ e.removeAttribute(a); });
        ['grid-row', 'grid-column', 'grid-template-columns', 'padding-right'].forEach(function(p){ e.style.removeProperty(p); });
      });
    }
    // разметка для вида 1: ничего в странице не переносится и не скрывается, элементам только ставятся метки
    function card(row){
      try {
        // окна с полями ввода (подсчёт, формы) не перестраиваются
        var fields = [].some.call(row.querySelectorAll('select,textarea,input:not([type=checkbox]):not([type=hidden])'), function(f){ return f.getClientRects().length > 0; });
        if (fields || !row.querySelector('a')) { row.removeAttribute('data-cgcard'); return; }
        var named = false;
        function put(e, kind){ if (e.getAttribute('data-cgp') !== kind) e.setAttribute('data-cgp', kind); }
        (function walk(box){
          [].forEach.call(box.children, function(c){
            if (c.tagName === 'BR' || c.tagName === 'SCRIPT' || c.tagName === 'STYLE') return;
            if (!c.hasAttribute('data-cgp') && !c.hasAttribute('data-cgflat') && getComputedStyle(c).display === 'none') return;
            var text = (c.textContent || '').replace(/\s+/g, ' ').trim();
            var own = [].some.call(c.childNodes, function(n){ return n.nodeType === 3 && n.nodeValue.trim(); });
            if (c.matches('button,a.btn,.btn,[role=button]') && !ST.test(text)) return put(c, named ? 'end' : 'btn');
            if (c.tagName === 'IMG') return put(c, 'img');
            if (c.matches('input[type=checkbox]') || (!text && c.querySelector('input[type=checkbox]'))) return put(c, 'cb');
            // цветная надпись: «Erledigt», «In Bearbeitung» или любая другая, что покажет сайт
            if (text && text.length <= 40 && !/\bStck\b/i.test(text) && c.matches('.badge,.label,.tag,.chip,.p-tag,[class*=badge]') && !c.querySelector('a,input,img')) return put(c, 'st');
            if (!own && c.children.length && !c.matches('a,label,svg,i')) { c.setAttribute('data-cgflat', '1'); boxed(c); return walk(c); }
            if (!text && !c.children.length && !c.matches('svg,i')) return;
            if (c.matches('[data-cgmain]') || c.querySelector('[data-cgmain]')) { named = true; return put(c, 'name'); }
            if (/^\d{1,4}$/.test(text) && !named) return put(c, 'pos');
            if (ST.test(text)) return put(c, 'st');
            if (/\bStck\b/i.test(text)) return put(c, 'cnt');
            put(c, 'txt');
          });
        })(row);
        row.setAttribute('data-cgcard', '1');
        layout(row);
      } catch (x) {}
    }
    // места в сетке: колонки = предметы нижнего ряда + свободная + фото
    function layout(row){
      var g = { info: [], cnt: [], img: [], cb: [], btn: [], end: [], st: [], pos: [] };
      [].forEach.call(row.querySelectorAll('[data-cgp]'), function(e){
        if (e.closest('[data-cgrow]') !== row || e.style.display === 'none') return;
        var k = e.getAttribute('data-cgp');
        g[k === 'name' || k === 'txt' ? 'info' : k].push(e);
      });
      // нижний ряд: галочка, «→», корзина, статус, номер — с равными промежутками (свободные колонки между ними)
      var bottom = g.cb.concat(g.btn, g.end, g.st, g.pos), n = bottom.length, line = 1, cols = [];
      function place(e, r, c){ e.style.setProperty('grid-row', r, 'important'); e.style.setProperty('grid-column', c, 'important'); }
      for (var i = 0; i < n; i++) cols.push('auto');
      row.style.setProperty('grid-template-columns', n > 1 ? cols.join(' minmax(4px,1fr) ') : 'auto minmax(0,1fr)', 'important');
      g.info.forEach(function(e){ place(e, String(line++), '1 / -1'); });
      // фото стоит справа напротив количеств: им оставлено место отступом
      var top = line;
      g.cnt.forEach(function(e){
        place(e, String(line++), '1 / -1');
        e.style.setProperty('padding-right', g.img.length ? '80px' : '0px', 'important');
      });
      if (g.img.length && line === top) line++;
      g.img.forEach(function(e){ place(e, top + ' / ' + line, '1 / -1'); });
      bottom.forEach(function(e, i){ place(e, String(line), String(2 * i + 1)); });
    }
    function cards(){ if (mode === 1) [].forEach.call(document.querySelectorAll('[data-cgrow]'), card); }
    function mark3(){
      try {
        [].forEach.call(document.querySelectorAll('input[type=checkbox]'), function(cb){
          if (cb.closest('[data-cgrow]') || cb.closest('.navbar,.topbar,.modal,.datepicker')) return;
          var x = cb, row = null;
          for (var k = 0; k < 14 && x.parentElement && x.parentElement !== document.body; k++) {
            var p = x.parentElement;
            if (p.querySelectorAll('input[type=checkbox]').length > 1 || p.querySelector('input[type=search],input[placeholder="Suche"]')) break;
            x = p;
            if (/Stck/.test(x.textContent || '') && x.querySelector('a')) row = x;
          }
          if (row) prep(row);
        });
      } catch (x) {}
    }
    // список есть, а строки перестроить не вышло: кнопка копирует разметку первой строки, чтобы её можно было прислать
    function help(){
      var b = document.getElementById('__cgListHelp');
      var cb = [].filter.call(document.querySelectorAll('input[type=checkbox]'), function(c){ return !c.closest('.navbar,.topbar,.modal') && c.getClientRects().length > 0; })[0];
      var need = mode === 1 && cb && /Stck/.test(document.body.textContent || '') && !document.querySelector('[data-cgcard]');
      if (!need) { if (b) b.remove(); return; }
      if (b) return;
      b = document.createElement('button');
      b.id = '__cgListHelp'; b.type = 'button'; b.textContent = 'Список не перестроен — скопировать разметку';
      b.style.cssText = 'position:fixed;left:8px;bottom:8px;z-index:2147482000;padding:10px 12px;border:0;border-radius:10px;background:#333;color:#fff;font-size:13px;';
      b.onclick = function(ev){
        ev.preventDefault(); ev.stopPropagation();
        try { window.WmsBridge.copyText(markup()); } catch (x) {}
      };
      document.body.appendChild(b);
    }
    function markup(){
      var cb = document.querySelector('input[type=checkbox]'), top = cb;
      for (var k = 0; k < 8 && top && top.parentElement && top.parentElement !== document.body; k++) {
        top = top.parentElement;
        if (top.querySelectorAll('input[type=checkbox]').length > 1) break;
      }
      var out = ['строк: ' + document.querySelectorAll('[data-cgrow]').length];
      (function walk(e, d){
        if (!e || out.length > 220 || /^(SCRIPT|STYLE|svg)$/.test(e.tagName)) return;
        var t = ''; for (var i = 0; i < e.childNodes.length; i++) if (e.childNodes[i].nodeType === 3) t += e.childNodes[i].nodeValue;
        t = t.replace(/\s+/g, ' ').trim();
        var hidden = getComputedStyle(e).display === 'none';
        out.push(new Array(d + 1).join(' ') + e.tagName.toLowerCase() + (e.getAttribute('class') ? '.' + e.getAttribute('class').trim().split(/\s+/).join('.') : '') +
          (e.getAttribute('type') ? '[' + e.getAttribute('type') + ']' : '') + (hidden ? ' (скрыт)' : '') + (t ? ' "' + t.slice(0, 30) + '"' : ''));
        if (d < 12) for (var j = 0; j < e.children.length; j++) walk(e.children[j], d + 1);
      })(top, 0);
      return out.join('\n');
    }
    function chain(e, row, set){ while (e && e !== row) { e.setAttribute('data-cgk', '1'); e = e.parentElement; } }
    function prep(row){
      if (row.getAttribute('data-cgrow') === '2') return;
      row.setAttribute('data-cgrow', '1');
      try {
        var cb = row.querySelector('input[type=checkbox]');
        if (cb) { cb.setAttribute('data-cgk', '1'); chain(cb.parentElement, row); }
        // главная ссылка: номер + название товара (самая длинная ссылка со словами)
        var main = null, best = 0;
        [].forEach.call(row.querySelectorAll('a'), function(a){
          var t = (a.textContent || '').trim();
          if (t.length > best && /[A-Za-zА-Яа-я]{3}/.test(t)) { best = t.length; main = a; }
        });
        if (main) {
          main.setAttribute('data-cgmain', '1'); main.setAttribute('data-cgk', '1');
          [].forEach.call(main.querySelectorAll('*'), function(d){ d.setAttribute('data-cgk', '1'); });
          chain(main.parentElement, row);
          // номер артикула — отдельная ссылка рядом с названием: он виден и в «Одной строке» (по нему приложение ставит галочки)
          [].forEach.call(main.parentElement.querySelectorAll('a'), function(a){
            if (!(a.textContent || '').trim()) return;
            a.setAttribute('data-cgmain', '1'); a.setAttribute('data-cgk', '1'); chain(a.parentElement, row);
          });
          var cell = main; while (cell.parentElement && cell.parentElement !== row) cell = cell.parentElement;
          cell.setAttribute('data-cgname', '1');
        }
        // ячейка со счётчиками «N Stck в заказе…»
        [].forEach.call(row.children, function(c){ if (/Stck\s+в|Stck\s+in|в заказе/i.test(c.textContent || '') && !c.querySelector('a,input')) c.setAttribute('data-cgcnt', '1'); });
        // строки с количеством («150 Stck», «108 Stck Wareneingang erledigt», «1 Stck in Bestellung») и статус («In Bearbeitung») остаются в сжатой строке
        var keep = [];
        [].forEach.call(row.querySelectorAll('div,span,p,td,li,small,b,strong,label'), function(e){
          if (e.querySelector('a,input,button,img,select')) return;
          var t = (e.textContent || '').replace(/\s+/g, ' ').trim();
          if (!t || t.length > 60) return;
          var isCnt = /^\d+(?:[.,]\d+)?\s*Stck\b/i.test(t) || /\bStck\s+(Wareneingang|in\s|verfügbar)/i.test(t) || /Wareneingang\s+(zugeordnet|erledigt)/i.test(t);
          var isSt = /^(In Bearbeitung|Offen|Neu|Erledigt|Abgeschlossen|Gebucht|Storniert|Teilweise\s\w+|Teilerledigt)$/i.test(t);
          if (isCnt || isSt) keep.push({ e: e, st: isSt });
        });
        // из вложенных совпадений берём самые мелкие элементы
        keep.filter(function(k){ return !keep.some(function(o){ return o !== k && k.e.contains(o.e); }); }).forEach(function(k){
          k.e.setAttribute('data-cgk', '1');
          if (!k.st) k.e.setAttribute('data-cgcnt', '1');
          chain(k.e.parentElement, row);
        });
        row.setAttribute('data-cgrow', '2');
        row.addEventListener('click', function(e){
          if (mode !== 2) return;
          if (e.target.closest('input,a,button,label,select')) return;
          if (row.hasAttribute('data-cgopen')) row.removeAttribute('data-cgopen'); else row.setAttribute('data-cgopen', '1');
        });
      } catch (x) {}
    }
    function dump(){
      try {
        var row = document.querySelector('[data-cgrow]');
        if (!row) { WmsBridge.log('rowdump: строка списка не найдена'); return; }
        var out = [];
        (function walk(e, d){
          if (d > 5 || out.length > 60) return;
          var t = ''; for (var i = 0; i < e.childNodes.length; i++) if (e.childNodes[i].nodeType === 3) t += e.childNodes[i].nodeValue;
          out.push(new Array(d + 1).join('  ') + e.tagName.toLowerCase() + (e.className && typeof e.className === 'string' ? '.' + e.className.trim().split(/\s+/).join('.') : '') + (t.trim() ? ' "' + t.trim().slice(0, 24) + '"' : ''));
          for (var j = 0; j < e.children.length; j++) walk(e.children[j], d + 1);
        })(row, 0);
        WmsBridge.log('rowdump:\n' + out.join('\n'));
      } catch (x) {}
    }
    // ---- окно палеты: сверху одна маленькая кнопка с номером палеты, остальное раскрывается ею ----
    var PAL_LABELS = ['barcode', 'ladehilfsmittel', 'mandant', 'we-datum', 'lagerplatz', 'dimensionen', 'bruttogewicht'];
    var PAL_HIDE_BTN = ['le umlagern', 'festplatz anlegen', 'le sperren', 'nachdruck nve-etikett', 'ausgewählte le umlagern'];
    function ntext(e){ return String((e && (e.textContent || '')) || '').replace(/[\u00AD\u200B]/g, '').replace(/\s+/g, ' ').trim().toLowerCase(); }
    function palClear(){
      try {
        var t = document.querySelector('.cg-pal-toggle'); if (t) t.remove();
        [].forEach.call(document.querySelectorAll('[data-cghide]'), function(e){ e.removeAttribute('data-cghide'); });
        document.documentElement.removeAttribute('data-cgpal-open');
      } catch (x) {}
    }
    function pal(){
      try {
        var btns = [].slice.call(document.querySelectorAll('button,a.btn,.btn,[role=button]'));
        var hasTotal = btns.some(function(b){ return ntext(b) === 'gesamten bestand umlagern'; });
        if (!hasTotal) { palClear(); return; }
        // подписи полей: элементы без вложенных элементов, текст которых — название поля
        var labels = {}, cands = {}, all = document.querySelectorAll('label,span,div,td,th,dt,b,strong,p');
        for (var i = 0; i < all.length; i++) {
          var e = all[i];
          if (e.children.length > 0 || e.closest('.navbar,.topbar,[data-cgrow],.modal,script,style,template')) continue;
          var t = ntext(e);
          if (!t || t.length > 40) continue;
          for (var k = 0; k < PAL_LABELS.length; k++) {
            var L = PAL_LABELS[k];
            if (t === L || (L === 'dimensionen' && t.indexOf('dimensionen') === 0)) (cands[L] = cands[L] || []).push(e);
          }
        }
        if (!cands['bruttogewicht'] || !cands['barcode']) { palClear(); return; }
        // «Barcode» встречается и в панели сканера выше — берём тот, что в одном блоке с «Bruttogewicht» (самый тесный общий предок)
        var anchor = cands['bruttogewicht'][0];
        function lcaSize(a, b){
          var x = a;
          while (x && !x.contains(b)) x = x.parentElement;
          return x ? (x.getElementsByTagName('*').length) : 1e9;
        }
        PAL_LABELS.forEach(function(L){
          var list = cands[L]; if (!list) return;
          var best = null, bs = 1e9;
          list.forEach(function(c){ var z = lcaSize(c, anchor); if (z < bs) { bs = z; best = c; } });
          if (best) labels[L] = best;
        });
        if (!labels['barcode'] || !labels['bruttogewicht']) { palClear(); return; }
        var els = PAL_LABELS.map(function(l){ return labels[l]; }).filter(Boolean);
        var rows = [];
        els.forEach(function(L){
          var e = L;
          while (e.parentElement && !els.some(function(o){ return o !== L && e.parentElement.contains(o); })) e = e.parentElement;
          rows.push(e);
        });
        rows.forEach(function(r){ r.setAttribute('data-cghide', '1'); });
        var bc = labels['barcode'];
        // фото палеты (картинка перед полями) — тоже скрыто
        var top = rows[0];
        var imgs = document.querySelectorAll('img');
        var pic = null;
        for (var j = 0; j < imgs.length; j++) {
          var im = imgs[j];
          if (im.closest('.navbar,.topbar,[data-cgrow],.modal')) continue;
          if (im.compareDocumentPosition(bc) & Node.DOCUMENT_POSITION_FOLLOWING) pic = im;
        }
        if (pic) {
          var b = pic;
          while (b.parentElement && !b.parentElement.contains(bc)) b = b.parentElement;
          if (!b.contains(bc)) { b.setAttribute('data-cghide', '1'); top = b; }
        }
        // лишние кнопки: остаются только «Gesamten Bestand umlagern», «Gewählten Bestand umlagern» и «Alle auswählen auf aktueller Seite»
        btns.forEach(function(bt){
          var tx = ntext(bt);
          if (PAL_HIDE_BTN.indexOf(tx) < 0) return;
          var h = bt;
          var g = bt.closest('.btn-group,.dropdown,.p-splitbutton,.split-button');
          if (g && ntext(g).indexOf('gesamten') < 0) h = g;
          h.setAttribute('data-cghide', '1');
        });
        // вкладки палеты (Inhalt, Bestand, Summierter Bestand, Bestandsbewegungen, Offene LE-Bewegungen) — тоже под кнопкой
        var PAL_TABS = ['inhalt', 'bestand', 'summierter bestand', 'bestandsbewegungen', 'offene le-bewegungen'];
        var tabLis = [];
        var tl = document.querySelectorAll('.generic-form-navtabs a, .generic-form-navtabs-link, .nav-tabs a, .nav-tabs li');
        [].forEach.call(tl, function(a){
          if (a.children.length > 0 || a.closest('[data-cgrow],.modal,.navbar,.topbar')) return;
          if (PAL_TABS.indexOf(ntext(a)) < 0) return;
          var li = a.closest('li') || a;
          li.setAttribute('data-cghide', '1');
          if (tabLis.indexOf(li) < 0) tabLis.push(li);
        });
        // пустые полоски вкладок (все их вкладки скрыты) тоже прячутся
        tabLis.forEach(function(li){
          var ul = li.parentElement;
          if (!ul || ul.tagName !== 'UL') return;
          var all = [].every.call(ul.children, function(c){ return c.hasAttribute('data-cghide'); });
          if (all) ul.setAttribute('data-cghide', '1');
        });
        // маленькая кнопка с номером палеты
        function val(row, lab){
          var parts = [], n;
          var w = document.createTreeWalker(row, NodeFilter.SHOW_TEXT, { acceptNode: function(x){
            var p = x.parentElement;
            if (!p || p.closest('script,style,template,noscript,textarea')) return NodeFilter.FILTER_REJECT;
            return NodeFilter.FILTER_ACCEPT;
          } });
          while ((n = w.nextNode())) parts.push(n.nodeValue);
          var t = parts.join(' ').replace(/<!--[\s\S]*?-->/g, ' ').replace(/\s+/g, ' ').trim();
          var i = t.toLowerCase().indexOf(lab.toLowerCase());
          var r = i === 0 ? t.slice(lab.length).trim() : t;
          // длинный текст или остатки разметки — это не значение поля: кнопка остаётся короткой
          if (r.length > 40 || /[<>{}]|ko\s+(if|foreach)|data-bind/i.test(r)) return '';
          return r;
        }
        var code = val(rows[0], 'Barcode');
        var lhi = els.indexOf(labels['ladehilfsmittel']);
        var lh = lhi >= 0 ? val(rows[lhi], 'Ladehilfsmittel') : '';
        var txt = ('Палета ' + code + (lh ? ' · ' + lh : '')).trim().slice(0, 60);
        var tg = document.querySelector('.cg-pal-toggle');
        if (!tg || !tg.isConnected) {
          tg = document.createElement('button');
          tg.type = 'button';
          tg.className = 'cg-pal-toggle';
          tg.addEventListener('click', function(ev){
            ev.preventDefault(); ev.stopPropagation();
            var d = document.documentElement;
            if (d.hasAttribute('data-cgpal-open')) d.removeAttribute('data-cgpal-open'); else d.setAttribute('data-cgpal-open', '1');
            tg.setAttribute('data-open', d.hasAttribute('data-cgpal-open') ? '1' : '');
            tg.textContent = (d.hasAttribute('data-cgpal-open') ? '▴ ' : '▾ ') + tg.getAttribute('data-txt');
          });
          top.parentElement.insertBefore(tg, top);
        }
        tg.setAttribute('data-txt', txt);
        var want = (document.documentElement.hasAttribute('data-cgpal-open') ? '▴ ' : '▾ ') + txt;
        if (tg.textContent !== want) tg.textContent = want;   // без лишних правок, чтобы не зациклить наблюдатель
      } catch (x) {}
    }
    function schedule(){ clearTimeout(timer); timer = setTimeout(function(){ if (mode) { mark(); mark2(); mark3(); cards(); pal(); help(); } }, 250); }
    window.__cgSetListView = function(m){
      mode = +m || 0;
      window.__cgListMode = mode;
      if (mode !== 1) { uncard(); var hb = document.getElementById('__cgListHelp'); if (hb) hb.remove(); }
      if (!mode) { document.documentElement.removeAttribute('data-cglv'); palClear(); css(false); if (obs) { try { obs.disconnect(); } catch (x) {} obs = null; } return; }
      css(true);
      document.documentElement.setAttribute('data-cglv', String(mode));
      mark(); mark2(); mark3(); cards(); pal(); setTimeout(help, 1500);
      if (!obs) { try { obs = new MutationObserver(schedule); obs.observe(document.body || document.documentElement, { childList: true, subtree: true }); } catch (x) {} }
      setTimeout(dump, 600);
    };
    var m0 = 0;
    try { m0 = +(window.WmsBridge && WmsBridge.listViewMode && WmsBridge.listViewMode()) || 0; } catch (e) {}
    if (m0) { if (document.body) window.__cgSetListView(m0); else document.addEventListener('DOMContentLoaded', function(){ window.__cgSetListView(m0); }); }
  })();

  // ---------- шапка накладной / заказа / прихода: скрыта под одной кнопкой ----------
  // Поля шапки (Anlagedatum … Priorität), служебные кнопки и вкладки «Anhänge / Verknüpfte Listen / Änderungshistorie» прячутся;
  // сверху остаётся маленькая кнопка с номером документа (нажать — всё раскрывается), кнопки «(Pos)» и список позиций.
  (function(){
    return; // выключено: шапка документа показывается так, как её рисует сайт
    var ID = '__cgHeadCss', OPEN = 'data-cghd-open', HIDE = 'data-cghd';
    var CSS =
      'html:not([' + OPEN + ']) [' + HIDE + ']{display:none!important;}' +
      '.cg-hd-toggle{display:inline-flex!important;align-items:center;gap:6px;margin:6px 8px!important;padding:6px 14px!important;border:1px solid rgba(128,128,128,.5);border-radius:16px;background:rgba(128,128,128,.12);color:inherit;font-size:13px;line-height:1.2;cursor:pointer;max-width:calc(100% - 16px);}';
    var FIELDS = ['anlagedatum','bestellung','nummer','ext. nummer','hauptreferenznummer (mrn)','kategorie','anlieferungsart','lkw-kennzeichen','anlieferungskennzeichen','lieferant','referenz nr.','referenz nr. 2','zielstrategie','geplantes we-tor','we-datum geplant','anlieferdatum','anmerkungen','deaktiviert','prüfung notwendig','status','priorität','mandant'];
    // кнопки шапки (без «(Pos)»: те стоят рядом со списком и остаются)
    var HEAD_BTNS = ['automatische vereinnahmung vollständiger menge','manuelle vereinnahmung offener menge','wareneingangsschein erstellen','übersicht drucken','übertragen tms','lieferschein mit offener bestellmenge hinzufügen'];
    var TABS = ['positionen','anhänge','verknüpfte listen','änderungshistorie'];
    var timer = 0, obs = null;
    function nt(e){ return String((e && (e.textContent || '')) || '').replace(/[\u00AD\u200B]/g, '').replace(/\s+/g, ' ').trim().toLowerCase(); }
    function css(){
      if (document.getElementById(ID)) return;
      var st = document.createElement('style'); st.id = ID; st.textContent = CSS;
      (document.head || document.documentElement).appendChild(st);
    }
    function clear(){
      try {
        var t = document.querySelector('.cg-hd-toggle'); if (t) t.remove();
        [].forEach.call(document.querySelectorAll('[' + HIDE + ']'), function(e){ e.removeAttribute(HIDE); });
        document.documentElement.removeAttribute(OPEN);
      } catch (x) {}
    }
    function lcaSize(a, b){
      var x = a;
      while (x && !x.contains(b)) x = x.parentElement;
      return x ? x.getElementsByTagName('*').length : 1e9;
    }
    // поднимаемся, пока родитель не содержит stop: получается самый большой блок, в котором нет stop
    function topOf(e, stop){
      while (e.parentElement && !e.parentElement.contains(stop)) e = e.parentElement;
      return e;
    }
    function leaves(){
      var out = [], all = document.querySelectorAll('label,span,div,td,th,dt,b,strong,p,a,li,h1,h2,h3,h4,h5,h6');
      for (var i = 0; i < all.length; i++) {
        var e = all[i];
        if (e.children.length > 0 || e.closest('.navbar,.topbar,[data-cgrow],.modal,script,style,template')) continue;
        var t = nt(e);
        if (t && t.length <= 40) out.push({ e: e, t: t });
      }
      return out;
    }
    function textOf(row, lab){
      var parts = [], n;
      var w = document.createTreeWalker(row, NodeFilter.SHOW_TEXT, { acceptNode: function(x){
        var p = x.parentElement;
        if (!p || p.closest('script,style,template,noscript,textarea')) return NodeFilter.FILTER_REJECT;
        return NodeFilter.FILTER_ACCEPT;
      } });
      while ((n = w.nextNode())) parts.push(n.nodeValue);
      var t = parts.join(' ').replace(/<!--[\s\S]*?-->/g, ' ').replace(/\s+/g, ' ').trim();
      if (t.toLowerCase().indexOf(lab) === 0) t = t.slice(lab.length).trim();
      return (t.length > 40 || /[<>{}]|data-bind/i.test(t)) ? '' : t;
    }
    function head(){
      try {
        // идёт автоматика приложения — шапка не прячется (скрипты ищут её кнопки)
        if (Date.now() - (window.__cgAutoLast || 0) < 30000) { clear(); return; }
        if (document.querySelector('.cg-pal-toggle')) { clear(); return; }
        var L = leaves(), kop = null, anl = null, pos = null, kb = null, i;
        for (i = 0; i < L.length; i++) {
          if (!kop && L[i].t === 'kopf') kop = L[i].e;
          else if (kop && !anl && L[i].t === 'anlagedatum') anl = L[i].e;
          else if (kop && !pos && L[i].t === 'positionen') pos = L[i].e;
          else if (!kb && L[i].t === 'keine bilder') kb = L[i].e;
        }
        if (!kop || !anl || !pos || !(kop.compareDocumentPosition(anl) & Node.DOCUMENT_POSITION_FOLLOWING)) { clear(); return; }
        // подписи полей шапки: для каждой берём ту, что ближе всего к «Anlagedatum» (в одном блоке)
        var best = {}, bs = {};
        L.forEach(function(o){
          var key = null;
          if (FIELDS.indexOf(o.t) >= 0) key = o.t;
          else if (o.t.indexOf('hauptreferenz') === 0) key = 'hauptreferenznummer (mrn)';
          else if (o.t === 'prioritaet') key = 'priorität';
          if (!key) return;
          if (!(kop.compareDocumentPosition(o.e) & Node.DOCUMENT_POSITION_FOLLOWING)) return;
          if (!(o.e.compareDocumentPosition(pos) & Node.DOCUMENT_POSITION_FOLLOWING)) return;
          var z = lcaSize(o.e, anl);
          if (bs[key] === undefined || z < bs[key]) { bs[key] = z; best[key] = o.e; }
        });
        var els = Object.keys(best).map(function(k){ return best[k]; });
        if (els.length < 6 || !best['anlagedatum']) { clear(); return; }
        var hide = [];
        els.forEach(function(Lb){
          var e = Lb;
          while (e.parentElement && !els.some(function(o){ return o !== Lb && e.parentElement.contains(o); })) {
            if (e.parentElement.contains(pos)) break;
            e = e.parentElement;
          }
          hide.push(e);
        });
        // заголовок «Kopf», фото-заглушка и неиспользуемые вкладки
        var kopTop = topOf(kop, anl);
        hide.push(kopTop);
        if (kb && (kop.compareDocumentPosition(kb) & Node.DOCUMENT_POSITION_FOLLOWING) && (kb.compareDocumentPosition(anl) & Node.DOCUMENT_POSITION_FOLLOWING)) hide.push(topOf(kb, anl));
        var tabLis = [];
        L.forEach(function(o){
          if (TABS.indexOf(o.t) < 0) return;
          if (!(kop.compareDocumentPosition(o.e) & Node.DOCUMENT_POSITION_FOLLOWING)) return;
          var li = o.e.closest('li');
          if (!li || li.getElementsByTagName('*').length > 14 || li.querySelector('input,[data-cgrow]')) return;
          hide.push(li);
          if (tabLis.indexOf(li) < 0) tabLis.push(li);
        });
        // полоска вкладок, в которой скрыты все вкладки, тоже прячется
        tabLis.forEach(function(li){
          var ul = li.parentElement;
          if (ul && ul.tagName === 'UL' && [].every.call(ul.children, function(c){ return tabLis.indexOf(c) >= 0; })) hide.push(ul);
        });
        // кнопки шапки (остаются: кнопки «(Pos)», «Zurück», «Buchen» и всё, что ниже)
        [].forEach.call(document.querySelectorAll('button,a.btn,.btn,[role=button]'), function(bt){
          if (bt.closest('.navbar,.topbar,[data-cgrow],.modal')) return;
          if (bt.classList.contains('cg-hd-toggle')) return;
          var bn = nt(bt);
          var inRegion = (kop.compareDocumentPosition(bt) & Node.DOCUMENT_POSITION_FOLLOWING) && (bt.compareDocumentPosition(pos) & Node.DOCUMENT_POSITION_FOLLOWING);
          if (inRegion) {
            if (bn.indexOf('buchen') === 0 || bn.indexOf('(pos)') >= 0 || bn === 'zurück') return;
          } else if (HEAD_BTNS.indexOf(bn) < 0) return;
          var h = bt;
          var g = bt.closest('.btn-group,.dropdown,.p-splitbutton,.split-button');
          if (g && nt(g).indexOf('(pos)') < 0 && g.getElementsByTagName('input').length === 0) h = g;
          hide.push(h);
          var nx = h.nextElementSibling;
          if (nx && /dropdown/.test(nx.className || '') && nt(nx) === '') hide.push(nx);
        });
        (function adv(){
          var stat = null, gt = null, add = null;
          L.forEach(function(o){
            if (!(pos.compareDocumentPosition(o.e) & Node.DOCUMENT_POSITION_FOLLOWING)) return;
            if (!stat && o.t === 'status') stat = o.e;
            else if (!gt && o.t.indexOf('artikel:') === 0) gt = o.e;
            else if (!add && o.t.indexOf('filter hinzu') === 0) add = o.e;
          });
          var inp = null, ins = document.querySelectorAll('input[type=text],input[type=search],input:not([type])');
          for (var k = 0; k < ins.length; k++) {
            var ph = (ins[k].getAttribute('placeholder') || '').toLowerCase();
            if (ph === 'suche' && (pos.compareDocumentPosition(ins[k]) & Node.DOCUMENT_POSITION_FOLLOWING)) { inp = ins[k]; break; }
          }
          var stop = gt || inp;
          if (!stop) return;
          if (stat && !stat.contains(stop)) hide.push(topOf(stat, stop));
          if (add && !add.contains(stop) && (stop.compareDocumentPosition(add) & Node.DOCUMENT_POSITION_FOLLOWING || !gt)) hide.push(topOf(add, stop));
          // строка сохранённых фильтров: синяя кнопка «+» слева от списка, выше строки «Status»
          if (stat) {
            var bts = document.querySelectorAll('button,a.btn,.btn');
            for (var j = 0; j < bts.length; j++) {
              var b = bts[j];
              if (!b.querySelector('.fa-plus,.fa-plus-circle') || nt(b) !== '') continue;
              if (!(pos.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
              if (!(b.compareDocumentPosition(stat) & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
              hide.push(topOf(b, stat));
              break;
            }
          }
        })();
        hide.forEach(function(e){ if (e && e.setAttribute) e.setAttribute(HIDE, '1'); });
        // маленькая кнопка с номером документа
        var num = best['nummer'] ? textOf(topOf(best['nummer'], anl), 'nummer') : '';
        var sup = best['lieferant'] ? textOf(topOf(best['lieferant'], anl), 'lieferant') : '';
        var txt = ('Данные' + (num ? ': ' + num : '') + (sup ? ' · ' + sup : '')).slice(0, 60);
        var tg = document.querySelector('.cg-hd-toggle');
        if (!tg || !tg.isConnected) {
          document.documentElement.removeAttribute(OPEN);   // новое окно — шапка снова скрыта
          tg = document.createElement('button');
          tg.type = 'button';
          tg.className = 'cg-hd-toggle';
          tg.addEventListener('click', function(ev){
            ev.preventDefault(); ev.stopPropagation();
            var d = document.documentElement;
            if (d.hasAttribute(OPEN)) d.removeAttribute(OPEN); else d.setAttribute(OPEN, '1');
            tg.textContent = (d.hasAttribute(OPEN) ? '▴ ' : '▾ ') + tg.getAttribute('data-txt');
          });
          kopTop.parentElement.insertBefore(tg, kopTop);
        }
        tg.setAttribute('data-txt', txt);
        var want = (document.documentElement.hasAttribute(OPEN) ? '▴ ' : '▾ ') + txt;
        if (tg.textContent !== want) tg.textContent = want;   // без лишних правок, чтобы не зациклить наблюдатель
      } catch (x) {}
    }
    function schedule(){ clearTimeout(timer); timer = setTimeout(head, 300); }
    css();
    try { obs = new MutationObserver(schedule); obs.observe(document.body || document.documentElement, { childList: true, subtree: true }); } catch (x) {}
    if (document.body) schedule(); else document.addEventListener('DOMContentLoaded', schedule);
  })();

  // ---------- списки сайта: на странице всегда по 50 строк (кнопка «50» из ряда 10 / 20 / 50 нажимается сама) ----------
  (function(){
    var timer = 0, clicks = [], done = [];
    function nt(e){ return String((e && (e.textContent || '')) || '').replace(/\s+/g, ' ').trim(); }
    function isActive(t){
      var els = [t, t.firstElementChild, t.parentElement];
      for (var i = 0; i < els.length; i++) {
        var e = els[i]; if (!e) continue;
        var c = (e.className && e.className.toString()) || '';
        if (/(^|\s)(active|selected|checked|current)(\s|$)/i.test(c)) return true;
        if (e.getAttribute && (e.getAttribute('aria-pressed') === 'true' || e.getAttribute('aria-checked') === 'true' || e.getAttribute('aria-selected') === 'true')) return true;
      }
      return false;
    }
    function run(){
      try {
        if (Date.now() - (window.__cgAutoLast || 0) < 30000) return;
        if (document.querySelector('.modal.show,.modal.in,.modal[style*="display: block"]')) return;
        var leaf = document.querySelectorAll('button,a,li,span,label');
        for (var i = 0; i < leaf.length; i++) {
          var e = leaf[i];
          if (nt(e) !== '50' || e.closest('[data-cgrow],.navbar,.topbar')) continue;
          var t = e.closest('button,a,li,label') || e;
          var g = t.parentElement;
          if (!g || g.children.length < 3 || g.children.length > 5) continue;
          var txt = [].map.call(g.children, nt).join('|');
          if (txt !== '10|20|50') continue;
          if (done.indexOf(g) >= 0 || isActive(t)) { if (done.indexOf(g) < 0) done.push(g); return; }
          // защита от зацикливания: не больше 3 нажатий за 20 секунд
          var now = Date.now();
          clicks = clicks.filter(function(x){ return now - x < 20000; });
          if (clicks.length >= 3) return;
          clicks.push(now);
          done.push(g);
          if (done.length > 30) done.shift();
          t.click();
          return;
        }
      } catch (x) {}
    }
    function schedule(){ clearTimeout(timer); timer = setTimeout(run, 500); }
    try { new MutationObserver(schedule).observe(document.body || document.documentElement, { childList: true, subtree: true }); } catch (x) {}
    if (document.body) schedule(); else document.addEventListener('DOMContentLoaded', schedule);
  })();

  // ---------- форма новой накладной: «Ext. Nummer» заполняется номером заказа (EB + 7 цифр, без «-03») и выделяется ----------
  // Форма открывается кнопкой «Lieferschein … hinzufügen (Pos)»: «Nummer» = EB2614783-03, «Ext. Nummer» пустая.
  // В «Ext. Nummer» сразу встаёт «EB2614783» и выделяется целиком — любая клавиша заменяет или стирает его.
  (function(){
    var timer = 0;
    function nt(e){ return String((e && (e.textContent || '')) || '').replace(/[\u00AD\u200B]/g, '').replace(/\s+/g, ' ').trim().toLowerCase(); }
    function vis(e){ try { return !!e && e.isConnected && e.getClientRects().length > 0; } catch (x) { return false; } }
    function leaf(txt){
      var all = document.querySelectorAll('label,span,div,td,th,dt,b,strong,p'), out = [];
      for (var i = 0; i < all.length; i++) {
        var e = all[i];
        if (e.children.length > 0 || e.closest('.navbar,.topbar,[data-cgrow],script,style,template')) continue;
        if (nt(e) === txt && vis(e)) out.push(e);
      }
      return out;
    }
    function inputFor(lab, other){
      var x = lab;
      for (var k = 0; k < 5 && x.parentElement; k++) {
        x = x.parentElement;
        if (other && x.contains(other)) return null;
        var i = x.querySelector('input:not([type=checkbox]):not([type=hidden]):not([type=radio]),textarea');
        if (i) return i;
      }
      return null;
    }
    function setVal(el, v){
      try {
        var d = Object.getOwnPropertyDescriptor(el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype, 'value');
        if (d && d.set) d.set.call(el, v); else el.value = v;
        el.dispatchEvent(new Event('input', { bubbles: true }));
        el.dispatchEvent(new Event('change', { bubbles: true }));
      } catch (x) { el.value = v; }
    }
    function run(){
      try {
        if (Date.now() - (window.__cgAutoLast || 0) < 30000) return;   // автоматика приложения заполняет форму сама
        var exts = leaf('ext. nummer'), nums = leaf('nummer');
        if (!exts.length || !nums.length) return;
        var extLab = exts[0], numLab = null, bs = 1e9;
        nums.forEach(function(n){
          var z = 0, x = n; while (x && !x.contains(extLab)) x = x.parentElement;
          z = x ? x.getElementsByTagName('*').length : 1e9;
          if (z < bs) { bs = z; numLab = n; }
        });
        if (!numLab) return;
        var numIn = inputFor(numLab, extLab), extIn = inputFor(extLab, numLab);
        if (!numIn || !extIn || numIn === extIn || !vis(extIn)) return;
        if (extIn.getAttribute('data-cgext')) return;            // один раз для этого поля
        if (String(extIn.value || '').trim() !== '') return;     // уже что-то введено — не трогаем
        var m = String(numIn.value || '').trim().match(/^(EB\d{7})(?!\d)/i);
        if (!m) return;
        extIn.setAttribute('data-cgext', '1');
        setVal(extIn, m[1].toUpperCase());
        function sel(){
          try {
            if (!extIn.isConnected) return;
            extIn.focus();
            extIn.setSelectionRange(0, extIn.value.length);
          } catch (x) {}
        }
        sel(); setTimeout(sel, 150); setTimeout(sel, 450);
      } catch (x) {}
    }
    function schedule(){ clearTimeout(timer); timer = setTimeout(run, 350); }
    try { new MutationObserver(schedule).observe(document.body || document.documentElement, { childList: true, subtree: true }); } catch (x) {}
    if (document.body) schedule(); else document.addEventListener('DOMContentLoaded', schedule);
  })();

  // ---------- строки позиций: нажатие в пустое место строки ставит / снимает галочку ----------
  // Не обязательно попадать в маленький квадратик: нажатие в любом пустом месте строки (между горизонтальными линиями) = нажатие на галочку.
  // Ссылки, кнопки (→, Erfassen, корзина), картинки и поля работают как раньше. В режиме списка «Одна строка» нажатие по строке раскрывает её, как и было.
  (function(){
    if (window.__cgRowTap) return;
    window.__cgRowTap = true;
    var INTERACTIVE = 'a,button,input,select,textarea,label,img,svg,[role=button],[role=checkbox],[role=link],.btn,.select2-container,.select2-dropdown,.dropdown-menu,.modal,.navbar,.topbar,.datepicker,[contenteditable],.cg-hd-toggle,.cg-pal-toggle';
    document.addEventListener('click', function(ev){
      try {
        if (!ev.isTrusted || ev.defaultPrevented) return;
        var t = ev.target;
        if (!t || !t.closest || t.closest(INTERACTIVE)) return;
        if (window.__cgListMode === 2 && t.closest('[data-cgrow]')) return;   // «Одна строка»: нажатие раскрывает строку
        var x = t, row = null, cb = null;
        for (var k = 0; k < 14 && x && x !== document.body; k++, x = x.parentElement) {
          var cbs = x.querySelectorAll('input[type=checkbox]');
          if (cbs.length > 1) return;                                  // слишком высоко: это уже не одна строка
          if (cbs.length === 1) {
            var tx = x.textContent || '';
            if (x.querySelector('a') && /Nr\.?:|№|MHD|Stck/.test(tx) && x.getElementsByTagName('*').length > 8) { row = x; cb = cbs[0]; break; }
          }
        }
        if (!row || !cb || cb.disabled) return;
        if (row.closest('.modal,.navbar,.topbar')) return;
        cb.click();
      } catch (x) {}
    }, true);
  })();

  // ---------- код из поиска списка («Bestellungen» / «Lieferscheine») переходит в открытую запись ----------
  // Отсканировали код в списке, нашлись заказы / накладные, нажали на один из них — в открывшемся окне код встаёт сам, там же, куда его ставит оранжевая
  // кнопка сканера (фильтр «Artikel: GTIN» в заказе, строка поиска в накладной). Один раз при каждом открытии; потом сканы работают как обычно.
  (function(){
    if (window.__cgCarryInit) return;
    window.__cgCarryInit = true;
    var carry = null, timer = 0, listScan = null;
    function nt(e){ return String((e && (e.textContent || '')) || '').replace(/[\u00AD\u200B]/g, '').replace(/\s+/g, ' ').trim().toLowerCase(); }
    function vis(e){ try { return !!e && e.isConnected && e.getClientRects().length > 0; } catch (x) { return false; } }
    function hasKopf(){
      var all = document.querySelectorAll('label,span,div,td,th,dt,b,strong,p,a,li,h1,h2,h3,h4,h5,h6');
      for (var i = 0; i < all.length; i++) if (all[i].children.length === 0 && nt(all[i]) === 'kopf' && vis(all[i])) return true;   // скрытые вкладки не в счёт
      return false;
    }
    function searchInput(){
      var ins = document.querySelectorAll('input');
      for (var i = 0; i < ins.length; i++) {
        var p = (ins[i].getAttribute('placeholder') || '').trim().toLowerCase();
        if (p === 'suche' && vis(ins[i])) return ins[i];
      }
      return null;
    }
    function ready(){
      var bs = document.querySelectorAll('button,a.btn,.btn');
      for (var i = 0; i < bs.length; i++) {
        var t = nt(bs[i]);
        if (t.indexOf('alle auswählen auf aktueller seite') >= 0 || t.indexOf('vereinnahmung') >= 0 || t.indexOf('hinzufügen (pos)') >= 0) return true;
      }
      return false;
    }
    // код, отсканированный в списке: запоминаем сразу, поле поиска сайт может очистить
    window.__cgListScan = function(code){
      var c = String(code || '').trim();
      listScan = !hasKopf() && /^\d{8,14}$/.test(c) ? { code: c, t: Date.now() } : null;
    };
    function inResultRow(t){
      var x = t;
      for (var k = 0; k < 8 && x && x !== document.body; k++, x = x.parentElement) {
        if (/EB\d{7}/i.test(x.textContent || '') && x.getElementsByTagName('*').length < 200) return true;
      }
      return false;
    }
    function run(){
      try {
        if (!carry || carry.done) return;
        var now = Date.now();
        if (now - carry.t > 20000 || now - (window.__cgAutoLast || 0) < 30000) { carry = null; return; }
        if (now - carry.t < 600 || !hasKopf() || !searchInput() || !ready()) return;
        // через приложение: первый скан считается как 1, следующий такой же будет 2
        carry.done = true;
        window.WmsBridge.carryScan(carry.code);
      } catch (x) {}
    }
    function schedule(){ if (!carry || carry.done) return; clearTimeout(timer); timer = setTimeout(run, 400); }
    document.addEventListener('click', function(ev){
      try {
        if (!ev.isTrusted) return;
        var t = ev.target;
        if (!t || !t.closest || !t.closest('a,button,.btn,[role=button]')) return;
        if (hasKopf() || !inResultRow(t)) return;                  // нажали на найденную запись в списке
        var si = searchInput();
        var code = si ? String(si.value || '').trim() : '';
        // код может стоять и в строке фильтра «Artikel GTIN»
        if (!/^\d{8,14}$/.test(code)) code = [].slice.call(document.querySelectorAll('input')).filter(vis)
          .map(function(i){ return String(i.value || '').trim(); }).filter(function(v){ return /^\d{8,14}$/.test(v); })[0] || '';
        if (!/^\d{8,14}$/.test(code) && listScan && Date.now() - listScan.t < 120000) code = listScan.code;
        if (!/^\d{8,14}$/.test(code)) return;                      // только штрих-код, не номер заказа
        listScan = null;
        carry = { code: code, t: Date.now(), done: false };
        schedule();
      } catch (x) {}
    }, true);
    try { new MutationObserver(schedule).observe(document.body || document.documentElement, { childList: true, subtree: true }); } catch (x) {}
    // страница могла догрузиться быстрее 0,6 с и больше не меняться: добиваемся по таймеру
    setInterval(run, 500);
  })();

  // ---------- тёмная тема сайта ----------
  // Вся страница переворачивается по яркости (белое -> тёмное, чёрный текст -> светлый) с сохранением оттенков (hue-rotate 180),
  // затем сразу же «возвращается» всё, что переворачивать нельзя: картинки, фото, видео, штрихкоды (canvas), фоны-картинки.
  // Синяя шапка сайта тоже возвращается как была (иначе белые значки в ней стали бы чёрными), а её выпадающие меню остаются тёмными.
  (function(){
    var ID = '__cgDarkCss';
    var F = 'invert(1) hue-rotate(180deg)';
    var CSS =
      'html{filter:' + F + ' contrast(.88) brightness(.95)!important;background:#fff!important;color-scheme:light!important;}' +
      'img,video,canvas,picture,iframe,embed,object,svg image,[style*="background-image"],[style*="url("],.profile-avatar,' +
      '.dashboard-logo-right-background,.wgt-welcome-img,.file-image img{filter:' + F + '!important;}' +
      // не переворачиваем дважды: картинка внутри уже возвращённого блока
      'img img,picture img,[style*="background-image"] img,[style*="url("] img,[style*="background-image"] [style*="background-image"]{filter:none!important;}' +
      // шапка сайта: как есть; её раскрывающиеся списки — снова тёмные
      '.topbar nav.navbar,.topbar .navbar{filter:' + F + '!important;}' +
      '.topbar .profile,.topbar .navbar-tab-unfit-list,.topbar .dropdown-menu{filter:' + F + '!important;}' +
      '::selection{background:#3b6fd6!important;color:#fff!important;}';
    function apply(on){
      try {
        var old = document.getElementById(ID);
        if (!on) { if (old) old.remove(); return; }
        if (old) return;
        var root = document.head || document.documentElement;
        if (!root) return;
        var st = document.createElement('style');
        st.id = ID;
        st.textContent = CSS;
        root.appendChild(st);
      } catch (e) {}
    }
    window.__cgSetDark = function(on){ window.__cgDark = !!on; apply(!!on); };
    var on = false;
    try { on = !!(window.WmsBridge && window.WmsBridge.darkOn && window.WmsBridge.darkOn()); } catch (e) {}
    window.__cgDark = on;
    apply(on);
    // сайт может пересобрать <head> — стиль возвращается
    var keep = function(){ if (window.__cgDark && !document.getElementById(ID)) apply(true); };
    try { new MutationObserver(keep).observe(document, { childList: true, subtree: true }); } catch (e) {}
    document.addEventListener('DOMContentLoaded', keep);
    window.addEventListener('load', keep);
  })();

  // ---------- вид ПК: сайт рисуется как в Chrome «Версия для ПК» ----------
  // Ширина 980 — как у Chrome в режиме «версия для ПК» (она же даёт на сайте тот же вид, что на скриншоте из Chrome).
  // Важно: у сайта своя meta viewport (width=device-width) приходит позже нашей и перебивает её, поэтому
  // правятся ВСЕ meta viewport, и по мере появления новых — тоже.
  try {
    var desk = false;
    try { desk = !!(window.WmsBridge && window.WmsBridge.desktopOn && window.WmsBridge.desktopOn()); } catch (e) {}
    if (desk) {
      var VW = 980, VC = 'width=' + VW;
      // сайт не должен считать устройство телефоном
      try {
        Object.defineProperty(navigator, 'platform', { get: function(){ return 'Linux x86_64'; } });
        Object.defineProperty(navigator, 'userAgentData', {
          get: function(){ return { mobile: false, platform: 'Linux', brands: [{ brand: 'Chromium', version: '120' }], getHighEntropyValues: function(){ return Promise.resolve({ mobile: false, platform: 'Linux' }); } }; }
        });
      } catch (e) {}
      var setVp = function(){
        try {
          var root = document.head || document.documentElement;
          if (!root) return;
          var all = document.querySelectorAll('meta[name=viewport]');
          if (!all.length) {
            var nm = document.createElement('meta');
            nm.setAttribute('name', 'viewport');
            nm.setAttribute('content', VC);
            root.appendChild(nm);
            return;
          }
          for (var i = 0; i < all.length; i++) {
            if (all[i].getAttribute('content') !== VC) all[i].setAttribute('content', VC);
          }
        } catch (e) {}
      };
      setVp();
      try {
        new MutationObserver(setVp).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['content'] });
      } catch (e) {}
      document.addEventListener('DOMContentLoaded', setVp);
      window.addEventListener('load', setVp);
    }
  } catch (e) {}

  // ---------- меню System: открыть нужное окно сайта по названию ----------
  // de — немецкое название пункта, ru — русское. Сайт мог уже перевести пункт, поэтому ищем по всем вариантам.
  window.__cgOpenMenu = function(de, ru){
    var T0 = Date.now(), lastTry = 0, cleared = false;
    function nm(x){ return String(x || '').replace(/[\u00AD\u200B]/g, '').toLowerCase().replace(/[\s\-,.&]+/g, ''); }
    var want = {};
    [de, ru, (window.__cgMap || {})[String(de).toLowerCase()]].forEach(function(x){ if (x) want[nm(x)] = 1; });
    function links(){ return [].slice.call(document.querySelectorAll('a.dashboard-menu-link')); }
    function textOf(a){ var t = a.querySelector('.dashboard-menu-title,h5'); return (t || a).textContent; }
    function onMap(){ return !!document.getElementById('searchDashboard') && links().length >= 20; }
    function find(){ var l = links(); for (var i = 0; i < l.length; i++) { if (want[nm(textOf(l[i]))]) return l[i]; } return null; }
    function report(m){ try { window.WmsBridge.menuResult(m); } catch (e) {} }
    function openSystem(){
      var c = [].slice.call(document.querySelectorAll('a.profile-link,a.navbar-tab-link,.topbar-menu a,nav a'));
      for (var i = 0; i < c.length; i++) {
        var t = nm(c[i].textContent);
        if (t === 'system' || t === 'система') { c[i].click(); return; }
      }
      var dd = document.getElementById('dropdownProfile');
      if (dd) dd.click();
    }
    (function step(){
      if (Date.now() - T0 > 9000) { report('Не удалось открыть «' + ru + '». Откройте System на сайте вручную.'); return; }
      if (onMap()) {
        var a = find();
        if (a) { a.click(); report('ok'); return; }
        var f = document.getElementById('searchDashboard');
        if (f && f.value && !cleared) {
          cleared = true;
          Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(f, '');
          f.dispatchEvent(new Event('input', { bubbles: true }));
          setTimeout(step, 500);
          return;
        }
        report('Пункта «' + ru + '» нет в меню System (нет прав или другое название).');
        return;
      }
      if (Date.now() - lastTry > 1500) { lastTry = Date.now(); openSystem(); }
      setTimeout(step, 300);
    })();
    return 'started';
  };

  // ---------- меню System: прочитать все пункты (для сканера «данные сайта → меню App») ----------
  // Результат уходит в WmsBridge.menuList(json): {items:[{text,href,group}]} или {err:"..."}
  window.__cgListMenu = function(){
    var T0 = Date.now(), lastTry = 0;
    function nm(x){ return String(x || '').replace(/[\u00AD\u200B]/g, '').toLowerCase().replace(/[\s\-,.&]+/g, ''); }
    function links(){ return [].slice.call(document.querySelectorAll('a.dashboard-menu-link')); }
    function textOf(a){ var t = a.querySelector('.dashboard-menu-title,h5'); return ((t || a).textContent || '').replace(/\s+/g, ' ').trim(); }
    function onMap(){ return !!document.getElementById('searchDashboard') && links().length >= 20; }
    function send(o){ try { window.WmsBridge.menuList(JSON.stringify(o)); } catch (e) {} }
    function openSystem(){
      var c = [].slice.call(document.querySelectorAll('a.profile-link,a.navbar-tab-link,.topbar-menu a,nav a'));
      for (var i = 0; i < c.length; i++) {
        var t = nm(c[i].textContent);
        if (t === 'system' || t === 'система') { c[i].click(); return; }
      }
      var dd = document.getElementById('dropdownProfile');
      if (dd) dd.click();
    }
    // заголовок группы: ближайший предыдущий заголовок рядом со ссылкой (если на сайте группы подписаны)
    function groupOf(a){
      var p = a, up = 0;
      while (p && p !== document.body && up < 5) {
        var sib = p.previousElementSibling, hops = 0;
        while (sib && hops < 40) {
          if (!sib.querySelector('a.dashboard-menu-link') && !(sib.matches && sib.matches('a.dashboard-menu-link'))) {
            var tg = (sib.tagName || '');
            var cl = String(sib.className || '');
            if (/^H[1-6]$/.test(tg) || /group|section|categor|header|heading/i.test(cl)) {
              var t = (sib.textContent || '').replace(/\s+/g, ' ').trim();
              if (t && t.length <= 60) return t;
            }
          }
          sib = sib.previousElementSibling; hops++;
        }
        p = p.parentElement; up++;
      }
      return '';
    }
    (function step(){
      if (Date.now() - T0 > 9000) { send({ err: 'Меню System не открылось. Войдите на сайте и откройте System вручную.' }); return; }
      if (onMap()) {
        var seen = {}, out = [];
        links().forEach(function(a){
          var t = textOf(a);
          if (!t || seen[nm(t)]) return;
          seen[nm(t)] = 1;
          out.push({ text: t, href: a.getAttribute('href') || '', group: groupOf(a) });
        });
        send({ items: out });
        return;
      }
      if (Date.now() - lastTry > 1500) { lastTry = Date.now(); openSystem(); }
      setTimeout(step, 300);
    })();
    return 'started';
  };

  // ---------- смена страницы сайта (адрес не меняется, меняется только заголовок) ----------
  try {
    var lastHead = null;
    setInterval(function(){
      try {
        var h = document.querySelector('.page-heading-title,.navbar-mobile-title');
        var t = h ? (h.textContent || '').trim() : '';
        if (t !== lastHead) { lastHead = t; window.WmsBridge.pageChanged(t); }
      } catch (e) {}
    }, 1200);
  } catch (e) {}
})();

// ---------- «Провести» (Buchen): уведомление сайта показываем на 5 секунд — большая галочка и текст внизу ----------
(function(){
  if (window.__cgNotice) return;
  window.__cgNotice = true;
  var buchenAt = 0, lastText = '', lastAt = 0;
  var WINDOW_MS = 30000;
  var RX_OK = /Wareneingangsschein\s+gebucht|(накладн|приход|поступлен|ордер|документ|товар|Wareneingang)[^.]{0,70}(проведен|оприходован|забронирован|учтен|учтён|занесен|занесён|gebucht|posted|booked)|(проведен|оприходован|забронирован)[а-я]*\s+(накладн|приход|поступлен)/i;
  var SEL = '.toast,.toastr,.toast-message,.snackbar,.snack-bar,.notification,.notify,.noty,.noty_body,.growl,.alert,[role=alert],[role=status],[aria-live=polite],[aria-live=assertive],' +
    '.mat-snack-bar-container,.mat-mdc-snack-bar-container,.mat-mdc-snack-bar-label,.p-toast-message,.ui-growl-item,.swal2-toast,.ajs-message,.k-notification,.ui-notificationbar,[class*=toast],[class*=Toast],[class*=notification],[class*=snackbar],[class*=Snackbar]';
  function vis(e){ try { return !!e && e.isConnected && e.getClientRects().length > 0; } catch (x) { return false; } }
  function txt(e){ return ((e && (e.innerText || e.textContent)) || '').replace(/\s+/g, ' ').trim(); }

  function scrapeRows(){
    var out = [];
    try {
      var rows = [].slice.call(document.querySelectorAll('[data-cgrow]')).filter(vis);
      if (!rows.length || rows.some(function(r){ return (txt(r).match(/(Nr|№|No)\.?:/g) || []).length > 1; })) {
        rows = [];
        var nrs = [], all = document.querySelectorAll('span,div,td,small,b,label,p');
        for (var i = 0; i < all.length; i++) {
          var e = all[i], o = '';
          for (var q = 0; q < e.childNodes.length; q++) if (e.childNodes[q].nodeType === 3) o += e.childNodes[q].nodeValue;
          o = o.replace(/\s+/g, ' ').trim();
          if (/^(Nr|№|No)\.?:?$/.test(o) && vis(e)) nrs.push(e);
        }
        nrs.forEach(function(nr){
          var x = nr, row = null;
          for (var k = 0; k < 12 && x.parentElement && x.parentElement !== document.body; k++) {
            var p = x.parentElement, cnt = 0;
            for (var j = 0; j < nrs.length; j++) if (p.contains(nrs[j])) cnt++;
            if (cnt > 1 || p.getElementsByTagName('*').length > 160) break;
            x = p; row = x;
          }
          if (row) rows.push(row);
        });
      }
      rows.forEach(function(r){
        var t = txt(r);
        var art = (t.match(/(?:Nr|№|No)\.?:\s*([A-Za-z0-9\-\/]+)/) || [])[1] || '';
        var name = '', best = 0;
        [].forEach.call(r.querySelectorAll('a'), function(a){
          var at = txt(a).replace(/^[\d\-\/A-Za-z]*,\s*/, '');
          if (at.length > best && /[A-Za-zА-Яа-я]{3}/.test(at)) { best = at.length; name = at; }
        });
        var bc = (t.replace(art, ' ').match(/(?:^|[^\d])(\d{13}|\d{14}|\d{12}|\d{8})(?!\d)/) || [])[1] || '';
        var q = (t.match(/(\d+(?:[.,]\d+)?)\s*Stck\s+Wareneingang\s+zugeordnet/i) || t.match(/(\d+(?:[.,]\d+)?)\s*Stck\s+in\s+Wareneing/i) || t.match(/(\d+(?:[.,]\d+)?)\s*Stck\s+Wareneingang\s+erledigt/i) || t.match(/(\d+(?:[.,]\d+)?)\s*Stck/i) || [])[1] || '';
        var mhd = (t.match(/MHD:\s*(\d{2}\.\d{2}\.\d{4})/) || [])[1] || '';
        if (name || bc) out.push({ el: r, article: art, name: name, barcode: bc, qty: q, expiry: mhd });
      });
    } catch (x) {}
    return out.slice(0, 1000);
  }

  // ---------- товары окна со всех страниц списка (10 / 20 / 50 на странице) ----------
  var seen = {}, seenSig = '', walkedSig = '', walking = false;
  function docNo(){
    var d = /(?:Nummer|Номер|Bestellung)\s*:?\s*(EB\d{7}(?:-\d+)?)/i.exec(document.body.innerText || '');
    return d ? d[1].toUpperCase() : '';
  }
  function totalRows(){
    var m = /(?:von|из)\s*(\d+)\s*(?:ergebnis|результат)/i.exec(document.body.innerText || '');
    return m ? +m[1] : 0;
  }
  // ---------- палеты: слева код (любые цифры или надпись), справа её товары ----------
  var RX_STRAT = /^(Effektive Strategie|Эффективная стратегия|Effective strategy)/i;
  var RX_NR = /(Nr|№|No)\.?:/;
  function ownText(e){
    var o = '';
    for (var i = 0; i < e.childNodes.length; i++) if (e.childNodes[i].nodeType === 3) o += e.childNodes[i].nodeValue;
    return o.trim();
  }
  function isGreen(c){
    var m = /rgba?\(\s*(\d+)[ ,]+(\d+)[ ,]+(\d+)(?:[ ,\/]+([\d.]+))?/.exec(c || '');
    return !!m && !(m[4] !== undefined && +m[4] < 0.1) && +m[2] > +m[1] + 12 && +m[2] > +m[3] + 8;
  }
  function pallets(){
    var out = [];
    [].forEach.call(document.querySelectorAll('span,div,td,small,b,label,p'), function(e){
      if (!RX_STRAT.test(ownText(e)) || !vis(e)) return;
      var cell = e;
      while (cell.parentElement && cell.parentElement !== document.body && !RX_NR.test(cell.parentElement.textContent)) cell = cell.parentElement;
      var code = (cell.innerText || cell.textContent || '').split('\n').map(function(s){ return s.trim(); }).filter(Boolean)[0] || '';
      var green = [cell].concat([].slice.call(cell.querySelectorAll('*'))).some(function(x){
        if (x.closest('button,a.btn,input')) return false;
        var s = getComputedStyle(x);
        return isGreen(s.backgroundColor) || (!!ownText(x) && isGreen(s.color));
      });
      out.push({ el: cell, code: code, green: green });
    });
    return out;
  }
  var colors = {};   // код палеты → зелёная ли она

  // запоминаем то, что сейчас на экране; другая запись или другое число позиций — считаем заново
  function collect(){
    var sig = docNo() + '|' + totalRows();
    if (sig !== seenSig) { seen = {}; colors = {}; seenSig = sig; }
    var now = {};
    var pals = pallets();
    pals.forEach(function(p){ colors[p.code] = p.green; });
    scrapeRows().forEach(function(r){
      // товар принадлежит последней палете, стоящей перед ним
      r.pallet = '';
      // сравниваем по метке «Nr»: блок единственного товара палеты может включать и саму ячейку палеты
      var mark = [].filter.call(r.el.querySelectorAll('span,div,td,small,b,label,p'), function(x){ return /^(Nr|№|No)\.?:?$/.test(ownText(x)); })[0] || r.el;
      pals.forEach(function(p){ if (p.el.compareDocumentPosition(mark) & 4) r.pallet = p.code; });
      delete r.el;
      var k = [r.pallet, r.article, r.barcode, r.name, r.expiry].join('|');
      (now[k] = now[k] || []).push(r);
    });
    for (var k in now) seen[k] = now[k];
  }
  function allRows(){
    var out = [];
    for (var k in seen) out = out.concat(seen[k]);
    return out;
  }
  function loaded(){ return Object.keys(colors).length || allRows().length; }
  function pager(marks){
    var els = document.querySelectorAll('.pagination a,.pagination button,.pagination li,.page-link,[class*=paginat] a,[class*=paginat] button');
    for (var i = 0; i < els.length; i++) {
      var e = els[i], label = txt(e) || e.getAttribute('aria-label') || '';
      if (marks.test(label) && vis(e) && !e.closest('.disabled,[disabled],[aria-disabled=true]')) return e;
    }
    return null;
  }
  // один раз пролистываем все страницы (только «‹ ›», кнопку Buchen не трогаем) и возвращаемся на первую
  function walk(){
    if (walking || !document.body || document.querySelector('.modal.show,.modal.in')) return;
    var btn = [].slice.call(document.querySelectorAll('button,a,[role=button]')).filter(function(e){ return vis(e) && /^(buchen|провести|проводить)$/i.test(txt(e)); })[0];
    if (!btn) return;
    collect();
    if (walkedSig === seenSig || !totalRows() || loaded() >= totalRows()) return;
    var first = pager(/^(«|first|1)$/i);
    if (!first && !pager(/^(›|>|next|weiter)$/i)) return;
    walkedSig = seenSig;
    readPages(function(){});
  }
  function readPages(done){
    var first = pager(/^(«|first|1)$/i);
    walking = true;
    if (first) first.click();
    var steps = 0;
    setTimeout(function step(){
      collect();
      var next = pager(/^(›|>|next|weiter)$/i);
      if (next && loaded() < totalRows() && ++steps < 100) { next.click(); setTimeout(step, 1200); return; }
      var back = pager(/^(«|first|1)$/i);
      if (back) back.click();
      walking = false;
      done();
    }, first ? 1200 : 0);
  }
  setInterval(function(){ try { if (!walking) walk(); } catch (x) {} }, 1500);

  var KEY = '__cgPallets';
  function load(){ try { return JSON.parse(sessionStorage.getItem(KEY) || 'null'); } catch (x) { return null; } }
  function save(v){ try { sessionStorage.setItem(KEY, JSON.stringify(v)); } catch (x) {} }
  // записываем только палеты, которые были не зелёными и стали зелёными
  function checkPallets(){
    var p = load();
    if (!p || p.done || walking) return;
    var turned = function(q){ return p.before[q.code] === false && q.green; };
    if (Date.now() - p.at > 300000) { p.done = true; save(p); return; }
    if (!pallets().some(turned)) return;
    p.done = true; save(p);
    setTimeout(function(){
      seenSig = '';
      readPages(function(){
        var rows = allRows().filter(function(r){ return turned({ code: r.pallet, green: colors[r.pallet] }); });
        if (!rows.length) return;
        try {
          window.WmsBridge.buchenDoc(p.doc);
          window.WmsBridge.buchenItems(JSON.stringify({ strict: true, complete: true, rows: rows }));
          window.WmsBridge.buchenClick(rows.length);
          window.WmsBridge.posted('Wareneingang gebucht');
        } catch (x) {}
      });
    }, 2000);
  }
  setInterval(function(){ try { checkPallets(); } catch (x) {} }, 1000);

  document.addEventListener('click', function(ev){
    try {
      var b = ev.target && ev.target.closest ? ev.target.closest('button,a,[role=button],.btn,input[type=button],input[type=submit]') : null;
      if (!b) return;
      var t = (b.innerText || b.textContent || b.value || '').replace(/\s+/g, ' ').trim();
      buchenAt = 0;
      // «Сбросить» / Zurücksetzen: только нажатие пальцем (свои нажатия скриптов не считаются)
      if (ev.isTrusted && /^(сбросить|сброс|zurücksetzen|reset)$/i.test(t)) {
        try { window.WmsBridge.resetClick(); } catch (x) {}
      }
      // «Провести» / Buchen: запоминаем, сколько позиций на странице (приложение дополнит своими цифрами)
      if (/(^|\s)(buchen|провести|проводить)(\s|$|\()/i.test(t)) {
        try { window.WmsBridge.buchenPressed(); } catch (x) {}
        collect();
        if (Object.keys(colors).length) {   // окно с палетами: запись только после смены цвета
          var d = /EB\d{7}/.exec(docNo());
          save({ at: Date.now(), doc: d ? d[0] : '', before: JSON.parse(JSON.stringify(colors)) });
          return;
        }
        save(null);
        var nrows = 0;
        try { nrows = [].slice.call(document.querySelectorAll('table tbody tr')).filter(vis).length; } catch (x) {}
        // позиции страницы: артикул, название, штрих-код, количество, срок годности (если окно приёма в приложении пустое)
        try {
          var page = document.body.innerText || '';
          var doc = /(?:Nummer|Номер|Bestellung)\s*:?\s*(EB\d{7})/i.exec(page);
          window.WmsBridge.buchenDoc(doc ? doc[1].toUpperCase() : '');
        } catch (x) {}
        try {
          var list = allRows();
          window.WmsBridge.buchenItems(JSON.stringify({ complete: list.length > 0 && list.length >= totalRows(), rows: list }));
        } catch (x) {}
        try { window.WmsBridge.buchenClick(nrows); } catch (x) {}
      }
    } catch (x) {}
  }, true);

  function rgbOf(el){
    try {
      var c = getComputedStyle(el).backgroundColor || '';
      var m = c.match(/rgba?\(\s*(\d+)[ ,]+(\d+)[ ,]+(\d+)(?:[ ,\/]+([\d.]+))?/);
      if (!m) return null;
      if (m[4] !== undefined && parseFloat(m[4]) < 0.3) return null;
      return [+m[1], +m[2], +m[3]];
    } catch (x) { return null; }
  }
  // цвет уведомления: зелёный — успех, красный — ошибка; остальные (синие, жёлтые) приложение не трогает
  function kindOf(e){
    var p = e;
    for (var i = 0; i < 4 && p && p.nodeType === 1; i++, p = p.parentElement) {
      var c = rgbOf(p);
      if (c) {
        if (c[1] > c[0] + 20 && c[1] > c[2] + 10) return 'ok';
        if (c[0] > 150 && c[1] < 110 && c[2] < 110) return 'err';
        return '';
      }
    }
    var cl = '';
    try { cl = (typeof e.className === 'string' ? e.className : '') + ' ' + ((e.parentElement && typeof e.parentElement.className === 'string') ? e.parentElement.className : ''); } catch (x) {}
    if (/success|green/i.test(cl)) return 'ok';
    if (/danger|error|red/i.test(cl)) return 'err';
    return '';
  }
  function report(e){
    var tries = 0;
    (function attempt(){
      setTimeout(function(){
        try {
          var t = txt(e).replace(/^[\s×✕✖]+/, '').replace(/[\s×✕✖]+$/, '').trim();
          var k = kindOf(e);
          // успех «Провести» запоминаем всегда, даже если вспомогательные уведомления выключены
          if (t && t.length <= 200 && k === 'ok' && RX_OK.test(t) && !(load() && Date.now() - load().at < 300000)) { try { window.WmsBridge.posted(t); } catch (x) {} }
          // вспомогательные уведомления приложения выключены — сайт показывает свои сообщения как есть
          try { if (window.WmsBridge.noticesOn && !window.WmsBridge.noticesOn()) return; } catch (x) {}
          if (k === 'err') return;   // красные уведомления приложение не трогает и не показывает
          if (t && t.length <= 200 && k) {
            if (t === lastText && Date.now() - lastAt < 3000) return;
            lastText = t; lastAt = Date.now();
            // вид «накладная проведена» — отдельный сигнал (звук)
            var kind = (k === 'ok' && RX_OK.test(t)) ? 'post' : k;
            window.WmsBridge.notice(kind, t);
            // уведомление сайта показывает приложение в центре экрана, свою полосу сайта прячем
            try { e.style.setProperty('visibility', 'hidden', 'important'); } catch (x) {}
            if (k === 'err') {
              // красное исчезает так же, как у сайта: следим, когда оно пропадёт
              var iv = setInterval(function(){
                var gone = !e.isConnected || e.getClientRects().length === 0;
                if (gone) { clearInterval(iv); try { window.WmsBridge.noticeEnd(); } catch (x) {} }
              }, 300);
              setTimeout(function(){ clearInterval(iv); }, 20000);
            }
            return;
          }
        } catch (x) {}
        // текст мог быть ещё не переведён на русский: пробуем ещё раз, пока уведомление на экране
        if (++tries < 5 && e.isConnected) attempt();
      }, tries === 0 ? 500 : 900);
    })();
  }
  function check(n){
    try {
      if (n.nodeType !== 1) return;
      if (n.id === '__cgBar' || n.id === '__cgWin' || n.id === '__cgScanBtn') return;
      var hit = null;
      if (n.matches && n.matches(SEL)) hit = n;
      else if (n.querySelector) hit = n.querySelector(SEL);
      if (!hit) return;
      if (!vis(hit) && !vis(n)) return;
      // уведомление — короткое сообщение, а не целая страница или диалог
      if (txt(hit).length > 300 || (hit.closest && hit.closest('.modal,[role=dialog]') && /modal|dialog/i.test(hit.className || ''))) return;
      report(hit);
    } catch (x) {}
  }
  function start(){
    if (!document.body) { setTimeout(start, 200); return; }
    new MutationObserver(function(ms){
      ms.forEach(function(m){ [].slice.call(m.addedNodes || []).forEach(check); });
    }).observe(document.body, { childList: true, subtree: true });
  }
  start();
})();

// ---------- ожидание: считаем запросы сайта; если сайт что-то грузит дольше 0,6 с — приложение показывает значок ожидания ----------
(function(){
  if (window.__cgNet) return;
  window.__cgNet = true;
  var pend = 0, netOn = false, onT = null, offT = null, maxT = null;
  var SKIP = /poll|heartbeat|ping|keepalive|signalr|websocket|notification\/count|session\/touch/i;
  function send(on){ try { window.WmsBridge.busy('net', on); } catch (x) {} }
  function upd(){
    if (pend > 0) {
      if (offT) { clearTimeout(offT); offT = null; }
      if (!netOn && !onT) {
        onT = setTimeout(function(){
          onT = null;
          if (pend > 0) {
            netOn = true; send(true);
            // защита: если запрос завис, значок не висит вечно
            maxT = setTimeout(function(){ if (netOn) { netOn = false; send(false); } }, 15000);
          }
        }, 600);
      }
    } else {
      if (onT) { clearTimeout(onT); onT = null; }
      if (netOn && !offT) {
        offT = setTimeout(function(){
          offT = null;
          if (pend === 0 && netOn) { netOn = false; if (maxT) clearTimeout(maxT); send(false); }
        }, 250);
      }
    }
  }
  try {
    var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(m, u){ try { this.__cgSkip = SKIP.test(String(u)); } catch (x) {} return XO.apply(this, arguments); };
    XMLHttpRequest.prototype.send = function(){
      if (!this.__cgSkip) {
        pend++; upd();
        var done = false, self = this;
        function fin(){ if (done) return; done = true; pend = Math.max(0, pend - 1); upd(); }
        this.addEventListener('loadend', fin);
      }
      return XS.apply(this, arguments);
    };
  } catch (x) {}
  try {
    var F = window.fetch;
    if (F) window.fetch = function(inp){
      var skip = false;
      try { skip = SKIP.test(String(inp && inp.url ? inp.url : inp)); } catch (x) {}
      if (skip) return F.apply(this, arguments);
      pend++; upd();
      var p = F.apply(this, arguments);
      var fin = function(){ pend = Math.max(0, pend - 1); upd(); };
      p.then(fin, fin);
      return p;
    };
  } catch (x) {}
})();

// ---------- захват ответов поиска сайта (только пока приложение само ищет через строку поиска сайта) ----------
(function(){
  if (window.__cgCapHook) return;
  window.__cgCapHook = true;
  var RX = /\.Actions\.Search\b/;
  try {
    var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(m, u){ try { this.__cgU = String(u); } catch (x) {} return XO.apply(this, arguments); };
    XMLHttpRequest.prototype.send = function(b){
      try {
        if (window.__cgCap && this.__cgU && RX.test(this.__cgU)) {
          var self = this, body = typeof b === 'string' ? b : '';
          this.addEventListener('loadend', function(){
            try {
              if (!window.__cgCap) return;
              var r = (self.responseType === '' || self.responseType === 'text') ? self.responseText : JSON.stringify(self.response);
              window.__cgCap.res = { url: self.__cgU, body: body, resp: r, t: Date.now() };
            } catch (x) {}
          });
        }
      } catch (x) {}
      return XS.apply(this, arguments);
    };
  } catch (x) {}
  try {
    var F = window.fetch;
    if (F) window.fetch = function(inp, init){
      var p = F.apply(this, arguments);
      try {
        var u = String(inp && inp.url ? inp.url : inp);
        if (window.__cgCap && RX.test(u)) {
          var body = (init && typeof init.body === 'string') ? init.body : '';
          p.then(function(r){ try { r.clone().text().then(function(t){ if (window.__cgCap) window.__cgCap.res = { url: u, body: body, resp: t, t: Date.now() }; }); } catch (x) {} });
        }
      } catch (x) {}
      return p;
    };
  } catch (x) {}
})();

// ---------- кнопка «Buchen» / «Провести»: приложение узнаёт, что она есть на странице, и держит её копию на самом верху экрана ----------
// Копия — не кнопка сайта, а свой блок: настоящая кнопка остаётся на месте, копия при нажатии нажимает её.
// Вертикальный экран: копия стоит сразу под шапкой сайта (шапка закреплена наверху), горизонтальный: в самом верху.
(function(){
  if (window.__cgBuchenWatch) return;
  window.__cgBuchenWatch = true;
  var last = null, miss = 0, pinEl = null, real = null;
  function vis(e){ try { return !!e && e.isConnected && e.getClientRects().length > 0; } catch (x) { return false; } }
  function btnText(e){ return String(e.innerText || e.textContent || e.value || '').replace(/[\u00AD\u200B\u00A0]/g, ' ').replace(/\s+/g, ' ').trim(); }
  function findBuchen(){
    try {
      var b = [].slice.call(document.querySelectorAll('button,a.btn,[role=button],input[type=button],input[type=submit]'));
      for (var i = 0; i < b.length; i++) {
        if (!vis(b[i])) continue;
        if (/^(buchen|провести|проводить)$/i.test(btnText(b[i]))) return b[i];
      }
    } catch (x) {}
    return null;
  }
  function isDisabled(e){
    try { return !!e.disabled || /(^|\s)disabled(\s|$)/.test(String(e.className)) || e.getAttribute('aria-disabled') === 'true'; } catch (x) { return false; }
  }
  function removePin(){ try { if (pinEl) pinEl.remove(); } catch (x) {} pinEl = null; real = null; room(false); }
  // под копией освобождается место, иначе она закрывает верхние кнопки страницы («Zurück»)
  function room(on){
    var s = document.getElementById('__cgBuchenRoom');
    if (!on) { if (s) s.remove(); return; }
    if (s) return;
    s = document.createElement('style');
    s.id = '__cgBuchenRoom';
    s.textContent = (document.getElementById('page-wrapper') ? '#page-wrapper' : 'body') + '{margin-top:44px!important}';
    (document.head || document.documentElement).appendChild(s);
  }
  // та же подгонка под масштаб страницы, что у шапки сайта (pin.js)
  function placePin(){
    if (!pinEl || !pinEl.isConnected) return;
    try {
      var bar = document.querySelector('[data-cgpin]');
      var vv = window.visualViewport;
      var lw = document.documentElement.clientWidth || window.innerWidth;
      var vw = vv ? vv.width : lw;
      var ox = vv ? vv.offsetLeft : 0, oy = vv ? vv.offsetTop : 0;
      var k = vw / lw;
      pinEl.style.setProperty('top', ((bar ? bar.offsetHeight : 0) + (window.__cgSearchH || 0)) + 'px', 'important');
      pinEl.style.setProperty('transform', 'translate(' + ox + 'px,' + oy + 'px) scale(' + k + ')', 'important');
    } catch (x) {}
  }
  function syncPin(el){
    if (!el) { removePin(); return; }
    real = el;
    if (!pinEl || !pinEl.isConnected) {
      pinEl = document.createElement('div');
      pinEl.id = '__cgBuchenPin';
      pinEl.addEventListener('click', function(ev){
        ev.preventDefault(); ev.stopPropagation();
        if (!real || !real.isConnected || isDisabled(real)) return;
        try { real.scrollIntoView({ block: 'center' }); } catch (x) {}
        try { real.click(); } catch (x) {}
      }, true);
      (document.body || document.documentElement).appendChild(pinEl);
    }
    room(true);
    var cs = getComputedStyle(el);
    var bg = cs.backgroundColor;
    if (!bg || /rgba\(\s*0,\s*0,\s*0,\s*0\s*\)|transparent/.test(bg)) bg = '#28a745';
    var dis = isDisabled(el);
    pinEl.textContent = btnText(el);
    pinEl.style.cssText = 'position:fixed!important;left:0!important;right:0!important;margin:0!important;height:44px!important;' +
      'display:flex!important;align-items:center!important;justify-content:center!important;box-sizing:border-box!important;' +
      'z-index:2147482999!important;transform-origin:0 0!important;font:600 18px/1 sans-serif!important;letter-spacing:.3px;' +
      'color:' + (cs.color || '#fff') + '!important;background:' + bg + '!important;border-bottom:2px solid rgba(0,0,0,.25)!important;' +
      'opacity:' + (dis ? '.5' : '1') + '!important;user-select:none;-webkit-user-select:none;touch-action:manipulation;cursor:pointer;';
    placePin();
  }
  // кнопка «→» приложения: первый тап (жёлтая) запоминает открытую запись, второй (зелёная) нажимает «Buchen».
  // Если между тапами открыли другую страницу или запись — не нажимаем.
  var armed = null;
  function pageKey(){
    var doc = null;
    try { doc = /(?:Nummer|Номер|Bestellung)\s*:?\s*(EB\d{7})/i.exec(document.body.innerText || ''); } catch (x) {}
    return location.href + '|' + (doc ? doc[1].toUpperCase() : '');
  }
  window.__cgBuchenArm = function(){ armed = pageKey(); };
  window.__cgBuchenGo = function(){
    var key = armed; armed = null;
    var el = findBuchen();
    if (!el) return 'none';
    if (key !== pageKey()) return 'changed';
    if (isDisabled(el)) return 'disabled';
    try { el.scrollIntoView({ block: 'center' }); } catch (x) {}
    el.click();
    return 'ok';
  };
  var raf = 0;
  function sched(){ if (raf) return; raf = requestAnimationFrame(function(){ raf = 0; placePin(); }); }
  try {
    window.addEventListener('scroll', sched, true);
    window.addEventListener('resize', sched);
    if (window.visualViewport) { window.visualViewport.addEventListener('scroll', sched); window.visualViewport.addEventListener('resize', sched); }
  } catch (x) {}
  setInterval(function(){
    try {
      if (document.visibilityState === 'hidden') return;
      var el = findBuchen(), now = !!el;
      // кнопка могла пропасть на миг, пока сайт перерисовывает страницу: «нет» принимаем после двух проверок подряд
      if (!now && last === true && ++miss < 2) return;
      miss = 0;
      syncPin(el);
      if (window.WmsBridge && window.WmsBridge.buchenPresent && now !== last) { last = now; window.WmsBridge.buchenPresent(now); }
    } catch (x) {}
  }, 600);

  // Открыта карточка артикула (есть «Artikeletikett drucken»): сообщаем приложению номер для «Etikett в Chrome»
  var toldArticle = '';
  setInterval(function(){
    try {
      if (!window.WmsBridge || !window.WmsBridge.article || !document.body) return;
      var text = document.body.innerText || '';
      var m = /Artikel[- ]?etikett drucken/i.test(text) && /Nummer\s+(\S+)\s+Bezeichnung/.exec(text);
      var nr = m ? m[1] : '';
      if (nr !== toldArticle) { window.WmsBridge.article(nr); toldArticle = nr; }
    } catch (x) {}
  }, 700);
})();
