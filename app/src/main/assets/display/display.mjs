// The page of the Display tab (ui/DisplayScreen.kt). wland does the work: it is the compositor's
// viewer, and its other half runs in the guest. This connects the two through the app, which has put
// the channel `railyard` here, and adds what a phone needs.
import { createWland } from './wland/client.mjs';
import { EVDEV } from './wland/keymap.mjs';

const KEY = { ctrl: EVDEV.ControlLeft, shift: EVDEV.ShiftLeft };

const app = window.railyard;
const desktop = document.getElementById('desktop');
const windowBar = document.getElementById('windows');
const hint = document.getElementById('hint');

// --- wland's link to the guest: every message is one record ---

let engine; // wland's callbacks
const link = {
  start(callbacks) {
    engine = callbacks;
    app.postMessage('open');
  },
  send(bytes) {
    // An ArrayBuffer of its own, as `bytes` may be a part of a larger one.
    app.postMessage(bytes.slice().buffer);
  },
  bufferedAmount: 0,
  close() {},
};

const commands = {
  connected: () => engine.onOpen(),
  closed: () => engine.onClose({ takenOver: false }),
  press: (name) => press(EVDEV[name]),
  ctrl: (state) => { isCtrlOn = state === 'on'; },
  type: openKeyboard,
};

app.onmessage = ({ data }) => {
  if (data instanceof ArrayBuffer) {
    engine.onMessage(data);
  } else {
    const [name, ...args] = data.split(' ');
    commands[name](...args);
  }
};

const wland = await createWland({
  container: desktop,
  link,
  // The guest draws without a GPU. More pixels than this cost more than they show.
  scale: Math.min(devicePixelRatio, 2),
  shortcuts: false,
  decorations: 'server', // the bar above has the title and the close button
  onWindowsChange: updateWindows,
});

// --- Windows ---

const known = new Set();

function updateWindows() {
  const windows = wland.windows();
  hint.hidden = windows.length > 0;
  for (const w of windows) {
    // A phone has no room for windows beside each other.
    if (!known.has(w.key) && desktop.clientWidth < 700) w.setMaximized(true);
    known.add(w.key);
  }
  for (const key of known) if (!windows.some((w) => w.key === key)) known.delete(key);
  windowBar.replaceChildren(...windows.map(windowChip));
}

// A press here leaves the focus to the window. Its loss would also make the bar anew under the finger.
windowBar.addEventListener('mousedown', (event) => event.preventDefault());

function windowChip(w) {
  const chip = document.createElement('div');
  chip.className = w.focused ? 'window focused' : 'window';
  const title = button('title', w.title || w.appId || 'Window', () => w.raise());
  const close = button('close', '✕', () => w.close());
  close.ariaLabel = `Close ${title.textContent}`;
  chip.append(title, close);
  return chip;
}

function button(className, text, onClick) {
  const element = document.createElement('button');
  element.className = className;
  element.textContent = text;
  element.addEventListener('click', onClick);
  return element;
}

// --- Keys ---

// wland takes keys and text from this hidden element, which has the page's focus.
const typingTarget = desktop.querySelector('[contenteditable]');
let isCtrlOn = false; // for the next key: the app's Ctrl key

// The keyboard of a phone gives text, or keys without a code, and wland expects those of a PC. It
// would hand over the text as such, which programs drop when they are busy. So this presses the
// keys that type it.
document.addEventListener('keydown', (event) => {
  if (event.target !== typingTarget || event.code) return;
  const code = EVDEV[event.key] ?? (event.ctrlKey && codeFor(event.key)?.code);
  if (code) take(event, () => press(code, event.ctrlKey ? [KEY.ctrl] : []));
}, true);

document.addEventListener('beforeinput', (event) => {
  if (event.target !== typingTarget || event.isComposing) return;
  if (event.inputType === 'insertText' && event.data) {
    const keys = [...event.data].map(codeFor);
    if (keys.every(Boolean)) {
      take(event, () => keys.forEach(({ code, level }) => press(code, level ? [KEY.shift] : [])));
    }
  } else if (event.inputType === 'deleteContentBackward') {
    take(event, () => press(EVDEV.Backspace));
  } else if (event.inputType === 'insertParagraph' || event.inputType === 'insertLineBreak') {
    take(event, () => press(EVDEV.Enter));
  }
}, true);

/** Does it in place of wland. */
function take(event, action) {
  event.preventDefault();
  event.stopImmediatePropagation();
  action();
}

/** The key for a character, or undefined if it takes more than Shift. */
function codeFor(character) {
  const key = wland.engine.keymap().key(character, false);
  return key && key.level < 2 ? key : undefined;
}

function press(code, modifiers = []) {
  const window = wland.view.windows().find((w) => wland.input.focused(w.conn, w.surface));
  if (!window) return;
  const held = isCtrlOn ? [KEY.ctrl, ...modifiers] : modifiers;
  const send = (key, isDown) => wland.engine.key(window.conn, performance.now() >>> 0, key, isDown);
  for (const key of [...held, code]) send(key, true);
  for (const key of [code, ...held.toReversed()]) send(key, false);
  if (isCtrlOn) {
    isCtrlOn = false;
    app.postMessage('ctrl-used');
  }
}

// wland opens the keyboard by itself for programs that say when they take text. Many do not.
function openKeyboard() {
  typingTarget.blur();
  typingTarget.inputMode = 'text';
  typingTarget.focus({ preventScroll: true });
  app.postMessage('typing');
}
