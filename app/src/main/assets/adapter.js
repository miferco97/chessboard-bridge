/*
 * Reads the chess.com board and plays the user's moves on it.
 * This is the only file that knows how chess.com works. When chess.com changes, repair it here.
 *
 * To the app:   {type: 'page', ...} on each change and every 4 s, {type: 'probe'}, {type: 'played'}
 * From the app: {type: 'play', from, to, promotion, attempt, people}, {type: 'next'}
 */
(function () {
  'use strict';
  const app = window.chessboardBridge;
  if (window.top !== window || !app || window.chessboardBridgeInfo) return;
  // Says openly which program this is. PageLink fills in the version.
  window.chessboardBridgeInfo = Object.freeze({
    name: 'Chessboard Bridge',
    version: '%VERSION%',
    source: 'https://github.com/miferco97/chessboard-bridge',
  });

  const BOARDS = 'wc-chess-board, chess-board';
  const REQUIRED = ['getFEN', 'move'];
  const HEARTBEAT = 4000;
  const GRACE = 20000; // a new board needs some time to load, on a slow tablet much more than on a phone

  // First match wins. An address that is not listed never sends moves.
  const MODES = [
    [/^\/(puzzles\/battle|play\/online|game\/(live|daily|\d)|live(\/|$)|daily(\/|$))/, 'PEOPLE'],
    [/^\/(play|game)\/(computer|coach)/, 'BOT'],
    [/^\/(puzzles|daily-chess-puzzle)(\/|$)/, 'PUZZLE'],
    [/^\/(lessons|learn)(\/|$)/, 'LESSON'],
    [/^\/analysis(\/|$)/, 'ANALYSIS'],
  ];
  const MAY_SEND = ['BOT', 'PUZZLE', 'LESSON', 'ANALYSIS']; // PEOPLE only when the user allows it in the settings

  const post = (message) => app.postMessage(JSON.stringify(message));
  const attempt = (read, fallback) => {
    try {
      const value = read();
      return value === undefined || value === null ? fallback : value;
    } catch (error) {
      return fallback;
    }
  };

  function mode() {
    const path = location.pathname.replace(/^\/[a-z]{2}([-_][A-Za-z]{2})?(?=\/)/, '');
    const found = MODES.find(([pattern]) => pattern.test(path));
    return found ? found[1] : 'UNKNOWN';
  }

  /** The largest visible board. Some pages also show small preview boards. */
  function findBoard() {
    let best = null;
    let bestWidth = 0;
    for (const element of document.querySelectorAll(BOARDS)) {
      const width = element.getBoundingClientRect().width;
      if (width > bestWidth) {
        best = element;
        bestWidth = width;
      }
    }
    return best;
  }

  const watched = new WeakSet();
  const probed = new Set();
  let seenBoard = null;
  let seenSince = 0;
  let last = '';
  let lastTime = 0;

  function snapshot() {
    const current = mode();
    const page = { type: 'page', mode: current, fen: null, side: 0, flipped: false, over: false, solved: false, raw: '', missing: [] };
    const board = findBoard();
    if (board !== seenBoard) {
      seenBoard = board;
      seenSince = Date.now();
    }
    if (!board) return page;
    const game = board.game;
    if (game) probe(current, game);
    const missing = game ? REQUIRED.filter((name) => typeof game[name] !== 'function') : ['game'];
    if (missing.length) {
      // A diagram on a page without a game has no functions either.
      if (current !== 'UNKNOWN' && Date.now() - seenSince > GRACE) page.missing = missing;
      return page;
    }
    watch(game);
    page.fen = attempt(() => String(game.getFEN()), null);
    page.side = Number(attempt(() => game.getPlayingAs(), 0)) || 0; // 1 white, 2 black
    page.flipped = Boolean(attempt(() => game.getOptions().flipped, board.classList.contains('flipped')));
    page.over = Boolean(attempt(() => game.getPositionInfo().gameOver, false));
    page.raw = String(attempt(() => game.getMode().name, ''));
    page.solved = current === 'PUZZLE' && solved(page.side);
    return page;
  }

  // The names of these buttons change with the language, their icons and colours do not.
  const CONTROLS = '.primary-control-buttons-component button';
  const nextButton = () => {
    const icon = document.querySelector(`${CONTROLS}[data-variant="primary"] svg[data-glyph="arrow-chevron-right"]`);
    return icon && icon.closest('button');
  };

  /** "Show solution" ends with the same buttons as a solved puzzle, but before it the page shows a red "Retry". */
  let solving = false;
  function solved(side) {
    if (side) solving = true;
    else if (document.querySelector(`${CONTROLS}[data-variant="danger"]`)) solving = false;
    return solving && !side && Boolean(nextButton());
  }

  function nextPuzzle() {
    const button = snapshot().solved ? nextButton() : null;
    if (button) button.click();
    post({ type: 'next', found: Boolean(button) });
  }

  /** Events make the app fast. The timer below still works when they disappear. */
  function watch(game) {
    if (watched.has(game)) return;
    watched.add(game);
    for (const name of ['Move', 'Undo', 'Load', 'ResetGame', 'ModeChanged', 'UpdateOptions']) {
      attempt(() => game.on(name, () => setTimeout(check, 0)));
    }
  }

  /** Once per mode: which functions exist. This shows what changed when something breaks. */
  function probe(current, game) {
    if (probed.has(current)) return;
    probed.add(current);
    const names = new Set();
    for (let object = game; object && object !== Object.prototype; object = Object.getPrototypeOf(object)) {
      Object.getOwnPropertyNames(object).forEach((name) => names.add(name));
    }
    post({ type: 'probe', mode: current, names: [...names].sort().slice(0, 200) });
  }

  function check() {
    const text = JSON.stringify(snapshot());
    const now = Date.now();
    if (text === last && now - lastTime < HEARTBEAT) return;
    last = text;
    lastTime = now;
    app.postMessage(text);
  }

  function play(order) {
    const done = (how, error) => post({ type: 'played', how, error });
    const current = mode();
    if (!MAY_SEND.includes(current) && !(current === 'PEOPLE' && order.people)) return done('refused', 'no moves in this mode');
    const board = findBoard();
    if (!board || !board.game) return done('refused', 'no board');
    if (current === 'PEOPLE' && !attempt(() => board.game.getPlayingAs(), 0)) return done('refused', 'not a game of the user');
    const byTouch = order.attempt > 1 && !order.promotion;
    let error = '';
    try {
      if (byTouch) {
        touch(board, 'pointerdown', order.from);
        touch(board, 'pointerup', order.to);
      } else {
        // Without userGenerated the move shows here but does not reach the other side.
        const move = { from: order.from, to: order.to, animate: false, userGenerated: true };
        if (order.promotion) move.promotion = order.promotion;
        board.game.move(move);
      }
    } catch (problem) {
      error = String(problem);
    }
    done(byTouch ? 'touch' : 'move', error);
    setTimeout(check, 0);
  }

  function touch(board, type, square) {
    const box = board.getBoundingClientRect();
    const size = box.width / 8;
    const flipped = Boolean(attempt(() => board.game.getOptions().flipped, false));
    let file = square.charCodeAt(0) - 97;
    let row = 8 - Number(square[1]);
    if (flipped) {
      file = 7 - file;
      row = 7 - row;
    }
    board.dispatchEvent(new PointerEvent(type, {
      bubbles: true,
      cancelable: true,
      view: window,
      clientX: box.left + (file + 0.5) * size,
      clientY: box.top + (row + 0.5) * size,
    }));
  }

  app.onmessage = (event) => {
    const order = attempt(() => JSON.parse(event.data), {});
    if (order.type === 'play') play(order);
    if (order.type === 'next') nextPuzzle();
  };
  setInterval(check, 300);
  document.addEventListener('visibilitychange', check);
})();
