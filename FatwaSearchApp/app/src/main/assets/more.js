/* Page ko neeche scroll karta hai aur "مزید" jaisa button ho to dabata hai. */
(function () {
  window.scrollTo(0, document.body.scrollHeight);
  var nodes = document.querySelectorAll('button, a[href="#"], a:not([href]), [role=button], .page-link[rel=next], a[rel=next]');
  for (var i = 0; i < nodes.length; i++) {
    var el = nodes[i];
    var t = (el.innerText || '').trim();
    if (el.offsetParent && (/^(مزید|مزید دیکھیں|اور دیکھیں|load more|show more|more|next|اگلا|›|»)$/i.test(t) ||
        el.getAttribute('rel') === 'next')) {
      el.click();
      return 'clicked';
    }
  }
  return 'scrolled';
})();
