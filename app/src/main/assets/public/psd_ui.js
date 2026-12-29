'use strict';

(() => {
  const SCREENS = [
    { id: 'kok', label: 'KÖK', file16: 'kok_bos.png', file9: 'kok_9_16.png' },
    { id: 'ray_ptz', label: 'RAY / PTZ', file16: 'ray_ptz_bos.png', file9: 'ray_ptz_9_16.png' },
    { id: 'takip', label: 'TAKİP', file16: 'takip_bos.png', file9: 'takip_9_16.png' },
    { id: 'kamera_kontrol', label: 'KAMERA KONTROL', file16: 'kamera_kontrol_bos.png', file9: 'kamera_kontrol_9_16.png' },
    { id: 'ses_mix', label: 'SES MIX', file16: 'ses_mix_bos.png', file9: 'ses_mix_9_16.png' },
    { id: 'reji_yayin', label: 'REJİ / YAYIN', file16: 'reji_yayin_bos.png', file9: 'reji_yayin_9_16.png' },
    { id: 'rop', label: 'RÖP', file16: 'rop_bos.png', file9: 'rop_bos.png' },
  ];

  const W = 3840;
  const H = 2160;
  const pctBox = (x1, y1, x2, y2) => ({
    left: `${(x1 / W * 100).toFixed(3)}%`,
    top: `${(y1 / H * 100).toFixed(3)}%`,
    width: `${((x2 - x1) / W * 100).toFixed(3)}%`,
    height: `${((y2 - y1) / H * 100).toFixed(3)}%`,
  });

  // Hotspots on screens 2..7 (tabs live in #studioHeader)
  const EXTRA_HOTSPOTS = {
    ray_ptz: [
      { label: 'BAŞLAT (sonraki aşama)', box: pctBox(627, 1906, 1025, 2110), msg: 'RAY / PTZ Hareket Başlat — sonraki aşamada bağlanacak' },
      { label: 'DURDUR (sonraki aşama)', box: pctBox(1054, 1906, 1454, 2110), msg: 'RAY / PTZ Acil Durdur — sonraki aşamada bağlanacak' },
    ],
    takip: [
      { label: 'Konum A', box: pctBox(198, 1280, 594, 1985), msg: 'TAKİP Konuşmacı A — sonraki aşamada bağlanacak' },
      { label: 'Konum B', box: pctBox(626, 1280, 1022, 1985), msg: 'TAKİP Konuşmacı B — sonraki aşamada bağlanacak' },
      { label: 'Konum C', box: pctBox(1056, 1280, 1452, 1985), msg: 'TAKİP Konuşmacı C — sonraki aşamada bağlanacak' },
      { label: 'Konum D', box: pctBox(1485, 1280, 1881, 1985), msg: 'TAKİP Konuşmacı D — sonraki aşamada bağlanacak' },
    ],
    reji_yayin: [
      { label: 'YAYINI BAŞLAT', box: pctBox(627, 1410, 1025, 1555), msg: 'REJİ / YAYIN Başlat — sonraki aşamada bağlanacak' },
      { label: 'YAYINI DURDUR', box: pctBox(1054, 1410, 1454, 1555), msg: 'REJİ / YAYIN Durdur — sonraki aşamada bağlanacak' },
    ],
  };

  let ws = null;
  let state = null;
  let activeScreen = localStorage.getItem('pqs_psd_screen') || 'kok';
  if (!SCREENS.some((s) => s.id === activeScreen)) activeScreen = 'kok';
  let activeSlot = 1; // 1..4 or 'slider'
  let bleDevices = [];
  let diskInfo = null;
  let toastTimer = null;
  let patternMode = 'unlock'; // 'unlock' | 'set'
  let patternSeq = [];
  let patternDragging = false;
  let camVuMap = { 1: { level: 0, db: -60 }, 2: { level: 0, db: -60 }, 3: { level: 0, db: -60 }, 4: { level: 0, db: -60 } };
  let dockManualShownOnKok = false;
  const FORM_STORAGE_KEY = 'pqs_kok_inputs_v1';
  const BAKIS_DEFAULT_WIFI_PASS = '99cccccccc';
  let passUserEdited = false;
  let lastAutoPassSsid = '';

  function maybeAutoFillBakisPassword(ssid, forceReset = false) {
    if (!els.kokPassInput) return;
    const clean = String(ssid || '').trim();
    if (!/bakis/i.test(clean)) {
      if (forceReset) lastAutoPassSsid = '';
      return;
    }
    if (forceReset) {
      passUserEdited = false;
      els.kokPassInput.value = BAKIS_DEFAULT_WIFI_PASS;
      lastAutoPassSsid = clean;
      return;
    }
    if (!passUserEdited && (!els.kokPassInput.value || lastAutoPassSsid !== clean) && document.activeElement !== els.kokPassInput) {
      els.kokPassInput.value = BAKIS_DEFAULT_WIFI_PASS;
      lastAutoPassSsid = clean;
    }
  }

  // Single-socket shared MJPEG decoder pool (attached offscreen so Chromium keeps multipart streams decoding)
  const streamPool = { 1: null, 2: null, 3: null, 4: null };
  let streamPoolHost = null;

  function ensureStreamPoolHost() {
    if (streamPoolHost) return streamPoolHost;
    streamPoolHost = document.createElement('div');
    streamPoolHost.id = 'pqsStreamPoolHost';
    streamPoolHost.setAttribute('aria-hidden', 'true');
    streamPoolHost.style.cssText = 'position:fixed;left:-9999px;top:-9999px;width:16px;height:16px;opacity:0.001;pointer-events:none;overflow:hidden;';
    document.body.appendChild(streamPoolHost);
    return streamPoolHost;
  }

  function syncStreamPool(st) {
    const cams = st?.cameras || [];
    const host = ensureStreamPoolHost();
    for (const id of [1, 2, 3, 4]) {
      const cam = cams.find((c) => c.id === id);
      const want = Boolean(cam && cam.online && cam.streaming);
      let img = streamPool[id];
      if (want) {
        if (!img) {
          img = document.createElement('img');
          img.alt = '';
          img.decoding = 'async';
          host.appendChild(img);
          streamPool[id] = img;
        }
        const src = `/api/stream/${id}.mjpeg`;
        if (img.getAttribute('src') !== src) {
          img.setAttribute('src', src);
        }
      } else if (img && img.hasAttribute('src')) {
        img.removeAttribute('src');
        img.src = '';
      }
    }
  }

  function drawStreamCover(ctx, camId, vw, vh) {
    const img = streamPool[Number(camId)];
    if (!img || !img.complete || !img.naturalWidth || !img.naturalHeight) return false;
    const iw = img.naturalWidth;
    const ih = img.naturalHeight;
    const scale = Math.max(vw / iw, vh / ih);
    const dw = iw * scale;
    const dh = ih * scale;
    const dx = (vw - dw) / 2;
    const dy = (vh - dh) / 2;
    try {
      ctx.drawImage(img, dx, dy, dw, dh);
      return true;
    } catch {
      return false;
    }
  }

  function captureStreamThumb(camId) {
    const img = streamPool[Number(camId)];
    if (!img || !img.complete || !img.naturalWidth || !img.naturalHeight) return null;
    try {
      const maxSide = 260;
      const scale = Math.min(1, maxSide / Math.max(img.naturalWidth, img.naturalHeight));
      const tw = Math.max(24, Math.round(img.naturalWidth * scale));
      const th = Math.max(24, Math.round(img.naturalHeight * scale));
      const c = document.createElement('canvas');
      c.width = tw;
      c.height = th;
      c.getContext('2d').drawImage(img, 0, 0, tw, th);
      const url = c.toDataURL('image/jpeg', 0.74);
      return url && url.length <= 140000 ? url : null;
    } catch {
      return null;
    }
  }

  const els = {
    stage: document.getElementById('psdStage'),
    vectorScreensHost: document.getElementById('vectorScreensHost'),
    kokWorkspace: document.getElementById('kokWorkspace'),
    topTabs: document.getElementById('topTabs'),
    headerLockRecBtn: document.getElementById('headerLockRecBtn'),
    headerRecTc: document.getElementById('headerRecTc'),
    headerBattFill: document.getElementById('headerBattFill'),
    headerBattPct: document.getElementById('headerBattPct'),

    bleProtocolMeta: document.getElementById('bleProtocolMeta'),
    kokSlotPills: document.getElementById('kokSlotPills'),
    bleScanBtn: document.getElementById('bleScanBtn'),
    kokSsidInput: document.getElementById('kokSsidInput'),
    wifiPickerBtn: document.getElementById('wifiPickerBtn'),
    kokPassInput: document.getElementById('kokPassInput'),
    togglePassBtn: document.getElementById('togglePassBtn'),
    kokManualIpInput: document.getElementById('kokManualIpInput'),
    directConnectBtn: document.getElementById('directConnectBtn'),
    bleStatusText: document.getElementById('bleStatusText'),
    bleDevicesList: document.getElementById('bleDevicesList'),

    previewPanelTitle: document.getElementById('previewPanelTitle'),
    previewMetaBadge: document.getElementById('previewMetaBadge'),
    kokPreviewFrame: document.getElementById('kokPreviewFrame'),
    kokPreviewImg: document.getElementById('kokPreviewImg'),
    kokPreviewCanvas: document.getElementById('kokPreviewCanvas'),
    pvCamBattBadge: document.getElementById('pvCamBattBadge'),
    pvVuL: document.getElementById('pvVuL'),
    pvVuR: document.getElementById('pvVuR'),
    pvVuDb: document.getElementById('pvVuDb'),
    pvCamLabel: document.getElementById('pvCamLabel'),
    pvSdRecTag: document.getElementById('pvSdRecTag'),
    pvIsoRecTag: document.getElementById('pvIsoRecTag'),

    diskFreeBadge: document.getElementById('diskFreeBadge'),
    kokRecDirInput: document.getElementById('kokRecDirInput'),
    browseDirBtn: document.getElementById('browseDirBtn'),
    openDirBtn: document.getElementById('openDirBtn'),
    fpsBtnGroup: document.getElementById('fpsBtnGroup'),
    sdResBtnGroup: document.getElementById('sdResBtnGroup'),
    qualityBtnGroup: document.getElementById('qualityBtnGroup'),
    isoRecBtn: document.getElementById('isoRecBtn'),
    isoRecSub: document.getElementById('isoRecSub'),
    camRecBtn: document.getElementById('camRecBtn'),
    camRecSub: document.getElementById('camRecSub'),
    powerSaveBtn: document.getElementById('powerSaveBtn'),
    powerSaveSub: document.getElementById('powerSaveSub'),
    lastSessionText: document.getElementById('lastSessionText'),
    formatBtnGroup: document.getElementById('formatBtnGroup'),

    dumlToggleBtn: document.getElementById('dumlToggleBtn'),
    dumlClearBtn: document.getElementById('dumlClearBtn'),
    changePatternBtn: document.getElementById('changePatternBtn'),
    dumlTerminal: document.getElementById('dumlTerminal'),
    demoModeBtn: document.getElementById('demoModeBtn'),
    refreshBtn: document.getElementById('refreshBtn'),
    resetSystemBtn: document.getElementById('resetSystemBtn'),
    saveSettingsBtn: document.getElementById('saveSettingsBtn'),

    patternModal: document.getElementById('patternModal'),
    patternCard: document.getElementById('patternCard'),
    patternTitle: document.getElementById('patternTitle'),
    patternDesc: document.getElementById('patternDesc'),
    patternPad: document.getElementById('patternPad'),
    patternLine: document.getElementById('patternLine'),
    patternDragLine: document.getElementById('patternDragLine'),
    patternDots: document.getElementById('patternDots'),
    patternHint: document.getElementById('patternHint'),
    patternClearBtn: document.getElementById('patternClearBtn'),
    patternCancelBtn: document.getElementById('patternCancelBtn'),
    patternCloseBtn: document.getElementById('patternCloseBtn'),

    wifiModal: document.getElementById('wifiModal'),
    wifiList: document.getElementById('wifiList'),
    wifiCloseBtn: document.getElementById('wifiCloseBtn'),

    dirBrowserModal: document.getElementById('dirBrowserModal'),
    dirDrivesBar: document.getElementById('dirDrivesBar'),
    dirUpBtn: document.getElementById('dirUpBtn'),
    dirCurrentPath: document.getElementById('dirCurrentPath'),
    dirFolderList: document.getElementById('dirFolderList'),
    dirNewFolderInput: document.getElementById('dirNewFolderInput'),
    dirMkdirBtn: document.getElementById('dirMkdirBtn'),
    dirNativeBtn: document.getElementById('dirNativeBtn'),
    dirCancelBtn: document.getElementById('dirCancelBtn'),
    dirSelectBtn: document.getElementById('dirSelectBtn'),
    dirCloseBtn: document.getElementById('dirCloseBtn'),

    dockEl: document.getElementById('protoDock'),
    statusPill: document.getElementById('protoStatusPill'),
    hotspotToggleBtn: document.getElementById('protoHotspotBtn'),
    protoHideBtn: document.getElementById('protoHideBtn'),
    toastEl: document.getElementById('protoToast'),
  };

  // Vector workspaces are rendered dynamically via window.PqsScreens (screens_ui.js)

  function toast(msg) {
    els.toastEl.textContent = msg;
    els.toastEl.classList.add('visible');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => els.toastEl.classList.remove('visible'), 2200);
  }

  function sendWs(payload) {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(payload));
      return true;
    }
    return false;
  }

  function setInputIfIdle(el, val) {
    if (!el || document.activeElement === el) return;
    const str = String(val ?? '');
    if (el.value !== str) el.value = str;
  }

  function formatTc(totalSec, fps = 25) {
    const s = Math.max(0, Math.floor(totalSec));
    const hh = String(Math.floor(s / 3600)).padStart(2, '0');
    const mm = String(Math.floor((s % 3600) / 60)).padStart(2, '0');
    const ss = String(s % 60).padStart(2, '0');
    const ff = String(Math.floor((totalSec % 1) * fps)).padStart(2, '0');
    return `${hh}:${mm}:${ss}:${ff}`;
  }

  function setScreen(id) {
    if (!SCREENS.some((s) => s.id === id)) return;
    activeScreen = id;
    localStorage.setItem('pqs_psd_screen', id);
    render();
  }

  function computeIsoStorageEstimate(overrideQualityTier = null) {
    if (!diskInfo?.ok || diskInfo.freeBytes == null) return null;
    const qTier = overrideQualityTier || state?.qualityTier || '1080p_8m';
    const qSpec = formatQualitySpec(
      qTier,
      overrideQualityTier ? null : state?.streamBitrateKbps,
      overrideQualityTier ? null : state?.streamResolution
    );
    const mbps = Math.max(1, Number(qSpec.mb) || 8);
    const onlineCount = (state?.cameras || []).filter((c) => c.online).length;
    const camCount = onlineCount > 0 ? onlineCount : 4;
    const bytesPerMin = camCount * mbps * 125000 * 60;
    const mins = Math.max(0, Math.floor(Number(diskInfo.freeBytes) / bytesPerMin));
    const totalBytes = Number(diskInfo.totalBytes) || 0;
    const freeRatio = totalBytes > 0 ? Math.max(0, Math.min(1, Number(diskInfo.freeBytes) / totalBytes)) : 0;
    const freePct = diskInfo.freePct != null ? Number(diskInfo.freePct) : Math.round(freeRatio * 100);
    return { mins, mbps, camCount, freeRatio, freePct, freeGb: diskInfo.freeGb, totalGb: diskInfo.totalGb };
  }

  function formatDurationHoursMins(totalMins) {
    const mins = Math.max(0, Math.round(Number(totalMins) || 0));
    const h = Math.floor(mins / 60);
    const m = mins % 60;
    if (h > 0) {
      return `${h.toLocaleString('tr-TR')} sa ${String(m).padStart(2, '0')} dk`;
    }
    return `${m} dk`;
  }

  function renderIsoStoragePie(overrideQualityTier = null) {
    const card = document.getElementById('isoStorageCard');
    const slice = document.getElementById('isoPieFreeSlice');
    const minsEl = document.getElementById('isoStorageMins');
    const subEl = document.getElementById('isoStorageSub');
    if (!card || !slice || !minsEl || !subEl) return;
    const est = computeIsoStorageEstimate(overrideQualityTier);
    if (!est) {
      minsEl.textContent = '— sa — dk';
      subEl.textContent = '— GB • —×—M';
      return;
    }
    const circ = 2 * Math.PI * 8;
    const freeArc = Math.max(0, Math.min(circ, est.freeRatio * circ));
    slice.setAttribute('stroke-dasharray', `${freeArc.toFixed(2)} ${circ.toFixed(2)}`);
    const isCrit = est.mins < 10 || est.freePct < 5;
    const isWarn = !isCrit && (est.mins < 30 || est.freePct < 15);
    card.classList.toggle('crit', isCrit);
    card.classList.toggle('warn', isWarn);
    minsEl.textContent = formatDurationHoursMins(est.mins);
    subEl.textContent = `${est.freeGb} GB (%${est.freePct}) • ${est.camCount}×${est.mbps}M`;
  }

  async function refreshDiskInfo() {
    try {
      const res = await fetch('/api/disk-info');
      const data = await res.json();
      if (data.ok && data.freeGb != null) {
        diskInfo = data;
        els.diskFreeBadge.textContent = `DİSK: ${data.freeGb} GB BOŞ`;
        renderIsoStoragePie();
      }
    } catch {}
  }

  function initBatteryMonitor() {
    if (!navigator.getBattery) return;
    navigator.getBattery().then((batt) => {
      const update = () => {
        const pct = Math.round(batt.level * 100);
        els.headerBattFill.style.width = `${pct}%`;
        els.headerBattFill.style.background = pct <= 20 ? '#ef4444' : batt.charging ? '#38bdf8' : '#22c55e';
        els.headerBattPct.textContent = `${batt.charging ? '⚡' : ''}${pct}%`;
      };
      update();
      batt.addEventListener('levelchange', update);
      batt.addEventListener('chargingchange', update);
    }).catch(() => {});
  }

  function mergeBleDevices(incoming = []) {
    const map = new Map();
    for (const old of bleDevices) {
      if (old?.mac) map.set(old.mac.toUpperCase(), old);
    }
    for (const d of incoming) {
      const key = (d?.mac || d?.id || d?.name || Math.random().toString(16)).toUpperCase();
      map.set(key, d);
    }
    bleDevices = Array.from(map.values());
  }

  const seqStatusByMac = {};
  let seqConnectRunning = false;

  function getMergedBleDevices() {
    const map = new Map();
    for (const d of (state?.knownBleDevices || [])) {
      if (d?.mac) map.set(d.mac.toUpperCase(), { ...d });
    }
    for (const d of bleDevices) {
      const key = (d?.mac || d?.id || d?.name || '').toUpperCase();
      if (!key) continue;
      const prev = map.get(key) || {};
      map.set(key, {
        ...prev,
        ...d,
        assignedSlot: d.assignedSlot ?? prev.assignedSlot ?? null,
      });
    }
    return Array.from(map.values()).sort((a, b) => (a.assignedSlot || 99) - (b.assignedSlot || 99));
  }

  function formatQualitySpec(qTier, kbps, res) {
    const map = {
      '480p_2m': { res: '480p', mb: 2 },
      '720p_3m': { res: '720p', mb: 3 },
      '720p_4m': { res: '720p', mb: 4 },
      '1080p_6m': { res: '1080p', mb: 6 },
      '1080p_8m': { res: '1080p', mb: 8 },
      '1080p_10m': { res: '1080p', mb: 10 },
    };
    const spec = map[qTier] || { res: res || '1080p', mb: kbps ? Math.round(kbps / 1000) : 8 };
    if (res) spec.res = res;
    if (kbps) spec.mb = Math.round(kbps / 1000);
    return spec;
  }

  function camDisplayName(id) {
    return Number(id) === 3 ? 'SEYİRCİ' : `KAMERA ${id}`;
  }

  function renderDevicesList() {
    const rows = [];
    const onlineCams = state?.cameras?.filter((c) => c.online) || [];
    const slider = state?.slider;
    const mergedDevs = getMergedBleDevices();
    const shownMacs = new Set();
    const shownSlotIds = new Set();

    // 1. Fixed / Scanned BLE Cameras with K1..K4 checkboxes + strict sequential status
    for (const d of mergedDevs) {
      const macKey = (d.mac || '').toUpperCase();
      const boundCam = state?.cameras?.find((c) => c.online && c.mac && macKey && c.mac.toUpperCase() === macKey);
      if (boundCam) shownSlotIds.add(boundCam.id);
      if (macKey) shownMacs.add(macKey);

      const assignedSlot = d.assignedSlot ?? (boundCam ? boundCam.id : null);
      const isSeen = Boolean(boundCam || d.seenInScan);
      const seqInfo = macKey ? seqStatusByMac[macKey] : null;
      const liveStatus = boundCam
        ? (boundCam.reconnecting
            ? `🔄 K${boundCam.id} Yeniden Bağlanıyor...`
            : boundCam.streaming
              ? `✓ K${boundCam.id} Canlı RTMP`
              : boundCam.ip
                ? `✓ K${boundCam.id} Wi-Fi: ${boundCam.ip}`
                : `K${boundCam.id} IP Bekleniyor`)
        : (isSeen ? '✓ BLE Hazır (Açık)' : 'Kapalı / Algılanmadı');
      const statusBadge = seqInfo ? seqInfo.text : liveStatus;
      const rowExtraCls = seqInfo?.state === 'connecting'
        ? 'connecting'
        : seqInfo?.state === 'error'
          ? 'connect-err'
          : boundCam ? 'connected' : (!isSeen ? 'dev-unseen' : '');

      const devJson = JSON.stringify({ id: d.id || d.mac, name: d.name, model: d.model, mac: d.mac, rssi: d.rssi }).replace(/'/g, '&#39;');
      const slotNum = [1, 2, 3, 4].includes(Number(assignedSlot)) ? Number(assignedSlot) : null;
      const devTitle = slotNum ? camDisplayName(slotNum) : 'ATANMAMIŞ KAMERA';
      const kChecksHtml = [1, 2, 3, 4].map((k) => {
        const isChecked = Number(assignedSlot) === k;
        return `<label class="k-check ${isChecked ? 'checked' : ''}"><input type="checkbox" data-kslot="${k}" data-mac="${macKey}" data-dev='${devJson}' ${isChecked ? 'checked' : ''} ${seqConnectRunning ? 'disabled' : ''}/><span>K${k}</span></label>`;
      }).join('');

      const liveRssi = isSeen && d.rssi != null ? ` • RSSI: ${d.rssi} dBm` : '';
      const liveBatt = isSeen && d.battery != null ? ` • Bat: ${d.battery}%` : '';
      const rowActionBtnHtml = boundCam
        ? `<button type="button" class="btn-inline dev-row-action-btn" data-disconnect-slot="${boundCam.id}" title="Slottan ayır" ${seqConnectRunning ? 'disabled' : ''}>AYIR</button>`
        : `<button type="button" class="btn-inline-accent dev-row-action-btn" data-connect-mac="${macKey}" data-connect-slot="${slotNum || ''}" data-dev='${devJson}' title="Bu kamerayı doğrudan bağla" ${seqConnectRunning ? 'disabled' : ''}>${seqInfo?.state === 'connecting' ? 'BAĞLANIYOR' : 'BAĞLAN'}</button>`;
      rows.push(`
        <div class="dev-row ${rowExtraCls}">
          <div class="dev-info">
            <span class="dev-name">${devTitle}</span>
            <span class="dev-meta">${statusBadge} • MAC: ${d.mac || '—'}${liveRssi}${liveBatt}</span>
          </div>
          <div class="dev-actions">
            <div class="k-checks" role="group" aria-label="Kamera Slot Seçimi">
              ${kChecksHtml}
            </div>
            ${rowActionBtnHtml}
          </div>
        </div>
      `);
    }

    // 2. Demo or direct-IP connected cameras without BLE MAC entry
    for (const cam of onlineCams) {
      if (shownSlotIds.has(cam.id)) continue;
      if (cam.mac && shownMacs.has(cam.mac.toUpperCase())) continue;
      rows.push(`
        <div class="dev-row connected">
          <div class="dev-info">
            <span class="dev-name">${camDisplayName(cam.id)}</span>
            <span class="dev-meta">${cam.driver === 'simulator' ? 'Demo Modu' : `${cam.streaming ? 'Canlı RTMP' : 'Beklemede'} • IP: ${cam.ip || '—'} • Bat: ${cam.battery ?? '—'}%`}</span>
          </div>
          <div class="dev-actions">
            <button type="button" class="btn-inline" data-select-slot="${cam.id}">SEÇ</button>
            ${cam.driver === 'dji_wifi' ? `<button type="button" class="btn-inline" data-disconnect-slot="${cam.id}">AYIR</button>` : ''}
          </div>
        </div>
      `);
    }

    // 3. Edelkrone SliderONE v2
    if (slider) {
      const realSlider = Boolean(slider.connected && slider.driver === 'real');
      const sliderList = slider.scannedDevices?.length ? slider.scannedDevices : (slider.devices?.length ? slider.devices : [{ name: slider.name || 'Edelkrone SliderONE v2', id: slider.mac || slider.deviceId || 'edl-v2' }]);
      for (const sd of sliderList) {
        rows.push(`
          <div class="dev-row ${realSlider ? 'connected' : ''}">
            <div class="dev-info">
              <span class="dev-name">${sd.name || 'Edelkrone SliderONE v2'}</span>
              <span class="dev-meta">BLE Motor • Konum: ${(slider.slideCm ?? slider.positionCm ?? 0).toFixed(1)} cm • ${realSlider ? `Bağlı • Pil %${slider.battery ?? '--'}` : slider.reconnecting ? `Yeniden Bağlanıyor (#${slider.reconnectAttempt || 1})` : slider.connected ? 'Demo Aktif' : 'Hazır'}</span>
            </div>
            <button type="button" class="btn-inline-accent dev-pair-btn" data-type="slider">
              ${realSlider ? 'BAĞLI (AYIR)' : 'SLIDER BAĞLA'}
            </button>
          </div>
        `);
      }
    }

    els.bleDevicesList.innerHTML = rows.length
      ? rows.join('')
      : '<div class="dev-row"><span class="dev-meta">Kameraları açıp "BLE SCAN BAŞLAT" butonuna basın veya DEMO MODU açın.</span></div>';
  }

  function formatQualityLabel(qTier, kbps, res) {
    const s = formatQualitySpec(qTier, kbps, res);
    return `${s.res} · ${s.mb} MB`;
  }

  function renderPreview() {
    const fmt = state?.screenFormat === '16:9' ? '16:9' : '9:16';
    const qTier = state?.qualityTier || '1080p_8m';
    const fps = state?.syncedFps || 25;
    const camId = typeof activeSlot === 'number' ? activeSlot : (state?.selectedCameraId || 1);
    const cam = state?.cameras?.find((c) => c.id === camId) || state?.cameras?.[0];

    const qSpec = formatQualitySpec(qTier, state?.streamBitrateKbps, state?.streamResolution);
    const sdRes = state?.sdResolution || '4k';
    const sdResLbl = sdRes === '1080p' ? '1080p' : sdRes === '2.7k' ? '2.7K' : (fmt === '16:9' ? '4K' : '3K (9:16)');
    els.previewPanelTitle.textContent = fmt === '9:16' ? '9:16 DİKEY ÖNİZLEME' : '16:9 ÖNİZLEME';
    els.previewMetaBadge.textContent = `SD ${sdResLbl} • ISO ${qSpec.res} ${qSpec.mb} MB • ${fps} FPS`;
    els.kokPreviewFrame.classList.toggle('ratio-9-16', fmt === '9:16');
    els.kokPreviewFrame.classList.toggle('ratio-16-9', fmt === '16:9');

    // Render KÖK preview via shared single-connection streamPool canvas so tabs never exhaust sockets
    if (els.kokPreviewImg.hasAttribute('src')) els.kokPreviewImg.removeAttribute('src');
    els.kokPreviewImg.classList.add('hidden');
    els.kokPreviewCanvas.classList.remove('hidden');

    if (cam) {
      els.pvCamBattBadge.textContent = cam.online ? `🔋 ${cam.battery ?? '—'}%` : '🔋 —';
      els.pvCamLabel.textContent = `${camDisplayName(cam.id)} - ${cam.online ? (cam.streaming ? 'Canlı RTMP' : 'Çevrimiçi') : 'Çevrimdışı'}`;
      els.pvSdRecTag.classList.toggle('hidden', !(cam.online && cam.recording));
      els.pvIsoRecTag.classList.toggle('hidden', !(cam.online && cam.pcRecording));
      const vu = camVuMap[cam.id] || { level: cam.audioLevel || 0, db: cam.audioDb || -60 };
      const pct = Math.max(0, Math.min(100, Math.round(vu.level * 100)));
      els.pvVuL.style.width = `${pct}%`;
      els.pvVuR.style.width = `${Math.max(0, pct - 4)}%`;
      els.pvVuDb.textContent = vu.db <= -58 ? '-∞' : `${Math.round(vu.db)}`;
    }
  }

  function render() {
    const scr = SCREENS.find((s) => s.id === activeScreen) || SCREENS[0];
    const fmt = state?.screenFormat === '16:9' ? '16:9' : '9:16';

    // 1. Header tabs
    els.topTabs.querySelectorAll('.top-tab').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.screen === activeScreen);
    });

    // 2. Header Lock Record status & timecode
    const anyRec = Boolean(state?.anyRecording || state?.anyPcRecording);
    els.headerLockRecBtn.classList.toggle('recording', anyRec);
    const maxSec = (state?.cameras || []).reduce((acc, c) => Math.max(acc, c.recSeconds || 0, c.pcSeconds || 0), 0);
    els.headerRecTc.textContent = formatTc(maxSec, state?.syncedFps || 25);

    // 3. Dock status pill
    els.statusPill.textContent = `${scr.label} • ${scr.id === 'rop' ? '2Y+2D' : fmt}`;

    // 4. Switch KÖK live workspace vs Vector Screens 2..7
    const isKok = activeScreen === 'kok';
    syncStreamPool(state);
    els.kokWorkspace.classList.toggle('hidden', !isKok);
    els.vectorScreensHost?.classList.toggle('hidden', isKok);
    els.dockEl.classList.toggle('hidden', isKok && !dockManualShownOnKok);

    if (!isKok) {
      if (els.kokPreviewImg.hasAttribute('src')) els.kokPreviewImg.removeAttribute('src');
      window.PqsScreens?.mountScreen(activeScreen, {
        state,
        activeSlot,
        camVuMap,
        sendWs,
        toast,
        formatTc,
        openPatternModal,
        getActiveScreen: () => activeScreen,
        drawStreamCover,
        captureStreamThumb,
        triggerRejiMarker,
        togglePgmFullscreen,
        refreshDiskInfo,
        computeIsoStorageEstimate,
        formatDurationHoursMins,
        renderIsoStoragePie,
        isWsOpen: () => !ws || ws.readyState === 1 || ws.readyState === 0,
      });
      return;
    }

    // 5. Render KÖK live state
    if (state) {
      els.bleProtocolMeta.textContent = `BLE 0xFFF0 • UDP:9004 • ${state.hostIp || '127.0.0.1'}`;
      setInputIfIdle(els.kokSsidInput, state.ssid || '');
      maybeAutoFillBakisPassword(els.kokSsidInput.value, false);
      setInputIfIdle(els.kokRecDirInput, state.recordingsDir || '');

      els.kokSlotPills.querySelectorAll('.slot-pill').forEach((btn) => {
        const s = btn.dataset.slot;
        const isSlider = s === 'slider';
        btn.classList.toggle('active', String(activeSlot) === s);
        if (isSlider) {
          btn.classList.toggle('online', Boolean(state.slider?.connected));
        } else {
          const cam = state.cameras?.find((c) => c.id === Number(s));
          btn.classList.toggle('online', Boolean(cam?.online));
        }
      });

      els.fpsBtnGroup.querySelectorAll('.seg-btn').forEach((btn) => {
        btn.classList.toggle('active', Number(btn.dataset.fps) === Number(state.syncedFps));
      });

      const curSdRes = state.sdResolution || '4k';
      els.sdResBtnGroup?.querySelectorAll('.seg-btn').forEach((btn) => {
        btn.classList.toggle('active', btn.dataset.sdres === curSdRes);
      });

      const qTier = state.qualityTier || '1080p_8m';
      els.qualityBtnGroup.querySelectorAll('.seg-btn').forEach((btn) => {
        btn.classList.toggle('active', btn.dataset.quality === qTier);
        const ratioEl = btn.querySelector('.q-ratio');
        if (ratioEl) ratioEl.textContent = fmt;
      });

      els.formatBtnGroup.querySelectorAll('.seg-btn').forEach((btn) => {
        btn.classList.toggle('active', btn.dataset.format === fmt);
      });

      els.isoRecBtn.classList.toggle('recording', Boolean(state.anyPcRecording));
      els.isoRecSub.textContent = state.anyPcRecording ? `KAYITTA (${state.streamBitrateKbps || 8000} kbps)` : 'PC Disk MP4 + Reji XML';

      els.camRecBtn.classList.toggle('recording', Boolean(state.anyRecording));
      const recCams = (state.cameras || []).filter((c) => c.online && c.recording).length;
      const sdTier = state.sdResolution || '4k';
      const sdTag = sdTier === '1080p' ? '1080p' : sdTier === '2.7k' ? '2.7K' : (fmt === '16:9' ? '4K' : '3K');
      const sdLabel = `${sdTag} ${fmt}`;
      els.camRecSub.textContent = state.anyRecording ? `${recCams} Kamera ${sdLabel} Kayıtta` : `SD Kart (${sdLabel})`;

      if (els.powerSaveBtn) {
        const psOn = Boolean(state.cameraPowerSave);
        els.powerSaveBtn.classList.toggle('power-save', psOn);
        if (els.powerSaveSub) {
          els.powerSaveSub.textContent = psOn ? 'AKTİF • Kayıt & Yayın Açık' : 'Kayıt/Yayın Açık • OLED Uyku';
        }
      }

      renderIsoStoragePie();

      els.lastSessionText.textContent = state.lastSessionName || '—';

      const dumlOn = state.dumlEnabled !== false;
      els.dumlToggleBtn.classList.toggle('active', dumlOn);
      els.dumlToggleBtn.textContent = dumlOn ? 'DUML AÇIK' : 'DUML KAPALI';

      els.demoModeBtn.classList.toggle('active', Boolean(state.demoMode));
      els.demoModeBtn.textContent = state.demoMode ? 'DEMO AÇIK' : 'DEMO MODU';

      // Render DUML terminal lines
      const logs = state.dumlLog || [];
      els.dumlTerminal.innerHTML = logs.length
        ? logs.map((e) => {
          const shortTs = e.ts ? String(e.ts).slice(11, 19) : '--:--:--';
          return `<div class="duml-line"><span class="ts">[${shortTs}]</span> [K${e.slotId || '-'}] <span class="cmd">${e.label || ''}</span> <span class="hex">${e.hex || ''}</span></div>`;
        }).join('')
        : '<div class="duml-line"><span class="ts">DUML paketi bekleniyor...</span></div>';
    }

    renderDevicesList();
    renderPreview();
    syncMarkerButtons(state?.rejiMarkersCount);
  }

  // Animated Demo Preview Loop
  function tickDemoCanvas(now) {
    if (activeScreen === 'kok' && !els.kokPreviewCanvas.classList.contains('hidden')) {
      const canvas = els.kokPreviewCanvas;
      const rect = canvas.getBoundingClientRect();
      const dpr = Math.min(2, window.devicePixelRatio || 1);
      const cw = Math.max(4, Math.floor(rect.width * dpr));
      const ch = Math.max(4, Math.floor(rect.height * dpr));
      if (canvas.width !== cw || canvas.height !== ch) {
        canvas.width = cw;
        canvas.height = ch;
      }
      const ctx = canvas.getContext('2d');
      ctx.save();
      ctx.scale(dpr, dpr);
      const vw = Math.max(4, rect.width);
      const vh = Math.max(4, rect.height);
      const camId = typeof activeSlot === 'number' ? activeSlot : (state?.selectedCameraId || 1);
      const cam = state?.cameras?.find((c) => c.id === camId);
      ctx.clearRect(0, 0, vw, vh);

      if (!cam || !cam.online) {
        ctx.fillStyle = '#060a12';
        ctx.fillRect(0, 0, vw, vh);
        ctx.fillStyle = '#64748b';
        ctx.font = '700 12px Segoe UI, sans-serif';
        ctx.textAlign = 'center';
        ctx.fillText(`${camDisplayName(camId)} ÇEVRİMDIŞI`, vw / 2, vh / 2 - 8);
        ctx.font = '600 11px Segoe UI, sans-serif';
        ctx.fillText('BLE Scan veya Demo açın', vw / 2, vh / 2 + 12);
      } else if (drawStreamCover(ctx, cam.id, vw, vh)) {
        // Live MJPEG frame rendered cleanly from shared streamPool
      } else {
        const hue = cam.sceneHue || (cam.id * 65);
        const grad = ctx.createLinearGradient(0, 0, 0, vh);
        grad.addColorStop(0, `hsl(${hue}, 38%, 17%)`);
        grad.addColorStop(1, '#090e17');
        ctx.fillStyle = grad;
        ctx.fillRect(0, 0, vw, vh);

        const t = now * 0.0014 + cam.id;
        const px = vw * 0.5 + Math.sin(t) * vw * 0.16 - (cam.pan || 0) * 1.1;
        const py = vh * 0.48 + Math.cos(t * 0.8) * vh * 0.08 + (cam.tilt || 0) * 1.1;
        ctx.strokeStyle = 'rgba(34, 211, 238, 0.38)';
        ctx.lineWidth = 1.5;
        ctx.beginPath();
        ctx.arc(px, py, Math.min(vw, vh) * 0.16 * (cam.zoom || 1), 0, Math.PI * 2);
        ctx.stroke();

        ctx.fillStyle = 'rgba(226, 232, 240, 0.82)';
        ctx.font = '700 10px Consolas, monospace';
        ctx.textAlign = 'center';
        ctx.fillText(
          cam.driver === 'simulator' ? `DEMO • P:${cam.pan}° T:${cam.tilt}°` : `CANLI (UDP:${cam.udpPort || 9004}) • Akış Bekleniyor`,
          vw / 2,
          vh - 34
        );
      }
      ctx.restore();
    } else if (activeScreen !== 'kok') {
      window.PqsScreens?.tick(now, { state, drawStreamCover });
    }
    requestAnimationFrame(tickDemoCanvas);
  }

  // ==================== 9-DOT PATTERN LOCK LOGIC ====================
  function dotCenter(dotNum) {
    const idx = dotNum - 1;
    const col = idx % 3;
    const row = Math.floor(idx / 3);
    return { x: 45 + col * 90, y: 45 + row * 90 };
  }

  function updatePatternVisuals(dragPt) {
    els.patternDots.querySelectorAll('.p-dot').forEach((el) => {
      el.classList.toggle('active', patternSeq.includes(Number(el.dataset.dot)));
    });
    const pts = patternSeq.map((n) => {
      const p = dotCenter(n);
      return `${p.x},${p.y}`;
    }).join(' ');
    els.patternLine.setAttribute('points', pts);

    if (dragPt && patternSeq.length > 0 && patternDragging) {
      const last = dotCenter(patternSeq[patternSeq.length - 1]);
      els.patternDragLine.setAttribute('x1', last.x);
      els.patternDragLine.setAttribute('y1', last.y);
      els.patternDragLine.setAttribute('x2', dragPt.x);
      els.patternDragLine.setAttribute('y2', dragPt.y);
      els.patternDragLine.classList.remove('hidden');
    } else {
      els.patternDragLine.classList.add('hidden');
    }
  }

  function openPatternModal(mode = 'unlock') {
    patternMode = mode;
    patternSeq = [];
    patternDragging = false;
    els.patternCard.classList.remove('error', 'success', 'shake');
    if (mode === 'set') {
      els.patternTitle.textContent = 'YENİ KİLİT DESENİ BELİRLE';
      els.patternDesc.textContent = 'En az 4 noktadan geçecek yeni kilit deseninizi çizin.';
      els.patternHint.textContent = 'Parmağınızı/farenizi basılı tutup çizin';
    } else {
      els.patternTitle.textContent = 'KAYDI DURDURMA KİLİDİ';
      els.patternDesc.textContent = 'REJİ / YAYIN ekranında tüm kayıtları durdurmak için deseni çizin.';
      const pat = (state?.lockPattern || [1, 4, 7, 8, 9]).join('→');
      els.patternHint.textContent = `Kayıtlı desen: ${pat}`;
    }
    updatePatternVisuals();
    els.patternModal.classList.remove('hidden');
  }

  function closePatternModal() {
    patternDragging = false;
    patternSeq = [];
    els.patternModal.classList.add('hidden');
  }

  function validatePattern() {
    if (patternSeq.length < 2) {
      patternSeq = [];
      updatePatternVisuals();
      return;
    }
    if (patternMode === 'set') {
      if (patternSeq.length < 4) {
        els.patternCard.classList.add('error', 'shake');
        toast('Desen en az 4 noktadan oluşmalıdır');
        setTimeout(() => {
          patternSeq = [];
          els.patternCard.classList.remove('error', 'shake');
          updatePatternVisuals();
        }, 550);
        return;
      }
      sendWs({ type: 'studio.setLockPattern', pattern: [...patternSeq] });
      els.patternCard.classList.add('success');
      toast(`Yeni kilit deseni kaydedildi: ${patternSeq.join('→')}`);
      setTimeout(closePatternModal, 500);
      return;
    }

    const expected = Array.isArray(state?.lockPattern) && state.lockPattern.length >= 4
      ? state.lockPattern
      : [1, 4, 7, 8, 9];
    const matched = patternSeq.length === expected.length && patternSeq.every((v, i) => v === expected[i]);
    if (matched) {
      els.patternCard.classList.add('success');
      sendWs({ type: 'studio.lockStopAll' });
      toast('Kilit açıldı — Tüm kamera ve ISO kayıtları durduruldu!');
      setTimeout(closePatternModal, 420);
    } else {
      els.patternCard.classList.add('error', 'shake');
      toast('Hatalı kilit deseni! Tekrar deneyin.');
      setTimeout(() => {
        patternSeq = [];
        els.patternCard.classList.remove('error', 'shake');
        updatePatternVisuals();
      }, 600);
    }
  }

  function hitDotFromClient(clientX, clientY) {
    const rect = els.patternPad.getBoundingClientRect();
    const x = ((clientX - rect.left) / rect.width) * 270;
    const y = ((clientY - rect.top) / rect.height) * 270;
    for (let n = 1; n <= 9; n++) {
      const c = dotCenter(n);
      if (Math.hypot(x - c.x, y - c.y) <= 27) {
        return { dot: n, pt: { x, y } };
      }
    }
    return { dot: null, pt: { x, y } };
  }

  els.patternPad.addEventListener('pointerdown', (ev) => {
    ev.preventDefault();
    els.patternPad.setPointerCapture(ev.pointerId);
    patternDragging = true;
    patternSeq = [];
    els.patternCard.classList.remove('error', 'success', 'shake');
    const hit = hitDotFromClient(ev.clientX, ev.clientY);
    if (hit.dot) patternSeq.push(hit.dot);
    updatePatternVisuals(hit.pt);
  });

  els.patternPad.addEventListener('pointermove', (ev) => {
    if (!patternDragging) return;
    const hit = hitDotFromClient(ev.clientX, ev.clientY);
    if (hit.dot && !patternSeq.includes(hit.dot)) {
      patternSeq.push(hit.dot);
    }
    updatePatternVisuals(hit.pt);
  });

  els.patternPad.addEventListener('pointerup', () => {
    if (!patternDragging) return;
    patternDragging = false;
    updatePatternVisuals();
    validatePattern();
  });

  els.patternClearBtn.addEventListener('click', () => {
    patternSeq = [];
    els.patternCard.classList.remove('error', 'success', 'shake');
    updatePatternVisuals();
  });
  els.patternCancelBtn.addEventListener('click', closePatternModal);
  els.patternCloseBtn.addEventListener('click', closePatternModal);

  // ==================== EVENT HANDLERS ====================
  els.topTabs.addEventListener('click', (ev) => {
    const tab = ev.target.closest('.top-tab');
    if (tab) setScreen(tab.dataset.screen);
  });

  els.headerLockRecBtn.addEventListener('click', () => {
    const anyRec = Boolean(state?.anyRecording || state?.anyPcRecording);
    if (!anyRec) {
      toast('Aktif kayıt yok — KÖK ekranından KAMERA KAYIT veya ISO KAYIT başlatın');
      return;
    }
    if (activeScreen === 'reji_yayin') {
      toast('Kaydı durdurmak için kilitli KAYIT butonuna ÇİFT tıklayın');
    } else {
      toast('Kaydı durdurmak için REJİ / YAYIN ekranına geçip bu butona çift tıklayın');
    }
  });

  els.headerLockRecBtn.addEventListener('dblclick', () => {
    if (activeScreen !== 'reji_yayin') {
      toast('Kilit ekranı yalnızca REJİ / YAYIN sekmesinde açılır');
      return;
    }
    const anyRec = Boolean(state?.anyRecording || state?.anyPcRecording);
    if (!anyRec) {
      toast('Durdurulacak aktif kayıt yok');
      return;
    }
    openPatternModal('unlock');
  });

  els.kokSlotPills.addEventListener('click', (ev) => {
    const btn = ev.target.closest('.slot-pill');
    if (!btn) return;
    const s = btn.dataset.slot;
    if (s === 'slider') {
      activeSlot = 'slider';
      render();
    } else {
      activeSlot = Number(s);
      sendWs({ type: 'camera.select', cameraId: activeSlot });
      render();
    }
  });

  els.bleScanBtn.addEventListener('click', async () => {
    els.bleScanBtn.disabled = true;
    els.bleStatusText.textContent = 'Kameralar taranıyor...';
    try {
      const fetchWithTimeout = (url, opts, ms = 12000) => {
        const ac = new AbortController();
        const t = setTimeout(() => ac.abort(), ms);
        return fetch(url, { ...opts, signal: ac.signal }).finally(() => clearTimeout(t));
      };
      const bleRes = await fetchWithTimeout('/api/ble/scan', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ timeoutSec: 6.0 }) }, 16000)
        .then((r) => r.json())
        .catch(() => ({ devices: [], mode: 'timeout' }));
      if (bleRes?.state) state = bleRes.state;
      mergeBleDevices(bleRes.devices || []);
      if (!(state?.slider?.connected && state?.slider?.driver === 'real')) {
        els.bleStatusText.textContent = 'Slider taranıyor...';
        await fetchWithTimeout('/api/slider/scan', { method: 'POST' }, 10000).then((r) => r.json()).catch(() => ({}));
      }
      const openCount = Array.isArray(bleRes.devices) ? bleRes.devices.length : 0;
      els.bleStatusText.textContent = `${openCount} açık kamera algılandı (${bleRes.mode || 'ok'})`;
      renderDevicesList();
    } catch (err) {
      els.bleStatusText.textContent = `Tarama hatası: ${err.message}`;
    } finally {
      els.bleScanBtn.disabled = false;
    }
  });

  els.bleDevicesList.addEventListener('change', async (ev) => {
    const chk = ev.target.closest('input[type="checkbox"][data-kslot]');
    if (!chk || seqConnectRunning) return;
    const mac = chk.dataset.mac;
    const slotId = chk.checked ? Number(chk.dataset.kslot) : null;
    const dev = JSON.parse(chk.dataset.dev || '{}');
    if (slotId) activeSlot = slotId;
    try {
      const r = await fetch('/api/ble/known-slot', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ mac, slotId, device: dev }),
      });
      const out = await r.json();
      if (out?.state) state = out.state;
      render();
    } catch (err) {
      toast(`Slot kayıt hatası: ${err.message}`);
    }
  });

  els.bleDevicesList.addEventListener('click', async (ev) => {
    const selBtn = ev.target.closest('[data-select-slot]');
    if (selBtn) {
      activeSlot = Number(selBtn.dataset.selectSlot);
      sendWs({ type: 'camera.select', cameraId: activeSlot });
      render();
      return;
    }
    const discBtn = ev.target.closest('[data-disconnect-slot]');
    if (discBtn) {
      const slotId = Number(discBtn.dataset.disconnectSlot);
      sendWs({ type: 'camera.disconnect', cameraId: slotId });
      toast(`Kamera ${slotId} bağlantısı kesildi`);
      return;
    }
    const rowConnBtn = ev.target.closest('[data-connect-mac]');
    if (rowConnBtn && !seqConnectRunning) {
      const macKey = (rowConnBtn.dataset.connectMac || '').toUpperCase();
      const dev = JSON.parse(rowConnBtn.dataset.dev || '{}');
      let slotId = Number(rowConnBtn.dataset.connectSlot || 0);
      if (![1, 2, 3, 4].includes(slotId)) {
        const used = new Set((state?.cameras || []).filter((c) => c.online).map((c) => Number(c.id)));
        slotId = [1, 2, 3, 4].find((k) => !used.has(k)) || Number(activeSlot) || 1;
        try {
          const r = await fetch('/api/ble/known-slot', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ mac: macKey, slotId, device: dev }),
          });
          const out = await r.json();
          if (out?.state) state = out.state;
        } catch {}
      }
      await runSingleConnect(dev, slotId);
      return;
    }
    const btn = ev.target.closest('.dev-pair-btn');
    if (!btn || btn.disabled) return;
    if (btn.dataset.type === 'slider') {
      btn.disabled = true;
      const wasRealConnected = Boolean(state?.slider?.connected && state?.slider?.driver === 'real');
      btn.textContent = wasRealConnected ? 'Kesiliyor...' : 'Bağlanıyor...';
      try {
        if (wasRealConnected) {
          await fetch('/api/slider/disconnect', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
          toast('Edelkrone SliderONE v2 bağlantısı kesildi');
        } else {
          const r = await fetch('/api/slider/connect', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
          const out = await r.json();
          if (out.ok && out.slider?.connected) {
            toast(`Edelkrone SliderONE v2 bağlandı (Pil %${out.slider?.battery ?? '--'})`);
          } else {
            toast(out.error || 'SliderONE bulunamadı veya bağlantı zaman aşımı');
          }
        }
      } catch (err) {
        toast(`Slider hatası: ${err.message}`);
      } finally {
        btn.disabled = false;
      }
    }
  });

  async function waitForSlotReady(slotId, maxWaitMs = 4500) {
    const deadline = Date.now() + maxWaitMs;
    while (Date.now() < deadline) {
      try {
        const sRes = await fetch('/api/state');
        const fresh = await sRes.json();
        if (fresh?.cameras) {
          state = fresh;
          const cam = fresh.cameras.find((c) => c.id === slotId);
          if (cam && (cam.streaming || cam.udpDiag?.ready)) {
            return { ready: true, cam };
          }
        }
      } catch {}
      await new Promise((r) => setTimeout(r, 500));
    }
    const cam = state?.cameras?.find((c) => c.id === slotId);
    return { ready: Boolean(cam?.online && cam?.ip), cam };
  }

  function validateWifiCredentials() {
    const ssid = els.kokSsidInput.value.trim();
    const password = els.kokPassInput.value;
    if (!ssid || ssid === 'LocalWiFi') {
      toast('Önce "AĞ SEÇ" ile kameranın bağlanacağı gerçek Wi-Fi ağını seçin');
      els.wifiPickerBtn.click();
      return null;
    }
    if (!password) {
      toast('Lütfen WI-FI ŞİFRESİ alanına ağ şifresini girin');
      els.kokPassInput.focus();
      return null;
    }
    return { ssid, password };
  }

  async function provisionSingleCamera(dev, slotId, ssid, password, statusPrefix) {
    const macKey = (dev.mac || '').toUpperCase();
    activeSlot = slotId;

    if (macKey) {
      seqStatusByMac[macKey] = { state: 'connecting', text: `🔄 ${statusPrefix}K${slotId} BLE/Wi-Fi bağlanıyor...` };
    }
    els.bleStatusText.textContent = `${statusPrefix}Bağlanıyor: KAMERA ${slotId}...`;
    renderDevicesList();

    let ok = false;
    try {
      const res = await fetch('/api/ble/provision', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          slotId,
          ssid,
          password,
          device: dev,
        }),
      });
      const out = await res.json();
      if (out?.state) state = out.state;

      if (out.wifiWarning || !out.ok) {
        const errMsg = out.wifiWarning || out.error || 'Bağlantı başarısız';
        if (macKey) seqStatusByMac[macKey] = { state: 'error', text: `⚠ K${slotId} başarısız: ${out.error || 'Wi-Fi hatası'}` };
        toast(`KAMERA ${slotId} bağlanamadı: ${errMsg}`);
      } else {
        if (macKey) seqStatusByMac[macKey] = { state: 'connecting', text: `🔄 K${slotId} yayın/kontrol bekleniyor...` };
        renderDevicesList();
        const chk = await waitForSlotReady(slotId, 9500);
        if (chk.ready) {
          ok = true;
          const infoTxt = chk.cam?.streaming ? 'Canlı RTMP' : `IP: ${chk.cam?.ip || out.ip}`;
          if (macKey) seqStatusByMac[macKey] = { state: 'ok', text: `✓ K${slotId} bağlandı (${infoTxt})` };
        } else {
          if (macKey) seqStatusByMac[macKey] = { state: 'error', text: `⚠ K${slotId} IP/RTMP doğrulanamadı` };
        }
      }
    } catch (err) {
      if (macKey) seqStatusByMac[macKey] = { state: 'error', text: `⚠ K${slotId} hata: ${err.message}` };
    }
    renderDevicesList();
    return ok;
  }

  async function runSingleConnect(dev, slotId) {
    if (seqConnectRunning) return;
    const creds = validateWifiCredentials();
    if (!creds) return;

    seqConnectRunning = true;
    els.directConnectBtn.disabled = true;
    els.directConnectBtn.textContent = 'BAĞLANIYOR...';
    els.bleScanBtn.disabled = true;
    try {
      const ok = await provisionSingleCamera(dev, slotId, creds.ssid, creds.password, '');
      els.bleStatusText.textContent = ok ? `KAMERA ${slotId} bağlandı` : `KAMERA ${slotId} bağlanamadı`;
    } finally {
      seqConnectRunning = false;
      els.directConnectBtn.disabled = false;
      els.directConnectBtn.textContent = 'BAĞLAN';
      els.bleScanBtn.disabled = false;
      render();
    }
  }

  async function runSequentialConnect() {
    if (seqConnectRunning) return;
    const queue = getMergedBleDevices()
      .filter((d) => [1, 2, 3, 4].includes(Number(d.assignedSlot)))
      .sort((a, b) => Number(a.assignedSlot) - Number(b.assignedSlot));

    if (!queue.length) {
      toast('Önce listeden bağlanacak kameraların K1..K4 kutularını işaretleyin');
      return;
    }

    const creds = validateWifiCredentials();
    if (!creds) return;

    seqConnectRunning = true;
    els.directConnectBtn.disabled = true;
    els.directConnectBtn.textContent = 'BAĞLANIYOR...';
    els.bleScanBtn.disabled = true;

    for (const d of queue) {
      const m = (d.mac || '').toUpperCase();
      if (m) seqStatusByMac[m] = { state: 'waiting', text: `⏳ K${d.assignedSlot} sıra bekliyor` };
    }
    renderDevicesList();

    let okCount = 0;
    try {
      for (let i = 0; i < queue.length; i += 1) {
        const dev = queue[i];
        const slotId = Number(dev.assignedSlot);
        const prefix = `Sıra ${i + 1}/${queue.length}: `;
        if (await provisionSingleCamera(dev, slotId, creds.ssid, creds.password, prefix)) {
          okCount += 1;
        }
        if (i < queue.length - 1) {
          // Strict BLE radio cooldown before starting next camera
          await new Promise((r) => setTimeout(r, 1200));
        }
      }

      els.bleStatusText.textContent = `Sıralı bağlantı tamamlandı: ${okCount}/${queue.length} aktif`;
      toast(`Sıralı bağlantı bitti: ${okCount}/${queue.length} kamera bağlandı`);
    } finally {
      seqConnectRunning = false;
      els.directConnectBtn.disabled = false;
      els.directConnectBtn.textContent = 'BAĞLAN';
      els.bleScanBtn.disabled = false;
      render();
    }
  }

  els.directConnectBtn.addEventListener('click', async () => {
    const manualIp = els.kokManualIpInput.value.trim();
    if (!manualIp) {
      await runSequentialConnect();
      return;
    }
    const slotId = typeof activeSlot === 'number' ? activeSlot : 1;
    els.directConnectBtn.disabled = true;
    try {
      const res = await fetch('/api/ble/provision', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          slotId,
          ssid: els.kokSsidInput.value.trim() || state?.ssid || 'LocalWiFi',
          password: els.kokPassInput.value,
          manualIp,
        }),
      });
      const out = await res.json();
      toast(out.ok ? `Kamera ${slotId} (${manualIp}) bağlandı` : (out.error || 'IP bağlantı hatası'));
    } finally {
      els.directConnectBtn.disabled = false;
    }
  });

  els.kokPassInput.addEventListener('input', () => {
    passUserEdited = true;
  });

  els.togglePassBtn.addEventListener('click', () => {
    const show = els.kokPassInput.type === 'password';
    els.kokPassInput.type = show ? 'text' : 'password';
    els.togglePassBtn.textContent = show ? 'GİZLE' : 'GÖSTER';
  });

  els.wifiPickerBtn.addEventListener('click', async () => {
    els.wifiList.innerHTML = '<div class="dev-meta">Yerel Wi-Fi ağları taranıyor...</div>';
    els.wifiModal.classList.remove('hidden');
    try {
      const res = await fetch('/api/wifi/networks');
      const data = await res.json();
      const list = data.networks || [];
      if (!list.length) {
        els.wifiList.innerHTML = '<div class="dev-meta">Ağ bulunamadı. SSID alanına elle yazabilirsiniz.</div>';
        return;
      }
      els.wifiList.innerHTML = list.map((n) => `
        <button type="button" class="wifi-item" data-ssid="${n.ssid.replace(/"/g, '&quot;')}">
          <span>${n.ssid}</span>
          <span class="dev-meta">${n.signal != null ? `${n.signal}%` : ''} ${n.auth || ''}</span>
        </button>
      `).join('');
    } catch {
      els.wifiList.innerHTML = '<div class="dev-meta">Wi-Fi taraması başarısız.</div>';
    }
  });
  els.wifiList.addEventListener('click', (ev) => {
    const item = ev.target.closest('.wifi-item');
    if (!item) return;
    const chosen = item.dataset.ssid;
    els.kokSsidInput.value = chosen;
    maybeAutoFillBakisPassword(chosen, true);
    sendWs({ type: 'studio.setSsid', ssid: chosen });
    els.wifiModal.classList.add('hidden');
    toast(`Wi-Fi SSID seçildi: ${chosen}`);
  });
  els.kokSsidInput.addEventListener('input', () => {
    const v = els.kokSsidInput.value.trim();
    if (/bakis/i.test(v) && lastAutoPassSsid !== v) {
      maybeAutoFillBakisPassword(v, true);
    } else if (!/bakis/i.test(v)) {
      lastAutoPassSsid = '';
    }
  });
  els.kokSsidInput.addEventListener('change', () => {
    const v = els.kokSsidInput.value.trim();
    if (/bakis/i.test(v) && lastAutoPassSsid !== v) {
      maybeAutoFillBakisPassword(v, true);
    }
    if (v) sendWs({ type: 'studio.setSsid', ssid: v });
  });
  els.wifiCloseBtn.addEventListener('click', () => els.wifiModal.classList.add('hidden'));

  let browseDirPath = '';
  let browseParentPath = null;

  async function loadDirBrowser(targetPath) {
    els.dirFolderList.innerHTML = '<div class="dev-meta">Klasörler yükleniyor...</div>';
    try {
      const q = targetPath ? `?path=${encodeURIComponent(targetPath)}` : '';
      const res = await fetch(`/api/fs/list${q}`);
      const data = await res.json();
      browseDirPath = data.path || targetPath || '';
      browseParentPath = data.parent || null;
      els.dirCurrentPath.value = browseDirPath;
      els.dirUpBtn.disabled = !browseParentPath;

      const drives = data.drives || [];
      els.dirDrivesBar.innerHTML = drives.map((d) => {
        const active = browseDirPath.toUpperCase().startsWith(d.toUpperCase());
        return `<button type="button" class="dir-drive-btn ${active ? 'active' : ''}" data-drive="${d}">${d}</button>`;
      }).join('');

      if (!data.ok && data.error) {
        els.dirFolderList.innerHTML = `<div class="dev-meta">Erişim hatası: ${data.error}</div>`;
        return;
      }
      const folders = data.folders || [];
      els.dirFolderList.innerHTML = folders.length
        ? folders.map((f) => `
            <button type="button" class="dir-folder-row" data-path="${f.path.replace(/"/g, '&quot;')}">
              <span>📁 ${f.name}</span>
              <span class="dev-meta">Aç ›</span>
            </button>
          `).join('')
        : '<div class="dev-meta">Alt klasör yok — "BU KLASÖRÜ SEÇ" ile seçebilirsiniz.</div>';
    } catch (err) {
      els.dirFolderList.innerHTML = `<div class="dev-meta">Klasör listelenemedi: ${err.message}</div>`;
    }
  }

  els.browseDirBtn.addEventListener('click', () => {
    els.dirNewFolderInput.value = '';
    els.dirBrowserModal.classList.remove('hidden');
    loadDirBrowser(els.kokRecDirInput.value.trim() || state?.recordingsDir || '');
  });

  els.dirDrivesBar.addEventListener('click', (ev) => {
    const btn = ev.target.closest('.dir-drive-btn');
    if (btn) loadDirBrowser(btn.dataset.drive);
  });
  els.dirUpBtn.addEventListener('click', () => {
    if (browseParentPath) loadDirBrowser(browseParentPath);
  });
  els.dirFolderList.addEventListener('click', (ev) => {
    const row = ev.target.closest('.dir-folder-row');
    if (row) loadDirBrowser(row.dataset.path);
  });
  els.dirMkdirBtn.addEventListener('click', async () => {
    const name = els.dirNewFolderInput.value.trim();
    if (!name) return;
    const res = await fetch('/api/fs/mkdir', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ parent: browseDirPath, name }),
    });
    const out = await res.json();
    if (out.ok && out.created) {
      els.dirNewFolderInput.value = '';
      loadDirBrowser(out.created);
      toast(`Klasör oluşturuldu: ${name}`);
    }
  });
  els.dirSelectBtn.addEventListener('click', async () => {
    if (!browseDirPath) return;
    const res = await fetch('/api/recordings-dir', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ path: browseDirPath }),
    });
    const out = await res.json();
    if (out.ok && out.recordingsDir) {
      els.kokRecDirInput.value = out.recordingsDir;
      refreshDiskInfo();
      els.dirBrowserModal.classList.add('hidden');
      toast(`Kayıt klasörü seçildi: ${out.recordingsDir}`);
    }
  });
  els.dirNativeBtn.addEventListener('click', async () => {
    toast('Windows klasör seçici açılıyor...');
    try {
      const res = await fetch('/api/recordings-dir/browse', { method: 'POST' });
      const out = await res.json();
      if (out.ok && !out.cancelled && out.recordingsDir) {
        els.kokRecDirInput.value = out.recordingsDir;
        refreshDiskInfo();
        els.dirBrowserModal.classList.add('hidden');
        toast(`Kayıt klasörü güncellendi: ${out.recordingsDir}`);
      } else if (out.cancelled) {
        toast('Windows klasör seçimi iptal edildi');
      }
    } catch {}
  });
  els.dirCancelBtn.addEventListener('click', () => els.dirBrowserModal.classList.add('hidden'));
  els.dirCloseBtn.addEventListener('click', () => els.dirBrowserModal.classList.add('hidden'));

  els.openDirBtn.addEventListener('click', async () => {
    try {
      const res = await fetch('/api/recordings-dir/open', { method: 'POST' });
      const out = await res.json();
      if (out.ok) {
        toast(`Klasör Explorer'da açıldı (${out.mediaCount ?? 0} medya dosyası): ${out.recordingsDir}`);
      } else {
        toast(`Klasör açılamadı: ${out.error || 'Hata'}`);
      }
    } catch (err) {
      toast(`Klasör açma hatası: ${err.message}`);
    }
  });
  els.kokRecDirInput.addEventListener('change', async () => {
    const dir = els.kokRecDirInput.value.trim();
    if (!dir) return;
    await fetch('/api/recordings-dir', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ path: dir }),
    });
    refreshDiskInfo();
    toast('Kayıt klasörü kaydedildi');
  });

  els.fpsBtnGroup.addEventListener('click', (ev) => {
    const btn = ev.target.closest('.seg-btn');
    if (!btn) return;
    sendWs({ type: 'camera.syncFps', fps: Number(btn.dataset.fps) });
    toast(`Sync Kare Hızı: ${btn.dataset.fps} FPS`);
  });

  els.sdResBtnGroup?.addEventListener('click', (ev) => {
    const btn = ev.target.closest('.seg-btn');
    if (!btn) return;
    const sdRes = btn.dataset.sdres;
    sendWs({ type: 'studio.formatAndQuality', sdResolution: sdRes });
    const lbl = sdRes === '1080p' ? '1080p' : sdRes === '2.7k' ? '2.7K' : '4K';
    toast(`SD Kart Çözünürlüğü: ${lbl} — Tüm kameralar ayarlandı`);
  });

  els.qualityBtnGroup.addEventListener('click', (ev) => {
    const btn = ev.target.closest('.seg-btn');
    if (!btn) return;
    sendWs({ type: 'studio.formatAndQuality', qualityTier: btn.dataset.quality });
    renderIsoStoragePie(btn.dataset.quality);
    const qLbl = formatQualityLabel(btn.dataset.quality);
    const hasLiveDji = (state?.cameras || []).some((c) => c.online && c.driver === 'dji_wifi');
    toast(
      hasLiveDji
        ? `Kalite: ${qLbl} — bağlı kameralarda geçerli olması için listeden ↻ TEKRARLA'ya basın`
        : `Kalite güncellendi: ${qLbl}`
    );
  });

  els.formatBtnGroup.addEventListener('click', (ev) => {
    const btn = ev.target.closest('.seg-btn');
    if (!btn) return;
    const fmt = btn.dataset.format;
    sendWs({ type: 'studio.formatAndQuality', screenFormat: fmt });
    toast(`Ekran Formatı: ${fmt === '16:9' ? '16:9 Yatay' : '9:16 Dikey'}`);
  });

  els.isoRecBtn.addEventListener('click', () => {
    const anyOnline = (state?.cameras || []).some((c) => c.online);
    if (!anyOnline) {
      toast('Önce en az bir kamera bağlayın veya DEMO MODU açın');
      return;
    }
    const wasRec = Boolean(state?.anyPcRecording);
    sendWs({ type: 'camera.pcRecordAll' });
    toast(wasRec ? 'ISO kayıt ve Reji XML dosyası oturum klasörüne kaydedildi' : 'ISO kayıt ve Reji XML oturumu başlatıldı');
  });
  els.camRecBtn.addEventListener('click', () => {
    const onlineCams = (state?.cameras || []).filter((c) => c.online);
    if (!onlineCams.length) {
      toast('Önce en az bir kamera bağlayın veya DEMO MODU açın');
      return;
    }
    if (onlineCams.every((c) => c.recording)) {
      toast('Kamera SD kayıtları kilitli — durdurmak için REJİ / YAYIN ekranından Desen Kilidini açın');
      return;
    }
    sendWs({ type: 'camera.recordAll' });
  });
  els.powerSaveBtn?.addEventListener('click', () => {
    const next = !Boolean(state?.cameraPowerSave);
    sendWs({ type: 'studio.powerSave', enabled: next });
    toast(next ? 'Güç Tasarrufu Açık — Kayıt ve yayın sürüyor (Kamera OLED: Scrn Off When Rec)' : 'Güç Tasarrufu Kapatıldı');
  });

  els.dumlToggleBtn.addEventListener('click', () => sendWs({ type: 'studio.dumlToggle', enabled: state?.dumlEnabled === false }));
  els.dumlClearBtn.addEventListener('click', () => sendWs({ type: 'studio.dumlClear' }));
  els.changePatternBtn.addEventListener('click', () => openPatternModal('set'));

  els.demoModeBtn.addEventListener('click', () => sendWs({ type: 'studio.demoMode', enabled: !state?.demoMode }));
  els.refreshBtn.addEventListener('click', () => {
    sendWs({ type: 'studio.refreshAll' });
    refreshDiskInfo();
    toast('Cihazlar ve disk durumu yenilendi');
  });
  els.resetSystemBtn.addEventListener('click', () => {
    els.kokManualIpInput.value = '';
    bleDevices = [];
    els.bleStatusText.textContent = 'Tarama bekliyor...';
    sendWs({ type: 'studio.resetSystem' });
    toast('Sistem başlangıç durumuna sıfırlandı');
  });
  els.saveSettingsBtn.addEventListener('click', async () => {
    try {
      localStorage.setItem(FORM_STORAGE_KEY, JSON.stringify({
        password: els.kokPassInput.value,
        manualIp: els.kokManualIpInput.value.trim(),
      }));
    } catch {}
    const res = await fetch('/api/studio/save-config', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        ssid: els.kokSsidInput.value.trim(),
        screenFormat: state?.screenFormat,
        qualityTier: state?.qualityTier,
        syncedFps: state?.syncedFps,
        recordingsDir: els.kokRecDirInput.value.trim(),
      }),
    });
    const out = await res.json();
    if (out.ok) toast('Tüm ayarlar diske kaydedildi ✓');
  });

  els.hotspotToggleBtn?.classList.add('hidden');
  els.protoHideBtn.addEventListener('click', () => {
    if (activeScreen === 'kok') {
      dockManualShownOnKok = false;
      els.dockEl.classList.add('hidden');
    } else {
      els.dockEl.classList.toggle('hidden');
    }
  });

  window.addEventListener('keydown', (ev) => {
    if (ev.target && ['INPUT', 'TEXTAREA'].includes(ev.target.tagName)) return;
    const idx = Number(ev.key) - 1;
    if (idx >= 0 && idx < SCREENS.length) {
      setScreen(SCREENS[idx].id);
      return;
    }
    if (ev.key.toLowerCase() === 'h') {
      if (activeScreen === 'kok') {
        dockManualShownOnKok = !dockManualShownOnKok;
        els.dockEl.classList.toggle('hidden', !dockManualShownOnKok);
      } else {
        els.dockEl.classList.toggle('hidden');
      }
    }
  });

  try {
    const savedForm = JSON.parse(localStorage.getItem(FORM_STORAGE_KEY) || '{}');
    if (savedForm.password) {
      els.kokPassInput.value = savedForm.password;
      passUserEdited = true;
    }
    if (savedForm.manualIp) els.kokManualIpInput.value = savedForm.manualIp;
  } catch {}
  maybeAutoFillBakisPassword(els.kokSsidInput.value, false);

  // ==================== 5-SECOND INTRO SPLASH (FIRST LAUNCH ONLY) ====================
  (function initIntroSplash() {
    const splash = document.getElementById('introSplash');
    const vid = document.getElementById('introVideo');
    const skipBtn = document.getElementById('introSkipBtn');
    const barFill = document.getElementById('introBarFill');
    const statusLbl = document.getElementById('introStatusLbl');
    if (!splash || !vid) return;

    const INTRO_SESSION_KEY = 'pqs_intro_seen_v1';
    const params = new URLSearchParams(window.location.search);
    const forceIntro = params.get('intro') === '1';
    const forceNoIntro = params.get('nointro') === '1';
    let alreadySeen = false;
    try {
      alreadySeen = sessionStorage.getItem(INTRO_SESSION_KEY) === '1';
    } catch {}

    if (forceNoIntro || (alreadySeen && !forceIntro)) {
      splash.classList.add('hidden');
      try {
        vid.pause();
        vid.removeAttribute('src');
        vid.load();
      } catch {}
      return;
    }

    // Mark seen for this session so F5/refresh jumps directly to studio UI
    try { sessionStorage.setItem(INTRO_SESSION_KEY, '1'); } catch {}

    if (!vid.getAttribute('src') && vid.dataset.src) {
      vid.src = vid.dataset.src;
    }

    let closed = false;
    const DURATION_MS = 5000;
    const startedAt = performance.now();

    const closeIntro = () => {
      if (closed) return;
      closed = true;
      if (barFill) barFill.style.width = '100%';
      splash.classList.add('fade-out');
      setTimeout(() => {
        splash.classList.add('hidden');
        try {
          vid.pause();
          vid.removeAttribute('src');
          vid.load();
        } catch {}
      }, 440);
    };

    const tickProgress = () => {
      if (closed) return;
      const vidDur = (vid.duration && isFinite(vid.duration) && vid.duration > 0) ? vid.duration : 5.0;
      const pct = vid.currentTime > 0
        ? Math.min(100, (vid.currentTime / vidDur) * 100)
        : Math.min(100, ((performance.now() - startedAt) / DURATION_MS) * 100);
      if (barFill) barFill.style.width = `${pct.toFixed(1)}%`;
      if (statusLbl && state) {
        statusLbl.textContent = 'Stüdyo bağlantısı hazır';
      }
      requestAnimationFrame(tickProgress);
    };

    vid.addEventListener('ended', closeIntro);
    vid.addEventListener('error', () => setTimeout(closeIntro, 600));
    skipBtn?.addEventListener('click', closeIntro);

    const onKeySkip = (ev) => {
      if (!closed && (ev.key === 'Escape' || ev.key === ' ' || ev.key === 'Enter')) {
        closeIntro();
        window.removeEventListener('keydown', onKeySkip);
      }
    };
    window.addEventListener('keydown', onKeySkip);

    // Failsafe in case autoplay or media stall exceeds 5.6s
    setTimeout(closeIntro, 5600);

    try {
      const p = vid.play();
      if (p && typeof p.catch === 'function') {
        p.catch(() => setTimeout(closeIntro, 900));
      }
    } catch {}
    requestAnimationFrame(tickProgress);
  })();

  // ==================== WEBSOCKET & BOOTSTRAP ====================
  function connectWebSocket() {
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    ws = new WebSocket(`${proto}//${location.host}/ws`);
    ws.addEventListener('message', (ev) => {
      if (typeof ev.data !== 'string') return;
      const msg = JSON.parse(ev.data);
      if (msg.type === 'state') {
        state = msg.data;
        render();
      } else if (msg.type === 'vu' && msg.data) {
        camVuMap[msg.data.id] = { level: msg.data.level || 0, db: msg.data.db ?? -60 };
        const camId = typeof activeSlot === 'number' ? activeSlot : (state?.selectedCameraId || 1);
        if (msg.data.id === camId && activeScreen === 'kok') {
          const pct = Math.max(0, Math.min(100, Math.round((msg.data.level || 0) * 100)));
          els.pvVuL.style.width = `${pct}%`;
          els.pvVuR.style.width = `${Math.max(0, pct - 4)}%`;
          els.pvVuDb.textContent = (msg.data.db ?? -60) <= -58 ? '-∞' : `${Math.round(msg.data.db)}`;
        } else if (activeScreen !== 'kok') {
          window.PqsScreens?.onVu(msg.data.id, msg.data, { state });
        }
      }
    });
    ws.addEventListener('open', () => {
      if (activeScreen !== 'kok') render();
    });
    ws.addEventListener('close', () => {
      if (activeScreen !== 'kok') render();
      setTimeout(connectWebSocket, 1200);
    });
  }

  fetch('/api/state')
    .then((r) => r.json())
    .then((snap) => {
      state = snap;
      activeSlot = snap.selectedCameraId || 1;
      render();
    })
    .catch(() => render());

  initBatteryMonitor();
  refreshDiskInfo();
  setInterval(() => {
    if (activeScreen === 'kok' || activeScreen === 'reji_yayin' || activeScreen === 'rop' || state?.anyPcRecording) {
      refreshDiskInfo();
    }
  }, 10000);
  connectWebSocket();
  requestAnimationFrame(tickDemoCanvas);

  function syncMarkerButtons(count) {
    const n = Number(count || 0);
    const label = n > 0 ? `★ MARKER (${n})` : '★ MARKER';
    document.querySelectorAll('[data-reji-marker-btn]').forEach((btn) => {
      btn.textContent = label;
    });
  }

  async function triggerRejiMarker() {
    try {
      const res = await fetch('/api/studio/reji-marker', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ label: 'Reji Marker' }),
      });
      const out = await res.json();
      if (out?.ok) {
        if (out.state) state = out.state;
        syncMarkerButtons(out.totalMarkers);
        toast(`★ Marker eklendi @ ${out.offsetSec} sn (CAM ${out.marker?.cameraId || 1})`);
      }
    } catch (err) {
      toast(`Marker hatası: ${err.message}`);
    }
  }

  const kokMarkerBtn = document.getElementById('kokMarkerBtn');
  if (kokMarkerBtn) {
    kokMarkerBtn.addEventListener('click', (ev) => {
      ev.stopPropagation();
      triggerRejiMarker();
    });
  }
  document.addEventListener('keydown', (ev) => {
    if (ev.key === 'm' || ev.key === 'M') {
      const tag = (ev.target?.tagName || '').toLowerCase();
      if (tag === 'input' || tag === 'textarea' || tag === 'select') return;
      triggerRejiMarker();
    }
  });

  function syncFsButtons() {
    const active = document.body.classList.contains('pgm-fs-open');
    document.querySelectorAll('[data-pgm-fs-btn]').forEach((btn) => {
      btn.classList.toggle('active', active);
      btn.textContent = active ? '↩ GERİ DÖN' : '⛶ TAM EKRAN';
    });
  }

  function togglePgmFullscreen(forceState) {
    const next = typeof forceState === 'boolean'
      ? forceState
      : !document.body.classList.contains('pgm-fs-open');
    document.body.classList.toggle('pgm-fs-open', next);
    syncFsButtons();
  }

  const kokFsBtn = document.getElementById('kokFsBtn');
  if (kokFsBtn) {
    kokFsBtn.addEventListener('click', (ev) => {
      ev.stopPropagation();
      togglePgmFullscreen();
    });
  }
  window.addEventListener('keydown', (ev) => {
    if (ev.key === 'Escape' && document.body.classList.contains('pgm-fs-open')) {
      togglePgmFullscreen(false);
    }
  });
  syncFsButtons();
})();
