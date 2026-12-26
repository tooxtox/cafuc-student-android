window.__cafucFillClassroom = function (filters) {
  var normalize = function (s) { return (s || '').replace(/\s+/g, ''); };
  var report = [];
  var used = [];
  function visible(el) {
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && !el.disabled;
  }
  function labelOf(el) {
    if (el.id) {
      var labels = document.querySelectorAll('label');
      for (var i = 0; i < labels.length; i++) {
        if (labels[i].htmlFor === el.id) return labels[i].innerText || labels[i].textContent || '';
      }
    }
    var box = el.closest('td,li,tr,div,p');
    return box ? (box.innerText || '').replace(/\s+/g, ' ').slice(0, 90) : '';
  }
  function keyOf(el) {
    return [el.id, el.name, el.placeholder, el.getAttribute && el.getAttribute('aria-label'),
      el.title, labelOf(el)].join(' ');
  }
  function setNative(el, value) {
    var proto = Object.getPrototypeOf(el);
    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
    if (desc && desc.set) desc.set.call(el, value); else el.value = value;
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
  }
  function fill(pattern, value, label, options) {
    value = (value || '').trim();
    if (!value) return false;
    options = options || {};
    var all = document.querySelectorAll('input:not([type=hidden]),select,textarea');
    var candidates = [];
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      if (!visible(el) || used.indexOf(el) >= 0) continue;
      var key = keyOf(el);
      if (!pattern.test(key)) continue;
      if (options.date && el.type !== 'date' && !/date|日期|rq/i.test(key)) continue;
      candidates.push(el);
    }
    candidates.sort(function (a, b) {
      var as = a.tagName === 'SELECT' ? 0 : 1, bs = b.tagName === 'SELECT' ? 0 : 1;
      if (options.date) { as = a.type === 'date' ? 0 : 1; bs = b.type === 'date' ? 0 : 1; }
      return as - bs;
    });
    for (var j = 0; j < candidates.length; j++) {
      var el = candidates[j];
      if (el.tagName === 'SELECT') {
        var want = normalize(value);
        var optionsList = Array.from(el.options);
        var hit = optionsList.find(function (o) {
          return normalize(o.value) === want || normalize(o.text) === want;
        }) || optionsList.find(function (o) {
          var t = normalize(o.text) + '|' + normalize(o.value);
          return t.indexOf(want) >= 0;
        });
        if (!hit) continue;
        el.selectedIndex = optionsList.indexOf(hit);
        el.dispatchEvent(new Event('change', { bubbles: true }));
        el.dispatchEvent(new Event('input', { bubbles: true }));
      } else {
        setNative(el, value);
      }
      used.push(el);
      report.push(label + ':已填');
      return true;
    }
    report.push(label + ':未找到');
    return false;
  }
  fill(/rq|date|日期/i, filters.date, '日期', { date: true });
  var startOk = fill(/ksjc|qssj|ksj|start.?j|start.?sec|开始节|起始节/i, filters.start, '开始节', {});
  var endOk = fill(/jsjc|jsj|end.?j|end.?sec|结束节|终止节/i, filters.end, '结束节', {});
  if (!startOk && !endOk) {
    // 只有单个「节次」下拉/输入框时，尝试匹配 "1-2" 或 "1-2节"。
    fill(/jcmc|节次|节数|jc\b/i, filters.start + '-' + filters.end, '节次', {});
  }
  fill(/jxl|jxldm|building|教学楼|楼宇|楼栋|教室楼/i, filters.building, '教学楼', {});
  return report.join('；');
};
