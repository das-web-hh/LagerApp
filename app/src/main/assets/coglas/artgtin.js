/*
 * Штрих-коды (GTIN) товаров с сайта Coglas — «руками» через страницу: System → Артикул → поиск → строка → GTIN.
 * Kotlin (CoglasArtGtin) вызывает window.__cgGtinTick(jobJson, stJson) раз в ~0,6 с.
 * За один вызов делается не больше одного действия; страница определяется по содержимому,
 * поэтому если сайт перезагрузился, работа продолжается с того же места.
 *
 * jobJson: {items:[{id, name, article}]}
 * stJson:  {i: номер товара, ph: фаза, s: счётчики текущего товара}
 * Ответ:   {st, status, msg, item?}
 *   status: wait | acted | need_menu | item | done | error
 *   item:   {id, gtin, exact, why} — итог по одному товару (gtin "" — не найден, why — причина)
 * Скрипт ничего не сохраняет и не меняет на сайте: только ищет и читает.
 */
(function(){
  if (window.__cgGtinVer === 1) return;
  window.__cgGtinVer = 1;

  var ITEM_TIMEOUT = 40000;   // на один товар (поиск + открытие карточки + чтение)
  var SEARCH_WAIT = 6000;     // сколько ждём результат одного варианта запроса

  // ---------- помощники ----------
  function norm(s){ return String(s == null ? '' : s).replace(/[­​ ]/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase(); }
  function key(s){ return norm(s).replace(/[^a-z0-9äöüßа-яё]+/g, ''); }
  function txt(e){ try { return norm(e.innerText || e.textContent || e.value || ''); } catch (x) { return ''; } }
  function vis(e){
    try {
      var r = e.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) return false;
      var cs = getComputedStyle(e);
      return cs.visibility !== 'hidden' && cs.display !== 'none';
    } catch (x) { return false; }
  }
  function all(sel, root){ try { return [].slice.call((root || document).querySelectorAll(sel)); } catch (x) { return []; } }
  // верхняя панель сайта и боковое меню в данные страницы не входят
  function inChrome(e){ try { return !!e.closest('nav,header,.navbar,.navbar-mobile,.topbar,.topbar-menu,.sidebar,aside'); } catch (x) { return false; } }
  function click(e){
    try { e.scrollIntoView({ block: 'center' }); } catch (x) {}
    e.click();
  }
  function fire(el, types){
    types.forEach(function(t){ try { el.dispatchEvent(new Event(t, { bubbles: true })); } catch (x) {} });
  }
  function setValue(el, v){
    window.__wmsAllowFocus = true;
    try { el.focus(); } catch (x) {}
    try {
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, v);
    } catch (x) { el.value = v; }
    fire(el, ['input', 'change', 'keyup']);
    // Enter: многие списки ищут по нажатию, а не при вводе
    ['keydown', 'keypress', 'keyup'].forEach(function(t){
      try { el.dispatchEvent(new KeyboardEvent(t, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
    });
    setTimeout(function(){ window.__wmsAllowFocus = false; }, 800);
  }
  function title(){
    var h = document.querySelector('.page-heading-title,.navbar-mobile-title');
    if (h && vis(h)) return txt(h);
    var hs = all('h1,h2,[role=heading]').filter(vis);
    return hs.length ? txt(hs[0]) : '';
  }
  function bump(st, k){ st.s[k] = (st.s[k] || 0) + 1; return st.s[k]; }

  // ---------- страница «Артикул» ----------
  var RX_TITLE = /артикул|artikel|article/;
  function isMap(){ return !!document.getElementById('searchDashboard') && all('a.dashboard-menu-link').length >= 20; }

  // поле поиска списка (не строка поиска меню System и не поля шапки)
  function searchInput(){
    var l = all('input[type=search],input[type=text],input:not([type])').filter(function(e){
      return vis(e) && e.id !== 'searchDashboard' && !inChrome(e) && !e.disabled && !e.readOnly;
    });
    for (var i = 0; i < l.length; i++) {
      var p = norm(l[i].placeholder || l[i].getAttribute('aria-label') || l[i].name || '');
      if (/поиск|such|search|фильтр|filter/.test(p)) return l[i];
    }
    return l.length === 1 ? l[0] : null;
  }
  // кнопка-«лупа», которая открывает поле поиска
  function searchButton(){
    var l = all('button,a,[role=button],i,span').filter(function(e){ return vis(e) && !inChrome(e); });
    for (var i = 0; i < l.length; i++) {
      var e = l[i];
      var lab = norm((e.getAttribute('aria-label') || '') + ' ' + (e.getAttribute('title') || '') + ' ' + (e.className && e.className.baseVal === undefined ? e.className : ''));
      var t = txt(e);
      if (/search|lupe|поиск|magnif/.test(lab) || (t.length < 14 && /^(поиск|suche|search)$/.test(t))) {
        return e.closest('button,a,[role=button]') || e;
      }
    }
    return null;
  }
  // список артикулов, а не карточка одного артикула (в заголовке карточки тоже есть слово «Артикул»): в карточке есть поле GTIN
  function onArticleList(){
    if (isMap()) return false;
    if (!RX_TITLE.test(title())) return false;
    if (labelEl()) return false;
    return !!(searchInput() || searchButton() || resultRows().length);
  }

  // ---------- варианты запроса ----------
  function queries(it){
    var out = [];
    function add(q){ q = String(q || '').replace(/\s+/g, ' ').trim(); if (q.length >= 3 && out.indexOf(q) < 0) out.push(q); }
    var name = String(it.name || '').replace(/\s+á\s+/gi, ' ').replace(/\s+/g, ' ').trim();
    if (it.article) add(it.article);
    add(name);
    // без веса/объёма и вида упаковки
    add(name.replace(/\b(sack|karton|eimer|dose|flasche|kanister|beutel|fass|box|bag|btl)\b/gi, ' ')
            .replace(/\d+(?:[.,]\d+)?\s*(?:kg|g|ml|l|ltr|stk|st)\b/gi, ' '));
    var w = name.split(' ').filter(Boolean);
    if (w.length > 2) add(w.slice(0, 2).join(' '));
    return out;
  }

  // ---------- сходство названий ----------
  function tokens(s){
    return norm(s).split(/[^a-z0-9äöüßа-яё,.]+/).map(function(t){ return t.replace(/^[.,]+|[.,]+$/g, ''); })
      .filter(function(t){ return t.length >= 2 || /^\d$/.test(t); });
  }
  // 1 — название целиком внутри текста строки; иначе доля слов названия, найденных в строке (слово целиком, не часть слова:
  // «25» не находится в «125»). Если в строке нет хотя бы одного числа из названия (вес, объём) — это другой товар.
  function score(name, text){
    var kn = key(name), kt = key(text);
    if (!kn) return 0;
    if (kt.indexOf(kn) >= 0) return 1;
    var tk = tokens(name).map(function(t){ return t.replace(',', '.'); });
    if (!tk.length) return 0;
    var have = {};
    tokens(text).forEach(function(t){ have[t.replace(',', '.')] = 1; });
    var hit = 0, numMiss = false;
    for (var i = 0; i < tk.length; i++) {
      if (have[tk[i]]) hit++;
      else if (/^\d/.test(tk[i])) numMiss = true;
    }
    var sc = hit / tk.length;
    return numMiss ? Math.min(sc, 0.4) : sc;
  }

  // ---------- строки результата ----------
  function resultRows(){
    var c = all('tbody tr,[role=row],li,.list-group-item,.card,.row').filter(function(e){
      if (!vis(e) || inChrome(e)) return false;
      if (e.querySelector('input[type=search],input[type=text]')) return false;   // строка с самим полем поиска
      if (e.querySelector('th,[role=columnheader]')) return false;
      var t = txt(e);
      return t.length > 2 && t.length < 400;
    });
    // из вложенных берём самый маленький элемент
    return c.filter(function(e){
      for (var i = 0; i < c.length; i++) if (c[i] !== e && e.contains(c[i])) return false;
      return true;
    });
  }
  // колонка GTIN в таблице: если она есть, код виден уже в списке
  function gtinFromRow(row){
    try {
      var tbl = row.closest('table,[role=grid],[role=table]');
      if (!tbl) return '';
      var ths = all('th,[role=columnheader]', tbl).filter(vis);
      var idx = -1;
      for (var i = 0; i < ths.length; i++) if (/^(gtin|ean)\b/.test(txt(ths[i]))) { idx = i; break; }
      if (idx < 0) return '';
      var cells = all('td,[role=cell],[role=gridcell]', row);
      if (idx >= cells.length) return '';
      var d = (cells[idx].innerText || '').replace(/\s+/g, '');
      return /^\d{8,14}$/.test(d) ? d : '';
    } catch (x) { return ''; }
  }
  function pickRow(name){
    var rows = resultRows();
    var best = null, bs = -1, bl = 1e9;
    rows.forEach(function(r){
      var t = txt(r);
      var sc = score(name, t);
      if (sc > bs || (sc === bs && t.length < bl)) { best = r; bs = sc; bl = t.length; }
    });
    return { row: best, score: bs, count: rows.length };
  }
  // самый маленький элемент строки с названием: на него и нажимаем
  function clickTarget(row, name){
    var kn = key(name), best = null, bl = 1e9;
    all('a,td,span,div,b,p', row).forEach(function(e){
      if (!vis(e)) return;
      var t = txt(e);
      if (t && key(t).indexOf(kn) >= 0 && t.length < bl) { best = e; bl = t.length; }
    });
    var a = row.querySelector('a');
    return a && vis(a) ? a : (best || row);
  }

  // ---------- карточка артикула: поле GTIN ----------
  var RX_GTIN_LABEL = /^(gtin|ean)(\s*[\/,]\s*(gtin|ean))?\s*:?$|^штрих\S*\s*(код)?\s*:?$|^gtin\b[^\d]{0,20}$/;
  function labelEl(){
    var c = all('label,div,span,td,th,dt,p,b,strong,h5,h6,mat-label').filter(function(e){
      if (!vis(e)) return false;
      if (e.closest('thead,th,[role=columnheader]')) return false;   // заголовок колонки «GTIN» в списке — не поле карточки
      var t = txt(e);
      if (!t || t.length > 30 || !RX_GTIN_LABEL.test(t)) return false;
      for (var i = 0; i < e.children.length; i++) if (RX_GTIN_LABEL.test(txt(e.children[i]))) return false;
      return true;
    });
    return c.length ? c[0] : null;
  }
  // значение рядом с подписью: поле (value), а если поля нет — текст соседнего элемента
  function valueNear(lab){
    if (lab.control && lab.control.value != null) return String(lab.control.value);
    var p = lab;
    for (var up = 0; up < 4 && p; up++, p = p.parentElement) {
      var inp = all('input,textarea', p).filter(function(e){ return e.type !== 'hidden' && e.type !== 'checkbox' && e.type !== 'radio'; })[0];
      if (inp) return String(inp.value || '');
      var s = lab.nextElementSibling;
      if (s && up === 0) { var tt = (s.innerText || s.textContent || '').trim(); if (tt) return tt; }
      var whole = (p.innerText || '').replace(/\s+/g, ' ').trim();
      var own = (lab.innerText || '').replace(/\s+/g, ' ').trim();
      if (whole.length > own.length) {
        var rest = whole.replace(own, '').trim();
        var m = rest.match(/\d{8,14}/);
        if (m) return m[0];
      }
    }
    return '';
  }
  function readGtin(){
    var lab = labelEl();
    if (!lab) return null;                       // карточка ещё не открылась
    var v = valueNear(lab).replace(/[\s\-]/g, '');
    var m = v.match(/\d{8,14}/);
    return m ? m[0] : '';                        // "" — поле есть, но пустое
  }

  // ---------- возврат к списку ----------
  function closeDetails(){
    var rx = /^(закрыть|schließen|schliessen|close|отмена|abbrechen|cancel|назад|zurück|back)$/;
    var b = all('button,a.btn,[role=button],a,.close,[data-dismiss=modal],[aria-label]').filter(vis);
    for (var i = 0; i < b.length; i++) {
      var t = txt(b[i]), al = norm(b[i].getAttribute('aria-label') || b[i].getAttribute('title') || '');
      if (rx.test(t) || rx.test(al)) { click(b[i]); return true; }
    }
    return false;
  }

  // ---------- шаг ----------
  function finish(st, it, gtin, exact, why){
    st.i++; st.ph = 'search'; st.s = {};
    return { status: 'item', msg: gtin ? ('Найден штрихкод: ' + it.name) : ('Не найден: ' + it.name), item: { id: it.id, gtin: gtin, exact: !!exact, why: why || '' } };
  }

  function step(job, st){
    var items = job.items || [];
    if (st.i >= items.length) return { status: 'done', msg: 'Готово' };
    var it = items[st.i];
    var now = Date.now();
    if (!st.s.t0) st.s.t0 = now;
    if (now - st.s.t0 > ITEM_TIMEOUT) {
      return finish(st, it, '', false, 'нет ответа сайта за ' + Math.round(ITEM_TIMEOUT / 1000) + ' с');
    }
    var label = (st.i + 1) + '/' + items.length + ' · ' + it.name;

    // 1) карточка артикула уже открыта → читаем GTIN
    if (st.ph === 'open') {
      var g = readGtin();
      if (g !== null) {
        st.ph = 'back'; st.s.t1 = now; st.s.gtin = g;
        // GTIN прочитан; к списку вернёмся на следующем шаге
        return { status: 'acted', msg: label + ' · GTIN ' + (g || 'пусто'), st: st };
      }
      if (bump(st, 'readWait') > 20) {
        st.ph = 'back'; st.s.gtin = ''; st.s.why = 'в карточке нет поля GTIN';
        return { status: 'acted', msg: label + ' · нет поля GTIN' };
      }
      return { status: 'wait', msg: label + ' · жду карточку…' };
    }

    if (st.ph === 'back') {
      var done = function(){
        var gtin = st.s.gtin || '';
        var exact = !!st.s.exact;
        var why = gtin ? '' : (st.s.why || 'GTIN у артикула пустой');
        return finish(st, it, gtin, exact, why);
      };
      // поле поиска после возврата может быть свёрнуто: его снова откроет шаг поиска, поэтому здесь достаточно самой страницы
      if (onArticleList()) return done();
      if (!st.s.closed || now - st.s.closed > 2500) {
        st.s.closed = now;
        if (closeDetails()) return { status: 'acted', msg: label + ' · закрываю карточку' };
        if (bump(st, 'backTry') > 2) return { status: 'need_menu', msg: 'Возвращаюсь к списку артикулов…' };
      }
      return { status: 'wait', msg: label + ' · возвращаюсь к списку…' };
    }

    // 2) мы должны быть на странице «Артикул»
    if (!onArticleList()) {
      if (bump(st, 'notList') > 3) return { status: 'need_menu', msg: 'Открываю System → Артикул…' };
      return { status: 'wait', msg: 'Жду страницу «Артикул»…' };
    }
    st.s.notList = 0;

    // 3) поле поиска (если его нет — нажимаем «лупу»)
    var inp = searchInput();
    if (!inp) {
      var sb = searchButton();
      if (sb && (!st.s.sbAt || now - st.s.sbAt > 1500)) {
        st.s.sbAt = now;
        click(sb);
        return { status: 'acted', msg: label + ' · открываю поиск' };
      }
      if (bump(st, 'noInput') > 25) return finish(st, it, '', false, 'на странице «Артикул» нет поля поиска');
      return { status: 'wait', msg: label + ' · ищу поле поиска…' };
    }

    // 4) вводим вариант запроса
    var qs = queries(it);
    var qi = st.s.qi || 0;
    if (qi >= qs.length) return finish(st, it, '', false, 'на сайте нет такого артикула');
    if (!st.s.sentAt || st.s.sentQ !== qi) {
      st.s.sentQ = qi;
      st.s.sentAt = now;
      setValue(inp, qs[qi]);
      return { status: 'acted', msg: label + ' · ищу «' + qs[qi] + '»' };
    }

    // 5) ждём результат и выбираем строку
    var waited = now - st.s.sentAt;
    if (waited < 1200) return { status: 'wait', msg: label + ' · жду результат…' };
    var pr = pickRow(it.name);
    var okRow = pr.row && (pr.score >= 0.75 || (pr.count === 1 && pr.score >= 0.5));
    if (!okRow) {
      if (waited < SEARCH_WAIT) return { status: 'wait', msg: label + ' · жду результат…' };
      st.s.qi = qi + 1;   // следующий вариант запроса
      st.s.sentAt = 0;
      return { status: 'acted', msg: label + ' · пробую другой запрос' };
    }
    st.s.exact = pr.score >= 1;
    st.s.sig = (st.s.sig || 0) + 1;
    // GTIN виден прямо в списке
    var direct = gtinFromRow(pr.row);
    if (direct) { st.s.gtin = direct; st.ph = 'back'; return { status: 'acted', msg: label + ' · GTIN ' + direct }; }
    // открываем строку
    st.ph = 'open';
    st.s.readWait = 0;
    click(clickTarget(pr.row, it.name));
    return { status: 'acted', msg: label + ' · открываю карточку' };
  }

  window.__cgGtinTick = function(jobJson, stJson){
    var res;
    var st = { i: 0, ph: 'search', s: {} };
    try { st = JSON.parse(stJson) || st; if (!st.s) st.s = {}; } catch (x) {}
    try {
      var job = JSON.parse(jobJson);
      res = step(job, st);
    } catch (e) {
      res = { status: 'error', msg: 'Сбой скрипта: ' + (e && e.message ? e.message : e) };
    }
    res.st = st;
    return JSON.stringify(res);
  };

  // для отчёта, если что-то пошло не так: названия на странице (без введённых значений)
  window.__cgGtinProbe = function(){
    return JSON.stringify({
      title: title(), list: onArticleList(), input: !!searchInput(), lupe: !!searchButton(),
      rows: resultRows().slice(0, 5).map(function(r){ return txt(r).slice(0, 100); }),
      gtinLabel: !!labelEl()
    });
  };
})();
