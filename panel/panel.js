'use strict';
const byId = id => document.getElementById(id);
const modes = [...document.querySelectorAll('[data-mode]')];
const moves = [...document.querySelectorAll('[data-move]')];
const form = byId('settings'), target = byId('target'), count = byId('count');
const phases = {idle:'En espera',running:'En curso',stopping:'Deteniendo',stopped:'Detenida',done:'Completada',error:'Con errores'};
const targets = {minecraft:{address:target.value, count:7}, web:{address:'', count:1}};
let mode = 'minecraft', movement = 'quieto', active = false, waiting = false;
let sequence = 0, last = null, editing = false;
const monitor = byId('monitor');

function webOptions() {
  const web = mode === 'web';
  const watching = web && monitor.checked;
  byId('webOptions').hidden = !web;
  byId('amountRow').hidden = watching;
  byId('monitorInfo').hidden = !watching;
  byId('edit').hidden = !web;
  byId('edit').textContent = active ? 'Detener y editar' : 'Cambiar objetivo';
  byId('webInfo').hidden = !web || watching;
  byId('start').textContent = watching ? 'Iniciar seguimiento' : web ? 'Comprobar página' : 'Iniciar sesión';
  count.disabled = watching || active || waiting;
}
monitor.onchange = webOptions;
function focusTarget() {
  editing = false;
  target.focus();
  target.select();
}
byId('edit').onclick = () => {
  if (!active) { focusTarget(); return; }
  editing = true;
  request('stop');
};

function showError(message) {
  byId('error').textContent = message;
  byId('error').hidden = !message;
}

function selectMove(value) {
  movement = value;
  for (const button of moves) button.setAttribute('aria-pressed', button.dataset.move === movement);
}

function selectMode(value) {
  targets[mode] = {address:target.value, count:count.value || 1};
  mode = value;
  const web = mode === 'web';
  for (const button of modes) button.setAttribute('aria-pressed', button.dataset.mode === mode);
  document.body.classList.toggle('web', web);
  byId('gameOptions').hidden = web;
  webOptions();
  byId('destination').textContent = web ? 'URL objetivo' : 'Servidor y puerto UDP';
  byId('amount').textContent = web ? 'Visitas' : 'Cantidad de bots';
  target.type = web ? 'url' : 'text';
  target.placeholder = web ? 'https://misitio.com' : 'dominio:puerto';
  target.value = targets[mode].address;
  count.value = targets[mode].count;
  showError('');
}

function render(state) {
  last = state;
  const busy = ['running','stopping'].includes(state.phase);
  if (busy && mode !== state.mode) selectMode(state.mode);
  if (busy) {
    if (!active && state.destination && target.value.trim().split(/[?#]/)[0] !== state.destination) {
      target.value = state.destination;
    }
    if (mode === 'web') monitor.checked = state.monitor;
    count.value = state.total;
    if (mode === 'minecraft') {
      selectMove(state.movement);
      byId('channel').checked = state.channel === 1;
    }
  }
  active = busy;
  const web = mode === 'web';
  const matching = mode === state.mode;
  const phase = matching ? state.phase : 'idle';
  for (const control of [...modes, target, count, byId('minus'), byId('plus'), byId('channel')]) {
    control.disabled = busy || waiting;
  }
  for (const button of moves) button.disabled = waiting || phase === 'stopping';
  monitor.disabled = busy || waiting;
  byId('edit').disabled = waiting || phase === 'stopping';
  webOptions();
  if (editing && !busy && !waiting) focusTarget();
  byId('next').hidden = !(busy && web && state.monitor && state.wait > 0);
  byId('next').textContent = 'Próxima comprobación en ' + Math.floor(state.wait/60) + ' min ' + (state.wait%60) + ' s';
  byId('start').hidden = busy;
  byId('start').disabled = waiting;
  byId('stop').hidden = !busy;
  byId('stop').disabled = waiting || phase === 'stopping';
  byId('phase').textContent = phases[phase];
  byId('phase').className = 'badge' + (phase === 'error' ? ' bad' : ['running','done'].includes(phase) ? ' good' : '');
  byId('okText').textContent = web ? 'Correctas' : busy || phase === 'idle' ? 'En el mundo' : 'Entraron';
  byId('failedText').textContent = web ? 'Fallidas' : busy ? 'Cerrados' : 'Sin entrada';
  byId('pendingText').textContent = web && matching && state.monitor ? 'Total' : busy || phase === 'idle' ? 'Pendientes' : 'Sin realizar';
  byId('ok').textContent = matching ? state.ok : 0;
  byId('failed').textContent = matching ? state.failed : 0;
  byId('pending').textContent = web && matching && state.monitor ? state.total : matching ? Math.max(0,state.total-state.ok-state.failed) : 0;
  const log = byId('events');
  const lines = matching ? state.events.join('\n') : '';
  byId('copy').disabled = !lines;
  const text = lines || (busy ? 'Iniciando…' : 'Esperando la primera sesión…');
  if (log.textContent !== text) {
    const atEnd = log.scrollTop + log.clientHeight >= log.scrollHeight - 32;
    log.textContent = text;
    if (atEnd) log.scrollTop = log.scrollHeight;
  }
}

async function request(action='status', fields={}) {
  if (waiting) return;
  const id = ++sequence;
  const post = action !== 'status';
  if (post) {
    waiting = true;
    showError('');
    if (last) render(last);
  }
  try {
    const response = await fetch('/api/' + action, {
      method: post ? 'POST' : 'GET',
      headers:{'X-MCPE-Panel':'1'},
      body:post ? new URLSearchParams(fields) : undefined,
      signal:globalThis.AbortSignal?.timeout?.(5000)
    });
    if (id !== sequence) return;
    if (!response.ok) {
      showError(await response.text());
      return;
    }
    const state = await response.json();
    if (id !== sequence) return;
    byId('online').className = 'badge good';
    byId('online').textContent = 'Panel local';
    last = state;
  } catch {
    if (id !== sequence) return;
    byId('online').className = 'badge bad';
    byId('online').textContent = 'Sin conexión';
    if (post) showError('No se pudo confirmar la acción. Comprueba Termux.');
  } finally {
    if (id === sequence) {
      waiting = false;
      if (last) render(last);
    }
  }
}

modes.forEach(button => button.onclick = () => {
  selectMode(button.dataset.mode);
  if (last) render(last);
});
moves.forEach(button => button.onclick = () => {
  if (active) request('movement', {movement:button.dataset.move});
  else selectMove(button.dataset.move);
});
byId('minus').onclick = () => count.stepDown();
byId('plus').onclick = () => count.stepUp();
form.onsubmit = event => {
  event.preventDefault();
  if (!active) request('start', {mode, target:target.value.trim(), count:mode === 'web' && monitor.checked ? 1 : count.value, movement,
                                 monitor:monitor.checked ? '1' : '0',
                                 channel:byId('channel').checked ? '1' : '0'});
};
byId('stop').onclick = () => request('stop');
byId('copy').onclick = async () => {
  try {
    await navigator.clipboard.writeText(byId('events').textContent);
    byId('copy').textContent = 'Copiado';
    setTimeout(() => { byId('copy').textContent = 'Copiar'; }, 1800);
  } catch {
    showError('Selecciona el texto del registro para copiarlo.');
  }
};
async function poll() {
  await request();
  setTimeout(poll, document.hidden ? 5000 : 1200);
}
poll();
