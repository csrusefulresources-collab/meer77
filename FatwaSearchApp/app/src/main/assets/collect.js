/* Search ke baad page par aane wale fatwa links jama karta hai (sirf fatwaqa.com). */
(function () {
  var pattern = /^https:\/\/(www\.)?fatwaqa\.com\/(ur|en)\/fatawa\/[^\/?#]+\/[^\/?#]+\/?(\?[^#]*)?$/i;
  var generic = /^(وزٹ پیج|وزٹ|visit page|visit|مزید پڑھیں|مزید دیکھیں|read more|پڑھیں)$/i;
  var base = window.__fatwaBaseline || {};
  var out = [], index = {};

  function clean(t) { return (t || '').replace(/\s+/g, ' ').trim(); }
  function fatwaUrl(a) {
    var u = a.href.split('#')[0];
    return pattern.test(u) ? u : null;
  }

  Array.prototype.forEach.call(document.querySelectorAll('a[href]'), function (a) {
    var url = fatwaUrl(a);
    if (!url || base[url]) return;
    if (a.closest('nav, header, footer')) return;

    /* Sab se bara dabba jis mein sirf yahi ek fatwa ho = result card */
    var card = a, p = a.parentElement;
    while (p && p !== document.body) {
      var others = Array.prototype.some.call(p.querySelectorAll('a[href]'), function (x) {
        var u = fatwaUrl(x);
        return u && u !== url;
      });
      if (others || clean(p.innerText).length > 700) break;
      card = p;
      p = p.parentElement;
    }

    var lines = (card.innerText || '').split('\n').map(clean).filter(function (l) {
      return l && !generic.test(l);
    });
    var linkText = clean(a.innerText);
    var title = (linkText && !generic.test(linkText)) ? linkText : '';
    var heading = card.querySelector('h1,h2,h3,h4,h5,h6');
    if (heading && clean(heading.innerText)) title = clean(heading.innerText);
    if (!title) title = lines[0] || decodeURIComponent(url.replace(/\/$/, '').split('/').pop()).replace(/-/g, ' ');
    if (title.length > 220) title = title.slice(0, 220) + '…';
    var snippet = lines.filter(function (l) { return l !== title; }).join(' ');
    if (snippet.length > 400) snippet = snippet.slice(0, 400) + '…';

    if (index[url] === undefined) {
      index[url] = out.length;
      out.push({ url: url, title: title, snippet: snippet });
    } else {
      var old = out[index[url]];
      if (!old.snippet) old.snippet = snippet;
    }
  });
  (window.__fatwaApi || []).forEach(function (item) {
    var url = item.url.split('#')[0];
    if (!pattern.test(url) || base[url] || index[url] !== undefined) return;
    index[url] = out.length;
    out.push({
      url: url,
      title: item.title || decodeURIComponent(url.replace(/\/$/, '').split('/').pop()).replace(/-/g, ' '),
      snippet: item.snippet
    });
  });
  return JSON.stringify(out);
})();
