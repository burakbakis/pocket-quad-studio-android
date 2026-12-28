'use strict';

(() => {
  const STORAGE_KEY = 'pqs_vkb_prefs_v1';
  const PRESETS = {
    small: { width: 420, height: 220 },
    medium: { width: 590, height: 275 },
    large: { width: 780, height: 340 },
  };

  const isTouchEnv = ('ontouchstart' in window && navigator.maxTouchPoints > 0) ||
    (window.matchMedia && window.matchMedia('(pointer: coarse)').matches);

  function loadPrefs() {
    try {
      const raw = JSON.parse(localStorage.getItem(STORAGE_KEY) || '{}');
      return {
        width: Number(raw.width) || (window.innerWidth < 900 ? 480 : PRESETS.medium.width),
        height: Number(raw.height) || PRESETS.medium.height,
        left: Number.isFinite(raw.left) ? raw.left : null,
        top: Number.isFinite(raw.top) ? raw.top : null,
        autoOpen: raw.autoOpen !== false,
        suppressOs: raw.suppressOs !== false,
      };
    } catch {
      return {
        width: PRESETS.medium.width,
        height: PRESETS.medium.height,
        left: null,
        top: null,
        autoOpen: true,
        suppressOs: true,
      };
    }
  }

  let prefs = loadPrefs();
  let visible = false;
  let mode = 'abc'; // 'abc' | 'sym' | 'num'
  let shifted = false;
  let activeInput = null;

  function savePrefs() {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(prefs));
    } catch {}
  }

  // Build Floating Keyboard DOM
  const panel = document.createElement('section');
  panel.id = 'virtualKeyboard';
  panel.className = 'vkb-panel hidden';
  panel.setAttribute('aria-label', 'Uygulama İçi Sanal Klavye');
  panel.innerHTML = `
    <div class="vkb-header" id="vkbDragHandle">
      <div class="vkb-title-wrap">
        <span class="vkb-grip">⠿</span>
        <span class="vkb-title">SANAL KLAVYE</span>
        <span class="vkb-target-badge" id="vkbTargetBadge">Hedef yok</span>
      </div>
      <div class="vkb-toolbar">
        <button type="button" class="vkb-tool-btn" data-size="small" title="Küçük Boyut">K</button>
        <button type="button" class="vkb-tool-btn" data-size="medium" title="Orta Boyut">O</button>
        <button type="button" class="vkb-tool-btn" data-size="large" title="Büyük Boyut">B</button>
        <button type="button" class="vkb-tool-btn" id="vkbAutoBtn" title="Giriş alanına dokununca otomatik aç">OTO</button>
        <button type="button" class="vkb-tool-btn" id="vkbOsLockBtn" title="Tablet sistem klavyesini bastır">SYS KİLİT</button>
        <button type="button" class="vkb-tool-btn vkb-close-btn" id="vkbCloseBtn" title="Klavyeyi Kapat">✕</button>
      </div>
    </div>
    <div class="vkb-body" id="vkbBody"></div>
    <div class="vkb-resize-handle" id="vkbResizeHandle" title="Boyutlandırmak için sürükleyin"></div>
  `;
  document.body.appendChild(panel);

  const dragHandle = document.getElementById('vkbDragHandle');
  const resizeHandle = document.getElementById('vkbResizeHandle');
  const targetBadge = document.getElementById('vkbTargetBadge');
  const vkbBody = document.getElementById('vkbBody');
  const autoBtn = document.getElementById('vkbAutoBtn');
  const osLockBtn = document.getElementById('vkbOsLockBtn');
  const closeBtn = document.getElementById('vkbCloseBtn');
  const headerToggleBtn = document.getElementById('headerVkbBtn');

  function isEditableInput(el) {
    if (!el || el.tagName !== 'INPUT') return false;
    if (el.disabled) return false;
    if (el.dataset.vkbIgnore === 'true') return false;
    if (el.id === 'dirCurrentPath') return false;
    const type = (el.type || 'text').toLowerCase();
    return ['text', 'password', 'search', 'url', 'tel', 'number', 'email'].includes(type);
  }

  function syncInputAttributes() {
    document.querySelectorAll('input').forEach((inp) => {
      if (!isEditableInput(inp)) return;
      if (prefs.suppressOs) {
        inp.setAttribute('inputmode', 'none');
        if (isTouchEnv) {
          inp.dataset.vkbTouchReadonly = '1';
          inp.readOnly = true;
        } else if (inp.dataset.vkbTouchReadonly === '1') {
          inp.readOnly = false;
          delete inp.dataset.vkbTouchReadonly;
        }
      } else {
        if (inp.getAttribute('inputmode') === 'none') inp.removeAttribute('inputmode');
        if (inp.dataset.vkbTouchReadonly === '1') {
          inp.readOnly = false;
          delete inp.dataset.vkbTouchReadonly;
        }
      }
    });
  }

  function getInputLabel(inp) {
    if (!inp) return 'Hedef seçin';
    if (inp.id) {
      const lbl = document.querySelector(`label[for="${inp.id}"]`);
      if (lbl && lbl.textContent.trim()) return lbl.textContent.trim();
    }
    return inp.placeholder || inp.id || 'Metin Alanı';
  }

  function clampGeometry() {
    const maxW = Math.max(320, window.innerWidth - 16);
    const maxH = Math.max(190, window.innerHeight - 16);
    prefs.width = Math.max(320, Math.min(maxW, prefs.width));
    prefs.height = Math.max(190, Math.min(maxH, prefs.height));

    if (prefs.left === null || prefs.top === null) {
      prefs.left = Math.round((window.innerWidth - prefs.width) / 2);
      prefs.top = Math.max(12, window.innerHeight - prefs.height - 16);
    }
    prefs.left = Math.max(8, Math.min(window.innerWidth - prefs.width - 8, prefs.left));
    prefs.top = Math.max(8, Math.min(window.innerHeight - prefs.height - 8, prefs.top));

    panel.style.width = `${prefs.width}px`;
    panel.style.height = `${prefs.height}px`;
    panel.style.left = `${prefs.left}px`;
    panel.style.top = `${prefs.top}px`;
  }

  function renderToolbarState() {
    autoBtn.classList.toggle('active', prefs.autoOpen);
    osLockBtn.classList.toggle('active', prefs.suppressOs);
    if (headerToggleBtn) headerToggleBtn.classList.toggle('active', visible);

    panel.querySelectorAll('[data-size]').forEach((btn) => {
      const p = PRESETS[btn.dataset.size];
      const match = p && Math.abs(prefs.width - p.width) <= 20;
      btn.classList.toggle('active', Boolean(match));
    });

    targetBadge.textContent = activeInput ? getInputLabel(activeInput) : 'Giriş seçin';
  }

  const LAYOUTS = {
    abc: [
      ['1', '2', '3', '4', '5', '6', '7', '8', '9', '0', ':', '.'],
      ['q', 'w', 'e', 'r', 't', 'y', 'u', 'ı', 'o', 'p', 'ğ', 'ü'],
      ['a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l', 'ş', 'i'],
      [
        { label: '⇧', act: 'shift', cls: 'fn w-1-5' },
        'z', 'x', 'c', 'v', 'b', 'n', 'm', 'ö', 'ç',
        { label: '⌫', act: 'backspace', cls: 'fn danger w-1-5' },
      ],
      [
        { label: '?123', act: 'mode:sym', cls: 'fn w-1-5' },
        { label: '123', act: 'mode:num', cls: 'fn' },
        { label: '\\', val: '\\', cls: 'fn' },
        { label: '/', val: '/', cls: 'fn' },
        { label: 'BOŞLUK', val: ' ', cls: 'w-4' },
        { label: '◀', act: 'left', cls: 'fn' },
        { label: '▶', act: 'right', cls: 'fn' },
        { label: 'TEMİZLE', act: 'clear', cls: 'fn danger' },
        { label: 'TAMAM', act: 'enter', cls: 'primary w-1-5' },
      ],
    ],
    sym: [
      ['1', '2', '3', '4', '5', '6', '7', '8', '9', '0', '-', '_'],
      ['!', '@', '#', '$', '%', '^', '&', '*', '(', ')', '+', '='],
      ['\\', '/', ':', ';', '"', '\'', '<', '>', '?', ',', '.', '~'],
      [
        { label: 'ABC', act: 'mode:abc', cls: 'fn w-1-5' },
        '[', ']', '{', '}', '|', '`', '€', '₺',
        { label: '⌫', act: 'backspace', cls: 'fn danger w-2' },
      ],
      [
        { label: 'ABC', act: 'mode:abc', cls: 'fn w-1-5' },
        { label: '123', act: 'mode:num', cls: 'fn w-1-5' },
        { label: 'BOŞLUK', val: ' ', cls: 'w-4' },
        { label: '◀', act: 'left', cls: 'fn' },
        { label: '▶', act: 'right', cls: 'fn' },
        { label: 'TAMAM', act: 'enter', cls: 'primary w-2' },
      ],
    ],
    num: [
      ['1', '2', '3', '.', { label: '⌫', act: 'backspace', cls: 'fn danger w-1-5' }],
      ['4', '5', '6', ':', { label: 'TEMİZLE', act: 'clear', cls: 'fn danger w-1-5' }],
      ['7', '8', '9', '/', { label: '◀', act: 'left', cls: 'fn' }, { label: '▶', act: 'right', cls: 'fn' }],
      [
        { label: 'ABC', act: 'mode:abc', cls: 'fn w-1-5' },
        '0',
        '-',
        { label: '?123', act: 'mode:sym', cls: 'fn' },
        { label: 'TAMAM', act: 'enter', cls: 'primary w-2' },
      ],
    ],
  };

  function trUpper(ch) {
    if (ch === 'i') return 'İ';
    if (ch === 'ı') return 'I';
    return ch.toLocaleUpperCase('tr-TR');
  }

  function renderKeys() {
    const rows = LAYOUTS[mode] || LAYOUTS.abc;
    vkbBody.innerHTML = '';
    for (const row of rows) {
      const rowEl = document.createElement('div');
      rowEl.className = 'vkb-row';
      for (const spec of row) {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'vkb-key';
        if (typeof spec === 'string') {
          const out = (mode === 'abc' && shifted) ? trUpper(spec) : spec;
          btn.textContent = out;
          btn.dataset.val = out;
        } else {
          btn.textContent = spec.label;
          if (spec.cls) btn.className += ` ${spec.cls}`;
          if (spec.act) btn.dataset.act = spec.act;
          if (spec.val !== undefined) btn.dataset.val = spec.val;
          if (spec.act === 'shift' && shifted) btn.classList.add('active');
        }
        rowEl.appendChild(btn);
      }
      vkbBody.appendChild(rowEl);
    }
  }

  function showKeyboard(targetEl) {
    if (targetEl && isEditableInput(targetEl)) {
      activeInput = targetEl;
      if (targetEl.id === 'kokManualIpInput') {
        mode = 'num';
      } else if (mode === 'num') {
        mode = 'abc';
      }
    }
    visible = true;
    panel.classList.remove('hidden');
    clampGeometry();
    renderKeys();
    renderToolbarState();
  }

  function hideKeyboard() {
    visible = false;
    panel.classList.add('hidden');
    renderToolbarState();
  }

  function applyTextChange(mutateFn) {
    if (!activeInput || !document.body.contains(activeInput)) {
      const fallback = document.querySelector('#kokSsidInput');
      if (fallback) activeInput = fallback;
      else return;
    }
    const inp = activeInput;
    const val = inp.value || '';
    let start = typeof inp.selectionStart === 'number' ? inp.selectionStart : val.length;
    let end = typeof inp.selectionEnd === 'number' ? inp.selectionEnd : val.length;
    const res = mutateFn(val, start, end);
    inp.value = res.value;
    try {
      inp.setSelectionRange(res.cursor, res.cursor);
    } catch {}
    inp.dispatchEvent(new Event('input', { bubbles: true }));
    renderToolbarState();
  }

  function handleKeyAction(btn) {
    const act = btn.dataset.act;
    const val = btn.dataset.val;
    if (act === 'shift') {
      shifted = !shifted;
      renderKeys();
      return;
    }
    if (act && act.startsWith('mode:')) {
      mode = act.split(':')[1] || 'abc';
      renderKeys();
      return;
    }
    if (act === 'backspace') {
      applyTextChange((text, start, end) => {
        if (start !== end) {
          return { value: text.slice(0, start) + text.slice(end), cursor: start };
        }
        if (start <= 0) return { value: text, cursor: 0 };
        return { value: text.slice(0, start - 1) + text.slice(start), cursor: start - 1 };
      });
      return;
    }
    if (act === 'clear') {
      applyTextChange(() => ({ value: '', cursor: 0 }));
      return;
    }
    if (act === 'left') {
      applyTextChange((text, start) => ({ value: text, cursor: Math.max(0, start - 1) }));
      return;
    }
    if (act === 'right') {
      applyTextChange((text, start) => ({ value: text, cursor: Math.min(text.length, start + 1) }));
      return;
    }
    if (act === 'enter') {
      if (activeInput) {
        activeInput.dispatchEvent(new Event('change', { bubbles: true }));
        activeInput.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
        if (activeInput.id === 'kokManualIpInput') {
          document.getElementById('directConnectBtn')?.click();
        }
      }
      hideKeyboard();
      return;
    }
    if (val !== undefined) {
      applyTextChange((text, start, end) => ({
        value: text.slice(0, start) + val + text.slice(end),
        cursor: start + val.length,
      }));
      if (shifted && mode === 'abc') {
        shifted = false;
        renderKeys();
      }
    }
  }

  // Keep focus on the input when pressing keyboard keys
  vkbBody.addEventListener('pointerdown', (ev) => {
    const btn = ev.target.closest('.vkb-key');
    if (!btn) return;
    ev.preventDefault();
    handleKeyAction(btn);
  });

  // Toolbar controls
  panel.querySelectorAll('[data-size]').forEach((btn) => {
    btn.addEventListener('pointerdown', (ev) => ev.preventDefault());
    btn.addEventListener('click', () => {
      const preset = PRESETS[btn.dataset.size];
      if (!preset) return;
      prefs.width = preset.width;
      prefs.height = preset.height;
      clampGeometry();
      savePrefs();
      renderToolbarState();
    });
  });

  autoBtn.addEventListener('pointerdown', (ev) => ev.preventDefault());
  autoBtn.addEventListener('click', () => {
    prefs.autoOpen = !prefs.autoOpen;
    savePrefs();
    renderToolbarState();
  });

  osLockBtn.addEventListener('pointerdown', (ev) => ev.preventDefault());
  osLockBtn.addEventListener('click', () => {
    prefs.suppressOs = !prefs.suppressOs;
    syncInputAttributes();
    savePrefs();
    renderToolbarState();
  });

  closeBtn.addEventListener('click', hideKeyboard);

  if (headerToggleBtn) {
    headerToggleBtn.addEventListener('click', () => {
      if (visible) hideKeyboard();
      else showKeyboard(activeInput || document.getElementById('kokSsidInput'));
    });
  }

  // Dragging panel by header
  let dragState = null;
  dragHandle.addEventListener('pointerdown', (ev) => {
    if (ev.target.closest('button')) return;
    ev.preventDefault();
    dragHandle.setPointerCapture(ev.pointerId);
    dragState = {
      startX: ev.clientX,
      startY: ev.clientY,
      origLeft: prefs.left ?? panel.offsetLeft,
      origTop: prefs.top ?? panel.offsetTop,
    };
  });
  dragHandle.addEventListener('pointermove', (ev) => {
    if (!dragState) return;
    prefs.left = dragState.origLeft + (ev.clientX - dragState.startX);
    prefs.top = dragState.origTop + (ev.clientY - dragState.startY);
    clampGeometry();
  });
  dragHandle.addEventListener('pointerup', () => {
    if (!dragState) return;
    dragState = null;
    savePrefs();
  });

  // Resizing panel from bottom-right corner
  let resizeState = null;
  resizeHandle.addEventListener('pointerdown', (ev) => {
    ev.preventDefault();
    ev.stopPropagation();
    resizeHandle.setPointerCapture(ev.pointerId);
    resizeState = {
      startX: ev.clientX,
      startY: ev.clientY,
      origW: prefs.width,
      origH: prefs.height,
    };
  });
  resizeHandle.addEventListener('pointermove', (ev) => {
    if (!resizeState) return;
    prefs.width = resizeState.origW + (ev.clientX - resizeState.startX);
    prefs.height = resizeState.origH + (ev.clientY - resizeState.startY);
    clampGeometry();
    renderToolbarState();
  });
  resizeHandle.addEventListener('pointerup', () => {
    if (!resizeState) return;
    resizeState = null;
    savePrefs();
  });

  // Track input focus/clicks across the whole app
  document.addEventListener('focusin', (ev) => {
    if (isEditableInput(ev.target)) {
      activeInput = ev.target;
      if (prefs.autoOpen) {
        showKeyboard(ev.target);
      } else {
        renderToolbarState();
      }
    }
  });
  document.addEventListener('pointerdown', (ev) => {
    if (isEditableInput(ev.target)) {
      activeInput = ev.target;
      if (prefs.autoOpen) {
        showKeyboard(ev.target);
      }
    }
  });

  window.addEventListener('resize', () => {
    if (visible) clampGeometry();
  });

  // Expose API cleanly if needed by future screens
  window.PqsVirtualKeyboard = {
    open: showKeyboard,
    close: hideKeyboard,
    toggle: () => (visible ? hideKeyboard() : showKeyboard(activeInput)),
    syncInputs: syncInputAttributes,
  };

  syncInputAttributes();
  renderKeys();
  renderToolbarState();
})();
