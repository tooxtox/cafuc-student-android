const fs = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const js = fs.readFileSync(__dirname + '/../app/src/main/assets/portal.js', 'utf8');
const portal = 'https://portal-cafuc-edu-cn-s.vpn.cafuc.edu.cn:8118/#/index4';

function harness() {
  const links = [], centers = [];
  let hit = null;
  const document = {
    location: { href: portal },
    defaultView: {
      getComputedStyle: el => ({ visibility: el.visibility || 'visible', opacity: '1' })
    },
    querySelectorAll: sel => {
      if (sel === 'a[href]') return links;
      if (sel === 'iframe') return [];
      if (sel === 'a,button,span,div,p,li,[role=button]') return links.concat(centers);
      throw new Error('unexpected selector ' + sel);
    },
    elementFromPoint: () => hit
  };
  function node(text, x, y, extra) {
    const el = {
      textContent: text, innerText: text, visibility: 'visible',
      parentElement: null, ownerDocument: document,
      contains: n => n === el, click() { el.clicks++; },
      scrollIntoView() {}, getBoundingClientRect: () => ({ left: x, top: y, width: 20, height: 20 }),
      closest: () => null, getAttribute: () => null,
      clicks: 0, ...extra
    };
    return el;
  }
  function addLink(route, text, x = 100, y = 100, rowText = '教务系统 进入') {
    const link = node(text, x, y, { getAttribute: n => n === 'href' ? route : null });
    const row = node(rowText, 0, 0);
    row.querySelectorAll = sel => sel === 'a[href]' ? [link] : [];
    link.parentElement = row;
    links.push(link); return link;
  }
  function addCenter(text, x = 50, y = 200) {
    const el = node(text, x, y);
    centers.push(el); return el;
  }
  function call(allowCenter, attempt) {
    return vm.runInNewContext(js + `(${allowCenter},${attempt})`, {
      window: { visualViewport: { width: 400, height: 800, offsetLeft: 0, offsetTop: 0 } },
      innerWidth: 400, innerHeight: 800, URL, document
    });
  }
  return { document, links, centers, addLink, addCenter, call, setHit: h => { hit = h; } };
}

{
  const h = harness();
  const center = h.addCenter('应用中心');
  assert.equal(h.call(false, 1), null);
  h.setHit(center);
  assert.equal(h.call(true, 1).kind, 'center');
}
{
  const h = harness();
  const link = h.addLink('https://jwpt-cafuc-edu-cn.vpn.cafuc.edu.cn:8118/sso/jznewsixlogin', '进入');
  h.setHit(link);
  const hit = h.call(true, 1);
  assert.equal(hit.kind, 'app');
  assert.equal(hit.x, 110 / 400);
  assert.equal(hit.y, 110 / 800);
  assert.equal(link.clicks, 0);
  assert.equal(h.call(false, 3).kind, 'js');
  assert.equal(link.clicks, 1);
}
{
  const h = harness();
  h.addLink('/other/page', '进入');
  h.setHit(null);
  assert.equal(h.call(false, 1), null);
}
{
  const h = harness();
  h.addLink('https://jwpt-cafuc-edu-cn.vpn.cafuc.edu.cn:8118/sso/jznewsixlogin', '进入');
  h.setHit(null);
  assert.equal(h.call(false, 1), null);
}
{
  const h = harness();
  // 旧代码写错的 -s 域名不能命中。
  h.addLink('https://jwpt-cafuc-edu-cn-s.vpn.cafuc.edu.cn:8118/sso/jznewsixlogin', '进入');
  assert.equal(h.call(false, 1), null);
}
console.log('portal entry-link tests passed');
