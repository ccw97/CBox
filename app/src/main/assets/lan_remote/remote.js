'use strict';

const byId = id => document.getElementById(id);
const feedback = message => { byId('feedback').textContent = message; };
const ticket = location.hash.slice(1);
if (ticket) history.replaceState(null, '', location.pathname);
let token = '', proof = '', sequence = 0, current = null, receipt = '', stateTimer, stateRequest = 0;
let queue = Promise.resolve(), direction, gesture, drag = false, movement, moveTimer;
const fingers = new Map();
const pad = byId('pad');
const controls = document.querySelectorAll('[data-key], [data-direction], #tap, #drag');
const messages = {
  expired: '会话已过期。请在电视上重新扫码。',
  rejected: '电视拒绝了连接。',
  busy: '电视正在处理其他请求，请稍后重试。',
  unauthorized: '配对已失效。请在电视上重新扫码。',
  target_changed: '电视窗口已切换，请在当前窗口重试。',
  draft_changed: '电视上的草稿已有改动。请先核对电视内容，再决定是否重新发送。',
  received: '电视已收到草稿。可切到方向键或触控板，选择电视上的「保存」。',
  saved: '电视已保存草稿。',
  discarded: '电视已取消本次草稿。',
  edited: '电视上已修改草稿，请以电视内容为准。',
  text_received: '文字已填入当前输入框。',
  input_changed: '电视输入框或内容已变化，请确认后重新发送。',
  single_line: '当前输入框只接受一行文字。',
  pushed: '已将播放地址交给 CBox。',
  invalid_push: '请填写一条播放地址。',
  push_unavailable: '当前配置不支持播放地址推送。',
  no_player: '当前窗口没有可暂停或继续的播放器。',
  invalid: '操作无效。订阅草稿最多 100 行、12,000 个字符。'
};

async function api(path, body, auth = token) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 3500);
  const options = {cache: 'no-store', headers: {}, signal: controller.signal};
  if (auth) options.headers['X-CBox-Token'] = auth;
  if (body) {
    options.method = 'POST';
    options.headers['Content-Type'] = 'application/json';
    options.body = JSON.stringify(body);
  }
  try {
    const response = await fetch('/remote/' + path, options);
    return await response.json();
  } finally {
    clearTimeout(timeout);
  }
}

function render() {
  const active = Boolean(token && current && current.target >= 0);
  byId('disconnect').hidden = !token;
  const editor = active && current.editor;
  const field = active && current.field;
  byId('input-label').textContent = editor ? '订阅与发现目录' : '电视输入框';
  byId('input-help').textContent = editor ? '每行一个地址，关注目录在网址前加「目录 」。'
    : field ? '发送会替换当前输入框的内容。可用方向键确认或运行搜索。'
    : '先用方向键或触控板选中 CBox 输入框。';
  byId('send').disabled = !field && !(editor && byId('draft').value.trim());
  byId('push-send').disabled = !active || !byId('push-url').value.trim();
  controls.forEach(button => { button.disabled = !active; });
  pad.setAttribute('aria-disabled', !active);
  if (token) byId('connection').textContent = active ? '已连接 · CBox' : '已连接，等待电视窗口';
}

function disconnected(message) {
  token = '';
  current = null;
  clearTimeout(stateTimer);
  clearGestures();
  byId('connection').textContent = '未连接';
  feedback(message);
  render();
}

async function state() {
  const activeToken = token;
  if (!activeToken) return;
  const request = ++stateRequest;
  try {
    const data = await api('state', null, activeToken);
    if (token !== activeToken || request !== stateRequest) return;
    if (data.status === 'unauthorized' || data.status === 'expired') return disconnected(messages[data.status]);
    if (data.status !== 'connected') return;
    if (current && current.target !== data.target) clearGestures();
    current = data;
    if (data.receipt && receipt !== data.receipt) feedback(messages[data.receipt]);
    receipt = data.receipt;
    render();
  } catch (error) {
    if (token === activeToken && request === stateRequest) {
      current = null;
      clearGestures();
      render();
      feedback('暂时无法连接电视，正在重试。');
    }
  }
}

function pollState() {
  stateTimer = setTimeout(async () => {
    await state();
    if (token) pollState();
  }, 700);
}

async function pair() {
  if (!/^[a-f0-9]{32}$/.test(ticket)) return disconnected('请在 CBox 打开手机遥控，再扫描电视二维码。');
  try {
    proof = Array.from(crypto.getRandomValues(new Uint8Array(16)),
      value => value.toString(16).padStart(2, '0')).join('');
    let data = await api('pair', {ticket, proof});
    if (data.status !== 'pending') return disconnected(messages[data.status] || '无法发起配对。');
    byId('connection').textContent = '等待电视确认';
    feedback('验证码 ' + data.code + '。请核对电视显示的数字，再用电视遥控器允许。');
    const expires = Date.now() + 120000;
    while (Date.now() < expires) {
      await new Promise(resolve => setTimeout(resolve, 600));
      data = await api('approval', null, proof);
      if (data.status === 'connected') {
        token = data.token;
        proof = '';
        feedback('已连接。可以返回 CBox 首页，继续遥控或输入。');
        await state();
        if (token) pollState();
        return;
      }
      if (data.status !== 'pending' && data.status !== 'busy') return disconnected(messages[data.status] || '配对失败。');
    }
    disconnected(messages.expired);
  } catch (error) {
    disconnected('无法连接电视。请确认手机与电视在同一家庭网络，再重新扫码。');
  }
}

function send(path, payload, target = current && current.target) {
  const auth = token;
  if (!auth || target == null || target < 0) return Promise.resolve();
  queue = queue.then(async () => {
    if (token !== auth || !current || current.target !== target) return;
    try {
      const result = await api(path, {...payload, target, seq: ++sequence}, auth);
      if (token !== auth) return;
      if (result.status === 'unauthorized' || result.status === 'expired') return disconnected(messages[result.status]);
      if (result.status === 'bad_url') feedback('第 ' + result.line + ' 行需要有效的 HTTP 或 HTTPS 地址。');
      else if (messages[result.status]) feedback(messages[result.status]);
      if (path === 'draft' || path === 'text' || result.status === 'target_changed') await state();
    } catch (error) {
      if (token === auth) await state();
    }
  });
  return queue;
}

function clearGestures() {
  direction = gesture = movement = undefined;
  clearTimeout(moveTimer);
  moveTimer = undefined;
  fingers.clear();
  drag = false;
  byId('drag').setAttribute('aria-pressed', 'false');
}

function releaseDirection() {
  if (!direction) return;
  send('key', {key: direction.key, action: 'up'}, direction.target);
  direction = undefined;
}

function flushMovement() {
  if (!movement || moveTimer) return;
  moveTimer = setTimeout(async () => {
    const next = movement;
    movement = undefined;
    if (next) await send('pointer', {
      action: next.action, dx: Math.max(-1, Math.min(1, next.dx)), dy: Math.max(-1, Math.min(1, next.dy))
    }, next.target);
    moveTimer = undefined;
    flushMovement();
  }, 34);
}

function addMovement(action, dx, dy, target) {
  if (!movement || movement.action !== action) movement = {action, dx: 0, dy: 0, target};
  movement.dx += dx;
  movement.dy += dy;
  flushMovement();
}

function endDrag(action) {
  if (!drag) return;
  drag = false;
  byId('drag').setAttribute('aria-pressed', 'false');
  // The terminal event must follow the last accumulated movement.
  const last = movement;
  movement = undefined;
  if (last && action === 'up') send('pointer', {action: 'move',
    dx: Math.max(-1, Math.min(1, last.dx)), dy: Math.max(-1, Math.min(1, last.dy))}, last.target);
  send('pointer', {action});
}

document.querySelectorAll('[data-pane]').forEach(button => button.onclick = () => {
  releaseDirection();
  endDrag('cancel');
  document.querySelectorAll('[data-pane]').forEach(tab => {
    const selected = tab === button;
    tab.setAttribute('aria-pressed', selected);
    byId(tab.dataset.pane).hidden = !selected;
  });
  if (button.dataset.pane === 'pointer') send('pointer', {action: 'move', dx: 0, dy: 0});
});
document.querySelectorAll('[data-key]').forEach(button => button.onclick =
  () => send('key', {key: button.dataset.key, action: 'tap'}));
document.querySelectorAll('[data-direction]').forEach(button => {
  button.onpointerdown = event => {
    if (direction || !current || current.target < 0 || event.button !== 0) return;
    event.preventDefault();
    button.setPointerCapture(event.pointerId);
    direction = {key: button.dataset.direction, target: current.target, id: event.pointerId};
    send('key', {key: direction.key, action: 'down'}, direction.target);
  };
  button.onpointerup = button.onpointercancel = button.onlostpointercapture = event => {
    if (direction && direction.id === event.pointerId) releaseDirection();
  };
  button.onclick = event => {
    if (event.detail === 0) send('key', {key: button.dataset.direction, action: 'tap'});
  };
});

pad.onpointerdown = event => {
  if (!current || current.target < 0 || event.button !== 0 || fingers.size >= 2) return;
  fingers.set(event.pointerId, event.clientY);
  pad.setPointerCapture(event.pointerId);
  if (gesture) {
    gesture.multi = true;
    movement = undefined;
    endDrag('cancel');
    return;
  }
  if (drag) send('pointer', {action: 'down'});
  gesture = {id: event.pointerId, x: event.clientX, y: event.clientY, moved: 0, at: performance.now(), target: current.target};
};
pad.onpointermove = event => {
  if (!gesture || !fingers.has(event.pointerId)) return;
  const scrollY = event.clientY - fingers.get(event.pointerId);
  fingers.set(event.pointerId, event.clientY);
  if (gesture.multi) {
    if (fingers.size === 2) addMovement('scroll', 0, scrollY / (2 * pad.clientHeight), gesture.target);
    return;
  }
  if (!gesture || gesture.id !== event.pointerId) return;
  const dx = event.clientX - gesture.x, dy = event.clientY - gesture.y;
  gesture.x = event.clientX;
  gesture.y = event.clientY;
  gesture.moved += Math.hypot(dx, dy);
  addMovement('move', dx / pad.clientWidth, dy / pad.clientHeight, gesture.target);
};
pad.onpointerup = event => {
  fingers.delete(event.pointerId);
  if (gesture && gesture.multi) {
    if (!fingers.size) gesture = undefined;
    return;
  }
  if (!gesture || gesture.id !== event.pointerId) return;
  if (drag) endDrag('up');
  else if (gesture.moved < 6 && performance.now() - gesture.at < 400) {
    movement = undefined;
    send('pointer', {action: 'tap'}, gesture.target);
  }
  gesture = undefined;
};
pad.onpointercancel = pad.onlostpointercapture = event => {
  if (!fingers.delete(event.pointerId) || !gesture) return;
  fingers.clear();
  gesture = movement = undefined;
  endDrag('cancel');
};
pad.addEventListener('wheel', event => {
  if (!current || current.target < 0) return;
  event.preventDefault();
  const factor = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? pad.clientHeight : 1;
  addMovement('scroll', 0, -event.deltaY * factor / pad.clientHeight, current.target);
}, {passive: false});
byId('drag').onclick = () => {
  drag = !drag;
  byId('drag').setAttribute('aria-pressed', drag);
  feedback(drag ? '下一次滑动将拖动光标下的控件。' : '拖动已取消。');
};
byId('tap').onclick = () => send('pointer', {action: 'tap'});
byId('draft').oninput = render;
byId('push-url').oninput = render;
byId('push-send').onclick = () => send('push', {url: byId('push-url').value});
byId('send').onclick = () => {
  if (!current) return;
  const text = byId('draft').value;
  if (current.editor) send('draft', {text, version: current.version});
  else if (current.field) send('text', {text, version: current.inputVersion});
};
byId('disconnect').onclick = () => {
  api('disconnect', {}, token).catch(() => {});
  disconnected('已断开。请在电视上重新扫码以连接。');
};
document.addEventListener('visibilitychange', () => {
  if (document.hidden) {
    releaseDirection();
    endDrag('cancel');
    clearGestures();
  } else if (token) state();
});
render();
pair();
