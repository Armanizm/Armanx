'use strict';

// ---------------------------------------------------------------- game rules (plain functions, no DOM)

const SIZE = 16; // cells per side
const DIRS = { up: [0, -1], down: [0, 1], left: [-1, 0], right: [1, 0] };
const OPPOSITE = { up: 'down', down: 'up', left: 'right', right: 'left' };

function newGame() {
  const mid = Math.floor(SIZE / 2);
  const snake = [[mid, mid], [mid - 1, mid], [mid - 2, mid]];
  return { snake, dir: 'right', next: 'right', food: placeFood(snake), score: 0, over: false };
}

/** A random empty cell (null when the board is full). */
function placeFood(snake, rnd = Math.random) {
  const free = [];
  for (let y = 0; y < SIZE; y++) for (let x = 0; x < SIZE; x++) {
    if (!snake.some(([sx, sy]) => sx === x && sy === y)) free.push([x, y]);
  }
  return free.length ? free[Math.floor(rnd() * free.length)] : null;
}

/** Turning straight back into the body is ignored. */
function turn(state, dir) {
  if (DIRS[dir] && dir !== OPPOSITE[state.dir]) state.next = dir;
}

/** One move. Returns true when a fruit was eaten. */
function step(state) {
  if (state.over) return false;
  state.dir = state.next;
  const [dx, dy] = DIRS[state.dir];
  const [hx, hy] = state.snake[0];
  const head = [hx + dx, hy + dy];
  const eats = state.food && head[0] === state.food[0] && head[1] === state.food[1];
  const body = eats ? state.snake : state.snake.slice(0, -1); // the tail moves away unless we grow
  const hitWall = head[0] < 0 || head[1] < 0 || head[0] >= SIZE || head[1] >= SIZE;
  if (hitWall || body.some(([x, y]) => x === head[0] && y === head[1])) { state.over = true; return false; }
  state.snake = [head, ...body];
  if (eats) { state.score++; state.food = placeFood(state.snake); if (!state.food) state.over = true; }
  return eats;
}

/** Milliseconds per move: a little faster with every fruit. */
function speed(score) { return Math.max(70, 160 - score * 4); }

// ---------------------------------------------------------------- page

const BEST_KEY = '{{PROJECT}}.best';
const fa = new Intl.NumberFormat('fa-IR');
const $ = (id) => document.getElementById(id);
const canvas = $('board');
const ctx = canvas.getContext('2d');
const overlay = $('overlay');

let state = newGame();
let timer = null;
let best = Number(localStorage.getItem(BEST_KEY)) || 0;

function css(name) { return getComputedStyle(document.documentElement).getPropertyValue(name).trim(); }

function resize() {
  const px = Math.round(canvas.clientWidth * (window.devicePixelRatio || 1));
  canvas.width = px; canvas.height = px;
  draw();
}

function draw() {
  const cell = canvas.width / SIZE;
  ctx.clearRect(0, 0, canvas.width, canvas.height);
  ctx.fillStyle = css('--grid');
  for (let y = 0; y < SIZE; y++) for (let x = 0; x < SIZE; x++) if ((x + y) % 2) ctx.fillRect(x * cell, y * cell, cell, cell);
  if (state.food) {
    ctx.fillStyle = css('--food');
    ctx.beginPath();
    ctx.arc((state.food[0] + .5) * cell, (state.food[1] + .5) * cell, cell * .38, 0, Math.PI * 2);
    ctx.fill();
  }
  ctx.fillStyle = css('--snake');
  state.snake.forEach(([x, y], i) => {
    const pad = i === 0 ? cell * .04 : cell * .1;
    ctx.fillRect(x * cell + pad, y * cell + pad, cell - pad * 2, cell - pad * 2);
  });
}

function showScores() {
  $('score').textContent = fa.format(state.score);
  $('best').textContent = fa.format(best);
}

function tick() {
  step(state);
  if (state.score > best) { best = state.score; localStorage.setItem(BEST_KEY, String(best)); }
  showScores();
  draw();
  if (state.over) return end();
  timer = setTimeout(tick, speed(state.score));
}

function start() {
  if (state.over) state = newGame();
  overlay.hidden = true;
  clearTimeout(timer);
  showScores();
  timer = setTimeout(tick, speed(state.score));
}

function pause() {
  if (timer === null || state.over) return;
  clearTimeout(timer); timer = null;
  $('message').textContent = 'بازی متوقف شد.';
  $('start').textContent = 'ادامه';
  overlay.hidden = false;
}

function end() {
  timer = null;
  $('message').textContent = 'بازی تمام شد! امتیاز: ' + fa.format(state.score);
  $('start').textContent = 'دوباره';
  overlay.hidden = false;
}

function steer(dir) {
  if (overlay.hidden === false) start();
  turn(state, dir);
}

// touch: swipe on the board (the wrapper, so it also works over the start/pause overlay)
const wrap = canvas.parentElement;
let touch = null;
wrap.addEventListener('pointerdown', (e) => { touch = [e.clientX, e.clientY]; });
wrap.addEventListener('pointerup', (e) => {
  if (!touch) return;
  const dx = e.clientX - touch[0], dy = e.clientY - touch[1];
  touch = null;
  if (Math.max(Math.abs(dx), Math.abs(dy)) < 20) return; // a tap, not a swipe
  steer(Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? 'right' : 'left') : (dy > 0 ? 'down' : 'up'));
});

// on-screen arrows
document.querySelectorAll('.pad [data-dir]').forEach((b) => b.addEventListener('click', () => steer(b.dataset.dir)));
$('pause').addEventListener('click', () => (overlay.hidden ? pause() : start()));
$('start').addEventListener('click', start);

// keyboard
const KEYS = { ArrowUp: 'up', ArrowDown: 'down', ArrowLeft: 'left', ArrowRight: 'right', w: 'up', s: 'down', a: 'left', d: 'right' };
document.addEventListener('keydown', (e) => {
  if (KEYS[e.key]) { e.preventDefault(); steer(KEYS[e.key]); }
  else if (e.key === ' ') { e.preventDefault(); overlay.hidden ? pause() : start(); }
});

document.addEventListener('visibilitychange', () => { if (document.hidden) pause(); });
window.addEventListener('resize', resize);
showScores();
resize();
