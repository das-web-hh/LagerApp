/*
 * Автоматический приём на сайте Coglas.
 * Kotlin вызывает window.__cgAutoTick(jobJson, stJson) раз в ~0,7 с.
 * За один вызов делается не больше одного действия; страница определяется по её содержимому,
 * поэтому если сайт перезагрузился, работа продолжается с того же места.
 * Возвращает JSON: {st:{...}, status:'wait'|'acted'|'need_menu'|'done'|'error', msg:'...', warn:['...']}
 * Кнопку «Провести» (Buchen) скрипт НИКОГДА не нажимает.
 */
(function(){
  // версия скрипта: если на странице остался старый скрипт, он заменяется новым
  if (window.__cgAutoVer === 8) return;
  window.__cgAutoVer = 8;

  // ---------- общие помощники ----------
  function norm(s){ return String(s == null ? '' : s).replace(/[\u00AD\u200B\u00A0]/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase(); }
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
  function buttons(root){
    return all('button,a.btn,[role=button],input[type=button],input[type=submit]', root).filter(function(b){
      return vis(b) && !b.disabled && !(b.classList && b.classList.contains('disabled'));
    });
  }
  function findBtn(rx, root){
    var b = buttons(root);
    for (var i = 0; i < b.length; i++) if (rx.test(txt(b[i]))) return b[i];
    return null;
  }
  function click(e){
    try { e.scrollIntoView({ block: 'center' }); } catch (x) {}
    e.click();
  }
  function fire(el, types){
    types.forEach(function(t){
      try { el.dispatchEvent(new Event(t, { bubbles: true })); } catch (x) {}
    });
  }
  function setValue(el, v){
    window.__wmsAllowFocus = true;
    try { el.focus(); } catch (x) {}
    try {
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, v);
    } catch (x) { el.value = v; }
    fire(el, ['input', 'change', 'keyup']);
    try { el.blur(); } catch (x) {}
    fire(el, ['blur']);
    setTimeout(function(){ window.__wmsAllowFocus = false; }, 500);
  }
  function title(){
    var h = document.querySelector('.page-heading-title,.navbar-mobile-title');
    if (h && vis(h)) return txt(h);
    var hs = all('h1,h2,[role=heading]').filter(vis);
    return hs.length ? txt(hs[0]) : '';
  }
  function bodyText(){ return norm(document.body ? document.body.innerText : ''); }
  function alertText(){
    var out = [];
    all('.alert-danger,.alert-warning,.toast,[role=alert],.modal.show,.modal.in,[role=dialog],.swal2-popup,.bootbox').forEach(function(e){
      if (vis(e)) { var t = (e.innerText || '').replace(/\s+/g, ' ').trim(); if (t) out.push(t.slice(0, 160)); }
    });
    return out.slice(0, 3).join(' | ');
  }
  // сайт сейчас что-то грузит (крутилка, блокирующий слой)
  function busy(){
    return all('[class*=spinner],[class*=loading],[class*=loader],[class*=blockui],[class*=busy],.progress,[role=progressbar]').filter(vis).length > 0;
  }
  // первый элемент по селектору, который идёт ПОСЛЕ подписи lab в документе (или внутри неё) и лежит внутри root
  function nextAfter(lab, selector, root){
    var l = all(selector, root);
    for (var i = 0; i < l.length; i++) {
      var e = l[i];
      if (e !== lab && (lab.compareDocumentPosition(e) & 4)) return e;
    }
    return null;
  }
  // подпись (самый глубокий элемент с нужным текстом) внутри root
  function labelEl(rx, root){
    var c = all('label,div,span,td,th,dt,p,b,strong,h5,h6', root).filter(function(e){
      if (!vis(e)) return false;
      var t = txt(e);
      if (!t || t.length > 60 || !rx.test(t)) return false;
      for (var i = 0; i < e.children.length; i++) if (rx.test(txt(e.children[i]))) return false;
      return true;
    });
    return c.length ? c[0] : null;
  }
  var INPUT = 'input:not([type=checkbox]):not([type=radio]):not([type=hidden]):not([type=button]):not([type=submit]),textarea';
  function inputByLabel(rx, root){
    var lab = labelEl(rx, root);
    if (!lab) return null;
    if (lab.control) return lab.control;
    return nextAfter(lab, INPUT, root);
  }
  function isChecked(cb){
    if (cb.checked !== undefined && cb.tagName === 'INPUT') return !!cb.checked;
    return cb.getAttribute('aria-checked') === 'true';
  }
  function same(a, b){ return norm(a) === norm(b); }
  function bump(st, key){ st.s[key] = (st.s[key] || 0) + 1; return st.s[key]; }

  // ---------- определение страницы ----------
  var RX_ADD_NOTE_POS = /накладн\S*[^()]*\(\s*поз|lieferschein[^()]*\(\s*pos/;
  var RX_SUBMIT_NOTE = /^добавить (товарн\S*\s+)?накладн\S*$|^lieferschein (hinzufügen|anlegen|erstellen)$/;
  // подписи полей формы «Добавить накладную» (немецкий и русский вид сайта)
  var RX_L_NUM = /^номер$|^nummer$/;
  var RX_L_EXT = /^внеш\.?\s*номер$|^ext\.?\s*nummer$|^extern\S*\s*nummer$/;
  var RX_L_TRUCK = /^госномер грузовика$|^lkw.?kennzeichen$/;
  var RX_L_DATE = /^дата поставки$|^anlieferdatum$|^lieferdatum$/;
  var RX_MANUAL_POS = /ручное оприходование\s*\(\s*поз|manuelle.*\(\s*pos/;
  var RX_PROCESS = /^обработать$|^verarbeit/;
  var RX_RESET = /^сбросить$|^zurücksetzen$/;
  var RX_BOOK = /^провести$|^buchen$/;

  function kind(){
    if (findBtn(RX_PROCESS) && findBtn(RX_RESET)) return 'collect';
    if (findBtn(RX_BOOK)) return 'goodsin';
    if (findBtn(RX_SUBMIT_NOTE) && findBtn(/^отмена$|^abbrechen$/)) return 'addnote';
    if (findBtn(RX_MANUAL_POS)) return 'note';
    if (findBtn(RX_ADD_NOTE_POS)) return 'order';
    var t = title();
    if (/^(заказы|bestellungen)$/.test(t) && searchInput()) return 'orders';
    return 'other';
  }
  var ORDER = ['order', 'addnote', 'note', 'collect', 'goodsin'];

  // ---------- позиции в списках (заказ, накладная) ----------
  var RX_ROW_EXCLUDE = /деактивирован|требуется проверка|всегда выбирать|deaktiviert|prüfung erforderlich|immer alle/;
  function posRows(){
    var out = [];
    all('input[type=checkbox],[role=checkbox]').forEach(function(cb){
      var a = cb, found = null;
      for (var i = 0; i < 8 && a; i++, a = a.parentElement) {
        var raw = a.innerText || '';
        if (/(?:№|\bnr\.?)\s*:?\s*[A-Za-z0-9]/i.test(raw)) { found = a; break; }
      }
      if (!found) return;
      // старые страницы (заказ, прошлые накладные) остаются в DOM скрытыми — их строки не считаем
      if (!vis(found)) return;
      if (out.some(function(o){ return o.el === found; })) return;
      var t = txt(found);
      if (t.length > 700 || RX_ROW_EXCLUDE.test(t)) return;
      if (!/stck|mhd|шт\b/.test(t)) return;
      var boxes = all('input[type=checkbox],[role=checkbox]', found);
      if (boxes.length !== 1 || boxes[0] !== cb) return;
      var m = /(?:№|\bnr\.?)\s*:?\s*([A-Za-z0-9._\-]+)\s*,?/i.exec(found.innerText || '');
      out.push({
        cb: cb, el: found, article: m ? m[1] : '',
        done: /выполнено|erledigt|abgeschlossen/.test(t)
      });
    });
    return out;
  }
  function wantedArticle(job, art){
    for (var i = 0; i < job.items.length; i++) if (job.items[i].article && same(job.items[i].article, art)) return true;
    return false;
  }
  function selectedCount(){
    var m = /(\d+)\s*(выбрано|ausgewählt)/.exec(bodyText());
    return m ? parseInt(m[1], 10) : null;
  }
  // ввести текст в поле «Поиск» так же, как это делает человек
  function doSearch(si, text){
    setValue(si, text);
    fire(si, ['keydown', 'keypress', 'keyup']);
    try { si.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
    try { si.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
  }
  // короткое слово из названия для запасного поиска: «… (Apfel)» → «Apfel», иначе первые слова
  function shortName(name){
    var m = /\(([^)]{3,30})\)\s*$/.exec(name || '');
    if (m) return m[1].trim();
    return String(name || '').split(/\s+/).slice(0, 3).join(' ');
  }
  // Запасной вариант без поиска (нет поля «Поиск»): отметить нужные строки в текущем списке.
  // Строки со статусом «Выполнено» ТОЖЕ берём: на сайте их выбирают так же, как «В работе».
  function selectPositionsPlain(job, st){
    var rows = posRows();
    if (!rows.length) {
      if (bump(st, 'noRows') > 25) return { state: 'error', msg: 'Не вижу список позиций на странице.' };
      return { state: 'wait', msg: 'Жду список позиций…' };
    }
    var wanted = rows.filter(function(r){ return wantedArticle(job, r.article); });
    var needArts = job.items.filter(function(i){ return i.article; }).length;
    if (wanted.length < needArts && !st.s.big) {
      var b50 = all('button,a,li,span').filter(vis).filter(function(e){ return txt(e) === '50' && e.children.length === 0; })[0];
      if (b50) { st.s.big = 1; click(b50); return { state: 'acted', msg: 'Показываю 50 позиций на странице…' }; }
    }
    if (!wanted.length) return { state: 'error', msg: 'Принимаемых позиций нет в этом списке (проверьте артикулы).' };
    var changed = 0;
    rows.forEach(function(r){
      var want = wanted.indexOf(r) >= 0;
      if (isChecked(r.cb) !== want) { click(r.cb); changed++; }
    });
    if (changed) return { state: 'acted', msg: 'Выбираю позиции (' + wanted.length + ')…' };
    return { state: 'ready', msg: '' };
  }
  // Основной вариант, как вручную: сбросить выбор → для каждого товара набрать артикул в «Поиск»
  // (если не нашёл — слово из названия) → отметить строку → в конце очистить поиск и проверить «N выбрано».
  // Возвращает {state:'wait'|'acted'|'ready'|'error', msg, warn?}
  function selectPositions(job, st){
    var si = searchInput();
    if (!si) return selectPositionsPlain(job, st);
    var now = Date.now();
    var S = st.s.sel;
    if (!S) S = st.s.sel = { i: 0, tryNo: 0, t: 0, found: 0, miss: [], stage: 'reset', at: now };
    var items = job.items;

    // 0) снять старый выбор со всех страниц
    if (S.stage === 'reset') {
      var cnt = selectedCount();
      if (cnt && !S.resetClicked) {
        var rb = findBtn(/снять выбор со всех страниц|alle seiten abw|auswahl.*aller seiten/);
        S.resetClicked = now;
        if (rb) { click(rb); return { state: 'acted', msg: 'Снимаю старый выбор…' }; }
      }
      if (S.resetClicked && now - S.resetClicked < 800) return { state: 'wait', msg: '' };
      S.stage = 'search'; S.at = now;
    }

    // 1) поиск и отметка по одному товару
    if (S.stage === 'search') {
      while (S.i < items.length && !items[S.i].article) S.i++;
      if (S.i < items.length) {
        var it = items[S.i];
        if (!S.t) {
          var text = S.tryNo === 0 ? it.article : shortName(it.name);
          doSearch(si, text);
          S.t = now;
          return { state: 'acted', msg: 'Ищу «' + text + '» (' + (S.i + 1) + '/' + items.length + ')…' };
        }
        var elapsed = now - S.t;
        var vr = posRows();
        var mine0 = vr.filter(function(r){ return same(r.article, it.article); });
        // одну и ту же строку сайт может показать дважды (вложенные блоки / старый и новый результат): одинаковый текст — одна позиция
        var seenT = {}, mine = [];
        mine0.forEach(function(r){ var k = txt(r.el); if (!seenT[k]) { seenT[k] = 1; mine.push(r); } });
        var onlyMine = vr.length > 0 && mine0.length === vr.length;
        if (mine.length && (onlyMine || elapsed > 2500) && elapsed > 600) {
          // если артикул встретился несколько раз — берём незавершённые, иначе все
          var pick = mine.filter(function(r){ return !r.done; });
          if (!pick.length) pick = mine;
          var w = [];
          if (mine.length > 1) w.push('Артикул ' + it.article + ' встречается в заказе ' + mine.length + ' раз(а) — проверьте выбор.');
          pick.forEach(function(r){ if (!isChecked(r.cb)) click(r.cb); });
          S.found += pick.length;
          S.i++; S.t = 0; S.tryNo = 0;
          return { state: 'acted', msg: 'Отметил ' + it.article + ' (' + S.found + ')', warn: w };
        }
        if (elapsed > 6500) {
          if (S.tryNo === 0 && shortName(it.name)) { S.tryNo = 1; S.t = 0; return { state: 'acted', msg: '' }; }
          S.miss.push(it.article);
          S.i++; S.t = 0; S.tryNo = 0;
          return { state: 'acted', msg: '', warn: ['Артикул ' + it.article + ' («' + it.name + '») не найден в списке — отметьте вручную.'] };
        }
        return { state: 'wait', msg: '' };
      }
      S.stage = 'clear'; S.at = 0;
    }

    // 2) очистить поиск, чтобы выбор был виден целиком
    if (S.stage === 'clear') {
      if (!S.at) {
        doSearch(si, '');
        S.at = now;
        return { state: 'acted', msg: 'Очищаю поиск…' };
      }
      if (now - S.at < 1800) return { state: 'wait', msg: '' };
      S.stage = 'check';
    }

    // 3) проверить «N выбрано»
    if (S.stage === 'check') {
      if (!S.found) return { state: 'error', msg: 'Принимаемых позиций нет в этом списке (проверьте артикулы).' };
      var c = selectedCount();
      if (c !== null && c !== S.found) {
        if (bump(st, 'chk') > 8) { S.stage = 'plain'; return { state: 'acted', msg: 'Проверяю отметки в списке…' }; }
        return { state: 'wait', msg: 'Проверяю выбор…' };
      }
      return { state: 'ready', msg: '', warn: S.miss.length ? ['Не найдены артикулы: ' + S.miss.join(', ')] : [] };
    }
    // 4) запасной вариант: отметки в видимом списке выставляем по артикулам (идемпотентно), потом сверяем счётчик
    if (S.stage === 'plain') {
      var pr = selectPositionsPlain(job, st);
      if (pr.state === 'ready') {
        var c2 = selectedCount();
        var need = posRows().filter(function(r){ return wantedArticle(job, r.article); }).length;
        if (c2 !== null && c2 !== need) {
          if (bump(st, 'chk2') <= 4) return { state: 'wait', msg: 'Проверяю выбор…' };
          // не останавливаемся: что отмечено на сайте, с тем и идём дальше (окно оприходования покажет состав)
          if (c2 > 0) return { state: 'ready', msg: '', info: ['На сайте отмечено ' + c2 + ', ожидалось ' + need + ' — сверьте список в окне оприходования.'] };
          return { state: 'error', msg: 'На сайте ничего не отмечено. Отметьте позиции вручную и нажмите кнопку «Накладная … (поз.)».' };
        }
      }
      return pr;
    }
    return { state: 'wait', msg: '' };
  }

  // ---------- шаг 0: заказ ----------
  function searchInput(){
    var l = all('input[type=search],input[type=text],input:not([type])').filter(vis);
    for (var i = 0; i < l.length; i++) {
      var p = norm(l[i].placeholder || l[i].getAttribute('aria-label') || '');
      if (/поиск|such/.test(p)) return l[i];
    }
    // запасной вариант: единственное видимое поле type=search
    var s = all('input[type=search]').filter(vis);
    return s.length ? s[0] : null;
  }
  // номер заказа в списке: элемент, где он стоит отдельно (в ссылке, ячейке, карточке; рядом могут быть значки и подписи)
  function orderLink(num){
    var n = norm(num);
    var c = all('a,td,span,div,b,strong,li,p,button').filter(vis).filter(function(e){
      var t = txt(e);
      return t === n || (t.indexOf(n) >= 0 && t.length <= n.length + 30);
    });
    // самый глубокий: без вложенных кандидатов
    var deep = c.filter(function(e){ return !c.some(function(o){ return o !== e && e.contains(o); }); });
    deep.sort(function(a, b){ return (a.closest('a') ? 0 : 1) - (b.closest('a') ? 0 : 1); });
    if (!deep.length) return null;
    return (deep[0].closest && deep[0].closest('a')) || deep[0];
  }
  // ждём, пока откроется следующая форма после нажатия кнопки rx. Если страница стоит без движения — один раз нажимаем ещё раз.
  function waitForm(st, rx, errText){
    var el = Date.now() - st.s.clicked;
    if (el > 45000) return { status: 'error', msg: errText + ' за ' + Math.round(el / 1000) + ' с. ' + alertText() + (openMenuVisible() ? ' Открылся выпадающий список (нажалась стрелка).' : '') };
    if (el > 18000 && !st.s.reclick && !busy() && !alertText()) {
      var b2 = findMainBtn(rx);
      if (b2) { st.s.reclick = Date.now(); click(b2); return { status: 'acted', msg: 'Страница не отреагировала — нажимаю кнопку ещё раз…' }; }
    }
    return { status: 'wait', msg: 'Сайт обрабатывает… ' + Math.round(el / 1000) + ' с' };
  }
  function stepOrder(job, st, k){
    if (k === 'order') {
      if (bodyText().indexOf(norm(job.order)) < 0) {
        // открыт другой заказ
        if (bump(st, 'wrongOrder') > 2) return { status: 'need_menu', msg: 'Открыт другой заказ, перехожу к списку заказов…' };
        return { status: 'wait', msg: 'Проверяю номер заказа…' };
      }
      // после нажатия кнопки выбор больше не трогаем — только ждём форму (сайт с несколькими позициями отвечает медленно)
      if (st.s.clicked) return waitForm(st, RX_ADD_NOTE_POS, 'Форма накладной не открылась');
      var r = selectPositions(job, st);
      if (r.state === 'error') return { status: 'error', msg: r.msg };
      if (r.state === 'wait') return { status: 'wait', msg: r.msg };
      if (r.state === 'acted') return { status: 'acted', msg: r.msg, warn: r.warn };
      var addBtn = findMainBtn(RX_ADD_NOTE_POS) || findBtn(RX_ADD_NOTE_POS);
      if (!addBtn) return { status: 'wait', msg: 'Жду кнопку «Накладная … (поз.)»…' };
      st.s.clicked = Date.now();
      click(addBtn);
      return { status: 'acted', msg: 'Нажимаю «Добавить накладную … (поз.)»', warn: (r.warn || []).concat(r.info || []) };
    }
    if (k === 'orders') {
      // Заголовок «Заказы» и поле поиска есть и у списка, и у открытой карточки заказа. Если на странице есть «Шапка»
      // и нужный номер — заказ уже открыт: номер не нажимаем (раньше скрипт бесконечно нажимал номер в шапке).
      if (bodyText().indexOf(norm(job.order)) >= 0 && labelEl(/^(шапка|kopf)$/)) {
        if (findBtn(RX_ADD_NOTE_POS)) return stepOrder(job, st, 'order');
        var posTab = labelEl(/^(позиции|positionen)$/);
        var nPos = bump(st, 'posWait');
        if (posTab && nPos % 6 === 1) { click(posTab); return { status: 'acted', msg: 'Заказ открыт, раскрываю «Позиции»…' }; }
        if (nPos > 40) {
          var names = buttons().map(function(b){ return txt(b); }).filter(Boolean).slice(0, 14).join(' | ');
          return { status: 'error', msg: 'Заказ открыт, но кнопку «Накладная … (поз.)» не нашёл. Кнопки на странице: ' + names };
        }
        return { status: 'wait', msg: 'Заказ открыт, жду кнопку «Накладная … (поз.)»…' };
      }
      var link = orderLink(job.order);
      if (link) { click(link); st.s.opened = Date.now(); return { status: 'acted', msg: 'Открываю заказ ' + job.order }; }
      var si = searchInput();
      if (si && !st.s.searched) {
        st.s.searched = Date.now();
        setValue(si, job.order);
        fire(si, ['keydown', 'keypress', 'keyup']);
        try { si.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
        try { si.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
        return { status: 'acted', msg: 'Ищу заказ ' + job.order + '…' };
      }
      // сайт отвечает не сразу: ждём до 20 с, затем один раз повторяем поиск только по цифрам (без «EB»), ещё до 15 с
      var waited = Date.now() - (st.s.retried || st.s.searched || Date.now());
      if (st.s.searched && !st.s.retried && waited > 20000 && si) {
        st.s.retried = Date.now();
        setValue(si, String(job.order).replace(/\D/g, '') || job.order);
        try { si.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
        try { si.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
        return { status: 'acted', msg: 'Повторяю поиск по цифрам…' };
      }
      if (st.s.searched && (st.s.retried ? waited > 15000 : false)) {
        return { status: 'error', msg: 'Заказ ' + job.order + ' не найден в списке. Номер на странице: ' + (bodyText().indexOf(norm(job.order)) >= 0 ? 'есть' : 'нет') +
          '; поле поиска: ' + (si ? 'есть' : 'нет') + '. Откройте заказ на сайте сами — дальше приём продолжится.' };
      }
      if (st.s.searched && !si && Date.now() - st.s.searched > 20000) {
        return { status: 'error', msg: 'Не нашёл поле поиска в списке заказов. Откройте заказ ' + job.order + ' на сайте сами — дальше приём продолжится.' };
      }
      return { status: 'wait', msg: 'Жду результат поиска…' };
    }
    if (st.s.opened && Date.now() - st.s.opened < 10000) return { status: 'wait', msg: 'Жду страницу заказа…' };
    return { status: 'need_menu', msg: 'Открываю список заказов…' };
  }

  // ---------- шаг 1: форма «Добавить товарную накладную» ----------
  // что видно на форме накладной: значения нужных полей и тексты ошибок (для отчёта)
  function formDiag(f){
    var out = [];
    try {
      f.forEach(function(x){
        var el = inputByLabel(x.rx);
        out.push(x.n + '=' + (el ? '«' + el.value + '»' : 'поле не найдено') + (x.v ? ' (нужно «' + x.v + '»)' : ' (пусто в задании)'));
      });
      var errs = all('.invalid-feedback,.text-danger,.has-error,.help-block,[class*=error],[class*=invalid],.field-validation-error').filter(vis)
        .map(function(e){ return (e.innerText || '').replace(/\s+/g, ' ').trim(); }).filter(Boolean);
      if (errs.length) out.push('ошибки на форме: ' + errs.slice(0, 5).join(' | '));
      var empt = all('input,select,textarea').filter(vis).filter(function(e){
        return (e.required || e.getAttribute('aria-required') === 'true') && !String(e.value || '').trim();
      }).map(function(e){ return e.placeholder || e.name || e.id || '?'; });
      if (empt.length) out.push('пустые обязательные: ' + empt.slice(0, 6).join(', '));
    } catch (x) {}
    return out.join('; ');
  }
  function stepAddNote(job, st){
    var f = [
      { rx: RX_L_EXT, v: job.waybill, n: 'номер накладной' },
      { rx: RX_L_TRUCK, v: job.truck, n: 'номер грузовика' },
      { rx: RX_L_DATE, v: job.date, n: 'дата приема' }
    ];
    var warn = [];
    if (!st.s.filled) {
      // форма рисуется не сразу: пока нужных полей нет, ждём (раньше сразу писалось «поле не найдено»)
      var missing = f.some(function(x){ return x.v && !inputByLabel(x.rx); });
      if (missing && bump(st, 'formwait') <= 10) return { status: 'wait', msg: 'Жду форму накладной…' };
      f.forEach(function(x){
        if (!x.v) return;
        var el = inputByLabel(x.rx);
        if (!el) { warn.push('Поле «' + x.n + '» не найдено — заполните вручную.'); return; }
        setValue(el, x.v);
      });
      st.s.filled = Date.now();
      return { status: 'acted', msg: 'Заполняю данные накладной…', warn: warn };
    }
    if (Date.now() - st.s.filled < 500) return { status: 'wait', msg: '' };
    if (!st.s.clicked) {
      var w2 = [], refilled = false;
      f.forEach(function(x){
        if (!x.v) return;
        var el = inputByLabel(x.rx);
        if (el && norm(el.value) !== norm(x.v)) {
          if ((st.s.refill || 0) < 2) { setValue(el, x.v); refilled = true; }
          else w2.push('«' + x.n + '»: на сайте «' + el.value + '», а нужно «' + x.v + '» — проверьте.');
        }
      });
      if (refilled) {
        st.s.refill = (st.s.refill || 0) + 1;
        st.s.filled = Date.now();
        return { status: 'acted', msg: 'Проверяю поля…' };
      }
      var sb = findBtn(RX_SUBMIT_NOTE);
      if (!sb) return { status: 'wait', msg: 'Жду кнопку «Добавить товарную накладную»…' };
      st.s.clicked = Date.now();
      click(sb);
      return { status: 'acted', msg: 'Нажимаю «Добавить товарную накладную»', warn: w2 };
    }
    if (Date.now() - st.s.clicked > 12000) return { status: 'error', msg: 'Накладная не создалась. ' + alertText() + ' ' + formDiag(f) };
    return { status: 'wait', msg: 'Жду страницу накладной…' };
  }

  // ---------- шаг 2: страница накладной ----------
  function stepNote(job, st){
    if (st.s.clicked) return waitForm(st, RX_MANUAL_POS, 'Окно оприходования не открылось');
    var r = selectPositions(job, st);
    if (r.state === 'error') return { status: 'error', msg: r.msg };
    if (r.state === 'wait') return { status: 'wait', msg: r.msg };
    if (r.state === 'acted') return { status: 'acted', msg: r.msg, warn: r.warn };
    var manBtn = findMainBtn(RX_MANUAL_POS) || findBtn(RX_MANUAL_POS);
    if (!manBtn) return { status: 'wait', msg: 'Жду кнопку «Ручное оприходование (поз.)»…' };
    st.s.clicked = Date.now();
    click(manBtn);
    return { status: 'acted', msg: 'Нажимаю «Ручное оприходование (поз.)»', warn: (r.warn || []).concat(r.info || []) };
  }

  // ---------- шаг 3: окно «Оприходование» ----------
  var RX_ART = /^(артикул|artikel)$/;
  var RX_QTY = /^(количество|menge)$/;
  var RX_MHD = /срок годности|mhd|mindesthaltbarkeit/;
  var RX_UNIT = /^(грузовая единица|ladeeinheit|lagereinheit|ladungsträger)$/;
  var RX_TYPE = /^(тип|typ)$/;
  var RX_SPLIT = /^(разделить|teilen|aufteilen)$/;
  var RX_ENTER = /^(ввод|eingabe)$/;

  function rowOfLabel(lab){
    var a = lab, last = lab;
    while (a.parentElement && a.parentElement !== document.body) {
      var n = 0;
      all('*', a.parentElement).forEach(function(e){ if (RX_ART.test(txt(e)) && e.children.length === 0) n++; });
      if (n > 1) break;
      a = a.parentElement; last = a;
    }
    return last;
  }
  function collectRows(){
    var labs = all('label,div,span,td,th,b,strong,p').filter(function(e){ return vis(e) && e.children.length === 0 && RX_ART.test(txt(e)); });
    var rows = [];
    labs.forEach(function(l){
      var el = rowOfLabel(l);
      var raw = el.innerText || '';
      var m = /(?:артикул|artikel)\s*:?\s*([A-Za-z0-9._\-]+)/i.exec(raw);
      var unitLab = labelEl(RX_UNIT, el), typeLab = labelEl(RX_TYPE, el), qtyLab = labelEl(RX_QTY, el);
      var mhdLab = labelEl(RX_MHD, el), splitLab = labelEl(RX_SPLIT, el), enterLab = labelEl(RX_ENTER, el);
      rows.push({
        el: el, article: m ? m[1] : '',
        qty: qtyLab ? nextAfter(qtyLab, INPUT, el) : null,
        date: mhdLab ? nextAfter(mhdLab, INPUT, el) : null,
        unit: unitLab ? nextAfter(unitLab, 'select', el) : null,
        type: typeLab ? nextAfter(typeLab, 'select', el) : null,
        split: splitLab ? nextAfter(splitLab, 'button,a.btn,[role=button]', el) : null,
        enter: enterLab ? nextAfter(enterLab, 'button,a.btn,[role=button]', el) : null
      });
    });
    return rows;
  }
  function pickOption(sel, rxSrc, letter){
    var opts = [].slice.call(sel.options || []);
    for (var i = 0; i < opts.length; i++) {
      var t = norm(opts[i].text);
      if (!t) continue;
      if (letter) { if (new RegExp('^' + letter.toLowerCase() + '(\\b|$)').test(t)) return opts[i]; }
      else if (rxSrc && new RegExp(rxSrc, 'i').test(t)) return opts[i];
    }
    return null;
  }
  function setSelect(sel, opt){
    window.__wmsAllowFocus = true;
    sel.value = opt.value;
    fire(sel, ['input', 'change']);
    setTimeout(function(){ window.__wmsAllowFocus = false; }, 500);
  }
  // строки задания в порядке форм на сайте: часть A, B, C… (у части A обычно паллет), внутри — по упаковке
  function sortedJobRows(item){
    return item.rows.slice().sort(function(a, b){
      var p = a.part.localeCompare(b.part);
      return p !== 0 ? p : a.pack.toLowerCase().localeCompare(b.pack.toLowerCase());
    });
  }
  function modalInput(){
    var l = all('.modal.show input,.modal.in input,[role=dialog] input,.swal2-popup input,.bootbox input').filter(function(e){
      return vis(e) && /^(text|search|number|tel|)$/i.test(e.type || '');
    });
    return l.length ? l[0] : null;
  }
  function modalRoot(){
    var l = all('.modal.show,.modal.in,[role=dialog],.swal2-popup,.bootbox').filter(vis);
    return l.length ? l[0] : null;
  }

  function stepCollect(job, st){
    var rows = collectRows();
    if (!rows.length) {
      if (bump(st, 'noRows') > 25) return { status: 'error', msg: 'Не вижу строки в окне оприходования.' };
      return { status: 'wait', msg: 'Жду окно оприходования…' };
    }
    var warn = [];
    // 1) разделить строки: на каждый артикул нужно столько строк, сколько видов упаковки/частей
    if (!st.s.splitDone) {
      for (var i = 0; i < job.items.length; i++) {
        var it = job.items[i];
        var ex = rows.filter(function(r){ return same(r.article, it.article); });
        if (!ex.length) continue;
        if (ex.length < it.rows.length) {
          if (st.s.lastSplit && Date.now() - st.s.lastSplit < 1500) return { status: 'wait', msg: '' };
          var tries = bump(st, 'sp_' + i);
          if (tries > it.rows.length + 4) return { status: 'error', msg: 'Не удалось разделить строку «' + it.name + '».' };
          if (!ex[0].split) return { status: 'error', msg: 'Не нашёл кнопку «Разделить» у «' + it.name + '».' };
          st.s.lastSplit = Date.now();
          click(ex[0].split);
          return { status: 'acted', msg: 'Разделяю «' + it.name + '» (' + (ex.length + 1) + '/' + it.rows.length + ')…' };
        }
      }
      st.s.splitDone = 1;
    }
    // 2) заполнить строки
    if (!st.s.filled) {
      job.items.forEach(function(it){
        var ex = rows.filter(function(r){ return same(r.article, it.article); });
        if (!ex.length) { warn.push('Артикул ' + it.article + ' не найден в окне оприходования.'); return; }
        var jr = sortedJobRows(it);
        for (var k = 0; k < jr.length && k < ex.length; k++) {
          var r = ex[k], j = jr[k];
          if (r.qty) setValue(r.qty, j.qty); else warn.push('«' + it.name + '»: нет поля «Количество».');
          if (j.expiry) { if (r.date) setValue(r.date, j.expiry); else warn.push('«' + it.name + '»: нет поля срока годности.'); }
          if (r.unit && j.part) { var uo = pickOption(r.unit, null, j.part); if (uo) setSelect(r.unit, uo); }
          if (r.type && j.typeRx) {
            var to = pickOption(r.type, j.typeRx, null);
            if (to) setSelect(r.type, to);
            else {
              var have = [].slice.call(r.type.options || []).map(function(o){ return (o.text || '').replace(/\s+/g, ' ').trim(); }).filter(function(t){ return t && !/^выберите/i.test(t); });
              warn.push('«' + it.name + '»: тип «' + j.pack + '» не найден в списке. На сайте есть: ' + (have.slice(0, 20).join(', ') || 'пусто') + '.');
            }
          }
        }
        if (ex.length > jr.length) warn.push('«' + it.name + '»: на сайте лишних строк: ' + (ex.length - jr.length) + ' — проверьте.');
      });
      st.s.filled = Date.now();
      return { status: 'acted', msg: 'Заполняю срок, количество и тип…', warn: warn };
    }
    if (Date.now() - st.s.filled < 700) return { status: 'wait', msg: '' };
    // 3) проверить, что значения на месте (сайт мог их сбросить)
    if (!st.s.verified) {
      var bad = 0;
      job.items.forEach(function(it){
        var ex = rows.filter(function(r){ return same(r.article, it.article); });
        var jr = sortedJobRows(it);
        for (var k = 0; k < jr.length && k < ex.length; k++) {
          var r = ex[k], j = jr[k];
          if (r.qty && norm(r.qty.value).replace(',', '.') !== norm(j.qty).replace(',', '.')) {
            if ((st.s.reQty || 0) < 2) { setValue(r.qty, j.qty); bad++; }
            else warn.push('«' + it.name + '»: количество на сайте «' + r.qty.value + '», нужно «' + j.qty + '».');
          }
          if (j.expiry && r.date && norm(r.date.value) !== norm(j.expiry)) {
            if ((st.s.reQty || 0) < 2) { setValue(r.date, j.expiry); bad++; }
            else warn.push('«' + it.name + '»: срок годности на сайте «' + r.date.value + '», нужно «' + j.expiry + '».');
          }
        }
      });
      if (bad) { st.s.reQty = (st.s.reQty || 0) + 1; st.s.filled = Date.now(); return { status: 'acted', msg: 'Перепроверяю значения…', warn: warn }; }
      st.s.verified = 1;
      return { status: 'acted', msg: 'Значения проверены.', warn: warn };
    }
    // 4) номера упаковок (имя, отсканированное в приложении)
    var todo = [];
    job.items.forEach(function(it){
      var ex = rows.filter(function(r){ return same(r.article, it.article); });
      var jr = sortedJobRows(it);
      for (var k = 0; k < jr.length && k < ex.length; k++) if (jr[k].packName) todo.push({ row: ex[k], name: jr[k].packName, id: it.article + '#' + k });
    });
    var pn = st.s.pn || 0;
    if (pn < todo.length) {
      var t = todo[pn];
      if (!st.s.pnStage) {
        if (!t.row.enter) { st.s.pn = pn + 1; return { status: 'acted', msg: '', warn: ['Нет кнопки «Ввод» для номера упаковки ' + t.name + ' — введите вручную.'] }; }
        st.s.pnInputs = all('input', t.row.el).length;
        st.s.pnStage = 1; st.s.pnAt = Date.now();
        click(t.row.enter);
        return { status: 'acted', msg: 'Ввожу номер упаковки ' + t.name + '…' };
      }
      if (st.s.pnStage === 1) {
        var mi = modalInput();
        var inl = null;
        if (!mi) { var ins = all('input', t.row.el).filter(function(e){ return vis(e) && !e.disabled; }); if (ins.length > st.s.pnInputs) inl = ins[ins.length - 1]; }
        var target = mi || inl;
        if (target) {
          setValue(target, t.name);
          try { target.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
          try { target.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
          var mr = modalRoot();
          if (mr) {
            var ok = findBtn(/^(ok|ввод|применить|готово|да|übernehmen|bestätigen|speichern|ja)$/, mr);
            if (ok) click(ok);
          }
          st.s.pnStage = 2; st.s.pnAt = Date.now();
          return { status: 'acted', msg: 'Подтверждаю номер упаковки…' };
        }
        if (Date.now() - st.s.pnAt > 4000) {
          st.s.pn = pn + 1; st.s.pnStage = 0;
          return { status: 'acted', msg: '', warn: ['Поле для номера упаковки ' + t.name + ' не открылось — введите вручную.'] };
        }
        return { status: 'wait', msg: '' };
      }
      if (st.s.pnStage === 2) {
        if (Date.now() - st.s.pnAt < 900) return { status: 'wait', msg: '' };
        var w3 = [];
        if (modalRoot()) {
          var ok2 = findBtn(/^(ok|закрыть|готово|schließen)$/, modalRoot());
          if (ok2) click(ok2);
        }
        if (txt(t.row.el).indexOf(norm(t.name)) < 0) w3.push('Номер упаковки ' + t.name + ' не появился в строке — проверьте.');
        st.s.pn = pn + 1; st.s.pnStage = 0;
        return { status: 'acted', msg: '', warn: w3 };
      }
    }
    // 5) обработать
    if (modalRoot()) return { status: 'wait', msg: 'Жду закрытия окна…' };
    if (!st.s.clicked) {
      var pb = findBtn(RX_PROCESS);
      if (!pb) return { status: 'wait', msg: 'Жду кнопку «Обработать»…' };
      st.s.clicked = Date.now();
      click(pb);
      return { status: 'acted', msg: 'Нажимаю «Обработать»' };
    }
    if (Date.now() - st.s.clicked > 15000) return { status: 'error', msg: 'После «Обработать» страница прихода не открылась. ' + alertText() };
    return { status: 'wait', msg: 'Жду страницу прихода товара…' };
  }

  // ---------- шаг 4: «Приход товара», кнопка «Провести» ----------
  function stepGoodsIn(){
    var b = findBtn(RX_BOOK);
    if (b) { try { b.scrollIntoView({ block: 'center' }); } catch (x) {} }
    return { status: 'done', msg: 'Готово. Проверьте и нажмите «Провести» сами.' };
  }


  // при ошибке: показать место, где остановились (окно с сообщением или кнопку текущего шага), с красной рамкой
  window.__cgAutoFocus = function(phase){
    try {
      var el = null;
      var al = all('.alert-danger,.alert-warning,.toast,[role=alert],.modal.show,.modal.in,[role=dialog],.swal2-popup,.bootbox,.invalid-feedback,.text-danger').filter(vis);
      if (al.length) el = al[0];
      if (!el) {
        var rx = { order: RX_ADD_NOTE_POS, addnote: RX_SUBMIT_NOTE, note: RX_MANUAL_POS, collect: RX_PROCESS, goodsin: RX_BOOK }[phase];
        if (rx) el = findBtn(rx);
      }
      if (!el) return 'none';
      el.scrollIntoView({ block: 'center' });
      el.style.outline = '3px solid #d32f2f';
      el.style.outlineOffset = '2px';
      setTimeout(function(){ try { el.style.outline = ''; el.style.outlineOffset = ''; } catch (x) {} }, 15000);
      return 'ok';
    } catch (x) { return 'err'; }
  };

  // ---------- зонд даты: один раз открыть форму накладной, прочитать «Дата поставки» и закрыть форму ----------
  // Накладная НЕ создаётся: кнопку «Добавить товарную накладную» зонд не нажимает, форма закрывается кнопкой «Отмена».
  window.__cgProbeTick = function(jobJson, stJson){
    var res;
    var st = { phase: 'order', s: {} };
    try { st = JSON.parse(stJson) || st; if (!st.s) st.s = {}; } catch (x) {}
    try {
      var job = JSON.parse(jobJson);
      var k = kind();
      if (k === 'addnote') {
        var el = inputByLabel(RX_L_DATE);
        var v = el ? String(el.value || '').trim() : '';
        if (!v) {
          if (bump(st, 'noDate') > 10) res = { status: 'error', msg: 'Поле даты на форме накладной не найдено.' };
          else res = { status: 'wait', msg: '' };
        } else {
          var cancel = findBtn(/^отмена$|^abbrechen$/);
          if (cancel) click(cancel);
          res = { status: 'done', date: v, msg: 'Дата на сайте: ' + v };
        }
      } else if (k === 'order' || k === 'orders' || k === 'other') {
        res = stepOrder(job, st, k);
      } else {
        res = { status: 'error', msg: 'Неожиданная страница: ' + k };
      }
    } catch (e) {
      res = { status: 'error', msg: 'Сбой скрипта: ' + (e && e.message ? e.message : e) };
    }
    res.st = st;
    return JSON.stringify(res);
  };


  // ---------- открыть заказ / накладную по номеру (для окон «Заказы» и «Накладные» приложения) ----------
  // Kotlin зовёт раз в ~0,5 с: window.__cgOpenDocTick(номер, 'orders'|'notes', stJson). Ничего, кроме открытия документа, не делает.
  window.__cgOpenDocTick = function(num, which, stJson){
    var st = { s: {} };
    try { st = JSON.parse(stJson) || st; if (!st.s) st.s = {}; } catch (x) {}
    var res;
    try {
      var k = kind();
      var want = which === 'orders' ? 'order' : 'note';
      var onNum = bodyText().indexOf(norm(num)) >= 0;
      var listRx = which === 'orders' ? /^(заказы|bestellungen)$/ : /^(накладные|lieferscheine)$/;
      if (k === want && onNum) {
        res = { status: 'ready', msg: '' };
      } else if (k === 'addnote' || k === 'collect' || k === 'goodsin') {
        res = { status: 'otherform', msg: 'На сайте открыта другая форма.' };
      } else if ((k === 'other' || k === 'orders') && listRx.test(title()) && searchInput()) {
        var link = orderLink(num);
        if (link) { click(link); st.s.opened = Date.now(); res = { status: 'acted', msg: 'Открываю ' + num }; }
        else {
          var si = searchInput();
          if (!st.s.searched) {
            st.s.searched = Date.now();
            setValue(si, num);
            fire(si, ['keydown', 'keypress', 'keyup']);
            try { si.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
            try { si.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (x) {}
            res = { status: 'acted', msg: 'Ищу ' + num + '…' };
          } else if (Date.now() - st.s.searched > 12000) {
            res = { status: 'error', msg: 'Документ ' + num + ' не найден в списке на сайте.' };
          } else res = { status: 'wait', msg: 'Жду результат поиска…' };
        }
      } else if (st.s.opened && Date.now() - st.s.opened < 10000) {
        res = { status: 'wait', msg: 'Жду страницу…' };
      } else if (k === 'other' && onNum && !st.s.tabbed) {
        // документ открыт, но блок «Позиции» свёрнут
        var tabEl = all('a,button,div,span,h4,h5,h6,[role=button]').filter(function(e){
          return vis(e) && e.children.length <= 3 && /^(позиции|positionen)$/.test(txt(e));
        })[0];
        st.s.tabbed = Date.now();
        if (tabEl) { try { tabEl.click(); } catch (x) {} res = { status: 'acted', msg: 'Открываю позиции…' }; }
        else res = { status: 'need_menu', msg: '' };
      } else if (st.s.tabbed && Date.now() - st.s.tabbed < 3000) {
        res = { status: 'wait', msg: 'Жду позиции…' };
      } else {
        res = { status: 'need_menu', msg: 'Открываю список…' };
      }
    } catch (e) {
      res = { status: 'error', msg: 'Сбой скрипта: ' + (e && e.message ? e.message : e) };
    }
    // для диагностики: какой тип страницы и заголовок видит скрипт
    try { res.dbg = kind() + ' | ' + String(title() || '').slice(0, 40); } catch (x) {}
    res.st = st;
    return JSON.stringify(res);
  };

  // ---------- создание накладной из окна «Заказы» (этап 2) ----------
  // основная часть кнопки, не стрелка выпадающего списка
  function findMainBtn(rx){
    var b = buttons(), first = null;
    for (var i = 0; i < b.length; i++) {
      if (!rx.test(txt(b[i]))) continue;
      var cl = (b[i].className || '') + '';
      if (!/dropdown-toggle/.test(cl)) return b[i];
      if (!first) first = b[i];
    }
    return first;
  }
  function openMenuVisible(){
    return all('.dropdown-menu.show,.dropdown-menu.open,.open>.dropdown-menu').filter(vis).length > 0;
  }
  // Kotlin зовёт раз в ~0,6 с. job: {order, number, mode, go, count, items, waybill, truck, date}. Кнопку «Провести» не трогает.
  // mode 'form' (окно «Заказы»): open (проверки, нажать «Добавить накладную … (поз.)») → hold (форма открыта, номер прочитан,
  //   ждём мини-окно: пока job.go не true, отвечаем status 'form') → fill (вписать поля, перечитать) → submit → select → done.
  // mode 'manual' (окно «Накладные»): сразу select (снять выбор, отметить запомненные товары, «Ручное оприходование (поз.)»).
  window.__cgNoteTick = function(jobJson, stJson){
    var st = { s: {} };
    try { st = JSON.parse(stJson) || st; if (!st.s) st.s = {}; } catch (x) {}
    var S = st.s, res;
    try {
      var job = JSON.parse(jobJson);
      var k = kind();
      var now = Date.now();
      if (!S.stage) {
        if (job.mode === 'manual' || job.mode === 'next') { S.stage = 'select'; S.at = now; S.number = job.number || ''; }
        else S.stage = 'open';
      }

      if (S.stage === 'open') {
        if (!S.clicked) {
          if (k === 'addnote') {
            res = { status: 'error', msg: 'На сайте уже открыта форма накладной. Закройте её кнопкой «Отмена» и повторите.' };
          } else if (k !== 'order' || bodyText().indexOf(norm(job.order)) < 0) {
            if (bump(st, 'wrong') > 6) res = { status: 'error', msg: 'На сайте открыт не заказ ' + job.order + ' (или нет кнопки «Добавить накладную … (поз.)»). Откройте заказ на сайте и повторите.' };
            else res = { status: 'wait', msg: '' };
          } else {
            var sc = selectedCount();
            if (sc === null) {
              res = { status: 'error', msg: 'Не вижу на сайте число отмеченных позиций. Накладная не создана. Проверьте отметки на вкладке «Сайт».' };
            } else if (sc < job.count) {
              res = { status: 'error', msg: 'На сайте отмечено позиций: ' + sc + ', а в приложении товаров: ' + job.count + '. Накладная не создана. Проверьте отметки на вкладке «Сайт» и отсканируйте нужное снова.' };
            } else {
              var mb = findMainBtn(RX_ADD_NOTE_POS);
              if (!mb) {
                if (bump(st, 'nobtn') > 8) res = { status: 'error', msg: 'Не нашёл кнопку «Добавить накладную … (поз.)» на странице заказа.' };
                else res = { status: 'wait', msg: '' };
              } else {
                S.clicked = now; S.selected = sc;
                click(mb);
                res = { status: 'acted', msg: 'Открываю форму накладной…', warn: sc > job.count ? ['На сайте отмечено позиций: ' + sc + ', а в приложении товаров: ' + job.count + '. Лишние позиции тоже попадут в накладную.'] : [] };
              }
            }
          }
        } else if (k === 'addnote') {
          S.stage = 'hold'; S.at = now;
        } else if (now - S.clicked > 12000) {
          res = { status: 'error', msg: 'Форма накладной не открылась.' + (openMenuVisible() ? ' Открылся выпадающий список (нажалась стрелка).' : '') + ' ' + alertText() };
        } else {
          res = { status: 'wait', msg: '' };
        }
      }

      // форма открыта: читаем предложенный номер (не меняем) и ждём, пока пользователь заполнит мини-окно приложения
      if (!res && S.stage === 'hold') {
        if (k !== 'addnote') {
          res = (now - S.at > 8000) ? { status: 'error', msg: 'Форма накладной пропала со страницы.' } : { status: 'wait', msg: '' };
        } else {
          var numH = inputByLabel(RX_L_NUM);
          var nvH = numH ? String(numH.value || '').trim() : '';
          if (!S.number) {
            if (!nvH) {
              if (bump(st, 'nonumh') > 14) res = { status: 'error', msg: 'Сайт не подставил номер накладной. Форма закрыта, накладная не создана.' };
              else res = { status: 'wait', msg: '' };
            } else if (norm(nvH).indexOf(norm(job.order)) !== 0) {
              res = { status: 'error', msg: 'Номер на форме («' + nvH + '») не начинается с номера заказа ' + job.order + '. Накладная не создана.' };
            } else S.number = nvH;
          }
          if (!res) {
            if (job.go) { S.stage = 'fill'; S.at = now; }
            else res = { status: 'form', msg: '' };
          }
        }
      }

      if (!res && S.stage === 'fill') {
        if (k !== 'addnote') {
          res = (now - S.at > 8000) ? { status: 'error', msg: 'Форма накладной пропала со страницы.' } : { status: 'wait', msg: '' };
        } else {
          var numEl = inputByLabel(RX_L_NUM);
          var extEl = inputByLabel(RX_L_EXT);
          var truckEl = inputByLabel(RX_L_TRUCK);
          var dateEl = inputByLabel(RX_L_DATE);
          if (!numEl || !extEl || !truckEl || !dateEl) {
            if (bump(st, 'nofields') > 12) {
              var miss = [];
              if (!numEl) miss.push('Номер'); if (!extEl) miss.push('Внеш. номер'); if (!truckEl) miss.push('Госномер грузовика'); if (!dateEl) miss.push('Дата поставки');
              res = { status: 'error', msg: 'На форме не найдены поля: ' + miss.join(', ') + '. Ничего не вписано.' };
            } else res = { status: 'wait', msg: '' };
          } else if ([numEl, extEl, truckEl, dateEl].some(function(e, i, a){ return a.indexOf(e) !== i; })) {
            res = { status: 'error', msg: 'Поля формы определились неоднозначно. Ничего не вписано.' };
          } else if (/barcode|штрих/i.test((dateEl.name || '') + ' ' + (dateEl.id || '') + ' ' + (dateEl.placeholder || ''))) {
            res = { status: 'error', msg: 'Поле даты похоже на поле штрихкода. Ничего не вписано.' };
          } else {
            if (!S.number) {
              var nv = String(numEl.value || '').trim();
              if (!nv) { res = { status: 'wait', msg: '' }; if (bump(st, 'nonum') > 12) res = { status: 'error', msg: 'Сайт не подставил номер накладной. Ничего не вписано.' }; }
              else if (norm(nv).indexOf(norm(job.order)) !== 0) res = { status: 'error', msg: 'Номер на форме («' + nv + '») не начинается с номера заказа ' + job.order + '. Ничего не вписано.' };
              else S.number = nv;
            }
            if (!res) {
              if (!S.filled) {
                if (job.waybill) setValue(extEl, job.waybill);
                if (job.truck) setValue(truckEl, job.truck);
                if (job.date) setValue(dateEl, job.date);
                S.filled = now;
                res = { status: 'acted', msg: 'Заполняю данные…' };
              } else if (now - S.filled < 600) {
                res = { status: 'wait', msg: '' };
              } else {
                // перечитать: номер не изменился, остальные значения приняты
                var bad = [];
                if (norm(numEl.value) !== norm(S.number)) bad.push('номер накладной изменился на «' + numEl.value + '»');
                if (job.waybill && norm(extEl.value) !== norm(job.waybill)) bad.push({ el: extEl, v: job.waybill, n: 'Накладная' });
                if (job.truck && norm(truckEl.value) !== norm(job.truck)) bad.push({ el: truckEl, v: job.truck, n: 'Номер грузовика' });
                if (job.date && norm(dateEl.value) !== norm(job.date)) bad.push({ el: dateEl, v: job.date, n: 'Дата приёма' });
                if (!bad.length) { S.stage = 'submit'; S.at = now; }
                else if (typeof bad[0] === 'string') res = { status: 'error', msg: 'Номер накладной на сайте изменился (был «' + S.number + '», стал «' + numEl.value + '»). Накладная не создана.' };
                else if ((S.refill || 0) < 2) {
                  S.refill = (S.refill || 0) + 1;
                  bad.forEach(function(b){ setValue(b.el, b.v); });
                  S.filled = now;
                  res = { status: 'acted', msg: 'Проверяю данные…' };
                } else {
                  res = { status: 'error', msg: 'Сайт не принял значения: ' + bad.map(function(b){ return b.n + ' — на сайте «' + b.el.value + '», нужно «' + b.v + '»'; }).join('; ') + '. Накладная не создана.' };
                }
              }
            }
          }
        }
      }

      if (!res && S.stage === 'submit') {
        if (!S.sub) {
          var sb = findBtn(RX_SUBMIT_NOTE);
          if (!sb) {
            if (bump(st, 'nosub') > 10) res = { status: 'error', msg: 'Не нашёл кнопку «Добавить накладную» на форме.' };
            else res = { status: 'wait', msg: '' };
          } else {
            S.sub = now;
            click(sb);
            res = { status: 'acted', msg: 'Создаю накладную…' };
          }
        } else {
          var onNum = bodyText().indexOf(norm(S.number)) >= 0;
          var t = title();
          if (k !== 'addnote' && onNum && (k === 'note' || k === 'other' || /^(накладная|lieferschein|накладные|lieferscheine)$/.test(t))) {
            S.created = now; S.stage = 'select'; S.sel = null; S.at = now;
            res = { status: 'acted', msg: 'Накладная ' + S.number + ' создана. Отмечаю товары…' };
          } else if (k === 'addnote' && now - S.sub > 3000 && alertText()) {
            res = { status: 'error', msg: 'Сайт не создал накладную: ' + alertText() };
          } else if (now - S.sub > 25000) {
            res = { status: 'error', msg: 'Страница накладной ' + S.number + ' не открылась за 25 секунд. ' + alertText() };
          } else {
            res = { status: 'wait', msg: '' };
          }
        }
      }
      // этап 3: страница накладной — снять старый выбор, отметить только запомненные товары по артикулу, «Ручное оприходование (поз.)»
      if (!res && S.stage === 'select') {
        if (k === 'collect') {
          res = { status: 'done', msg: 'Накладная ' + S.number + ' создана, товары отмечены, открыто окно оприходования.' };
        } else if (S.clicked2) {
          res = (now - S.clicked2 > 12000)
            ? { status: 'error', msg: 'Окно оприходования не открылось. ' + (openMenuVisible() ? 'Открылся выпадающий список (нажалась стрелка). ' : '') + alertText() }
            : { status: 'wait', msg: '' };
        } else if (job.mode === 'next') {
          // «Далее»: как человек — нажать «Ручное оприходование (поз.)» с тем, что уже отмечено на сайте
          if (k !== 'note') {
            res = (now - S.at > 15000) ? { status: 'error', msg: 'На сайте не открыта страница накладной. Ничего не нажато.' } : { status: 'wait', msg: '' };
          } else if (!selectedCount() && !st.s.sel && !job.items.length) {
            res = { status: 'error', msg: 'Не выбрана позиция. Отметьте позицию галочкой (в приложении или на сайте) или отсканируйте штрихкод товара из этой накладной и нажмите «Далее».' };
          } else if (st.s.sel || !selectedCount()) {
            // на сайте ничего не отмечено: отмечаем только то, что выбрано/отсканировано в приложении (по артикулу)
            var rn = selectPositions(job, st);
            if (rn.state === 'error') res = { status: 'error', msg: rn.msg };
            else if (rn.state === 'wait') res = { status: 'wait', msg: rn.msg };
            else if (rn.state === 'acted') res = { status: 'acted', msg: rn.msg, warn: rn.warn };
            else if (rn.warn && rn.warn.length) res = { status: 'error', msg: rn.warn.join(' ') + ' Отметьте нужное вручную.' };
            else {
              var mbm = findMainBtn(RX_MANUAL_POS);
              if (!mbm) res = (bump(st, 'nomanual') > 10) ? { status: 'error', msg: 'Не нашёл кнопку «Ручное оприходование (поз.)».' } : { status: 'wait', msg: '' };
              else { S.clicked2 = now; click(mbm); res = { status: 'acted', msg: 'Открываю окно оприходования…' }; }
            }
          } else {
            var mbn = findMainBtn(RX_MANUAL_POS);
            if (!mbn) res = (bump(st, 'nomanual') > 10) ? { status: 'error', msg: 'Не нашёл кнопку «Ручное оприходование (поз.)».' } : { status: 'wait', msg: '' };
            else { S.clicked2 = now; click(mbn); res = { status: 'acted', msg: 'Открываю окно оприходования…' }; }
          }
        } else if (job.items.some(function(i){ return !i.article; })) {
          res = { status: 'error', msg: 'У части товаров неизвестен артикул, автоматически отметить их нельзя.' };
        } else if (job.mode === 'manual' && k !== 'note') {
          res = (now - S.at > 15000) ? { status: 'error', msg: 'На сайте не открыта страница накладной. Ничего не нажато.' } : { status: 'wait', msg: '' };
        } else if (job.mode !== 'manual' && bodyText().indexOf(norm(S.number)) < 0) {
          res = (now - S.at > 15000) ? { status: 'error', msg: 'На сайте открыта не накладная ' + S.number + '.' } : { status: 'wait', msg: '' };
        } else if (job.mode === 'manual' && !job.items.length && !selectedCount()) {
          res = { status: 'error', msg: 'Запомненных товаров нет, и на сайте ничего не отмечено. Отметьте позиции на сайте или отсканируйте товары.' };
        } else {
          var r3 = (job.mode === 'manual' && !job.items.length) ? { state: 'ready', warn: [] } : selectPositions(job, st);
          if (r3.state === 'error') res = { status: 'error', msg: r3.msg };
          else if (r3.state === 'wait') res = { status: 'wait', msg: r3.msg };
          else if (r3.state === 'acted') res = { status: 'acted', msg: r3.msg, warn: r3.warn };
          else if (r3.warn && r3.warn.length) res = { status: 'error', msg: r3.warn.join(' ') + ' Отметьте нужное вручную.' };
          else {
            var mb3 = findMainBtn(RX_MANUAL_POS);
            if (!mb3) res = (bump(st, 'nomanual') > 10) ? { status: 'error', msg: 'Не нашёл кнопку «Ручное оприходование (поз.)».' } : { status: 'wait', msg: '' };
            else { S.clicked2 = now; click(mb3); res = { status: 'acted', msg: 'Открываю окно оприходования…' }; }
          }
        }
      }
      if (!res) res = { status: 'wait', msg: '' };
    } catch (e) {
      res = { status: 'error', msg: 'Сбой скрипта: ' + (e && e.message ? e.message : e) };
    }
    try { res.dbg = kind() + ' | ' + String(title() || '').slice(0, 40) + ' | номер на странице: ' + (S.number ? (bodyText().indexOf(norm(S.number)) >= 0 ? 'да' : 'нет') : '?'); } catch (x) {}
    res.st = st;
    res.created = !!S.created;
    res.phase = S.stage || 'open';
    res.number = S.number || '';
    res.selected = selectedCount();
    res.submitted = !!S.sub;
    return JSON.stringify(res);
  };

  // закрыть форму накладной кнопкой «Отмена» (если накладная ещё не отправлялась)
  window.__cgNoteAbort = function(){
    try {
      if (kind() !== 'addnote') return 'none';
      var c = findBtn(/^отмена$|^abbrechen$/);
      if (c) { click(c); return 'ok'; }
    } catch (x) {}
    return 'none';
  };

  // ---------- вход ----------
  window.__cgAutoTick = function(jobJson, stJson){
    var res;
    var st = { phase: 'order', s: {} };
    try { st = JSON.parse(stJson) || st; if (!st.s) st.s = {}; } catch (x) {}
    try {
      var job = JSON.parse(jobJson);
      var k = kind();
      var ki = ORDER.indexOf(k), pi = ORDER.indexOf(st.phase);
      if (ki > pi) { st.phase = k; st.s = {}; pi = ki; }
      if (st.phase === 'order') res = stepOrder(job, st, k);
      else if (k !== st.phase) res = { status: 'wait', msg: 'Жду страницу…' };
      else if (st.phase === 'addnote') res = stepAddNote(job, st);
      else if (st.phase === 'note') res = stepNote(job, st);
      else if (st.phase === 'collect') {
        // по умолчанию автоматика приводит человека в окно «Vereinnahmung» (Ladeeinheit, Typ) и останавливается:
        // дальше человек выбирает EURO / Karton и жмёт «Verarbeiten» сам. Старое заполнение — только при job.fill === true
        if (job.fill === true) res = stepCollect(job, st);
        else res = { status: 'done', msg: 'Окно «Vereinnahmung» открыто. Выберите Ladeeinheit и Typ (EURO / Karton), срок годности и нажмите «Verarbeiten» сами.' };
      }
      else res = stepGoodsIn();
    } catch (e) {
      res = { status: 'error', msg: 'Сбой скрипта: ' + (e && e.message ? e.message : e) };
    }
    res.st = st;
    res.kind = (function(){ try { return kind(); } catch (x) { return '?'; } })();
    return JSON.stringify(res);
  };
})();
