/* «Новый подсчёт»: снять галочки со строк позиций. «Immer alle auswählen» и другие галочки не трогаются. */
(function(){
  if (window.__cgUncheckRows) return;
  var timer = 0, stop = false;
  document.addEventListener('pointerdown', function(e){ if (e.isTrusted) stop = true; }, true);
  function isRow(cb){
    for (var x = cb.parentElement, k = 0; x && x !== document.body && k < 14; k++, x = x.parentElement) {
      if (x.querySelectorAll('input[type=checkbox]').length > 1) return false;
      if (x.querySelector('a') && /Nr\.?:|№|MHD|Stck/.test(x.textContent || '')) return true;
    }
    return false;
  }
  window.__cgUncheckRows = function(){
    clearInterval(timer); stop = false;
    var t0 = Date.now(), clean = 0;
    function run(){
      var rows = [].filter.call(document.querySelectorAll('input[type=checkbox]'), isRow);
      var on = rows.filter(function(c){ return c.checked && !c.disabled; });
      on.forEach(function(c){ c.click(); });
      clean = rows.length && !on.length ? clean + 1 : 0;
      if (stop || clean >= 4 || Date.now() - t0 > 4000) clearInterval(timer);
    }
    timer = setInterval(run, 300);
    run();
  };
})();
