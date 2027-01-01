/* Сборка «Ausführung Kommissionierung»: автонажатие Transportbox, события для голоса, надпись «Ошибка скана».
   Сайт сам проверяет сканы — здесь только чтение экрана. */
(function(){
  if (window.__cgPick || window.top !== window) return;
  function parse(t){
    var r = {}, m;
    if (/Auftrag abgeschlossen/i.test(t)) r.done = true;
    m = /Nr\.\s*([A-Z]{2}\d+-[A-Z]{2}\d+)/.exec(t);
    if (!m || !/Quelllagerplatz|Lagereinheit|Ziellagereinheit/.test(t)) return r;
    r.order = m[1];
    m = /Pos\.\s*(\d+)\s*(?:von|\/)\s*(\d+)/.exec(t);
    r.pos = m ? +m[1] : 0; r.total = m ? +m[2] : 0;
    if (/Falscher\s+Scan/i.test(t)) r.fail = true;
    r.ruesten = /Lagereinheit rüsten/.test(t) && !/Quelllagerplatz/.test(t);
    m = /\b(FB|R)\s?(\d+)-\s*F(\d+)-\s*E(\d+)-\s*P(\d+)/.exec(t);
    if (m) r.addr = [m[1], +m[2], +m[3], +m[4], +m[5]];
    m = /Artikel Nr\.?\s*(\S+)\s+([\s\S]*?)\n\s*(?:\d{2}\.\d{2}\.\d{4}|MHD\b|-\s*(?:\n|$))/.exec(t);
    if (m) { r.art = m[1]; r.name = m[2].replace(/\s+/g, ' ').trim(); }
    m = /Entnehmen\s+Sie\s+(\d+)\s*(\S+)/.exec(t);
    if (m) r.qty = +m[1];
    m = /Transportbox,\s*Nr\.\s*(\S+)/.exec(t);
    if (m && /Ziellagereinheit/.test(t)) r.box = m[1];
    return r;
  }
  window.__cgPick = { parse: parse };
  if (typeof document === 'undefined') return;

  // «Глушить гудок сайта»: на экране сборки не даём странице играть звук
  function muted(){
    try { return !!last && window.WmsBridge.pickMute(); } catch (e) { return false; }
  }
  if (window.HTMLMediaElement) {
    var play = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function(){
      return muted() ? Promise.resolve() : play.apply(this, arguments);
    };
  }
  [window.OscillatorNode, window.AudioBufferSourceNode].forEach(function(N){
    if (!N) return;
    var start = N.prototype.start || (window.AudioScheduledSourceNode && AudioScheduledSourceNode.prototype.start);
    if (start) N.prototype.start = function(){
      if (!muted()) return start.apply(this, arguments);
      this.disconnect();
      return start.apply(this, arguments);
    };
  });

  function yellow(el){
    for (var i = 0; el && i < 3; i++, el = el.parentElement) {
      var c = (getComputedStyle(el).backgroundColor || '').match(/[\d.]+/g);
      if (c && (c[3] === undefined || +c[3] > 0.2) && +c[0] > 200 && +c[1] > 200 && +c[2] < 150) return true;
    }
    return false;
  }
  function highlighted(re){
    var all = document.body.getElementsByTagName('*');
    for (var i = 0; i < all.length; i++) {
      var e = all[i];
      if (e.childElementCount === 0 && e.getClientRects().length && re.test((e.textContent || '').trim()) && yellow(e)) return true;
    }
    return false;
  }
  function stepOf(r){
    if (r.box) return 'box';
    if (r.qty) return 'qty';
    if (r.art && highlighted(new RegExp('(^|\\s)' + r.art.replace(/[^\w-]/g, '') + '$'))) return 'art';
    // FB F07 F3, E1 F1 P1, HRL R08 F7 E2 P4
    if (r.addr && highlighted(/\b[FE]\d+\b/)) return 'loc';
    return '';
  }
  function counters(){
    var out = [];
    [].forEach.call(document.querySelectorAll('input'), function(i){
      if (i.getClientRects().length && !/scan/i.test(i.placeholder || '')) out.push(i.value);
    });
    return out.join(',');
  }
  var clicked = '', last = '', pending = '', doneSaid = false, lastScan = 0, timer = 0, wasFail = false, failedAt = 0;
  function bridge(){ return window.WmsBridge; }

  function autoBox(r){
    var key = r.order + '|' + r.pos;
    if (clicked === key) return;
    var filled = [].some.call(document.querySelectorAll('input'), function(i){
      return i.getClientRects().length && /^\d{3,}$/.test((i.value || i.placeholder || '').trim());
    });
    if (!filled) return;
    var btn = [].filter.call(document.querySelectorAll('button,a,[role=button],div,span'), function(e){
      return e.getClientRects().length && (e.textContent || '').trim() === 'Transportbox';
    }).pop();
    if (!btn) return;
    clicked = key;
    (btn.closest('button,a,[role=button]') || btn).click();
  }

  function banner(){
    var d = document.createElement('div');
    d.textContent = 'Ошибка скана';
    d.style.cssText = 'position:fixed;left:10%;right:10%;top:35%;z-index:2147483647;background:#c62828;color:#fff;font:bold 32px sans-serif;text-align:center;padding:28px 8px;border-radius:12px;pointer-events:none';
    document.body.appendChild(d);
    setTimeout(function(){ d.remove(); }, 2000);
  }

  // сайт сам пишет «Falscher Scan» — ошибку берём только оттуда
  function fail(){
    if (!last || Date.now() - failedAt < 1500) return;
    var s = JSON.parse(last);
    if (s.step !== 'loc' && s.step !== 'art' && s.step !== 'qty') return;
    failedAt = Date.now();
    banner();
    s.ev = 'error';
    try { bridge().pickEvent(JSON.stringify(s)); } catch (e) {}
  }
  function onScan(){
    var now = Date.now();
    if (now - lastScan < 400 || !last) return;
    lastScan = now;
    var before = last + counters();
    try { bridge().pickStop(); } catch (e) {}
    clearTimeout(timer);
    // прежняя надпись ещё висит, а экран не сменился — снова неверный скан
    timer = setTimeout(function(){
      if (wasFail && last + counters() === before) fail();
    }, 1500);
  }
  window.addEventListener('keydown', function(e){ if (e.key === 'Enter') onScan(); }, true);
  var orig = window.__cgScanResult;
  if (orig) window.__cgScanResult = function(code){ onScan(); return orig.apply(this, arguments); };

  setInterval(function(){
    if (!document.body || !bridge() || !bridge().pickEvent) return;
    var r = parse(document.body.innerText || '');
    if (r.done) {
      if (!doneSaid) { doneSaid = true; bridge().pickEvent('{"step":"done"}'); }
      last = pending = '';
      return;
    }
    doneSaid = false;
    var appeared = r.fail && !wasFail;
    wasFail = !!r.fail;
    delete r.fail;
    if (appeared) fail();
    if (!r.order) { last = pending = ''; return; }
    if (r.ruesten) { autoBox(r); return; }
    r.step = stepOf(r);
    if (!r.step) return;
    var s = JSON.stringify(r);
    if (s !== pending) { pending = s; return; }   // экран должен устояться
    if (s !== last) { last = s; bridge().pickEvent(s); }
  }, 250);
})();
