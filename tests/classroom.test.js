const fs = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const js = fs.readFileSync(__dirname + '/../app/src/main/assets/classroom.js', 'utf8');

function field(tag, id, value, options) {
  const el = {
    tagName: tag.toUpperCase(), id, name: id, type: tag === 'input' ? value : '', placeholder: '',
    disabled: false, options: options || [], selectedIndex: -1, dispatchCount: 0,
    getBoundingClientRect: () => ({ width: 100, height: 20 }),
    closest: () => null,
    getAttribute: () => null,
    dispatchEvent() { this.dispatchCount++; }
  };
  return el;
}
const date = field('input', 'rq', 'date');
const start = field('select', 'ksjc', '', [{ text: '1', value: '1' }, { text: '2', value: '2' }]);
const end = field('select', 'jsjc', '', [{ text: '3', value: '3' }, { text: '4', value: '4' }]);
const building = field('select', 'jxl', '', [{ text: '第一教学楼', value: 'A' }, { text: '第二教学楼', value: 'B' }]);
const fields = [date, start, end, building];
const document = {
  querySelectorAll: sel => sel === 'label' ? [] : fields
};
const window = {};
vm.runInNewContext(js, { window, document, Event: function () {} });
const report = window.__cafucFillClassroom({ date: '2026-12-26', start: '1', end: '4', building: '第二教学楼' });
assert.equal(date.value, '2026-12-26');
assert.equal(start.selectedIndex, 0);
assert.equal(end.selectedIndex, 1);
assert.equal(building.selectedIndex, 1);
assert.ok(date.dispatchCount > 0);
assert.match(report, /日期:已填/);
assert.match(report, /教学楼:已填/);
console.log('classroom fill tests passed');
