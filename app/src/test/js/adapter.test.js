// Runs the adapter against a small imitation of the page. Run: ./dev test
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../../main/assets/adapter.js'), 'utf8');
const START = 'rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1';

function open(pathname, game, { tag = true } = {}) {
  let clock = 0;
  const posted = [];
  const timers = [];
  const touches = [];
  const element = {
    game,
    classList: { contains: () => false },
    getBoundingClientRect: () => ({ left: 0, top: 0, width: 800 }),
    dispatchEvent: (event) => touches.push([event.type, event.clientX, event.clientY]),
  };
  const window = { moveBridge: { postMessage: (text) => posted.push(JSON.parse(text)) } };
  window.top = window;
  vm.runInNewContext(source, {
    window,
    location: { pathname },
    document: { querySelectorAll: () => (tag ? [element] : []), addEventListener() {} },
    Date: { now: () => clock },
    setTimeout: (run) => run(),
    setInterval: (run) => timers.push(run),
    PointerEvent: class { constructor(type, options) { Object.assign(this, options, { type }); } },
  });
  return {
    posted, touches, element,
    pages: () => posted.filter((message) => message.type === 'page'),
    tick: (ms = 300) => { clock += ms; timers.forEach((run) => run()); },
    order: (order) => window.moveBridge.onmessage({ data: JSON.stringify({ type: 'play', attempt: 1, ...order }) }),
  };
}

function fakeGame(extra = {}) {
  const handlers = {};
  return {
    fen: START, moves: [], handlers,
    getFEN() { return this.fen; },
    move(move) { this.moves.push(move); },
    on(name, run) { handlers[name] = run; },
    getPlayingAs: () => 2,
    getOptions: () => ({ flipped: true }),
    getMode: () => ({ name: 'playing' }),
    getPositionInfo: () => ({ gameOver: false }),
    ...extra,
  };
}

test('reads the board and reports changes once', () => {
  const game = fakeGame();
  const page = open('/play/computer', game);
  page.tick();
  page.tick();
  assert.deepEqual(page.pages(), [
    { type: 'page', mode: 'BOT', fen: START, side: 2, flipped: true, over: false, raw: 'playing', missing: [] },
  ]);
  game.fen = START.replace(' w ', ' b ');
  game.handlers.Move();
  assert.equal(page.pages().length, 2, 'a page event is reported without waiting for the timer');
  page.tick(4000);
  assert.equal(page.pages().length, 3, 'heartbeat');
  assert.ok(page.posted.find((message) => message.type === 'probe').names.includes('getFEN'));
});

test('every address has the right mode', () => {
  const expected = {
    '/play/computer': 'BOT', '/es/play/computer/Martin': 'BOT', '/play/coach': 'BOT',
    '/puzzles/rated': 'PUZZLE', '/puzzles/rush': 'PUZZLE', '/daily-chess-puzzle/2026-12-26': 'PUZZLE',
    '/puzzles/battle': 'PEOPLE', '/game/live/123': 'PEOPLE', '/game/daily/123': 'PEOPLE', '/game/123': 'PEOPLE',
    '/play/online/new': 'PEOPLE', '/live': 'PEOPLE', '/daily': 'PEOPLE',
    '/lessons/opening': 'LESSON', '/analysis': 'ANALYSIS', '/analysis/game/live/123': 'ANALYSIS',
    '/home': 'UNKNOWN', '/': 'UNKNOWN', '/play': 'UNKNOWN',
  };
  for (const [address, mode] of Object.entries(expected)) {
    const page = open(address, fakeGame());
    page.tick();
    assert.equal(page.pages()[0].mode, mode, address);
  }
});

test('names what is missing after chess.com changes, but waits while loading', () => {
  const page = open('/play/computer', undefined);
  page.tick();
  assert.deepEqual(page.pages().at(-1).missing, []);
  page.tick(7000);
  assert.deepEqual(page.pages().at(-1).missing, ['game']);
  page.element.game = fakeGame({ getFEN: undefined });
  page.tick();
  assert.deepEqual(page.pages().at(-1).missing, ['getFEN']);
});

test('works without the optional functions', () => {
  const page = open('/analysis', { getFEN: () => START, move() {} });
  page.tick();
  assert.deepEqual({ ...page.pages()[0] }, { type: 'page', mode: 'ANALYSIS', fen: START, side: 0, flipped: false, over: false, raw: '', missing: [] });
});

test('plays a move, then tries by touch, and passes the promotion', () => {
  const game = fakeGame();
  const page = open('/play/computer', game);
  page.order({ from: 'e7', to: 'e5' });
  assert.deepEqual({ ...game.moves[0] }, { from: 'e7', to: 'e5', animate: false, userGenerated: true });
  page.order({ from: 'e7', to: 'e5', attempt: 2 });
  assert.equal(game.moves.length, 1);
  assert.deepEqual(page.touches, [['pointerdown', 350, 650], ['pointerup', 350, 450]]);
  page.order({ from: 'a2', to: 'a1', promotion: 'q', attempt: 2 });
  assert.equal(game.moves[1].promotion, 'q');
});

test('never sends a move in a game against a person or on an unknown page', () => {
  for (const address of ['/game/live/1', '/play/online', '/puzzles/battle', '/home']) {
    const game = fakeGame();
    const page = open(address, game);
    page.order({ from: 'e7', to: 'e5' });
    page.order({ from: 'e7', to: 'e5', attempt: 2 });
    assert.equal(game.moves.length + page.touches.length, 0, address);
    assert.equal(page.posted.at(-1).how, 'refused');
  }
});
