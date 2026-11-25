/* fatwaqa.com ke AI Search page par sawal likh kar bhejta hai.
   __QUERY__ ko app asal sawal se badal deti hai. */
(function () {
  var query = __QUERY__;

  function visible(el) {
    if (!el) return false;
    var r = el.getBoundingClientRect();
    var s = window.getComputedStyle(el);
    return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none';
  }

  var inputs = Array.prototype.slice.call(document.querySelectorAll(
    'textarea, input:not([type]), input[type=text], input[type=search]'))
    .filter(function (el) { return !el.disabled && !el.readOnly; });
  if (!inputs.length) return 'no-input';

  function score(el) {
    var hint = [el.id, el.name, el.className, el.placeholder, el.getAttribute('aria-label')].join(' ');
    var n = 0;
    if (/ai/i.test(el.id + ' ' + el.name + ' ' + el.className)) n += 2;
    if (/search|query|question|sawal|سوال|تلاش|سرچ/i.test(hint)) n += 4;
    if (visible(el)) n += 8;
    return n;
  }
  inputs.sort(function (a, b) { return score(b) - score(a); });
  var input = inputs[0];

  /* Agar result card mein seedha link na ho, to website ke data jawab se links lo. */
  window.__fatwaApi = [];
  if (!window.__fatwaHooked) {
    window.__fatwaHooked = true;
    var keep = function (text) {
      try { walk(JSON.parse(text), 0); } catch (e) { /* JSON nahi */ }
    };
    var plain = function (v) {
      if (typeof v !== 'string') return '';
      var d = new DOMParser().parseFromString(v, 'text/html');
      return (d.body.textContent || '').replace(/\s+/g, ' ').trim();
    };
    var walk = function (node, depth) {
      if (!node || typeof node !== 'object' || depth > 8) return;
      if (!Array.isArray(node)) {
        var link = null;
        Object.keys(node).forEach(function (k) {
          var v = node[k];
          if (!link && typeof v === 'string' &&
              /^(https:\/\/(www\.)?fatwaqa\.com)?\/?(ur|en)\/fatawa\/[^\/?#\s<>"]+\/[^\/?#\s<>"]+\/?$/i.test(v)) {
            link = new URL(v.replace(/^(?!https:|\/)/, '/'), 'https://www.fatwaqa.com').href;
          }
        });
        if (link) {
          window.__fatwaApi.push({
            url: link,
            title: plain(node.title || node.question || node.name || node.heading).slice(0, 220),
            snippet: plain(node.description || node.excerpt || node.summary || node.answer).slice(0, 400)
          });
        }
      }
      Object.keys(node).forEach(function (k) { walk(node[k], depth + 1); });
    };
    var send = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.send = function () {
      var xhr = this;
      xhr.addEventListener('load', function () {
        if (xhr.responseType === '' || xhr.responseType === 'text') keep(xhr.responseText);
        else if (xhr.responseType === 'json') walk(xhr.response, 0);
      });
      return send.apply(this, arguments);
    };
    if (window.fetch) {
      var original = window.fetch;
      window.fetch = function () {
        return original.apply(this, arguments).then(function (response) {
          response.clone().text().then(keep, function () {});
          return response;
        });
      };
    }
  }

  window.__fatwaBaseline = {};
  Array.prototype.forEach.call(document.querySelectorAll('a[href]'), function (a) {
    window.__fatwaBaseline[a.href.split('#')[0]] = true;
  });

  var proto = input.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  input.focus();
  Object.getOwnPropertyDescriptor(proto, 'value').set.call(input, query);
  ['input', 'change'].forEach(function (t) {
    input.dispatchEvent(new Event(t, { bubbles: true }));
  });

  var selector = 'button, input[type=submit], input[type=button], [role=button], ' +
    '[class*="search-btn"], [class*="searchBtn"], [class*="search_btn"], [id*="searchBtn"], ' +
    '[id*="search-btn"], img[src*="search"]';
  var node = input.parentElement;
  for (var depth = 0; node && node !== document.body && depth < 4; depth++, node = node.parentElement) {
    var found = Array.prototype.slice.call(node.querySelectorAll(selector)).filter(function (el) {
      var label = (el.className + ' ' + el.id + ' ' + (el.innerText || el.value || ''));
      return el !== input && visible(el) && !/close|clear|reset|menu|voice|\bmic\b|بند/i.test(label);
    });
    if (found.length) {
      var best = found.filter(function (el) {
        return /search|submit|تلاش|سرچ/i.test(el.outerHTML.slice(0, 300));
      })[0] || found[0];
      best.click();
      return 'clicked';
    }
  }

  if (input.form) {
    if (input.form.requestSubmit) input.form.requestSubmit(); else input.form.submit();
    return 'submitted';
  }
  ['keydown', 'keypress', 'keyup'].forEach(function (t) {
    input.dispatchEvent(new KeyboardEvent(t, {
      key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true
    }));
  });
  return 'enter';
})();
