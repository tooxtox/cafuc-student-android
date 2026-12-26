(function (allowCenter, attempt) {
  const normalize = s => (s || '').replace(/\s+/g, '');
  const centerLabels = ['教学应用', '应用中心', '全部应用', '应用'];
  function visible(el, win) {
    const style = win.getComputedStyle(el);
    const rect = el.getBoundingClientRect();
    return rect.width > 0 && rect.height > 0 && style.visibility === 'visible' &&
      +style.opacity !== 0 && !el.closest('[disabled],[aria-hidden=true]');
  }
  function isSso(link, doc) {
    try {
      const raw = link.getAttribute('href') || '';
      if (!raw || /^javascript:/i.test(raw)) return false;
      const u = new URL(raw, doc.location.href);
      const validJwptHost = /^jwpt-cafuc-edu-cn(?:\.|$)/i.test(u.hostname) ||
        u.hostname.toLowerCase() === 'jwpt.cafuc.edu.cn';
      return /^https?:$/i.test(u.protocol) && validJwptHost &&
        /\/sso\/jznewsixlogin\/?$/i.test(u.pathname);
    } catch (_) { return false; }
  }
  function nearestScore(link, doc, win) {
    let score = 0;
    const text = normalize(link.innerText || link.textContent);
    if (text === '进入') score += 100;
    else if (text.includes('进入')) score += 50;
    let p = link.parentElement, depth = 1;
    while (p && depth <= 8) {
      const t = normalize(p.innerText || p.textContent);
      if (t.includes('教务系统') && t.length <= 160) {
        score += 160 - depth * 10;
        break;
      }
      p = p.parentElement; depth++;
    }
    if ((link.getAttribute('target') || '').toLowerCase() === '_blank') score += 5;
    return score;
  }
  function scan(doc, frames) {
    const win = doc.defaultView;
    const links = [];
    for (const link of doc.querySelectorAll('a[href]')) {
      if (!visible(link, win) || !isSso(link, doc)) continue;
      links.push({link, score: nearestScore(link, doc, win)});
    }
    if (links.length) {
      links.sort((a, b) => b.score - a.score);
      // 有多个 /sso/jznewsixlogin 时，优先教务系统同一行、文字为「进入」的链接。
      const pick = links[0];
      if (pick.score > 0) {
        const el = pick.link;
        el.scrollIntoView({block: 'center', inline: 'center', behavior: 'instant'});
        const rect = el.getBoundingClientRect();
        let x = rect.left + rect.width / 2, y = rect.top + rect.height / 2;
        if (!el.contains(el.ownerDocument.elementFromPoint(x, y))) return null;
        for (const f of frames) {
          f.scrollIntoView({block: 'center', inline: 'center', behavior: 'instant'});
          const box = f.getBoundingClientRect();
          x += box.left + f.clientLeft; y += box.top + f.clientTop;
          if (f.ownerDocument.elementFromPoint(x, y) !== f) return null;
        }
        if (attempt === 3) { el.click(); return {kind: 'js'}; }
        const v = window.visualViewport;
        return {
          kind: 'app',
          x: (x - (v ? v.offsetLeft : 0)) / (v ? v.width : innerWidth),
          y: (y - (v ? v.offsetTop : 0)) / (v ? v.height : innerHeight)
        };
      }
    }
    if (!allowCenter) return null;
    for (const el of doc.querySelectorAll('a,button,span,div,p,li,[role=button]')) {
      const text = normalize(el.innerText || el.textContent);
      if (!centerLabels.includes(text) || !visible(el, win)) continue;
      el.scrollIntoView({block: 'center', inline: 'center', behavior: 'instant'});
      const rect = el.getBoundingClientRect();
      let x = rect.left + rect.width / 2, y = rect.top + rect.height / 2;
      if (!el.contains(el.ownerDocument.elementFromPoint(x, y))) continue;
      for (const f of frames) {
        f.scrollIntoView({block: 'center', inline: 'center', behavior: 'instant'});
        const box = f.getBoundingClientRect();
        x += box.left + f.clientLeft; y += box.top + f.clientTop;
        if (f.ownerDocument.elementFromPoint(x, y) !== f) return null;
      }
      if (attempt === 3) { el.click(); return {kind: 'js'}; }
      const v = window.visualViewport;
      return {
        kind: 'center',
        x: (x - (v ? v.offsetLeft : 0)) / (v ? v.width : innerWidth),
        y: (y - (v ? v.offsetTop : 0)) / (v ? v.height : innerHeight)
      };
    }
    return null;
  }
  const result = scan(document, []);
  if (result) return result;
  // 门户可能是同源 iframe；递归查找并保留 iframe 偏移。
  for (const frame of document.querySelectorAll('iframe')) {
    try {
      if (!frame.contentDocument) continue;
      const inner = scan(frame.contentDocument, [frame]);
      if (inner) return inner;
    } catch (_) {}
  }
  return null;
})
