/* Fatwa page se sirf fatwa ka matn nikalta hai (menu aur "متعلقہ فتاویٰ" ke baghair). */
(function () {
  var h1 = document.querySelector('h1');
  if (!h1 || !h1.innerText.trim()) return '';
  var title = h1.innerText.trim();

  var end = null;
  var heads = document.querySelectorAll('h2,h3,h4,h5,h6');
  for (var i = 0; i < heads.length; i++) {
    var after = h1.compareDocumentPosition(heads[i]) & Node.DOCUMENT_POSITION_FOLLOWING;
    if (after && /متعلقہ|related/i.test(heads[i].textContent)) { end = heads[i]; break; }
  }

  var range = document.createRange();
  range.setStartAfter(h1);
  if (end) range.setEndBefore(end);
  else range.setEndAfter(document.body.lastChild);

  var box = document.createElement('div');
  box.appendChild(range.cloneContents());
  Array.prototype.forEach.call(
    box.querySelectorAll('script,style,noscript,nav,footer,header,aside,form,button,iframe,.modal'),
    function (el) { el.remove(); });
  box.style.cssText = 'position:absolute;left:0;top:0;width:360px;';
  document.body.appendChild(box);
  var text = box.innerText;
  box.remove();

  /* Fatwe ke aakhir ke baad "شیئر / ڈاؤن لوڈ" wali lines hata do */
  var lines = text.split('\n').map(function (l) { return l.replace(/[ \t]+/g, ' ').trim(); });
  var junk = /^(شیئر|ڈاؤن لوڈ|share|download)$/i;
  var dateAt = -1;
  lines.forEach(function (l, n) { if (/تاریخ اجرا|تاریخ اجاء|date of issu/i.test(l)) dateAt = n; });
  if (dateAt >= 0) {
    for (var k = dateAt + 1; k < lines.length; k++) {
      if (junk.test(lines[k])) { lines = lines.slice(0, k); break; }
    }
  }
  var body = lines.filter(function (l) { return !junk.test(l); })
    .join('\n').replace(/\n{3,}/g, '\n\n').trim();
  if (body.length < 20) return '';
  return JSON.stringify({ title: title, body: body });
})();
