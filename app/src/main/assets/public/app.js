'use strict';

(() => {
  let state = null;
  let ws = null;
  let activeView = 'quad'; // 'quad' | 'slider' | 'control'
  let tapFocusArmed = false;
  let mezoArmPoint = null; // null | 1 | 2
  let lastTapTrackCam = null;
  let dragTrack = null;
  let activeSpeakerHold = null;

  const monitoredSlots = new Set();
  let masterVolume = 1.0;

  // WebAudio Multi-Camera Live PCM Mixer
  let audioCtx = null;
  let masterGain = null;
  let compressor = null;
  const slotGains = new Map();
  const slotCursors = new Map();

  function ensureAudioEngine() {
    if (!audioCtx) {
      const AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) return null;
      audioCtx = new AC({ sampleRate: 22050 });
      compressor = audioCtx.createDynamicsCompressor();
      compressor.threshold.value = -12;
      compressor.knee.value = 10;
      compressor.ratio.value = 4;
      compressor.attack.value = 0.004;
      compressor.release.value = 0.15;
      masterGain = audioCtx.createGain();
      masterGain.gain.value = masterVolume;
      compressor.connect(masterGain);
      masterGain.connect(audioCtx.destination);
    }
    if (audioCtx.state === 'suspended') {
      audioCtx.resume().catch(() => {});
    }
    return audioCtx;
  }

  function pushAudioPcm(arrayBuf) {
    if (!audioCtx || audioCtx.state !== 'running' || arrayBuf.byteLength < 4) return;
    const view = new Uint8Array(arrayBuf);
    const slotId = view[0];
    if (!monitoredSlots.has(slotId)) return;

    const pcmBytes = arrayBuf.byteLength - 2;
    const sampleCount = Math.floor(pcmBytes / 2);
    if (sampleCount <= 0) return;
    const int16 = new Int16Array(arrayBuf, 2, sampleCount);
    const audioBuf = audioCtx.createBuffer(1, sampleCount, 22050);
    const ch = audioBuf.getChannelData(0);
    for (let i = 0; i < sampleCount; i++) {
      ch[i] = int16[i] / 32768;
    }

    let gain = slotGains.get(slotId);
    if (!gain) {
      gain = audioCtx.createGain();
      gain.gain.value = 1.0;
      gain.connect(compressor);
      slotGains.set(slotId, gain);
    }

    const src = audioCtx.createBufferSource();
    src.buffer = audioBuf;
    src.connect(gain);

    const now = audioCtx.currentTime;
    let cursor = slotCursors.get(slotId) ?? 0;
    if (cursor < now || cursor > now + 0.22) {
      cursor = now + 0.045;
    }
    src.start(cursor);
    slotCursors.set(slotId, cursor + audioBuf.duration);
  }

  function toggleSlotAudio(camId) {
    if (monitoredSlots.has(camId)) {
      monitoredSlots.delete(camId);
      slotCursors.delete(camId);
    } else {
      monitoredSlots.add(camId);
    }
    syncMonitorSubscription();
    renderAll();
  }

  function syncMonitorSubscription() {
    if (monitoredSlots.size > 0) ensureAudioEngine();
    sendWs({ type: 'audio.monitor', slots: Array.from(monitoredSlots) });
    renderAudioHeaderButton();
  }

  function renderAudioHeaderButton() {
    if (!els.monitorAllBtn) return;
    const count = monitoredSlots.size;
    els.monitorAllBtn.classList.toggle('audio-on', count > 0);
    els.monitorAllBtn.textContent = count > 0 ? `🔊 Dinleniyor (${count})` : '🔇 Ses: Kapalı';
  }

  const els = {
    networkPill: document.getElementById('networkPill'),
    navTabs: document.getElementById('navTabs'),
    navSliderChip: document.getElementById('navSliderChip'),
    viewQuad: document.getElementById('viewQuad'),
    viewSlider: document.getElementById('viewSlider'),
    viewControl: document.getElementById('viewControl'),
    fpsSyncSelect: document.getElementById('fpsSyncSelect'),
    monitorAllBtn: document.getElementById('monitorAllBtn'),
    masterVolumeSlider: document.getElementById('masterVolumeSlider'),
    openBleBtn: document.getElementById('openBleBtn'),
    openRecDirBtn: document.getElementById('openRecDirBtn'),
    toggleDumlBtn: document.getElementById('toggleDumlBtn'),
    pcRecAllBtn: document.getElementById('pcRecAllBtn'),
    recAllBtn: document.getElementById('recAllBtn'),
    demoToggleBtn: document.getElementById('demoToggleBtn'),

    // Quad view & Solo over-video HUD
    cameraGrid: document.getElementById('cameraGrid'),
    soloPtzHud: document.getElementById('soloPtzHud'),
    soloHudTitle: document.getElementById('soloHudTitle'),
    soloHudTelemetry: document.getElementById('soloHudTelemetry'),
    soloExitBtn: document.getElementById('soloExitBtn'),
    soloJoystickPad: document.getElementById('soloJoystickPad'),
    soloJoystickKnob: document.getElementById('soloJoystickKnob'),
    soloResetAngleBtn: document.getElementById('soloResetAngleBtn'),
    soloFlip180Btn: document.getElementById('soloFlip180Btn'),
    soloZoomSlider: document.getElementById('soloZoomSlider'),

    // Slider & Motion view
    sliderSlotSelect: document.getElementById('sliderSlotSelect'),
    sliderCamStatusBadge: document.getElementById('sliderCamStatusBadge'),
    sliderCamTelemetry: document.getElementById('sliderCamTelemetry'),
    sliderMezoArmF1Btn: document.getElementById('sliderMezoArmF1Btn'),
    sliderMezoArmF2Btn: document.getElementById('sliderMezoArmF2Btn'),
    sliderCamRecBtn: document.getElementById('sliderCamRecBtn'),
    sliderCamAudioBtn: document.getElementById('sliderCamAudioBtn'),
    sliderPreviewStage: document.getElementById('sliderPreviewStage'),
    sliderPreviewCanvas: document.getElementById('sliderPreviewCanvas'),
    sliderPreviewStream: document.getElementById('sliderPreviewStream'),
    mezoMarkerF1: document.getElementById('mezoMarkerF1'),
    mezoMarkerF2: document.getElementById('mezoMarkerF2'),
    mezoArmBanner: document.getElementById('mezoArmBanner'),
    sliderJoystickPad: document.getElementById('sliderJoystickPad'),
    sliderJoystickKnob: document.getElementById('sliderJoystickKnob'),
    sliderResetAngleBtn: document.getElementById('sliderResetAngleBtn'),
    sliderGoControlBtn: document.getElementById('sliderGoControlBtn'),
    sliderZoomReadout: document.getElementById('sliderZoomReadout'),
    sliderZoomSlider: document.getElementById('sliderZoomSlider'),
    motionPhaseBadge: document.getElementById('motionPhaseBadge'),
    motionProgressFill: document.getElementById('motionProgressFill'),
    motionTimerReadout: document.getElementById('motionTimerReadout'),
    motionGotoABtn: document.getElementById('motionGotoABtn'),
    motionStartBtn: document.getElementById('motionStartBtn'),
    motionStopBtn: document.getElementById('motionStopBtn'),
    motionGotoBBtn: document.getElementById('motionGotoBBtn'),
    motionSwapBtn: document.getElementById('motionSwapBtn'),
    captureABtn: document.getElementById('captureABtn'),
    captureBBtn: document.getElementById('captureBBtn'),
    ptAPan: document.getElementById('ptAPan'),
    ptATilt: document.getElementById('ptATilt'),
    ptAZoom: document.getElementById('ptAZoom'),
    ptASlideCm: document.getElementById('ptASlideCm'),
    ptBPan: document.getElementById('ptBPan'),
    ptBTilt: document.getElementById('ptBTilt'),
    ptBZoom: document.getElementById('ptBZoom'),
    ptBSlideCm: document.getElementById('ptBSlideCm'),
    motionDurationInput: document.getElementById('motionDurationInput'),
    motionEasingSelect: document.getElementById('motionEasingSelect'),
    motionLoopSelect: document.getElementById('motionLoopSelect'),
    motionAlignChk: document.getElementById('motionAlignChk'),
    motionAutoRecChk: document.getElementById('motionAutoRecChk'),
    sliderHardwareStatus: document.getElementById('sliderHardwareStatus'),
    sliderScanBtn: document.getElementById('sliderScanBtn'),
    sliderConnectBtn: document.getElementById('sliderConnectBtn'),
    sliderDisconnectBtn: document.getElementById('sliderDisconnectBtn'),
    sliderSyncChk: document.getElementById('sliderSyncChk'),
    sliderDevicesMini: document.getElementById('sliderDevicesMini'),
    sliderPosReadout: document.getElementById('sliderPosReadout'),
    sliderRailRange: document.getElementById('sliderRailRange'),
    sliderJogLeftBtn: document.getElementById('sliderJogLeftBtn'),
    sliderJogStopBtn: document.getElementById('sliderJogStopBtn'),
    sliderJogRightBtn: document.getElementById('sliderJogRightBtn'),
    sliderSpeedInput: document.getElementById('sliderSpeedInput'),
    mezoStatusReadout: document.getElementById('mezoStatusReadout'),
    mezoPull1Btn: document.getElementById('mezoPull1Btn'),
    mezoPull2Btn: document.getElementById('mezoPull2Btn'),
    mezoSyncChk: document.getElementById('mezoSyncChk'),
    mezoTriggerPctInput: document.getElementById('mezoTriggerPctInput'),
    saveMotionSetupBtn: document.getElementById('saveMotionSetupBtn'),
    motionSetupsList: document.getElementById('motionSetupsList'),

    // Camera Control & Setup Studio view
    targetTabs: document.getElementById('targetTabs'),
    syncAllControlBtn: document.getElementById('syncAllControlBtn'),
    controlCamName: document.getElementById('controlCamName'),
    controlRenameBtn: document.getElementById('controlRenameBtn'),
    panelTelemetry: document.getElementById('panelTelemetry'),
    controlRecBtn: document.getElementById('controlRecBtn'),
    controlPcRecBtn: document.getElementById('controlPcRecBtn'),
    controlAudioBtn: document.getElementById('controlAudioBtn'),
    controlRefreshTelBtn: document.getElementById('controlRefreshTelBtn'),
    controlPreviewStage: document.getElementById('controlPreviewStage'),
    controlPreviewCanvas: document.getElementById('controlPreviewCanvas'),
    controlPreviewStream: document.getElementById('controlPreviewStream'),
    joystickPad: document.getElementById('joystickPad'),
    joystickKnob: document.getElementById('joystickKnob'),
    resetAngleBtn: document.getElementById('resetAngleBtn'),
    flip180Btn: document.getElementById('flip180Btn'),
    zoomReadout: document.getElementById('zoomReadout'),
    zoomSlider: document.getElementById('zoomSlider'),
    afStatusReadout: document.getElementById('afStatusReadout'),
    tapFocusModeBtn: document.getElementById('tapFocusModeBtn'),
    afTrackRow: document.getElementById('afTrackRow'),
    controlSpeakerGrid: document.getElementById('controlSpeakerGrid'),
    presetsList: document.getElementById('presetsList'),
    savePresetBtn: document.getElementById('savePresetBtn'),
    saveSetupProfileBtn: document.getElementById('saveSetupProfileBtn'),
    setupProfilesList: document.getElementById('setupProfilesList'),
    setupTargetBadge: document.getElementById('setupTargetBadge'),
    setShootingMode: document.getElementById('setShootingMode'),
    setResolutionKey: document.getElementById('setResolutionKey'),
    setFps: document.getElementById('setFps'),
    setColorProfile: document.getElementById('setColorProfile'),
    setExposureMode: document.getElementById('setExposureMode'),
    setShutterDenom: document.getElementById('setShutterDenom'),
    setManualIso: document.getElementById('setManualIso'),
    setIsoMax: document.getElementById('setIsoMax'),
    setEvLabel: document.getElementById('setEvLabel'),
    setAudioChannel: document.getElementById('setAudioChannel'),
    setWbMode: document.getElementById('setWbMode'),
    wbKelvinWrap: document.getElementById('wbKelvinWrap'),
    wbKelvinReadout: document.getElementById('wbKelvinReadout'),
    setWbKelvin: document.getElementById('setWbKelvin'),

    // Drawers & Modals
    dumlDrawer: document.getElementById('dumlDrawer'),
    closeDumlBtn: document.getElementById('closeDumlBtn'),
    dumlLogList: document.getElementById('dumlLogList'),
    bleModal: document.getElementById('bleModal'),
    closeBleBtn: document.getElementById('closeBleBtn'),
    bleSlotSelect: document.getElementById('bleSlotSelect'),
    bleSsidInput: document.getElementById('bleSsidInput'),
    blePassInput: document.getElementById('blePassInput'),
    bleManualIpInput: document.getElementById('bleManualIpInput'),
    bleQualitySelect: document.getElementById('bleQualitySelect'),
    runBleScanBtn: document.getElementById('runBleScanBtn'),
    bleScanStatus: document.getElementById('bleScanStatus'),
    bleDevicesList: document.getElementById('bleDevicesList'),
    recDirModal: document.getElementById('recDirModal'),
    closeRecDirBtn: document.getElementById('closeRecDirBtn'),
    recDirInput: document.getElementById('recDirInput'),
    browseRecDirBtn: document.getElementById('browseRecDirBtn'),
    saveRecDirBtn: document.getElementById('saveRecDirBtn'),
    exploreRecDirBtn: document.getElementById('exploreRecDirBtn'),
    recDirStatus: document.getElementById('recDirStatus'),
  };

  function sendWs(payload) {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(payload));
    }
  }

  function formatTimer(sec) {
    const m = String(Math.floor(sec / 60)).padStart(2, '0');
    const s = String(sec % 60).padStart(2, '0');
    return `${m}:${s}`;
  }

  function formatAngle(deg) {
    const r = Math.round(deg || 0);
    return r > 0 ? `+${r}°` : `${r}°`;
  }

  function setInputIfIdle(el, val) {
    if (!el || document.activeElement === el) return;
    const str = String(val);
    if (el.value !== str) el.value = str;
  }

  function setActiveView(viewName) {
    activeView = ['quad', 'slider', 'control'].includes(viewName) ? viewName : 'quad';
    els.navTabs.querySelectorAll('.nav-tab').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.view === activeView);
    });
    els.viewQuad.classList.toggle('active', activeView === 'quad');
    els.viewSlider.classList.toggle('active', activeView === 'slider');
    els.viewControl.classList.toggle('active', activeView === 'control');
    syncPreviewStreams();
    renderAll();
  }

  function setStreamElementSrc(imgEl, cam, shouldStream) {
    if (!imgEl) return;
    if (shouldStream && cam && cam.online && cam.streaming) {
      const targetSrc = `/api/stream/${cam.id}.mjpeg`;
      if (imgEl.getAttribute('src') !== targetSrc) {
        imgEl.setAttribute('src', targetSrc);
      }
      imgEl.classList.remove('hidden');
    } else {
      if (imgEl.hasAttribute('src')) {
        imgEl.removeAttribute('src');
      }
      imgEl.classList.add('hidden');
    }
  }

  function syncPreviewStreams() {
    if (!state) return;
    // Quad streams
    els.cameraGrid.querySelectorAll('.cam-tile').forEach((tile) => {
      const camId = Number(tile.dataset.camId);
      const cam = state.cameras.find((c) => c.id === camId);
      const img = tile.querySelector('[data-role="videoStream"]');
      setStreamElementSrc(img, cam, activeView === 'quad');
    });
    // Slider view stream
    const sliderCam = state.cameras.find((c) => c.id === (state.sliderSlotId || 4));
    setStreamElementSrc(els.sliderPreviewStream, sliderCam, activeView === 'slider');
    // Control view stream
    const ctrlCam = state.cameras.find((c) => c.id === state.selectedCameraId);
    setStreamElementSrc(els.controlPreviewStream, ctrlCam, activeView === 'control');
  }

  function getVideoContentRect(tile, cam) {
    const tileRect = tile.getBoundingClientRect();
    if (!tileRect.width || !tileRect.height) {
      return { left: 0, top: 0, width: 1, height: 1, tileLeft: 0, tileTop: 0 };
    }
    const streamImg = tile.querySelector('[data-role="videoStream"]');
    let aspect = cam.orientation === 'portrait' ? 9 / 16 : 16 / 9;
    if (cam.streaming && streamImg && streamImg.naturalWidth > 0 && streamImg.naturalHeight > 0) {
      aspect = streamImg.naturalWidth / streamImg.naturalHeight;
    } else if (cam.videoWidth > 0 && cam.videoHeight > 0) {
      aspect = cam.videoWidth / cam.videoHeight;
    }
    const tileAspect = tileRect.width / tileRect.height;
    let width = tileRect.width;
    let height = tileRect.height;
    let left = 0;
    let top = 0;
    if (tileAspect > aspect) {
      height = tileRect.height;
      width = height * aspect;
      left = (tileRect.width - width) / 2;
    } else {
      width = tileRect.width;
      height = width / aspect;
      top = (tileRect.height - height) / 2;
    }
    return {
      left,
      top,
      width: Math.max(1, width),
      height: Math.max(1, height),
      tileLeft: tileRect.left,
      tileTop: tileRect.top,
    };
  }

  function syncOverlayForTile(tile, cam) {
    const vp = tile.querySelector('[data-role="overlayViewport"]');
    if (!vp) return;
    const rect = getVideoContentRect(tile, cam);
    vp.style.left = `${rect.left}px`;
    vp.style.top = `${rect.top}px`;
    vp.style.width = `${rect.width}px`;
    vp.style.height = `${rect.height}px`;

    const boxEl = tile.querySelector('[data-role="trackBoxOverlay"]');
    if (boxEl) {
      const showBox = Boolean(cam.activeTrack && cam.trackBox);
      boxEl.classList.toggle('hidden', !showBox);
      if (showBox) {
        boxEl.style.left = `${(cam.trackBox.x * 100).toFixed(2)}%`;
        boxEl.style.top = `${(cam.trackBox.y * 100).toFixed(2)}%`;
        boxEl.style.width = `${((cam.trackBox.w || 0.16) * 100).toFixed(2)}%`;
        boxEl.style.height = `${((cam.trackBox.h || 0.24) * 100).toFixed(2)}%`;
      }
    }

    const focusEl = tile.querySelector('[data-role="focusReticle"]');
    if (focusEl) {
      const recent = cam.focusPoint && (!cam.focusPoint.ts || Date.now() - cam.focusPoint.ts < 3500);
      focusEl.classList.toggle('hidden', !recent);
      if (recent) {
        focusEl.style.left = `${(cam.focusPoint.x * 100).toFixed(2)}%`;
        focusEl.style.top = `${(cam.focusPoint.y * 100).toFixed(2)}%`;
      }
    }
  }

  function connectWebSocket() {
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    ws = new WebSocket(`${proto}//${location.host}/ws`);
    ws.binaryType = 'arraybuffer';

    ws.addEventListener('open', () => {
      if (monitoredSlots.size > 0) {
        sendWs({ type: 'audio.monitor', slots: Array.from(monitoredSlots) });
      }
    });

    ws.addEventListener('message', (ev) => {
      if (ev.data instanceof ArrayBuffer) {
        pushAudioPcm(ev.data);
        return;
      }
      const msg = JSON.parse(ev.data);
      if (msg.type === 'state') {
        state = msg.data;
        renderAll();
      } else if (msg.type === 'vu' && msg.data) {
        updateTileVu(msg.data.id, msg.data.level, msg.data.peak, msg.data.db);
      }
    });

    ws.addEventListener('close', () => {
      setTimeout(connectWebSocket, 1000);
    });
  }

  function updateTileVu(camId, level = 0, peak = 0, db = -60) {
    const tile = els.cameraGrid.querySelector(`.cam-tile[data-cam-id="${camId}"]`);
    if (!tile) return;
    const fillEl = tile.querySelector('[data-role="vuFill"]');
    const peakEl = tile.querySelector('[data-role="vuPeak"]');
    const dbEl = tile.querySelector('[data-role="vuDb"]');
    const wrapEl = tile.querySelector('[data-role="vuWrap"]');
    const pct = Math.max(0, Math.min(100, Math.round(level * 100)));
    const peakPct = Math.max(0, Math.min(98, Math.round(peak * 100)));
    if (fillEl) fillEl.style.clipPath = `inset(${100 - pct}% 0 0 0)`;
    if (peakEl) peakEl.style.bottom = `${peakPct}%`;
    if (dbEl) dbEl.textContent = db <= -58 ? '-∞' : `${Math.round(db)}`;
    if (wrapEl) wrapEl.classList.toggle('hot', db > -6);
  }

  function renderAll() {
    if (!state) return;

    els.networkPill.textContent = `${state.liveCount}/${state.totalSlots} Live • ${state.ssid} • ${state.hostIp}`;
    els.fpsSyncSelect.value = String(state.syncedFps);
    els.pcRecAllBtn.classList.toggle('recording', Boolean(state.anyPcRecording));
    els.pcRecAllBtn.textContent = state.anyPcRecording ? 'STOP PC ISO' : 'PC ISO';
    els.recAllBtn.classList.toggle('recording', state.anyRecording);
    els.recAllBtn.textContent = state.anyRecording ? 'STOP ALL' : 'REC ALL';
    els.demoToggleBtn.classList.toggle('active', state.demoMode);

    const sliderCamId = state.sliderSlotId || 4;
    const slBadge = state.slider?.connected
      ? `Cam ${sliderCamId} • ${Number(state.slider.slideCm || 0).toFixed(1)}cm`
      : `Cam ${sliderCamId}`;
    els.navSliderChip.textContent = slBadge;

    if (activeView === 'quad') {
      renderCameraGrid();
      renderSoloHud();
    } else if (activeView === 'slider') {
      renderSliderView();
    } else if (activeView === 'control') {
      renderControlView();
    }
    syncPreviewStreams();
    renderDumlLog();
  }

  function captureCameraThumbnailDataUrl(camId) {
    try {
      const tile = els.cameraGrid.querySelector(`.cam-tile[data-cam-id="${camId}"]`);
      const tileImg = tile?.querySelector('[data-role="videoStream"]');
      const tileCanvas = tile?.querySelector('.cam-canvas');
      const ctrlImg = state?.selectedCameraId === camId ? els.controlPreviewStream : null;
      const ctrlCanvas = state?.selectedCameraId === camId ? els.controlPreviewCanvas : null;

      let source = null;
      let sw = 0;
      let sh = 0;

      for (const img of [tileImg, ctrlImg]) {
        if (img && !img.classList.contains('hidden') && img.naturalWidth > 0 && img.naturalHeight > 0) {
          source = img;
          sw = img.naturalWidth;
          sh = img.naturalHeight;
          break;
        }
      }
      if (!source) {
        for (const cv of [tileCanvas, ctrlCanvas]) {
          if (cv && cv.width > 0 && cv.height > 0) {
            source = cv;
            sw = cv.width;
            sh = cv.height;
            break;
          }
        }
      }
      if (!source) return null;

      const tw = 144;
      const th = 84;
      const off = document.createElement('canvas');
      off.width = tw;
      off.height = th;
      const ctx = off.getContext('2d');
      ctx.fillStyle = '#070b12';
      ctx.fillRect(0, 0, tw, th);

      const scale = Math.max(tw / sw, th / sh);
      const dw = sw * scale;
      const dh = sh * scale;
      const dx = (tw - dw) / 2;
      const dy = (th - dh) / 2;
      ctx.drawImage(source, dx, dy, dw, dh);
      return off.toDataURL('image/jpeg', 0.72);
    } catch {
      return null;
    }
  }

  function syncSpeakerBarInPlace(spWrap) {
    if (!spWrap) return;
    if (spWrap.dataset.built !== '1') {
      spWrap.dataset.built = '1';
      spWrap.innerHTML = `
        <div class="cam2-speaker-bar">
          ${['A', 'B', 'C', 'D']
            .map(
              (k) =>
                `<button class="spk-btn" data-action="speakerBtn" data-slot-key="${k}">` +
                `<img class="spk-thumb hidden" data-role="spkThumb" alt="" />` +
                `<span class="spk-key-badge">${k}</span>` +
                `</button>`
            )
            .join('')}
        </div>
      `;
    }
    const sp = state.speakerPresets || {};
    const active = state.activeSpeakerPreset || null;
    spWrap.querySelectorAll('.spk-btn').forEach((btn) => {
      const k = btn.dataset.slotKey;
      const p = sp[k] || { pan: 0, tilt: 0, zoom: 1, saved: false, thumbnail: null };
      btn.classList.toggle('saved', Boolean(p.saved));
      btn.classList.toggle('active', active === k);
      const thumbImg = btn.querySelector('[data-role="spkThumb"]');
      if (thumbImg) {
        if (p.thumbnail) {
          if (thumbImg.getAttribute('src') !== p.thumbnail) {
            thumbImg.setAttribute('src', p.thumbnail);
          }
          thumbImg.classList.remove('hidden');
        } else {
          thumbImg.classList.add('hidden');
        }
      }
      btn.title = `Konuşmacı ${k} (${p.pan}° / ${p.tilt}° / ${Number(p.zoom || 1).toFixed(1)}x)\n• Tek bas: Konuma git\n• 3 sn basılı tut: Şu anki ekran görüntüsü & konumu kaydet`;
    });
  }

  function promptRenameCamera(camId) {
    const cam = state?.cameras.find((c) => c.id === Number(camId));
    if (!cam) return;
    const current = cam.customName || cam.name || `Cam ${cam.id}`;
    const next = window.prompt(
      `Cam ${cam.id} için yeni ad girin (varsayılana dönmek için boş bırakın):`,
      current
    );
    if (next === null) return;
    sendWs({ type: 'camera.rename', cameraId: cam.id, name: next.trim() });
  }

  function renderCameraGrid() {
    const soloId = state.soloCameraId;
    const sliderSlotId = state.sliderSlotId || 4;
    els.cameraGrid.classList.toggle('solo-mode', soloId !== null);

    const visibleCameras =
      soloId !== null ? state.cameras.filter((c) => c.id === soloId) : state.cameras;

    const signature = visibleCameras.map((c) => `${c.id}:${c.online}:${soloId}:${sliderSlotId}`).join('|');
    if (els.cameraGrid.dataset.sig !== signature) {
      els.cameraGrid.dataset.sig = signature;
      els.cameraGrid.innerHTML = '';

      for (const cam of visibleCameras) {
        const tile = document.createElement('div');
        tile.className = 'cam-tile';
        tile.dataset.camId = String(cam.id);

        if (!cam.online) {
          tile.innerHTML = `
            <div class="cam-top-bar">
              <div class="cam-top-left">
                <span class="cam-name cam-name-editable" data-role="offlineName" data-action="renameCam" title="Kamera adını değiştir">${cam.slotLabel}</span>
                <button class="icon-btn cam-rename-btn" data-action="renameCam" title="Kamera adını değiştir">✎</button>
                ${cam.id === sliderSlotId ? '<span class="badge-slider-cam">🎞 SLIDER CAM</span>' : ''}
              </div>
              <div class="cam-top-right">
                ${cam.id === sliderSlotId ? '<button class="tile-btn tile-btn-slider" data-action="openSlider">🎞 Slider</button>' : ''}
              </div>
            </div>
            <div class="cam-offline-body">
              <span>Camera ${cam.id} Offline</span>
              <button class="btn btn-primary connect-slot-btn" data-cam-id="${cam.id}">Connect Camera</button>
            </div>
          `;
        } else {
          const isCam2 = cam.id === 2;
          const isSliderCam = cam.id === sliderSlotId;
          tile.innerHTML = `
            <canvas class="cam-canvas" data-cam-id="${cam.id}"></canvas>
            <img class="cam-video-stream hidden" data-role="videoStream" alt="${cam.name} live stream" />
            <div class="cam-overlay-stage">
              <div class="cam-overlay-viewport" data-role="overlayViewport">
                <div class="track-box-overlay hidden" data-role="trackBoxOverlay"></div>
                <div class="track-drag-overlay hidden" data-role="trackDragOverlay"></div>
                <div class="focus-reticle-overlay hidden" data-role="focusReticle"></div>
              </div>
            </div>
            <div class="cam-top-bar">
              <div class="cam-top-left">
                <span class="cam-name cam-name-editable" data-role="name" data-action="renameCam" title="Kamera adını değiştirmek için tıklayın"></span>
                <button class="icon-btn cam-rename-btn" data-action="renameCam" title="Kamera adını değiştir">✎</button>
                <span class="badge badge-model" data-role="model"></span>
                <span class="badge badge-fps" data-role="targetFps"></span>
                <span class="badge badge-orient" data-role="orient" data-action="toggleOrient" title="Otomatik yön algılama"></span>
                <span class="badge badge-zoom" data-role="zoom"></span>
                ${isSliderCam ? '<span class="badge-slider-cam">🎞 SLIDER CAM</span>' : ''}
              </div>
              <div class="cam-top-center">
                <button class="tile-btn tile-btn-top" data-action="rec">• REC</button>
                <button class="tile-btn tile-btn-top" data-action="pcRec">PC ISO</button>
              </div>
              <div class="cam-top-right">
                <span class="badge badge-pc-rec hidden" data-role="pcRecTimer"></span>
                <span class="badge badge-rec hidden" data-role="recTimer"></span>
                <span class="cam-stat" data-role="liveFps"></span>
                <button class="icon-btn" data-action="openControl" title="Kamera Kontrol & Ayarlara Git">🎛</button>
                <button class="icon-btn" data-action="recenter" title="Açıyı Merkezle">↺</button>
                <button class="icon-btn" data-action="disconnect" title="Bağlantıyı Kes">✕</button>
              </div>
            </div>
            <div class="cam-middle-hud">
              <div class="cam-middle-left">
                <div class="bat-meter-wrap" data-role="batWrap" title="Kamera Pil Seviyesi (%)">
                  <div class="bat-bar-bg">
                    <div class="bat-bar-fill" data-role="batFill"></div>
                  </div>
                  <span class="bat-pct" data-role="batPct">100%</span>
                </div>
              </div>
              <div class="cam-middle-center">
                <div class="track-banner hidden" data-role="trackBanner">
                  ActiveTrack Kilitli (Hedefe dokunun veya Track ✕)
                </div>
              </div>
              <div class="cam-middle-right">
                <div class="vu-meter-wrap" data-role="vuWrap" title="Mikrofon Ses Seviyesi (dBFS)">
                  <div class="vu-bar-bg">
                    <div class="vu-bar-fill" data-role="vuFill"></div>
                    <div class="vu-peak-tick" data-role="vuPeak"></div>
                  </div>
                  <span class="vu-db" data-role="vuDb">-∞</span>
                </div>
                <div class="angle-hud" data-role="angleHud">PAN 0° TILT 0°</div>
              </div>
            </div>
            <div class="cam-bottom-bar">
              <div class="cam-bottom-left">
                ${isCam2 ? '<span data-role="cam2SpeakerWrap"></span>' : '<span class="quick-presets-slot" data-role="quickPresets"></span>'}
              </div>
              <div class="cam-bottom-right">
                ${isSliderCam ? '<button class="tile-btn tile-btn-slider" data-action="openSlider">🎞 Slider</button>' : ''}
                <button class="tile-btn audio-btn" data-action="toggleAudio" title="Mikrofon dinle/kapat">🔇</button>
                <button class="tile-btn" data-action="focusTap" title="Videoda noktaya netle">AF</button>
                <button class="tile-btn" data-action="track">Track</button>
                <button class="tile-btn" data-action="solo">Solo</button>
              </div>
            </div>
          `;
        }
        els.cameraGrid.appendChild(tile);
      }
    }

    for (const cam of visibleCameras) {
      const tile = els.cameraGrid.querySelector(`.cam-tile[data-cam-id="${cam.id}"]`);
      if (!tile) continue;

      tile.classList.toggle('selected', cam.id === state.selectedCameraId);
      tile.classList.toggle('recording', cam.online && cam.recording);
      tile.classList.toggle('portrait', cam.online && cam.orientation === 'portrait');

      if (!cam.online) {
        const offNameEl = tile.querySelector('[data-role="offlineName"]');
        if (offNameEl) offNameEl.textContent = cam.slotLabel;
        continue;
      }

      const nameEl = tile.querySelector('[data-role="name"]');
      if (nameEl) {
        nameEl.textContent = cam.name;
        if (cam.deviceName && cam.customName) {
          nameEl.title = `${cam.customName} (Cihaz: ${cam.deviceName}) — Adı değiştirmek için tıklayın`;
        }
      }
      const modelEl = tile.querySelector('[data-role="model"]');
      modelEl.textContent = cam.model;
      modelEl.classList.toggle('p3', cam.model === 'P3');

      tile.querySelector('[data-role="targetFps"]').textContent = `${cam.targetFps}p`;
      const orientEl = tile.querySelector('[data-role="orient"]');
      if (orientEl) {
        const isPort = cam.orientation === 'portrait';
        orientEl.textContent = isPort ? '9:16' : '16:9';
        orientEl.classList.toggle('portrait', isPort);
      }
      tile.querySelector('[data-role="zoom"]').textContent = `${cam.zoom.toFixed(1)}x`;
      tile.querySelector('[data-role="liveFps"]').textContent = `${cam.liveFps}fps`;

      const batPct = Math.max(0, Math.min(100, Math.round(cam.battery ?? 100)));
      const batWrap = tile.querySelector('[data-role="batWrap"]');
      const batFill = tile.querySelector('[data-role="batFill"]');
      const batPctEl = tile.querySelector('[data-role="batPct"]');
      if (batFill) batFill.style.clipPath = `inset(${100 - batPct}% 0 0 0)`;
      if (batPctEl) batPctEl.textContent = `${batPct}%`;
      if (batWrap) {
        batWrap.classList.toggle('med', batPct <= 40 && batPct > 20);
        batWrap.classList.toggle('low', batPct <= 20);
      }

      const recTimer = tile.querySelector('[data-role="recTimer"]');
      recTimer.classList.toggle('hidden', !cam.recording);
      recTimer.textContent = `● REC ${formatTimer(cam.recSeconds)}`;

      const pcRecTimer = tile.querySelector('[data-role="pcRecTimer"]');
      if (pcRecTimer) {
        pcRecTimer.classList.toggle('hidden', !cam.pcRecording);
        pcRecTimer.textContent = `PC ${formatTimer(cam.pcRecSeconds || 0)}`;
      }

      tile.querySelector('[data-role="trackBanner"]').classList.toggle('hidden', !cam.activeTrack);
      tile.querySelector('[data-role="angleHud"]').textContent = `PAN ${formatAngle(cam.pan)} TILT ${formatAngle(cam.tilt)}`;

      const recBtn = tile.querySelector('[data-action="rec"]');
      recBtn.classList.toggle('rec-active', cam.recording);
      recBtn.textContent = cam.recording ? '■ STOP' : '• REC';

      const pcRecBtn = tile.querySelector('[data-action="pcRec"]');
      if (pcRecBtn) {
        pcRecBtn.classList.toggle('pc-rec-active', Boolean(cam.pcRecording));
        pcRecBtn.textContent = cam.pcRecording ? '■ PC' : 'PC ISO';
      }

      const trackBtn = tile.querySelector('[data-action="track"]');
      trackBtn.classList.toggle('track-active', cam.activeTrack);
      trackBtn.textContent = cam.activeTrack ? 'Track ✕' : 'Track';

      const focusBtn = tile.querySelector('[data-action="focusTap"]');
      if (focusBtn) {
        const fLabel = (cam.focusMode || 'af-c').toUpperCase();
        focusBtn.textContent = tapFocusArmed ? `🎯 ${fLabel}` : fLabel;
        focusBtn.classList.toggle('focus-active', tapFocusArmed);
      }

      syncOverlayForTile(tile, cam);

      const soloBtn = tile.querySelector('[data-action="solo"]');
      const isSolo = state.soloCameraId === cam.id;
      soloBtn.classList.toggle('solo-active', isSolo);
      soloBtn.textContent = isSolo ? 'Quad' : 'Solo';

      const audioBtn = tile.querySelector('[data-action="toggleAudio"]');
      if (audioBtn) {
        const monitoring = monitoredSlots.has(cam.id);
        audioBtn.classList.toggle('audio-active', monitoring);
        audioBtn.textContent = monitoring ? '🔊' : '🔇';
      }
      updateTileVu(cam.id, cam.audioLevel || 0, cam.audioPeak || 0, cam.audioDb ?? -60);

      if (cam.id === 2) {
        const spWrap = tile.querySelector('[data-role="cam2SpeakerWrap"]');
        syncSpeakerBarInPlace(spWrap);
      } else {
        const quickWrap = tile.querySelector('[data-role="quickPresets"]');
        if (quickWrap) {
          const presetKey = state.presets.slice(0, 3).map((p) => p.id).join(',');
          if (quickWrap.dataset.pkey !== presetKey) {
            quickWrap.dataset.pkey = presetKey;
            quickWrap.innerHTML = state.presets
              .slice(0, 3)
              .map((p) => `<button class="tile-btn" data-action="preset" data-preset-id="${p.id}">${p.name}</button>`)
              .join('');
          }
        }
      }
    }
  }

  function renderSoloHud() {
    const soloId = state.soloCameraId;
    const cam = soloId !== null ? state.cameras.find((c) => c.id === soloId) : null;
    const show = Boolean(activeView === 'quad' && cam && cam.online);
    els.soloPtzHud.classList.toggle('hidden', !show);
    if (!show) return;

    els.soloHudTitle.textContent = `${cam.name} • PAN/TILT`;
    els.soloHudTelemetry.textContent = `PAN ${formatAngle(cam.pan)} • TILT ${formatAngle(cam.tilt)}`;
    els.soloZoomSlider.value = String(cam.zoom);
    document.querySelectorAll('.solo-zoom-pill').forEach((btn) => {
      btn.classList.toggle('active', Math.abs(cam.zoom - Number(btn.dataset.zoom)) < 0.08);
    });
  }

  function renderSliderView() {
    const slotId = state.sliderSlotId || 4;
    for (const opt of els.sliderSlotSelect.options) {
      const c = state.cameras.find((x) => x.id === Number(opt.value));
      if (c) {
        const labelBase = c.customName || c.name || `Cam ${c.id}`;
        opt.textContent = Number(opt.value) === 4 ? `${c.id} • ${labelBase} (Varsayılan)` : `${c.id} • ${labelBase}`;
      }
    }
    if (els.sliderSlotSelect.value !== String(slotId)) {
      els.sliderSlotSelect.value = String(slotId);
    }
    const cam = state.cameras.find((c) => c.id === slotId);
    const sl = state.slider || {};
    const m = state.motion || {};

    els.sliderCamStatusBadge.textContent = cam?.online
      ? `${cam.name} • Canlı`
      : `Cam ${slotId} Offline`;
    els.sliderCamTelemetry.textContent = `PAN ${formatAngle(cam?.pan)} • TILT ${formatAngle(cam?.tilt)} • ${(cam?.zoom || 1).toFixed(1)}x • RAY ${Number(sl.slideCm || 0).toFixed(2)} cm`;
    els.sliderZoomReadout.textContent = `${(cam?.zoom || 1).toFixed(1)}x`;
    els.sliderZoomSlider.value = String(cam?.zoom || 1);
    document.querySelectorAll('.slider-zoom-pill').forEach((b) => {
      b.classList.toggle('active', Math.abs((cam?.zoom || 1) - Number(b.dataset.zoom)) < 0.08);
    });

    els.sliderCamRecBtn.classList.toggle('rec-active', Boolean(cam?.recording));
    els.sliderCamRecBtn.textContent = cam?.recording ? '■ STOP' : '• REC';
    const mon = monitoredSlots.has(slotId);
    els.sliderCamAudioBtn.classList.toggle('audio-active', mon);
    els.sliderCamAudioBtn.textContent = mon ? '🔊' : '🔇';

    // Motion Transport
    const phaseLabels = {
      idle: 'Beklemede',
      aligning_a: "A'ya Hizalanıyor...",
      running_ab: 'A → B Çalışıyor',
      running_ba: 'B → A Dönüyor',
      dwell: 'Duraklama...',
      goto: m.gotoLabel || 'Konuma Gidiliyor...',
    };
    els.motionPhaseBadge.textContent = phaseLabels[m.phase] || m.phase || 'Beklemede';
    els.motionProgressFill.style.width = `${Math.round((m.progress || 0) * 100)}%`;
    els.motionTimerReadout.textContent = `${Number(m.phaseElapsedSec || 0).toFixed(1)}s / ${Number(m.durationSec || 15).toFixed(1)}s`;

    // Point A & B inputs
    setInputIfIdle(els.ptAPan, m.pointA?.pan ?? 0);
    setInputIfIdle(els.ptATilt, m.pointA?.tilt ?? 0);
    setInputIfIdle(els.ptAZoom, m.pointA?.zoom ?? 1);
    setInputIfIdle(els.ptASlideCm, m.pointA?.slideCm ?? 0);
    setInputIfIdle(els.ptBPan, m.pointB?.pan ?? 0);
    setInputIfIdle(els.ptBTilt, m.pointB?.tilt ?? 0);
    setInputIfIdle(els.ptBZoom, m.pointB?.zoom ?? 1);
    setInputIfIdle(els.ptBSlideCm, m.pointB?.slideCm ?? 20);

    setInputIfIdle(els.motionDurationInput, m.durationSec ?? 15);
    setInputIfIdle(els.motionEasingSelect, m.easing || 'quintic');
    setInputIfIdle(els.motionLoopSelect, m.loopMode || 'once');
    els.motionAlignChk.checked = Boolean(m.alignBeforeStart);
    els.motionAutoRecChk.checked = Boolean(m.autoRecord);

    // Hardware Slider status
    if (sl.connecting) {
      els.sliderHardwareStatus.textContent = 'BLE Bağlanıyor...';
    } else if (sl.connected) {
      els.sliderHardwareStatus.textContent = `Bağlı (${sl.name}) • Pil %${sl.battery ?? '--'} • FW ${sl.firmware || '--'}`;
    } else {
      els.sliderHardwareStatus.textContent = sl.error ? `Hata: ${sl.error}` : 'Bağlı Değil';
    }
    els.sliderConnectBtn.classList.toggle('hidden', Boolean(sl.connected));
    els.sliderDisconnectBtn.classList.toggle('hidden', !sl.connected);
    els.sliderSyncChk.checked = Boolean(sl.syncWithMotion);

    const railMax = sl.railLengthCm || 20;
    els.sliderRailRange.max = String(railMax);
    els.sliderPosReadout.textContent = `${Number(sl.slideCm || 0).toFixed(2)} / ${railMax.toFixed(1)} cm`;
    setInputIfIdle(els.sliderRailRange, sl.slideCm ?? 0);
    setInputIfIdle(els.sliderSpeedInput, sl.speedPct ?? 50);

    if (Array.isArray(sl.scannedDevices) && sl.scannedDevices.length > 0 && !sl.connected) {
      els.sliderDevicesMini.classList.remove('hidden');
      els.sliderDevicesMini.innerHTML = sl.scannedDevices
        .map(
          (d) => `
          <div class="ble-device-row">
            <div class="ble-device-meta">
              <strong>${d.name}</strong>
              <span>MAC: ${d.mac} • RSSI: ${d.signal}</span>
            </div>
            <button class="btn btn-primary btn-xs slider-pick-btn" data-mac="${d.mac}">Bağlan</button>
          </div>
        `
        )
        .join('');
    } else {
      els.sliderDevicesMini.classList.add('hidden');
    }

    // Mezopan markers
    const mz = state.mezopan || {};
    els.sliderMezoArmF1Btn.classList.toggle('focus-active', mezoArmPoint === 1);
    els.sliderMezoArmF2Btn.classList.toggle('focus-active', mezoArmPoint === 2);
    els.mezoArmBanner.classList.toggle('hidden', mezoArmPoint === null);
    if (mezoArmPoint) {
      els.mezoArmBanner.textContent = `F${mezoArmPoint} için görüntü üzerinde bir noktaya tıklayın`;
    }
    if (mz.f1) {
      els.mezoMarkerF1.classList.remove('hidden');
      els.mezoMarkerF1.style.left = `${(mz.f1.x * 100).toFixed(1)}%`;
      els.mezoMarkerF1.style.top = `${(mz.f1.y * 100).toFixed(1)}%`;
    }
    if (mz.f2) {
      els.mezoMarkerF2.classList.remove('hidden');
      els.mezoMarkerF2.style.left = `${(mz.f2.x * 100).toFixed(1)}%`;
      els.mezoMarkerF2.style.top = `${(mz.f2.y * 100).toFixed(1)}%`;
    }
    els.mezoStatusReadout.textContent = `F1 (${(mz.f1?.x ?? 0.33).toFixed(2)}, ${(mz.f1?.y ?? 0.5).toFixed(2)}) • F2 (${(mz.f2?.x ?? 0.68).toFixed(2)}, ${(mz.f2?.y ?? 0.5).toFixed(2)})`;
    els.mezoSyncChk.checked = Boolean(mz.syncWithMotion);
    setInputIfIdle(els.mezoTriggerPctInput, mz.syncTriggerPct ?? 50);

    // Ready Motion Setups
    const setups = state.motionSetups || [];
    els.motionSetupsList.innerHTML = setups
      .map(
        (s) => `
        <div class="msetup-card" data-setup-id="${s.id}">
          <div>
            <div class="msetup-card-title">${s.name}</div>
            <div class="msetup-card-meta">${s.durationSec}sn • ${s.easing}</div>
          </div>
          <div class="msetup-card-actions">
            <button class="btn btn-secondary btn-xs" data-action="loadMotionSetup" data-id="${s.id}">Yükle</button>
            <button class="btn btn-primary btn-xs" data-action="runMotionSetup" data-id="${s.id}">▶ Başlat</button>
            ${s.builtin ? '' : `<button class="icon-btn" data-action="delMotionSetup" data-id="${s.id}">✕</button>`}
          </div>
        </div>
      `
      )
      .join('');
  }

  function populateSetupSelectsOnce() {
    const opts = state?.setupOptions;
    if (!opts || els.setShootingMode.dataset.loaded === '1') return;
    els.setShootingMode.dataset.loaded = '1';

    els.setShootingMode.innerHTML = opts.shootingModes
      .map((o) => `<option value="${o.id}">${o.label}</option>`)
      .join('');
    els.setResolutionKey.innerHTML = opts.resolutions
      .map((o) => `<option value="${o.id}">${o.label}</option>`)
      .join('');
    els.setFps.innerHTML = opts.fpsList
      .map((f) => `<option value="${f}">${f} fps</option>`)
      .join('');
    els.setColorProfile.innerHTML = opts.colorProfiles
      .map((o) => `<option value="${o.id}">${o.label}</option>`)
      .join('');
    els.setShutterDenom.innerHTML = opts.shutterDenominators
      .map((d) => `<option value="${d}">1/${d} s</option>`)
      .join('');
    els.setManualIso.innerHTML = opts.isoList
      .map((v) => `<option value="${v}">${v === 'auto' ? 'Auto ISO' : `ISO ${v}`}</option>`)
      .join('');
    els.setIsoMax.innerHTML = opts.isoMaxList
      .map((v) => `<option value="${v}">Max ${v}</option>`)
      .join('');
    els.setEvLabel.innerHTML = opts.evSteps
      .map((v) => `<option value="${v}">${v} EV</option>`)
      .join('');
  }

  function renderControlView() {
    populateSetupSelectsOnce();
    const selectedCam =
      state.cameras.find((c) => c.id === state.selectedCameraId) || state.cameras[0];

    els.syncAllControlBtn.classList.toggle('active', state.syncAllControl);
    els.targetTabs.innerHTML = state.cameras
      .map(
        (c) => {
          const tabTitle = c.customName || `Cam ${c.id}`;
          return `<button class="target-tab ${c.id === state.selectedCameraId ? 'active' : ''}" data-cam-id="${c.id}">${tabTitle}${c.online ? '' : ' (Off)'}</button>`;
        }
      )
      .join('');

    if (selectedCam) {
      els.controlCamName.textContent = `${selectedCam.name} ${selectedCam.id === (state.sliderSlotId || 4) ? '• 🎞 Slider' : ''}`;
      els.panelTelemetry.textContent = `PAN ${formatAngle(selectedCam.pan)} • TILT ${formatAngle(selectedCam.tilt)}`;
      els.controlRecBtn.classList.toggle('rec-active', selectedCam.recording);
      els.controlRecBtn.textContent = selectedCam.recording ? '■ STOP' : '• REC';
      els.controlPcRecBtn.classList.toggle('pc-rec-active', Boolean(selectedCam.pcRecording));
      els.controlPcRecBtn.textContent = selectedCam.pcRecording ? '■ PC' : 'PC ISO';
      const mon = monitoredSlots.has(selectedCam.id);
      els.controlAudioBtn.classList.toggle('audio-active', mon);
      els.controlAudioBtn.textContent = mon ? '🔊' : '🔇';

      const eqMm = Math.round(20 * selectedCam.zoom);
      els.zoomReadout.textContent = `${selectedCam.zoom.toFixed(1)}x (${eqMm}mm eq)`;
      els.zoomSlider.value = String(selectedCam.zoom);

      document.querySelectorAll('.control-zoom-pill').forEach((btn) => {
        btn.classList.toggle('active', Math.abs(selectedCam.zoom - Number(btn.dataset.zoom)) < 0.08);
      });

      const modeLabel = (selectedCam.focusMode || 'af-c').toUpperCase();
      const subLabel =
        selectedCam.focusMode === 'af-s'
          ? 'Single'
          : (selectedCam.afTrackMode || 'default').replace(/^./, (c) => c.toUpperCase());
      els.afStatusReadout.textContent = `${modeLabel} • ${subLabel}`;
      document.querySelectorAll('[data-focus-mode]').forEach((btn) => {
        btn.classList.toggle('active', (selectedCam.focusMode || 'af-c') === btn.dataset.focusMode);
      });
      els.tapFocusModeBtn.classList.toggle('active', tapFocusArmed);
      els.afTrackRow.classList.toggle('disabled', selectedCam.focusMode === 'af-s');
      document.querySelectorAll('[data-af-track]').forEach((btn) => {
        btn.classList.toggle('active', (selectedCam.afTrackMode || 'default') === btn.dataset.afTrack);
      });

      // Setup Studio fields
      els.setupTargetBadge.textContent = state.syncAllControl
        ? 'TÜM KAMERALAR (SYNC)'
        : `${selectedCam.name} (Cam ${selectedCam.id})`;
      const st = selectedCam.settings || {};
      setInputIfIdle(els.setShootingMode, st.shootingMode || 'video');
      setInputIfIdle(els.setResolutionKey, st.resolutionKey || '1080p_16_9');
      setInputIfIdle(els.setFps, st.fps || selectedCam.targetFps || 25);
      setInputIfIdle(els.setColorProfile, st.colorProfile || 'normal');
      setInputIfIdle(els.setExposureMode, st.exposureMode || 'auto');
      setInputIfIdle(els.setShutterDenom, st.shutterDenom || 50);
      setInputIfIdle(els.setManualIso, st.manualIso || 'auto');
      setInputIfIdle(els.setIsoMax, st.isoMax || 1600);
      setInputIfIdle(els.setEvLabel, st.evLabel || '0.0');
      setInputIfIdle(els.setAudioChannel, st.audioChannel || 'stereo');
      setInputIfIdle(els.setWbMode, st.wbMode || 'auto');
      setInputIfIdle(els.setWbKelvin, st.wbKelvin || 5600);
      els.wbKelvinReadout.textContent = `${st.wbKelvin || 5600}K`;
      els.wbKelvinWrap.classList.toggle('disabled', (st.wbMode || 'auto') !== 'custom');
    }

    // Cam 2 Speaker A/B/C/D manager in Control View
    const sp = state.speakerPresets || {};
    els.controlSpeakerGrid.innerHTML = ['A', 'B', 'C', 'D']
      .map((k) => {
        const p = sp[k] || { pan: 0, tilt: 0, zoom: 1 };
        const isActive = state.activeSpeakerPreset === k;
        return `
          <div class="speaker-ctrl-item ${isActive ? 'active' : ''}">
            ${p.thumbnail ? `<img class="speaker-ctrl-thumb" src="${p.thumbnail}" alt="${k}" />` : ''}
            <div class="speaker-ctrl-meta">
              <strong>Konuşmacı ${k}</strong>
              <span>${p.pan}° / ${p.tilt}° / ${Number(p.zoom || 1).toFixed(1)}x</span>
            </div>
            <div>
              <button class="btn btn-secondary btn-xs" data-ctrl-spk-recall="${k}">Git</button>
              <button class="btn btn-primary btn-xs" data-ctrl-spk-save="${k}" title="Cam 2'nin şu anki konumunu kaydet">Set</button>
            </div>
          </div>
        `;
      })
      .join('');

    // Setup Profiles
    const profiles = state.setupProfiles || [];
    els.setupProfilesList.innerHTML = profiles
      .map(
        (prof) => `
        <div class="setup-profile-pill" data-profile-id="${prof.id}">
          <span data-apply-profile="${prof.id}">${prof.name}</span>
          ${prof.builtin ? '' : `<button class="icon-btn" data-delete-profile="${prof.id}">✕</button>`}
        </div>
      `
      )
      .join('');

    // Saved PTZ Presets
    els.presetsList.innerHTML = state.presets
      .map(
        (p) => `
        <div class="preset-row" data-preset-id="${p.id}">
          <div class="preset-info">
            <span class="preset-name">${p.name}</span>
            <span class="preset-coords">${formatAngle(p.pan)} / ${formatAngle(p.tilt)} / ${p.zoom.toFixed(1)}x</span>
          </div>
          <button class="icon-btn" data-delete-preset="${p.id}" title="Delete preset">✕</button>
        </div>
      `
      )
      .join('');
  }

  function renderDumlLog() {
    if (els.dumlDrawer.classList.contains('hidden')) return;
    els.dumlLogList.innerHTML = state.dumlLog
      .map(
        (entry) => `
        <div class="duml-entry">
          <span>Cam ${entry.slotId ?? '-'}</span>
          <span>${entry.transport}</span>
          <span>${entry.label}</span>
          <span class="duml-hex">${entry.hex || ''}</span>
        </div>
      `
      )
      .join('');
  }

  /* Live Synthetic / Telemetry Canvas Renderer */
  function drawCameraCanvas(canvas, cam, now, syncOverlayTile) {
    const rect = canvas.getBoundingClientRect();
    const w = Math.max(240, Math.floor(rect.width));
    const h = Math.max(135, Math.floor(rect.height));
    if (canvas.width !== w || canvas.height !== h) {
      canvas.width = w;
      canvas.height = h;
    }

    const ctx = canvas.getContext('2d');
    ctx.save();
    ctx.clearRect(0, 0, w, h);

    if (syncOverlayTile) syncOverlayForTile(syncOverlayTile, cam);

    if (!cam || !cam.online) {
      ctx.fillStyle = '#060a12';
      ctx.fillRect(0, 0, w, h);
      ctx.fillStyle = '#64748b';
      ctx.font = '600 13px Segoe UI, sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('Kamera Çevrimdışı — BLE Scan ile bağlayın veya Demo açın', w / 2, h / 2);
      ctx.restore();
      return;
    }

    if (cam.orientation === 'portrait') {
      const pw = Math.round(h * (9 / 16));
      const px = Math.round((w - pw) / 2);
      ctx.fillStyle = '#02050a';
      ctx.fillRect(0, 0, w, h);
      ctx.beginPath();
      ctx.rect(px, 0, pw, h);
      ctx.clip();
    }

    if (cam.driver === 'dji_wifi') {
      const bg = ctx.createLinearGradient(0, 0, 0, h);
      bg.addColorStop(0, '#091422');
      bg.addColorStop(1, '#05080f');
      ctx.fillStyle = bg;
      ctx.fillRect(0, 0, w, h);

      const cx = w / 2 - cam.pan * 1.4;
      const cy = h / 2 + cam.tilt * 1.4;
      ctx.strokeStyle = 'rgba(34, 211, 238, 0.35)';
      ctx.lineWidth = 1.5;
      ctx.beginPath();
      ctx.arc(cx, cy, 36 * cam.zoom, 0, Math.PI * 2);
      ctx.stroke();
      ctx.beginPath();
      ctx.moveTo(cx - 50, cy);
      ctx.lineTo(cx + 50, cy);
      ctx.moveTo(cx, cy - 50);
      ctx.lineTo(cx, cy + 50);
      ctx.stroke();

      ctx.fillStyle = '#22d3ee';
      ctx.font = '600 12px Segoe UI, sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText(`REAL HARDWARE • ${cam.name}`, w / 2, h / 2 - 48);
      ctx.fillStyle = cam.ip ? '#4ade80' : '#fbbf24';
      ctx.font = '600 11px Consolas, monospace';
      ctx.fillText(
        cam.ip ? `UDP:${cam.udpPort || 9004} -> ${cam.ip}` : 'BLE Bağlandı — RTMP yayını bekleniyor...',
        w / 2,
        h / 2 + 52
      );
      ctx.restore();
      return;
    }

    ctx.translate(w / 2, h / 2);
    if (cam.flip180) ctx.rotate(Math.PI);
    ctx.scale(cam.zoom, cam.zoom);
    ctx.translate(-w / 2, -h / 2);

    const panShift = -cam.pan * 2.4;
    const tiltShift = cam.tilt * 2.2;

    const grad = ctx.createLinearGradient(0, 0, 0, h);
    grad.addColorStop(0, `hsl(${cam.sceneHue}, 36%, 16%)`);
    grad.addColorStop(0.55, `hsl(${cam.sceneHue}, 28%, 11%)`);
    grad.addColorStop(1, '#0b0f17');
    ctx.fillStyle = grad;
    ctx.fillRect(-w, -h, w * 3, h * 3);

    const horizonY = h * 0.54 + tiltShift;
    ctx.strokeStyle = 'rgba(56, 189, 248, 0.14)';
    ctx.lineWidth = 1;
    for (let i = -6; i <= 6; i++) {
      const x = w / 2 + i * 70 + panShift;
      ctx.beginPath();
      ctx.moveTo(x, horizonY);
      ctx.lineTo(w / 2 + (x - w / 2) * 2.1, h * 1.5);
      ctx.stroke();
    }

    ctx.fillStyle = '#1e293b';
    ctx.strokeStyle = '#334155';
    const rackX = w * 0.16 + panShift;
    const rackY = horizonY - 75;
    ctx.fillRect(rackX, rackY, 130, 75);
    ctx.strokeRect(rackX, rackY, 130, 75);

    ctx.fillStyle = '#172554';
    ctx.fillRect(w * 0.62 + panShift, horizonY - 45, 95, 58);

    const subjX = cam.trackBox.x * w + Math.sin(now * 0.0012 + cam.id) * 6;
    const subjY = cam.trackBox.y * h;
    ctx.fillStyle = '#334155';
    ctx.beginPath();
    ctx.arc(subjX, subjY - 22, 14, 0, Math.PI * 2);
    ctx.fill();
    ctx.fillRect(subjX - 18, subjY - 6, 36, 42);

    ctx.restore();
  }

  function renderCanvases(now) {
    if (state) {
      if (activeView === 'quad') {
        els.cameraGrid.querySelectorAll('.cam-canvas').forEach((canvas) => {
          const camId = Number(canvas.dataset.camId);
          const cam = state.cameras.find((c) => c.id === camId);
          if (cam && cam.online) {
            drawCameraCanvas(canvas, cam, now, canvas.closest('.cam-tile'));
          }
        });
      } else if (activeView === 'slider') {
        const cam = state.cameras.find((c) => c.id === (state.sliderSlotId || 4));
        drawCameraCanvas(els.sliderPreviewCanvas, cam, now, null);
      } else if (activeView === 'control') {
        const cam = state.cameras.find((c) => c.id === state.selectedCameraId);
        drawCameraCanvas(els.controlPreviewCanvas, cam, now, null);
      }
    }
    requestAnimationFrame(renderCanvases);
  }

  function clientToNormalized(tile, cam, clientX, clientY) {
    const r = getVideoContentRect(tile, cam);
    const x = Math.max(0.02, Math.min(0.98, (clientX - (r.tileLeft + r.left)) / r.width));
    const y = Math.max(0.02, Math.min(0.98, (clientY - (r.tileTop + r.top)) / r.height));
    return { x, y, rect: r };
  }

  /* Shared Joystick Binder */
  function bindJoystick(padEl, knobEl, getCamId) {
    if (!padEl || !knobEl) return;
    let dragging = false;

    const update = (clientX, clientY) => {
      const rect = padEl.getBoundingClientRect();
      const cx = rect.left + rect.width / 2;
      const cy = rect.top + rect.height / 2;
      const maxRadius = Math.max(18, rect.width / 2 - 18);
      let dx = clientX - cx;
      let dy = clientY - cy;
      const dist = Math.hypot(dx, dy);
      if (dist > maxRadius) {
        dx = (dx / dist) * maxRadius;
        dy = (dy / dist) * maxRadius;
      }
      knobEl.style.transform = `translate(calc(-50% + ${dx}px), calc(-50% + ${dy}px))`;
      sendWs({
        type: 'ptz.velocity',
        cameraId: getCamId(),
        pan: dx / maxRadius,
        tilt: -dy / maxRadius,
      });
    };

    const release = () => {
      if (!dragging) return;
      dragging = false;
      knobEl.style.transform = 'translate(-50%, -50%)';
      sendWs({ type: 'ptz.velocity', cameraId: getCamId(), pan: 0, tilt: 0 });
    };

    padEl.addEventListener('pointerdown', (ev) => {
      dragging = true;
      padEl.setPointerCapture(ev.pointerId);
      update(ev.clientX, ev.clientY);
    });
    padEl.addEventListener('pointermove', (ev) => {
      if (dragging) update(ev.clientX, ev.clientY);
    });
    padEl.addEventListener('pointerup', release);
    padEl.addEventListener('pointercancel', release);
  }

  /* Navigation Tabs */
  els.navTabs.addEventListener('click', (ev) => {
    const tab = ev.target.closest('.nav-tab');
    if (!tab) return;
    setActiveView(tab.dataset.view);
  });

  /* Quad Grid Drag & Click */
  /* Cam 2 Speaker A/B/C/D: Hold >= 3s to save, single press to recall */
  function cancelSpeakerHold(triggerRecall = false) {
    if (!activeSpeakerHold) return;
    const h = activeSpeakerHold;
    activeSpeakerHold = null;
    clearTimeout(h.timer);
    h.btn.classList.remove('holding');
    if (triggerRecall && !h.completed) {
      sendWs({ type: 'speaker.recall', slotKey: h.slotKey });
    }
  }

  els.cameraGrid.addEventListener('pointerdown', (ev) => {
    const spkBtn = ev.target.closest('[data-action="speakerBtn"]');
    if (spkBtn) {
      if (ev.pointerType === 'mouse' && ev.button !== 0) return;
      ev.stopPropagation();
      cancelSpeakerHold(false);
      const slotKey = spkBtn.dataset.slotKey;
      try { spkBtn.setPointerCapture(ev.pointerId); } catch {}
      spkBtn.classList.add('holding');
      const timer = setTimeout(() => {
        if (!activeSpeakerHold || activeSpeakerHold.btn !== spkBtn) return;
        activeSpeakerHold.completed = true;
        spkBtn.classList.remove('holding');
        spkBtn.classList.add('just-saved');
        const thumbnail = captureCameraThumbnailDataUrl(2);
        sendWs({ type: 'speaker.set', slotKey, thumbnail });
        setTimeout(() => spkBtn.classList.remove('just-saved'), 1200);
      }, 3000);
      activeSpeakerHold = { slotKey, btn: spkBtn, timer, completed: false };
      return;
    }
    if (ev.target.closest('[data-action]') || ev.target.closest('.connect-slot-btn')) return;
    if (!ev.target.classList.contains('cam-canvas') && !ev.target.classList.contains('cam-video-stream')) return;
    const tile = ev.target.closest('.cam-tile');
    if (!tile) return;
    const camId = Number(tile.dataset.camId);
    const cam = state?.cameras.find((c) => c.id === camId);
    if (!cam || !cam.online || !cam.activeTrack) return;
    const start = clientToNormalized(tile, cam, ev.clientX, ev.clientY);
    dragTrack = { camId, tile, cam, startX: ev.clientX, startY: ev.clientY, startNorm: start };
  });

  els.cameraGrid.addEventListener('contextmenu', (ev) => {
    if (ev.target.closest('[data-action="speakerBtn"]')) {
      ev.preventDefault();
    }
  });

  window.addEventListener('pointerup', (ev) => {
    if (activeSpeakerHold) {
      ev.stopPropagation();
      cancelSpeakerHold(true);
    }
  });

  window.addEventListener('pointercancel', () => {
    if (activeSpeakerHold) {
      cancelSpeakerHold(false);
    }
  });

  window.addEventListener('pointermove', (ev) => {
    if (!dragTrack) return;
    const dist = Math.hypot(ev.clientX - dragTrack.startX, ev.clientY - dragTrack.startY);
    const dragEl = dragTrack.tile.querySelector('[data-role="trackDragOverlay"]');
    if (!dragEl) return;
    if (dist < 10) {
      dragEl.classList.add('hidden');
      return;
    }
    const cur = clientToNormalized(dragTrack.tile, dragTrack.cam, ev.clientX, ev.clientY);
    const left = Math.min(dragTrack.startNorm.x, cur.x);
    const top = Math.min(dragTrack.startNorm.y, cur.y);
    const width = Math.max(0.05, Math.abs(cur.x - dragTrack.startNorm.x));
    const height = Math.max(0.05, Math.abs(cur.y - dragTrack.startNorm.y));
    dragEl.classList.remove('hidden');
    dragEl.style.left = `${(left * 100).toFixed(2)}%`;
    dragEl.style.top = `${(top * 100).toFixed(2)}%`;
    dragEl.style.width = `${(width * 100).toFixed(2)}%`;
    dragEl.style.height = `${(height * 100).toFixed(2)}%`;
  });

  window.addEventListener('pointerup', (ev) => {
    if (!dragTrack) return;
    const d = dragTrack;
    dragTrack = null;
    const dragEl = d.tile.querySelector('[data-role="trackDragOverlay"]');
    if (dragEl) dragEl.classList.add('hidden');
    const dist = Math.hypot(ev.clientX - d.startX, ev.clientY - d.startY);
    if (dist >= 12) {
      const cur = clientToNormalized(d.tile, d.cam, ev.clientX, ev.clientY);
      const cx = (d.startNorm.x + cur.x) / 2;
      const cy = (d.startNorm.y + cur.y) / 2;
      const w = Math.max(0.08, Math.abs(cur.x - d.startNorm.x));
      const h = Math.max(0.08, Math.abs(cur.y - d.startNorm.y));
      sendWs({ type: 'camera.activeTrack', cameraId: d.camId, coords: { x: cx, y: cy, w, h } });
      lastTapTrackCam = d.camId;
    }
  });

  els.cameraGrid.addEventListener('click', (ev) => {
    const connectBtn = ev.target.closest('.connect-slot-btn');
    if (connectBtn) {
      els.bleSlotSelect.value = connectBtn.dataset.camId;
      if (state?.ssid && !els.bleSsidInput.value.trim()) {
        els.bleSsidInput.value = state.ssid;
      }
      els.bleModal.classList.remove('hidden');
      return;
    }

    const tile = ev.target.closest('.cam-tile');
    if (!tile) return;
    const camId = Number(tile.dataset.camId);
    const actionBtn = ev.target.closest('[data-action]');

    if (actionBtn) {
      ev.stopPropagation();
      const action = actionBtn.dataset.action;
      if (action === 'speakerBtn') return;
      if (action === 'renameCam') {
        promptRenameCamera(camId);
        return;
      }
      if (action === 'rec') sendWs({ type: 'camera.record', cameraId: camId });
      if (action === 'pcRec') sendWs({ type: 'camera.pcRecord', cameraId: camId });
      if (action === 'recenter') sendWs({ type: 'ptz.recenter', cameraId: camId });
      if (action === 'disconnect') sendWs({ type: 'camera.disconnect', cameraId: camId });
      if (action === 'track') {
        tapFocusArmed = false;
        sendWs({ type: 'camera.activeTrack', cameraId: camId });
      }
      if (action === 'focusTap') {
        tapFocusArmed = !tapFocusArmed;
        sendWs({ type: 'camera.select', cameraId: camId });
        renderAll();
      }
      if (action === 'toggleOrient') {
        const camObj = state?.cameras.find((c) => c.id === camId);
        const next = camObj?.orientation === 'portrait' ? 'landscape' : 'portrait';
        sendWs({ type: 'camera.orientation', cameraId: camId, orientation: next });
      }
      if (action === 'solo') {
        const nextSolo = state?.soloCameraId === camId ? null : camId;
        sendWs({ type: 'camera.solo', cameraId: nextSolo });
      }
      if (action === 'toggleAudio') {
        toggleSlotAudio(camId);
      }
      if (action === 'preset') {
        sendWs({ type: 'preset.recall', presetId: actionBtn.dataset.presetId, cameraId: camId });
      }
      if (action === 'openSlider') {
        setActiveView('slider');
      }
      if (action === 'openControl') {
        sendWs({ type: 'camera.select', cameraId: camId });
        setActiveView('control');
      }
      return;
    }

    const cam = state?.cameras.find((c) => c.id === camId);
    const hitFeed =
      ev.target.classList.contains('cam-canvas') ||
      ev.target.classList.contains('cam-video-stream');
    if (cam && cam.online && hitFeed) {
      if (lastTapTrackCam === camId) {
        lastTapTrackCam = null;
        return;
      }
      if (cam.activeTrack) {
        const pt = clientToNormalized(tile, cam, ev.clientX, ev.clientY);
        sendWs({ type: 'camera.activeTrack', cameraId: camId, coords: { x: pt.x, y: pt.y } });
        return;
      }
      if (tapFocusArmed) {
        const pt = clientToNormalized(tile, cam, ev.clientX, ev.clientY);
        sendWs({ type: 'camera.select', cameraId: camId });
        sendWs({ type: 'camera.tapFocus', cameraId: camId, coords: { x: pt.x, y: pt.y } });
        return;
      }
    }

    sendWs({ type: 'camera.select', cameraId: camId });
    lastTapTrackCam = null;
  });

  /* Solo Over-Video HUD Controls */
  bindJoystick(els.soloJoystickPad, els.soloJoystickKnob, () => state?.soloCameraId ?? state?.selectedCameraId);
  els.soloExitBtn.addEventListener('click', () => {
    sendWs({ type: 'camera.solo', cameraId: null });
  });
  els.soloResetAngleBtn.addEventListener('click', () => {
    sendWs({ type: 'ptz.recenter', cameraId: state?.soloCameraId });
  });
  els.soloFlip180Btn.addEventListener('click', () => {
    sendWs({ type: 'ptz.flip180', cameraId: state?.soloCameraId });
  });
  document.querySelectorAll('.solo-zoom-pill').forEach((btn) => {
    btn.addEventListener('click', () => {
      sendWs({ type: 'ptz.zoom', cameraId: state?.soloCameraId, zoom: Number(btn.dataset.zoom) });
    });
  });
  els.soloZoomSlider.addEventListener('input', () => {
    sendWs({ type: 'ptz.zoom', cameraId: state?.soloCameraId, zoom: Number(els.soloZoomSlider.value) });
  });

  /* Screen 2: Slider & Motion Controls */
  els.sliderSlotSelect.addEventListener('change', () => {
    sendWs({ type: 'slider.slot', slotId: Number(els.sliderSlotSelect.value) });
  });
  bindJoystick(els.sliderJoystickPad, els.sliderJoystickKnob, () => state?.sliderSlotId || 4);
  els.sliderResetAngleBtn.addEventListener('click', () => {
    sendWs({ type: 'ptz.recenter', cameraId: state?.sliderSlotId || 4 });
  });
  els.sliderGoControlBtn.addEventListener('click', () => {
    sendWs({ type: 'camera.select', cameraId: state?.sliderSlotId || 4 });
    setActiveView('control');
  });
  document.querySelectorAll('.slider-zoom-pill').forEach((btn) => {
    btn.addEventListener('click', () => {
      sendWs({ type: 'ptz.zoom', cameraId: state?.sliderSlotId || 4, zoom: Number(btn.dataset.zoom) });
    });
  });
  els.sliderZoomSlider.addEventListener('input', () => {
    sendWs({ type: 'ptz.zoom', cameraId: state?.sliderSlotId || 4, zoom: Number(els.sliderZoomSlider.value) });
  });
  els.sliderCamRecBtn.addEventListener('click', () => {
    sendWs({ type: 'camera.record', cameraId: state?.sliderSlotId || 4 });
  });
  els.sliderCamAudioBtn.addEventListener('click', () => {
    toggleSlotAudio(state?.sliderSlotId || 4);
  });

  els.sliderMezoArmF1Btn.addEventListener('click', () => {
    mezoArmPoint = mezoArmPoint === 1 ? null : 1;
    renderSliderView();
  });
  els.sliderMezoArmF2Btn.addEventListener('click', () => {
    mezoArmPoint = mezoArmPoint === 2 ? null : 2;
    renderSliderView();
  });
  els.sliderPreviewStage.addEventListener('click', (ev) => {
    const r = els.sliderPreviewStage.getBoundingClientRect();
    const x = Math.max(0.02, Math.min(0.98, (ev.clientX - r.left) / r.width));
    const y = Math.max(0.02, Math.min(0.98, (ev.clientY - r.top) / r.height));
    if (mezoArmPoint) {
      const pt = mezoArmPoint;
      mezoArmPoint = null;
      sendWs({ type: 'mezopan.setPoint', which: pt, x, y });
      return;
    }
    sendWs({ type: 'camera.tapFocus', cameraId: state?.sliderSlotId || 4, coords: { x, y } });
  });

  els.motionGotoABtn.addEventListener('click', () => sendWs({ type: 'motion.goto', which: 'A' }));
  els.motionGotoBBtn.addEventListener('click', () => sendWs({ type: 'motion.goto', which: 'B' }));
  els.motionStartBtn.addEventListener('click', () => sendWs({ type: 'motion.start' }));
  els.motionStopBtn.addEventListener('click', () => sendWs({ type: 'motion.stop' }));
  els.motionSwapBtn.addEventListener('click', () => sendWs({ type: 'motion.swap' }));
  els.captureABtn.addEventListener('click', () => sendWs({ type: 'motion.capture', which: 'A' }));
  els.captureBBtn.addEventListener('click', () => sendWs({ type: 'motion.capture', which: 'B' }));

  const bindPointInputs = (which, panEl, tiltEl, zoomEl, slideEl) => {
    const emit = () => {
      sendWs({
        type: 'motion.setPoint',
        which,
        coords: {
          pan: Number(panEl.value),
          tilt: Number(tiltEl.value),
          zoom: Number(zoomEl.value),
          slideCm: Number(slideEl.value),
        },
      });
    };
    [panEl, tiltEl, zoomEl, slideEl].forEach((el) => el.addEventListener('change', emit));
  };
  bindPointInputs('A', els.ptAPan, els.ptATilt, els.ptAZoom, els.ptASlideCm);
  bindPointInputs('B', els.ptBPan, els.ptBTilt, els.ptBZoom, els.ptBSlideCm);

  const sendMotionConfig = () => {
    sendWs({
      type: 'motion.config',
      patch: {
        durationSec: Number(els.motionDurationInput.value),
        easing: els.motionEasingSelect.value,
        loopMode: els.motionLoopSelect.value,
        alignBeforeStart: els.motionAlignChk.checked,
        autoRecord: els.motionAutoRecChk.checked,
      },
    });
  };
  [els.motionDurationInput, els.motionEasingSelect, els.motionLoopSelect, els.motionAlignChk, els.motionAutoRecChk].forEach((el) =>
    el.addEventListener('change', sendMotionConfig)
  );

  els.sliderScanBtn.addEventListener('click', () => sendWs({ type: 'slider.scan' }));
  els.sliderConnectBtn.addEventListener('click', () => sendWs({ type: 'slider.connect' }));
  els.sliderDisconnectBtn.addEventListener('click', () => sendWs({ type: 'slider.disconnect' }));
  els.sliderDevicesMini.addEventListener('click', (ev) => {
    const btn = ev.target.closest('.slider-pick-btn');
    if (btn) sendWs({ type: 'slider.connect', mac: btn.dataset.mac });
  });
  els.sliderSyncChk.addEventListener('change', () => {
    sendWs({ type: 'slider.config', patch: { syncWithMotion: els.sliderSyncChk.checked } });
  });
  els.sliderSpeedInput.addEventListener('change', () => {
    sendWs({ type: 'slider.config', patch: { speedPct: Number(els.sliderSpeedInput.value) } });
  });
  els.sliderRailRange.addEventListener('change', () => {
    sendWs({ type: 'slider.moveTo', slideCm: Number(els.sliderRailRange.value) });
  });
  const bindJog = (btn, dir) => {
    btn.addEventListener('pointerdown', () => sendWs({ type: 'slider.jog', dir }));
    btn.addEventListener('pointerup', () => sendWs({ type: 'slider.stop' }));
    btn.addEventListener('pointercancel', () => sendWs({ type: 'slider.stop' }));
  };
  bindJog(els.sliderJogLeftBtn, -1);
  bindJog(els.sliderJogRightBtn, 1);
  els.sliderJogStopBtn.addEventListener('click', () => sendWs({ type: 'slider.stop' }));

  els.mezoPull1Btn.addEventListener('click', () => sendWs({ type: 'mezopan.pull', target: 1 }));
  els.mezoPull2Btn.addEventListener('click', () => sendWs({ type: 'mezopan.pull', target: 2 }));
  els.mezoSyncChk.addEventListener('change', () => {
    sendWs({ type: 'mezopan.config', patch: { syncWithMotion: els.mezoSyncChk.checked } });
  });
  els.mezoTriggerPctInput.addEventListener('change', () => {
    sendWs({ type: 'mezopan.config', patch: { syncTriggerPct: Number(els.mezoTriggerPctInput.value) } });
  });

  els.saveMotionSetupBtn.addEventListener('click', () => {
    const name = window.prompt('Hareket setup adı:', `Setup ${(state?.motionSetups?.length || 0) + 1}`);
    if (name && name.trim()) sendWs({ type: 'setup.save', name: name.trim() });
  });
  els.motionSetupsList.addEventListener('click', (ev) => {
    const btn = ev.target.closest('[data-action]');
    if (!btn) return;
    const id = btn.dataset.id;
    if (btn.dataset.action === 'loadMotionSetup') sendWs({ type: 'setup.apply', setupId: id, autoStart: false });
    if (btn.dataset.action === 'runMotionSetup') sendWs({ type: 'setup.apply', setupId: id, autoStart: true });
    if (btn.dataset.action === 'delMotionSetup') sendWs({ type: 'setup.delete', setupId: id });
  });

  /* Screen 3: Camera Control & Setup Studio */
  els.targetTabs.addEventListener('click', (ev) => {
    const tab = ev.target.closest('.target-tab');
    if (!tab) return;
    sendWs({ type: 'camera.select', cameraId: Number(tab.dataset.camId) });
  });
  els.syncAllControlBtn.addEventListener('click', () => {
    sendWs({ type: 'studio.syncAllControl', enabled: !state?.syncAllControl });
  });
  if (els.controlRenameBtn) {
    els.controlRenameBtn.addEventListener('click', () => promptRenameCamera(state?.selectedCameraId));
  }
  els.controlRecBtn.addEventListener('click', () => {
    sendWs({ type: 'camera.record', cameraId: state?.selectedCameraId });
  });
  els.controlPcRecBtn.addEventListener('click', () => {
    sendWs({ type: 'camera.pcRecord', cameraId: state?.selectedCameraId });
  });
  els.controlAudioBtn.addEventListener('click', () => {
    toggleSlotAudio(state?.selectedCameraId || 1);
  });
  els.controlRefreshTelBtn.addEventListener('click', () => {
    sendWs({ type: 'camera.refreshTelemetry', cameraId: state?.selectedCameraId });
  });

  bindJoystick(els.joystickPad, els.joystickKnob, () => state?.selectedCameraId);
  els.resetAngleBtn.addEventListener('click', () => sendWs({ type: 'ptz.recenter', cameraId: state?.selectedCameraId }));
  els.flip180Btn.addEventListener('click', () => sendWs({ type: 'ptz.flip180', cameraId: state?.selectedCameraId }));

  document.querySelectorAll('.control-zoom-pill').forEach((btn) => {
    btn.addEventListener('click', () => {
      sendWs({ type: 'ptz.zoom', cameraId: state?.selectedCameraId, zoom: Number(btn.dataset.zoom) });
    });
  });
  els.zoomSlider.addEventListener('input', () => {
    sendWs({ type: 'ptz.zoom', cameraId: state?.selectedCameraId, zoom: Number(els.zoomSlider.value) });
  });

  document.querySelectorAll('[data-focus-mode]').forEach((btn) => {
    btn.addEventListener('click', () => {
      sendWs({ type: 'camera.focusMode', cameraId: state?.selectedCameraId, mode: btn.dataset.focusMode });
    });
  });
  els.tapFocusModeBtn.addEventListener('click', () => {
    tapFocusArmed = !tapFocusArmed;
    renderControlView();
  });
  document.querySelectorAll('[data-af-track]').forEach((btn) => {
    btn.addEventListener('click', () => {
      sendWs({ type: 'camera.afTrackMode', cameraId: state?.selectedCameraId, trackMode: btn.dataset.afTrack });
    });
  });
  els.controlPreviewStage.addEventListener('click', (ev) => {
    const r = els.controlPreviewStage.getBoundingClientRect();
    const x = Math.max(0.02, Math.min(0.98, (ev.clientX - r.left) / r.width));
    const y = Math.max(0.02, Math.min(0.98, (ev.clientY - r.top) / r.height));
    sendWs({ type: 'camera.tapFocus', cameraId: state?.selectedCameraId, coords: { x, y } });
  });

  els.controlSpeakerGrid.addEventListener('click', (ev) => {
    const recall = ev.target.closest('[data-ctrl-spk-recall]');
    if (recall) {
      sendWs({ type: 'speaker.recall', slotKey: recall.dataset.ctrlSpkRecall });
      return;
    }
    const save = ev.target.closest('[data-ctrl-spk-save]');
    if (save) {
      const thumbnail = captureCameraThumbnailDataUrl(2);
      sendWs({ type: 'speaker.set', slotKey: save.dataset.ctrlSpkSave, thumbnail });
    }
  });

  els.savePresetBtn.addEventListener('click', () => {
    const name = window.prompt('Preset adı (ör. Geniş, Konuşmacı):', `Açı ${(state?.presets.length || 0) + 1}`);
    if (name && name.trim()) {
      sendWs({ type: 'preset.save', name: name.trim(), cameraId: state?.selectedCameraId });
    }
  });
  els.presetsList.addEventListener('click', (ev) => {
    const del = ev.target.closest('[data-delete-preset]');
    if (del) {
      ev.stopPropagation();
      sendWs({ type: 'preset.delete', presetId: del.dataset.deletePreset });
      return;
    }
    const row = ev.target.closest('.preset-row');
    if (row) {
      sendWs({ type: 'preset.recall', presetId: row.dataset.presetId, cameraId: state?.selectedCameraId });
    }
  });

  // Setup Studio Settings
  const bindSetting = (el, key, parseFn = (v) => v) => {
    el.addEventListener('change', () => {
      sendWs({ type: 'camera.setting', cameraId: state?.selectedCameraId, key, value: parseFn(el.value) });
    });
  };
  bindSetting(els.setShootingMode, 'shootingMode');
  bindSetting(els.setResolutionKey, 'resolutionKey');
  bindSetting(els.setFps, 'fps', Number);
  bindSetting(els.setColorProfile, 'colorProfile');
  bindSetting(els.setExposureMode, 'exposureMode');
  bindSetting(els.setShutterDenom, 'shutterDenom', Number);
  bindSetting(els.setManualIso, 'manualIso');
  bindSetting(els.setIsoMax, 'isoMax', Number);
  bindSetting(els.setEvLabel, 'evLabel');
  bindSetting(els.setAudioChannel, 'audioChannel');
  bindSetting(els.setWbMode, 'wbMode');
  els.setWbKelvin.addEventListener('input', () => {
    els.wbKelvinReadout.textContent = `${els.setWbKelvin.value}K`;
  });
  els.setWbKelvin.addEventListener('change', () => {
    sendWs({ type: 'camera.setting', cameraId: state?.selectedCameraId, key: 'wbKelvin', value: Number(els.setWbKelvin.value) });
  });

  els.saveSetupProfileBtn.addEventListener('click', () => {
    const name = window.prompt('Setup profil adı:', `Profil ${(state?.setupProfiles?.length || 0) + 1}`);
    if (name && name.trim()) {
      sendWs({ type: 'camera.profileSave', cameraId: state?.selectedCameraId, name: name.trim() });
    }
  });
  els.setupProfilesList.addEventListener('click', (ev) => {
    const del = ev.target.closest('[data-delete-profile]');
    if (del) {
      sendWs({ type: 'camera.profileDelete', profileId: del.dataset.deleteProfile });
      return;
    }
    const app = ev.target.closest('[data-apply-profile]');
    if (app) {
      sendWs({ type: 'camera.profileApply', cameraId: state?.selectedCameraId, profileId: app.dataset.applyProfile });
    }
  });

  /* Topbar Controls & Modals */
  if (els.monitorAllBtn) {
    els.monitorAllBtn.addEventListener('click', () => {
      if (monitoredSlots.size > 0) {
        monitoredSlots.clear();
        slotCursors.clear();
      } else if (state?.cameras) {
        for (const c of state.cameras) {
          if (c.online) monitoredSlots.add(c.id);
        }
      }
      syncMonitorSubscription();
      renderAll();
    });
  }
  if (els.masterVolumeSlider) {
    els.masterVolumeSlider.addEventListener('input', () => {
      masterVolume = Number(els.masterVolumeSlider.value) / 100;
      if (masterGain) masterGain.gain.value = masterVolume;
    });
  }

  els.fpsSyncSelect.addEventListener('change', () => {
    sendWs({ type: 'camera.syncFps', fps: Number(els.fpsSyncSelect.value) });
  });
  els.pcRecAllBtn.addEventListener('click', () => sendWs({ type: 'camera.pcRecordAll' }));
  els.recAllBtn.addEventListener('click', () => sendWs({ type: 'camera.recordAll' }));
  els.demoToggleBtn.addEventListener('click', () => sendWs({ type: 'studio.demoMode', enabled: !state?.demoMode }));

  els.toggleDumlBtn.addEventListener('click', () => {
    els.dumlDrawer.classList.toggle('hidden');
    renderDumlLog();
  });
  els.closeDumlBtn.addEventListener('click', () => els.dumlDrawer.classList.add('hidden'));

  els.openBleBtn.addEventListener('click', () => {
    if (state?.ssid && !els.bleSsidInput.value.trim()) els.bleSsidInput.value = state.ssid;
    els.bleModal.classList.remove('hidden');
  });
  els.closeBleBtn.addEventListener('click', () => els.bleModal.classList.add('hidden'));

  els.openRecDirBtn.addEventListener('click', () => {
    els.recDirInput.value = state?.recordingsDir || '';
    els.recDirStatus.textContent = '';
    els.recDirModal.classList.remove('hidden');
  });
  els.closeRecDirBtn.addEventListener('click', () => els.recDirModal.classList.add('hidden'));

  els.browseRecDirBtn.addEventListener('click', async () => {
    els.recDirStatus.textContent = 'Windows klasör seçici açılıyor...';
    try {
      const res = await fetch('/api/recordings-dir/browse', { method: 'POST' });
      const out = await res.json();
      if (out.cancelled) els.recDirStatus.textContent = 'İptal edildi';
      else if (out.ok) {
        els.recDirInput.value = out.recordingsDir;
        els.recDirStatus.textContent = 'Kaydedildi!';
      } else els.recDirStatus.textContent = out.error || 'Hata';
    } catch (err) {
      els.recDirStatus.textContent = err.message;
    }
  });
  els.saveRecDirBtn.addEventListener('click', async () => {
    const dir = els.recDirInput.value.trim();
    if (!dir) return;
    try {
      const res = await fetch('/api/recordings-dir', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ path: dir }),
      });
      const out = await res.json();
      els.recDirStatus.textContent = out.ok ? `Kaydedildi: ${out.recordingsDir}` : out.error;
    } catch (err) {
      els.recDirStatus.textContent = err.message;
    }
  });
  els.exploreRecDirBtn.addEventListener('click', async () => {
    await fetch('/api/recordings-dir/open', { method: 'POST' });
  });

  els.runBleScanBtn.addEventListener('click', async () => {
    els.bleScanStatus.textContent = 'Bluetooth LE (0xFFF0) taranıyor...';
    els.bleDevicesList.innerHTML = '';
    try {
      const res = await fetch('/api/ble/scan', { method: 'POST' });
      const data = await res.json();
      if (data.error) {
        els.bleScanStatus.textContent = `BLE Hatası: ${data.error}`;
        return;
      }
      els.bleScanStatus.textContent = `${data.devices.length} DJI cihazı bulundu (${data.mode})`;
      if (data.devices.length === 0) {
        els.bleDevicesList.innerHTML =
          '<div class="ble-device-row"><span>Cihaz bulunamadı. Kameraları açık tutun ve DJI Mimo uygulamasını kapatın.</span></div>';
        return;
      }
      els.bleDevicesList.innerHTML = data.devices
        .map(
          (d) => `
          <div class="ble-device-row">
            <div class="ble-device-meta">
              <strong>${d.name} <span class="badge badge-model ${d.model === 'P3' ? 'p3' : ''}">${d.model}</span></strong>
              <span>MAC: ${d.mac} • RSSI: ${d.rssi} dBm${d.battery != null ? ` • Bat: ${d.battery}%` : ''}</span>
            </div>
            <button class="btn btn-primary pair-ble-btn" data-device='${JSON.stringify(d)}'>Join Wi-Fi &amp; Bind</button>
          </div>
        `
        )
        .join('');
    } catch (err) {
      els.bleScanStatus.textContent = `Tarama başarısız: ${err.message}`;
    }
  });

  els.bleDevicesList.addEventListener('click', async (ev) => {
    const btn = ev.target.closest('.pair-ble-btn');
    if (!btn || btn.disabled) return;
    const device = JSON.parse(btn.dataset.device);
    const slotId = Number(els.bleSlotSelect.value);
    const ssid = els.bleSsidInput.value.trim() || state?.ssid || 'LocalWiFi';
    const password = els.blePassInput.value;
    const manualIp = els.bleManualIpInput.value.trim();
    const [resolution, bitrateStr] = (els.bleQualitySelect?.value || '1080p|8000').split('|');

    btn.disabled = true;
    const prevText = btn.textContent;
    btn.textContent = 'Bağlanıyor...';
    els.bleScanStatus.textContent = `BLE bağlanıyor: ${device.name} (${device.mac})...`;
    try {
      const res = await fetch('/api/ble/provision', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          slotId,
          ssid,
          password,
          manualIp: manualIp || undefined,
          resolution,
          bitrateKbps: Number(bitrateStr) || 8000,
          useRealUdp: true,
          device,
        }),
      });
      const out = await res.json();
      if (out.wifiWarning) {
        els.bleScanStatus.textContent = `⚠ ${out.wifiWarning}`;
      } else if (out.ok) {
        const ackSummary = out.acks?.length ? ` • ${out.acks.join(' | ')}` : '';
        els.bleScanStatus.textContent = `Bağlandı: ${out.name} -> Cam ${slotId} (${out.ip || 'RTMP dinleniyor'})${ackSummary}`;
        setTimeout(() => els.bleModal.classList.add('hidden'), 1400);
      } else {
        els.bleScanStatus.textContent = `BLE Uyarı (${out.error || 'bilinmiyor'}) — Cam ${slotId}`;
      }
    } catch (err) {
      els.bleScanStatus.textContent = `BLE isteği başarısız: ${err.message}`;
    } finally {
      btn.disabled = false;
      btn.textContent = prevText;
    }
  });

  connectWebSocket();
  requestAnimationFrame(renderCanvases);
})();
