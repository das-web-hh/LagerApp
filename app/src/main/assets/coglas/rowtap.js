/*
 * Список заказов: нажатие по свободному месту строки (между горизонтальными линиями) открывает заказ EB этой строки.
 * Ссылки, кнопки, стрелки, галочки и всё нажимаемое работают как обычно.
 */
(function(){
  if (window.__cgRowTap) return;
  window.__cgRowTap = true;
  var OWN = 'a,button,input,select,textarea,label,summary,[role=button],[role=checkbox],[role=tab],[role=menuitem],[onclick],[ng-click],.btn,.dropdown-menu,.modal,[role=dialog],nav,.navbar,.topbar';
  var EB = /^EB\d{7}(-\d{2})?$/i;
  function txt(e){ return String(e.textContent || '').replace(/[\u00AD\u200B\u00A0]/g, ' ').trim(); }
  function numbers(box){
    return [].slice.call(box.querySelectorAll('a,span,b,strong,div,td')).filter(function(e){ return !e.children.length && EB.test(txt(e)); });
  }
  // значок-кнопка без тега ссылки: у него курсор «рука», а у самой строки нет
  function pointer(e){ try { return getComputedStyle(e).cursor === 'pointer'; } catch (x) { return false; } }
  document.addEventListener('click', function(ev){
    try {
      var t = ev.target;
      if (ev.defaultPrevented || !t || !t.closest || t.closest(OWN)) return;
      if (String(window.getSelection && window.getSelection() || '')) return;
      for (var row = t; row && row !== document.body; row = row.parentElement) {
        var n = numbers(row);
        if (n.length > 1) return;           // это уже весь список, а не одна строка
        if (!n.length) continue;
        // только строка списка: в ней есть «N Positionen»; на странице самого заказа ничего не нажимаем
        if (!/\d+\s*(Positionen|Position|позиц)/i.test(txt(row))) continue;
        if (/Ergebnis|результат/i.test(txt(row))) return;
        if (pointer(t) && !pointer(row)) return;
        (n[0].closest('a,button,[ng-click]') || n[0]).click();
        return;
      }
    } catch (x) {}
  });
})();
