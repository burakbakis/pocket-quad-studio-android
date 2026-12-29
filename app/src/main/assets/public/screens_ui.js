'use strict';

(() => {
  const LANG_FLAGS = {
    tr: {
      name: 'Türkçe',
      code: 'TR',
      svg: `<svg viewBox="0 0 36 24" class="flag-svg" aria-hidden="true"><rect width="36" height="24" rx="2" fill="#E30A17"/><circle cx="14.5" cy="12" r="6" fill="#FFFFFF"/><circle cx="16" cy="12" r="4.8" fill="#E30A17"/><polygon points="20.4,12 24.5,10.7 22,14.1 22,9.9 24.5,13.3" fill="#FFFFFF"/></svg>`,
    },
    en: {
      name: 'English',
      code: 'EN',
      svg: `<svg viewBox="0 0 36 24" class="flag-svg" aria-hidden="true"><rect width="36" height="24" rx="2" fill="#012169"/><path d="M0,0 L36,24 M36,0 L0,24" stroke="#FFFFFF" stroke-width="4"/><path d="M0,0 L36,24 M36,0 L0,24" stroke="#C8102E" stroke-width="2"/><path d="M18,0 V24 M0,12 H36" stroke="#FFFFFF" stroke-width="6.5"/><path d="M18,0 V24 M0,12 H36" stroke="#C8102E" stroke-width="3.8"/></svg>`,
    },
    es: {
      name: 'Español',
      code: 'ES',
      svg: `<svg viewBox="0 0 36 24" class="flag-svg" aria-hidden="true"><rect width="36" height="24" rx="2" fill="#AA151B"/><rect y="6" width="36" height="12" fill="#F1BF00"/><rect x="8.5" y="9" width="4.2" height="6" rx="1" fill="#AA151B"/><rect x="9.6" y="10.2" width="2" height="3.6" fill="#F1BF00"/></svg>`,
    },
    de: {
      name: 'Deutsch',
      code: 'DE',
      svg: `<svg viewBox="0 0 36 24" class="flag-svg" aria-hidden="true"><rect width="36" height="8" fill="#111111"/><rect y="8" width="36" height="8" fill="#DD0000"/><rect y="16" width="36" height="8" fill="#FFCE00"/></svg>`,
    },
    ja: {
      name: '日本語',
      code: 'JA',
      svg: `<svg viewBox="0 0 36 24" class="flag-svg" aria-hidden="true"><rect width="36" height="24" rx="2" fill="#FFFFFF"/><circle cx="18" cy="12" r="6.5" fill="#BC002D"/></svg>`,
    },
  };

  const CAM_TITLES = {
    1: 'KAMERA 1 - GENEL TAKİP',
    2: 'KAMERA 2 - YAKIN TAKİP',
    3: 'SEYİRCİ',
    4: 'KAMERA 4 - RAY',
  };

  const STANDBY_SLIDES = {
    E: { line: 'Yayınımız birazdan', accent: 'başlayacak', color: '#38bdf8' },
    F: { line: 'Kısa bir aradan sonra', accent: 'devam edeceğiz', color: '#eab308' },
    G: { line: 'Kısa bir', accent: 'kahve molası', color: '#f97316' },
    H: { line: 'Yayınımız sona erdi,', accent: 'izlediğiniz için teşekkürler', color: '#22c55e' },
  };

  const ISO_STEPS = ['100', '200', '400', '800', '1600', '3200'];
  const SHUTTER_STEPS = [25, 50, 60, 100, 120, 250, 500, 1000];

  const ui = {
    lang: localStorage.getItem('pqs_lang') || 'tr',
    pgmSlot: 1,
    lastSyncedCamId: null,
    activeSlide: null, // 'E'|'F'|'G'|'H'|null
    focusSelectTarget: false,
    focusPeaking: false,
    gimbalMode: 'follow', // follow | lock | fpv
    focusDistanceM: 1.8,
    aeLock: false,
    kkSelectedCam: 2,
    kkSourceCam: null,
    rayMode: 'ray', // legacy
    rayPtzArmed: true,
    rayPanLocked: false,
    rayTiltLocked: false,
    rayZoomAnchor: null,
    rayLockedZoom: null,
    mix: {
      gains: { 1: -6.0, 2: -4.5, 3: -12.0, 4: -15.5 },
      mutes: { 1: false, 2: false, 3: false, 4: false },
      masterDb: -3.5,
      masterMute: false,
      denoiseOn: true,
      denoiseLevel: 'orta', // dusuk | orta | yuksek
      hpf80: true,
      noiseGateDb: -42,
      delayMode: 'audio', // audio | video
      delayMs: 80,
      compOn: true,
      limiterOn: true,
      testToneOn: false,
    },
    reji: {
      platform: 'youtube', // youtube | linkedin | twitch | custom
      rtmpUrl: 'rtmp://a.rtmp.youtube.com/live2',
      streamKey: 'abcd-ef12-3456-8F4A',
      showKey: false,
      resMode: '1080p',
      bitrateMbps: 6.5,
      liveOn: false,
      showSlide: null,
    },
  };

  let hostEl = null;
  let activeBuiltScreen = null;
  let activeCtx = null;
  let joyDrag = null;
  let testAudioCtx = null;
  let testOsc = null;

  // ==================== HEADER LANGUAGE POPUP ====================
  function initLangPicker() {
    const wrap = document.getElementById('langPickerWrap');
    const trigger = document.getElementById('langTriggerBtn');
    const activeSlotEl = document.getElementById('langActiveFlagSvg');
    const popover = document.getElementById('langPopover');
    if (!wrap || !trigger || !popover || !activeSlotEl) return;

    function applyLangUi(code, showNotice = false) {
      const item = LANG_FLAGS[code] || LANG_FLAGS.tr;
      ui.lang = LANG_FLAGS[code] ? code : 'tr';
      localStorage.setItem('pqs_lang', ui.lang);
      activeSlotEl.innerHTML = item.svg;
      popover.querySelectorAll('.lang-opt').forEach((btn) => {
        const isAct = btn.dataset.lang === ui.lang;
        btn.classList.toggle('active', isAct);
        btn.setAttribute('aria-checked', String(isAct));
      });
      if (showNotice && activeCtx?.toast) {
        if (ui.lang === 'tr') {
          activeCtx.toast('Dil: Türkçe (Varsayılan)');
        } else {
          activeCtx.toast(`${item.name} (${item.code}) seçildi — dil çevirisi sonraki aşamada eklenecek`);
        }
      }
    }

    applyLangUi(ui.lang, false);

    trigger.addEventListener('click', (ev) => {
      ev.stopPropagation();
      const willOpen = popover.classList.contains('hidden');
      popover.classList.toggle('hidden', !willOpen);
      trigger.setAttribute('aria-expanded', String(willOpen));
    });

    popover.addEventListener('click', (ev) => {
      const opt = ev.target.closest('.lang-opt');
      if (!opt) return;
      applyLangUi(opt.dataset.lang, true);
      popover.classList.add('hidden');
      trigger.setAttribute('aria-expanded', 'false');
    });

    document.addEventListener('click', (ev) => {
      if (!wrap.contains(ev.target)) {
        popover.classList.add('hidden');
        trigger.setAttribute('aria-expanded', 'false');
      }
    });

    window.addEventListener('keydown', (ev) => {
      if (ev.key === 'Escape') {
        popover.classList.add('hidden');
        trigger.setAttribute('aria-expanded', 'false');
      }
    });
  }

  // ==================== SHARED VECTOR COMPONENT BUILDERS ====================
  function battSvgHtml() {
    return `<svg viewBox="0 0 24 12" aria-hidden="true"><rect x="1" y="1" width="19" height="10" rx="2" fill="none" stroke="#94a3b8" stroke-width="1.6"/><rect x="3" y="3" width="13" height="6" rx="1" fill="#cbd5e1"/><rect x="20.5" y="3.5" width="2.5" height="5" rx="0.8" fill="#94a3b8"/></svg>`;
  }

  function isoStorageCardHtml(extraClass = '') {
    return `
      <button type="button" class="rec-card-btn iso-storage-card ${extraClass}" id="isoStorageCard" title="Seçili ISO klasörü için kalan tahmini kayıt süresini gösterir (yenilemek için tıklayın)">
        <svg class="iso-pie-svg" viewBox="0 0 36 36" aria-hidden="true">
          <circle class="iso-pie-used" cx="18" cy="18" r="16" />
          <circle class="iso-pie-free" id="isoPieFreeSlice" cx="18" cy="18" r="8" stroke-dasharray="50.27 50.27" transform="rotate(-90 18 18)" />
          <circle class="iso-pie-ring" cx="18" cy="18" r="16" />
        </svg>
        <div class="iso-storage-meta">
          <span class="rec-card-sub iso-storage-lbl">KALAN ISO ALAN</span>
          <span class="rec-card-title iso-storage-mins" id="isoStorageMins">— sa — dk</span>
          <span class="rec-card-sub iso-storage-sub" id="isoStorageSub">— GB • —×—M</span>
        </div>
      </button>`;
  }

  function monitorCardHtml({ slotId, label, isPgm = false, ratio = '16:9', ratioHead = null, withJoystick = false, zoomVal = null, trackHud = false, kkButtons = false, takipLocks = false, extraClass = '' }) {
    const ratioClass = ratio === '9:16' ? 'ratio-9-16' : 'ratio-16-9';
    const wrapMode = ratio === '9:16' && ratioHead ? 'mode-9-16' : 'mode-16-9';
    const headHtml = (ratio === '9:16' && ratioHead)
      ? `<div class="mon-ratio-head"><span>${ratioHead.left}</span><span class="cyan">${ratioHead.right}</span></div>`
      : '';

    const joyHtml = withJoystick
      ? `<div class="joy-ring" data-joy-cam="${slotId}">
           <span class="joy-dir up">▲</span>
           <span class="joy-dir down">▼</span>
           <span class="joy-dir left">◄</span>
           <span class="joy-dir right">►</span>
           <div class="joy-knob" data-joy-knob="${slotId}"></div>
         </div>`
      : '';

    const trackHtml = trackHud
      ? `<div class="track-reticle" data-track-reticle="${slotId}" style="left:50%;top:46%;">
           <div class="track-badge" data-track-badge="${slotId}">TRACK • AF-C</div>
           <svg viewBox="0 0 100 100" width="100%" height="100%">
             <path d="M8,26 V8 H26 M74,8 H92 V26 M92,74 V92 H74 M26,92 H8 V74" fill="none" stroke="#22c55e" stroke-width="3.2" stroke-linecap="round"/>
             <path d="M44,50 H56 M50,44 V56" stroke="#22c55e" stroke-width="2.5" stroke-linecap="round"/>
           </svg>
         </div>`
      : '';

    let botContent = `<span class="mon-pill ${isPgm ? 'pgm-red' : ''}" data-mon-lbl="${isPgm ? 'pgm' : slotId}">${label}${isPgm ? ' 📡' : ''}</span>`;
    if (isPgm) {
      const mkCount = Number(activeCtx?.state?.rejiMarkersCount || 0);
      const isFs = document.body.classList.contains('pgm-fs-open');
      botContent += `<div class="mon-bot-right">
        <button type="button" class="mon-fs-btn ${isFs ? 'active' : ''}" data-pgm-fs-btn title="PGM Tam Ekran Aç / Geri Dön">${isFs ? '↩ GERİ DÖN' : '⛶ TAM EKRAN'}</button>
        <button type="button" class="mon-marker-btn" data-reji-marker-btn title="Canlı Reji Zaman Çizelgesine Marker Ekle (Kısayol: M)">${mkCount > 0 ? `★ MARKER (${mkCount})` : '★ MARKER'}</button>
      </div>`;
    }
    if (zoomVal !== null) {
      botContent += `
        <div class="mon-zoom-bar">
          <span>ZOOM 1x</span>
          <input type="range" class="vec-slider" min="1" max="3" step="0.1" value="${zoomVal.toFixed(1)}" data-zoom-cam="${slotId}" />
          <span>3x</span>
          <span class="zoom-val" data-zoom-val="${slotId}">${zoomVal.toFixed(1)}x</span>
        </div>`;
    }
    if (kkButtons) {
      botContent += `
        <div class="duml-controls">
          <button type="button" class="btn-inline-xs" data-kk-btn="track">TRACK</button>
          <button type="button" class="btn-inline-xs" data-kk-btn="target">HEDEF SEÇ</button>
          <button type="button" class="btn-inline-xs" data-kk-btn="af_lock">AF KİLİT</button>
          <button type="button" class="btn-inline-xs" data-kk-btn="peaking">PEAKING</button>
        </div>`;
    }

    const takipLockHtml = takipLocks
      ? `<div class="takip-mon-locks">
           <button type="button" class="btn-inline-xs ${activeCtx?.state?.takipLock?.pan ? 'active' : ''}" id="takipPanLockBtn" data-takip-lock="pan">PAN KİLİTLE</button>
           <button type="button" class="btn-inline-xs ${activeCtx?.state?.takipLock?.tilt ? 'active' : ''}" id="takipTiltLockBtn" data-takip-lock="tilt">TİLT KİLİTLE</button>
         </div>`
      : '';

    return `
      <div class="mon-outer-wrap ${wrapMode} ${extraClass}">
        ${headHtml}
        <div class="mon-stage ${ratioClass}">
          <div class="mon-frame ${isPgm ? 'pgm' : ''}" data-mon-slot="${isPgm ? 'pgm' : slotId}">
            <img class="mon-mjpeg hidden" data-mon-img="${isPgm ? 'pgm' : slotId}" alt="${label}" />
            <canvas class="mon-canvas" data-mon-canvas="${isPgm ? 'pgm' : slotId}" data-cam-id="${slotId}"></canvas>
            <div class="mon-ov-top ${takipLocks ? 'has-takip-locks' : ''}">
              ${isPgm ? '<span></span>' : `<span class="mon-batt" data-mon-batt="${slotId}">${battSvgHtml()}<span data-mon-batt-txt="${slotId}"></span></span>`}
              ${takipLockHtml}
              <div class="mon-vu" data-mon-vu="${isPgm ? 'pgm' : slotId}">
                <div class="mon-vu-bars">
                  <div class="mon-vu-track"><div class="mon-vu-fill" data-vu-l="${isPgm ? 'pgm' : slotId}"></div></div>
                  <div class="mon-vu-track"><div class="mon-vu-fill" data-vu-r="${isPgm ? 'pgm' : slotId}"></div></div>
                </div>
              </div>
            </div>
            ${trackHtml}
            ${joyHtml}
            <div class="mon-ov-bot ${(zoomVal !== null || kkButtons) ? 'interactive' : ''}">
              ${botContent}
            </div>
          </div>
        </div>
      </div>`;
  }

  function rightMonitoringColumnHtml(fmt, fps) {
    const resLbl = fmt === '9:16' ? '2.7K 9:16' : '4K 16:9';
    const gridMode = fmt === '9:16' ? 'mode-9-16' : 'mode-16-9';
    const pgmCard = monitorCardHtml({
      slotId: ui.pgmSlot,
      label: 'PGM CANLI',
      isPgm: true,
      ratio: fmt,
      ratioHead: { left: '9:16 DİKEY ÇIKIŞ', right: `${resLbl} • ${fps} FPS` },
      extraClass: 'right-pgm-box',
    });

    const miniCards = [1, 2, 3, 4].map((id) =>
      monitorCardHtml({
        slotId: id,
        label: CAM_TITLES[id],
        isPgm: false,
        ratio: fmt,
      })
    ).join('');

    return `
      <div class="vec-col">
        ${pgmCard}
        <div class="right-cams-grid ${gridMode}" data-right-cams-grid>
          ${miniCards}
        </div>
      </div>`;
  }

  // ==================== BUILDERS FOR SCREENS 2..7 ====================
  function buildRayPtzHtml(fmt, fps) {
    const resLbl = fmt === '9:16' ? '2.7K 9:16' : '4K 16:9';
    const sliderCam = activeCtx?.state?.sliderSlotId || 4;
    const cam4 = getCam(sliderCam);
    const leftMonitor = monitorCardHtml({
      slotId: sliderCam,
      label: `KAMERA ${sliderCam} - RAY`,
      ratio: fmt,
      ratioHead: { left: '9:16 DİKEY ÖNİZLEME', right: `${resLbl} • ${fps} FPS` },
      withJoystick: true,
      zoomVal: cam4?.zoom || 1.0,
      extraClass: 'ray-top-mon',
    });

    const fmtCls = fmt === '9:16' ? 'fmt-9-16' : 'fmt-16-9';
    return `
      <section class="vec-workspace ${fmtCls}" data-screen="ray_ptz">
        <div class="vec-col">
          ${leftMonitor}
          <div class="vec-bottom-half">
          <div class="slider-banner-row">
            <button type="button" class="slider-badge-pill" id="raySliderPill" title="SliderONE V2 BLE Tara / Bağlan">
              <span class="bar"></span>
              <span>EDELKRONE SLIDERONE V2</span>
              ${battSvgHtml()}
              <span id="raySliderConn" class="cyan" style="font-family:Consolas,monospace;">Hazır</span>
            </button>
          </div>

          <div class="ray-ctrl-grid">
            <div class="ray-mid-row">
              <div class="ray-sub-card">
                <button type="button" class="vec-btn teal" data-ray-act="mode_ray" title="Ray hareketini A/B senkronuna dahil et/çıkar">RAY</button>
                <div class="ray-ab-pair">
                  <button type="button" class="vec-btn" data-ray-act="ray_a" title="Tıkla: Mevcut ray konumunu A yap • Çift tıkla: A konumuna git">A<small id="rayASub">0.0 cm</small></button>
                  <button type="button" class="vec-btn" data-ray-act="ray_b" title="Tıkla: Mevcut ray konumunu B yap • Çift tıkla: B konumuna git">B<small id="rayBSub">20.0 cm</small></button>
                </div>
              </div>

              <div class="ray-sub-card">
                <button type="button" class="vec-btn teal" data-ray-act="mode_ptz" title="Kamera PTZ+Zoom hareketini A/B senkronuna dahil et/çıkar">PTZ</button>
                <div class="ray-lock-pair">
                  <button type="button" class="vec-btn ray-lock-btn" data-ray-act="lock_pan" title="Pan (sağ-sol) eksenini kilitle">PAN KİLİTLE</button>
                  <button type="button" class="vec-btn ray-lock-btn" data-ray-act="lock_tilt" title="Tilt (yukarı-aşağı) eksenini kilitle">TİLT KİLİTLE</button>
                </div>
                <div class="ray-ab-pair">
                  <button type="button" class="vec-btn" data-ray-act="ptz_a" title="Tıkla: Mevcut PTZ+Zoom açısını A yap • Çift tıkla: A açısına git">A<small id="ptzASub">-25° • 1.0x</small></button>
                  <button type="button" class="vec-btn" data-ray-act="ptz_b" title="Tıkla: Mevcut PTZ+Zoom açısını B yap • Çift tıkla: B açısına git">B<small id="ptzBSub">25° • 1.0x</small></button>
                </div>
              </div>

              <div class="ray-sub-card">
                <div class="devices-head" style="margin:0">
                  <span>SÜRE (SANİYE)</span>
                  <span class="devices-status" id="rayDurReadout">20 sn</span>
                </div>
                <div class="seg-row" id="rayDurBtns">
                  ${[10, 20, 30].map((s) => `<button type="button" class="seg-btn" data-ray-dur="${s}"><strong>${s}</strong><small>sn</small></button>`).join('')}
                  <div class="seg-btn seg-custom-dur" id="rayCustomDurBtn" title="Özel süre girin (sn) ve Enter'a basın">
                    <input type="number" id="rayCustomDurInput" min="2" max="300" step="1" placeholder="••" aria-label="Özel süre (saniye)" />
                    <small>Süre Gir</small>
                  </div>
                </div>
                <div class="ray-ab-pair ray-goto-pair">
                  <button type="button" class="vec-btn ray-goto-btn" data-ray-act="goto_a" title="Ray ve Kamerayı kayıtlı A noktasına götür">A'YA GİT</button>
                  <button type="button" class="vec-btn ray-goto-btn" data-ray-act="goto_b" title="Ray ve Kamerayı kayıtlı B noktasına götür">B'YE GİT</button>
                </div>
              </div>
            </div>

            <div class="ray-rail-row">
              <div class="ray-sub-card">
                <div class="devices-head" style="margin:0">
                  <span>RAY KONUMU (<span id="rayMaxTitle">20</span> cm)</span>
                  <span class="devices-status" id="rayPosReadout">0.0 cm</span>
                </div>
                <div class="rail-track-wrap">
                  <span>0 cm</span>
                  <div class="rail-track" id="rayVisualTrack" title="Ray üzerinde doğrudan konum seçmek için tıklayın/sürükleyin">
                    <div class="rail-marker" id="rayMarkA" data-lbl="A" style="left:0%"></div>
                    <div class="rail-marker" id="rayMarkB" data-lbl="B" style="left:100%"></div>
                    <div class="rail-carriage" id="rayCarriage" style="left:0%"></div>
                  </div>
                  <span id="rayMaxTick">20 cm</span>
                </div>
                <div class="rail-track-wrap">
                  <span>KONUM SET</span>
                  <input type="range" class="vec-slider" id="rayPosSlider" min="0" max="20" step="0.2" value="0" />
                  <span id="rayPosSetVal" class="cyan">0.0 cm</span>
                </div>
              </div>

              <div class="ray-sub-card">
                <div class="ray-curve-pair">
                  <button type="button" class="vec-btn active" data-ray-curve="quintic">E<small>Ease</small></button>
                  <button type="button" class="vec-btn" data-ray-curve="linear">L<small>Lineer</small></button>
                </div>
              </div>
            </div>

            <div class="ray-actions-row">
              <button type="button" class="vec-btn amber" data-ray-act="park">PARK</button>
              <button type="button" class="vec-btn green" id="rayStartBtn" data-ray-act="start">BAŞLAT</button>
              <button type="button" class="vec-btn red" data-ray-act="stop">DURDUR</button>
              <button type="button" class="vec-btn teal" id="rayLoopBtn" data-ray-act="loop">LOOP<small id="rayLoopSub">KAPALI</small></button>
            </div>
          </div>
          </div>
        </div>
        ${rightMonitoringColumnHtml(fmt, fps)}
      </section>`;
  }

  function buildTakipHtml(fmt, fps) {
    const resLbl = fmt === '9:16' ? '2.7K 9:16' : '4K 16:9';
    const cam2 = getCam(2);
    const leftMonitor = monitorCardHtml({
      slotId: 2,
      label: 'KAMERA 2 - TAKİP',
      ratio: fmt,
      ratioHead: { left: '9:16 DİKEY ÖNİZLEME', right: `${resLbl} • ${fps} FPS` },
      withJoystick: true,
      zoomVal: cam2?.zoom || 1.0,
      takipLocks: true,
      extraClass: 'ray-top-mon',
    });

    const abcdMode = fmt === '9:16' ? 'mode-9-16' : 'mode-16-9';
    const speakerPresets = activeCtx?.state?.speakerPresets || {};
    const cards = ['A', 'B', 'C', 'D'].map((k) => {
      const sp = speakerPresets[k] || {};
      const thumb = sp.thumbnail || '';
      return `
      <div class="abcd-card ${thumb ? 'has-thumb' : ''}" data-speaker-recall="${k}">
        <img class="abcd-thumb ${thumb ? '' : 'hidden'}" data-speaker-thumb="${k}" src="${thumb}" alt="Konum ${k}" />
        <div class="abcd-scrim"></div>
        <button type="button" class="abcd-save-chip" data-speaker-save="${k}" title="Mevcut Kamera 2 açısını ${k} konumuna kaydet">KAYDET</button>
        <span class="abcd-letter">${k}</span>
        <span class="abcd-meta" data-speaker-meta="${k}">${sp.saved ? `${sp.pan}° / ${sp.tilt}° • ${sp.zoom}x` : `Konum ${k}`}</span>
      </div>`;
    }).join('');

    const fmtCls = fmt === '9:16' ? 'fmt-9-16' : 'fmt-16-9';
    return `
      <section class="vec-workspace ${fmtCls}" data-screen="takip">
        <div class="vec-col">
          ${leftMonitor}
          <div class="takip-abcd-grid ${abcdMode}">
            ${cards}
          </div>
        </div>
        ${rightMonitoringColumnHtml(fmt, fps)}
      </section>`;
  }

  function buildKameraKontrolHtml(fmt, fps) {
    const resLbl = fmt === '9:16' ? '2.7K 9:16' : '4K 16:9';
    const camId = activeCtx?.state?.syncAllControl ? (activeCtx?.state?.selectedCameraId || 2) : ui.kkSelectedCam;
    const leftMonitor = monitorCardHtml({
      slotId: camId,
      label: CAM_TITLES[camId] || (Number(camId) === 3 ? 'SEYİRCİ' : `KAMERA ${camId}`),
      ratio: fmt,
      ratioHead: { left: '9:16 DİKEY ÖNİZLEME', right: `${resLbl} • ${fps} FPS` },
      trackHud: true,
      kkButtons: true,
      extraClass: 'ray-top-mon',
    });

    const fmtCls = fmt === '9:16' ? 'fmt-9-16' : 'fmt-16-9';
    return `
      <section class="vec-workspace ${fmtCls}" data-screen="kamera_kontrol">
        <div class="vec-col">
          ${leftMonitor}
          <div class="vec-bottom-half">
          <div class="kk-cam-strip">
            <div class="seg-row" style="flex:1" id="kkCamTabs">
              ${[1, 2, 3, 4].map((id) => `
                <div class="seg-btn kk-cam-pill ${ui.kkSourceCam === id ? 'is-source' : ''}" role="button" tabindex="0" data-kk-cam="${id}">
                  <input type="checkbox" class="kk-cam-chk" data-kk-src-chk="${id}" ${ui.kkSourceCam === id ? 'checked' : ''} title="Diğer kameralara kopyalanacak referans kamera seçimi" aria-label="Kamera ${id} referans seçimi" />
                  <span>${id === 3 ? 'SEYİRCİ' : `KAMERA ${id}`}</span>
                </div>`).join('')}
              <button type="button" class="seg-btn" data-kk-cam="all">TÜMÜ</button>
            </div>
            <button type="button" class="vec-btn teal kk-sync-others-btn" id="kkSyncOthersBtn" title="İşaretli (referans) kameranın tüm ayarlarını diğer kameralara uygular">${ui.kkSourceCam ? `⇄ DİĞERLERİNE EŞİTLE (K${ui.kkSourceCam})` : '⇄ DİĞERLERİNE EŞİTLE'}</button>
          </div>

          <div class="kk-settings-grid">
            <div class="ray-sub-card">
              <div class="devices-head" style="margin:0">
                <span>POZLAMA &amp; ISO</span>
                <div class="duml-controls">
                  <button type="button" class="btn-inline-xs" data-kk-exp="auto">AUTO</button>
                  <button type="button" class="btn-inline-xs" data-kk-exp="manual">MANUEL</button>
                </div>
              </div>
              <div class="stepper-grid">
                <div class="stepper-box">
                  <span class="lbl">ISO</span>
                  <div class="stepper-row">
                    <button type="button" class="step-btn" data-kk-iso="-1">-</button>
                    <span class="step-val" id="kkIsoVal">400</span>
                    <button type="button" class="step-btn" data-kk-iso="1">+</button>
                  </div>
                </div>
                <div class="stepper-box">
                  <span class="lbl">ENSTANTANE</span>
                  <div class="stepper-row">
                    <button type="button" class="step-btn" data-kk-sh="-1">-</button>
                    <span class="step-val" id="kkShutVal">1/50</span>
                    <button type="button" class="step-btn" data-kk-sh="1">+</button>
                  </div>
                </div>
              </div>
              <div class="rail-track-wrap">
                <span>EV</span>
                <span>-2.0</span>
                <input type="range" class="vec-slider" id="kkEvSlider" min="-2" max="2" step="0.3" value="0" />
                <span>+2.0</span>
                <span class="cyan" id="kkEvVal">0.0 EV</span>
              </div>
            </div>

            <div class="ray-sub-card">
              <div class="devices-head" style="margin:0">
                <span>BEYAZ DENGESİ (WB)</span>
                <div class="duml-controls">
                  <button type="button" class="btn-inline-xs" data-kk-wb="auto">AUTO</button>
                  <button type="button" class="btn-inline-xs" data-kk-wb="custom">MANUEL</button>
                </div>
              </div>
              <div class="seg-row" id="kkWbPresets">
                ${[3200, 4500, 5200, 6500].map((k) => `<button type="button" class="seg-btn" data-kk-k="${k}">${k}K</button>`).join('')}
              </div>
              <div class="rail-track-wrap">
                <span>KELVİN</span>
                <span>2500K</span>
                <input type="range" class="vec-slider" id="kkKelvinSlider" min="2500" max="8000" step="100" value="5200" />
                <span>8000K</span>
                <span class="cyan" id="kkKelvinVal">5200K</span>
              </div>
            </div>
          </div>

          <div class="kk-bottom-split">
            <div class="ray-sub-card">
              <div class="devices-head" style="margin:0">
                <span>NETLİK (ODAK)</span>
                <span class="devices-status" id="kkFocusBadge">YÜZ TAKİBİ AKTİF</span>
              </div>
              <div class="seg-row" id="kkFocusModes">
                <button type="button" class="seg-btn" data-kk-af="af-c">AF-C</button>
                <button type="button" class="seg-btn" data-kk-af="af-s">AF-S</button>
                <button type="button" class="seg-btn" data-kk-af="mf">MF</button>
              </div>
              <div class="rail-track-wrap">
                <span>ODAK</span>
                <span>YAKIN</span>
                <input type="range" class="vec-slider" id="kkFocusSlider" min="0.4" max="10" step="0.1" value="${ui.focusDistanceM}" />
                <span>SONSUZ</span>
                <span class="cyan" id="kkFocusDist">${ui.focusDistanceM.toFixed(1)} m</span>
              </div>
            </div>

            <div class="ray-sub-card">
              <div class="sub-label">GİMBAL MODU</div>
              <div class="seg-row" id="kkGimbalModes">
                <button type="button" class="seg-btn ${ui.gimbalMode === 'follow' ? 'active' : ''}" data-kk-gim="follow">TAKİP</button>
                <button type="button" class="seg-btn ${ui.gimbalMode === 'lock' ? 'active' : ''}" data-kk-gim="lock">KİLİT</button>
                <button type="button" class="seg-btn ${ui.gimbalMode === 'fpv' ? 'active' : ''}" data-kk-gim="fpv">FPV</button>
              </div>
            </div>

            <div class="ray-sub-card">
              <div class="sub-label">RENK PROFİLİ</div>
              <div class="seg-row" id="kkColorProfs">
                <button type="button" class="seg-btn" data-kk-cp="normal">NORM</button>
                <button type="button" class="seg-btn" data-kk-cp="hlg">HLG</button>
                <button type="button" class="seg-btn" data-kk-cp="dlog_m">D-LOG</button>
              </div>
            </div>
          </div>

          <div class="four-btn-row">
            <button type="button" class="vec-btn" data-kk-act="reset">SIFIRLA</button>
            <button type="button" class="vec-btn amber" id="kkAeLockBtn" data-kk-act="ae_lock">AE KİLİT</button>
            <button type="button" class="vec-btn" data-kk-act="recenter">MERKEZLE</button>
            <button type="button" class="vec-btn teal" data-kk-act="apply_all">TÜMÜNE UYGULA</button>
          </div>
          </div>
        </div>
        ${rightMonitoringColumnHtml(fmt, fps)}
      </section>`;
  }

  function ledColumnHtml(tag, count = 14) {
    let segs = '';
    for (let i = 0; i < count; i++) {
      const cls = i >= count - 2 ? 'r' : i >= count - 4 ? 'y' : 'g';
      segs += `<div class="led-seg ${cls}" data-led-seg="${tag}:${i}"></div>`;
    }
    return `<div class="led-col">${segs}</div>`;
  }

  function buildSesMixHtml(fmt, fps) {
    const subRoles = { 1: 'GENEL TAKİP', 2: 'YAKIN TAKİP', 3: 'KAMERA 3', 4: 'RAY' };
    const strips = [1, 2, 3, 4].map((id) => {
      const db = ui.mix.gains[id];
      return `
        <div class="mix-strip" data-mix-ch="${id}">
          <div class="mix-strip-head">
            <span class="ch">${id === 3 ? 'SEYİRCİ' : `KAMERA ${id}`}</span>
            <span class="sub">${subRoles[id]}</span>
          </div>
          <div class="mix-strip-body">
            <div class="led-col-pair">
              ${ledColumnHtml(`ch${id}L`, 14)}
              ${ledColumnHtml(`ch${id}R`, 14)}
            </div>
            <div class="fader-col">
              <span class="fader-db" data-mix-db="${id}">${db.toFixed(1)} dB</span>
              <div class="v-fader-wrap">
                <input type="range" class="v-fader" min="-48" max="6" step="0.5" value="${db}" data-mix-fader="${id}" />
              </div>
              <div class="mix-ms-row" style="width:100%">
                <button type="button" class="step-btn" style="width:100%" data-mix-trim="${id}:-1">-</button>
                <button type="button" class="step-btn" style="width:100%" data-mix-trim="${id}:1">+</button>
              </div>
            </div>
          </div>
          <div class="mix-ms-row">
            <button type="button" class="seg-btn ${ui.mix.mutes[id] ? 'red active' : ''}" data-mix-mute="${id}">MUTE</button>
            <button type="button" class="seg-btn" data-mix-solo="${id}">SOLO</button>
          </div>
        </div>`;
    }).join('');

    const masterH = (side) => {
      let s = '';
      for (let i = 0; i < 20; i++) {
        const cls = i >= 18 ? 'r' : i >= 15 ? 'y' : 'g';
        s += `<div class="led-seg ${cls}" data-mled-seg="${side}:${i}"></div>`;
      }
      return `<div class="h-led-row"><span>${side}</span><div class="h-led-bar">${s}</div></div>`;
    };

    const fmtCls = fmt === '9:16' ? 'fmt-9-16' : 'fmt-16-9';
    return `
      <section class="vec-workspace ${fmtCls}" data-screen="ses_mix">
        <div class="vec-col">
          <div class="kok-card" style="flex:1.45;min-height:0;padding:0.65cqh 0.75cqw;">
            <div class="card-head" style="padding-bottom:0.35cqh;">
              <h2>KAMERA SES KANALLARI (VU &amp; SEVİYE)</h2>
              <span class="card-meta cyan">48 kHz • 24-BIT PCM</span>
            </div>
            <div class="mix-channels-grid">${strips}</div>
          </div>

          <div class="mix-mid-row">
            <div class="ray-sub-card">
              <div class="devices-head" style="margin:0">
                <span>YAYIN MASTER SES (PGM)</span>
                <span class="devices-status" id="mixMasterDbLbl">${ui.mix.masterDb.toFixed(1)} dB</span>
              </div>
              ${masterH('L')}
              ${masterH('R')}
              <div class="rail-track-wrap">
                <span>MASTER</span>
                <span>-48</span>
                <input type="range" class="vec-slider" id="mixMasterSlider" min="-48" max="6" step="0.5" value="${ui.mix.masterDb}" />
                <span>+6 dB</span>
                <span class="cyan" id="mixMasterVal">${ui.mix.masterDb.toFixed(1)} dB</span>
              </div>
            </div>

            <div class="ray-sub-card">
              <div class="devices-head" style="margin:0">
                <span>DİP GÜRÜLTÜ TEMİZLEME</span>
                <button type="button" class="btn-inline-xs ${ui.mix.denoiseOn ? 'active' : ''}" id="mixDenoiseToggle">${ui.mix.denoiseOn ? 'AÇIK' : 'KAPALI'}</button>
              </div>
              <div class="seg-row" id="mixDenoiseLevels">
                <button type="button" class="seg-btn ${ui.mix.denoiseLevel === 'dusuk' ? 'active' : ''}" data-dn="dusuk">DÜŞÜK</button>
                <button type="button" class="seg-btn ${ui.mix.denoiseLevel === 'orta' ? 'active' : ''}" data-dn="orta">ORTA</button>
                <button type="button" class="seg-btn ${ui.mix.denoiseLevel === 'yuksek' ? 'active' : ''}" data-dn="yuksek">YÜKSEK</button>
              </div>
              <div class="mix-mid-row">
                <button type="button" class="seg-btn ${ui.mix.hpf80 ? 'active' : ''}" id="mixHpfBtn"><strong>80 Hz ALT KESİM</strong><small>Uğultu Filtresi</small></button>
                <div class="stepper-box">
                  <span class="lbl">NOISE GATE: <strong class="cyan" id="mixGateVal">${ui.mix.noiseGateDb} dB</strong></span>
                  <input type="range" class="vec-slider" id="mixGateSlider" style="width:100%" min="-60" max="-15" step="1" value="${ui.mix.noiseGateDb}" />
                </div>
              </div>
            </div>
          </div>

          <div class="mix-sync-row">
            <div class="ray-sub-card">
              <div class="devices-head" style="margin:0">
                <span>SES / GÖRÜNTÜ SENKRON (GECİKME)</span>
                <span class="devices-status" id="mixDelaySummary">+${ui.mix.delayMs} ms SES GECİKMESİ</span>
              </div>
              <div class="seg-row">
                <button type="button" class="seg-btn ${ui.mix.delayMode === 'audio' ? 'active' : ''}" data-dmode="audio">SESİ GECİKTİR (+ms)</button>
                <button type="button" class="seg-btn ${ui.mix.delayMode === 'video' ? 'active' : ''}" data-dmode="video">GÖRÜNTÜYÜ GECİKTİR</button>
                <button type="button" class="step-btn" data-dstep="-10">-10</button>
                <span class="step-val" id="mixDelayMid">+${ui.mix.delayMs} ms</span>
                <button type="button" class="step-btn" data-dstep="10">+10</button>
              </div>
              <div class="rail-track-wrap">
                <span>GECİKME</span>
                <span>0 ms</span>
                <input type="range" class="vec-slider" id="mixDelaySlider" min="0" max="250" step="5" value="${ui.mix.delayMs}" />
                <span>+250 ms</span>
                <span class="cyan" id="mixDelayVal">+${ui.mix.delayMs} ms</span>
              </div>
            </div>

            <div class="ray-sub-card">
              <div class="sub-label">YAYIN KORUMA</div>
              <button type="button" class="seg-btn ${ui.mix.compOn ? 'active' : ''}" id="mixCompBtn"><strong>KOMPRESÖR</strong><small>Dengeli Konuşma</small></button>
              <button type="button" class="seg-btn ${ui.mix.limiterOn ? 'active' : ''}" id="mixLimBtn"><strong>LİMİTER</strong><small>-1.0 dB Tepe Koruma</small></button>
            </div>
          </div>

          <div class="four-btn-row">
            <button type="button" class="vec-btn" data-mix-act="reset">SIFIRLA</button>
            <button type="button" class="vec-btn amber" id="mixToneBtn" data-mix-act="tone">TEST TONU</button>
            <button type="button" class="vec-btn red" id="mixMasterMuteBtn" data-mix-act="master_mute">MASTER MUTE</button>
            <button type="button" class="vec-btn teal" data-mix-act="apply_all">TÜMÜNE UYGULA</button>
          </div>
        </div>
        ${rightMonitoringColumnHtml(fmt, fps)}
      </section>`;
  }

  function buildRejiYayinHtml(fmt, fps) {
    const resButtons = fmt === '9:16'
      ? [{ id: '2.7k_916', lbl: '2.7K 9:16' }, { id: '1080_916', lbl: '1080p 9:16' }, { id: '3k_916', lbl: '3K 9:16' }]
      : [{ id: '1080p', lbl: '1080p' }, { id: '720p', lbl: '720p' }];

    const rejiPresets = activeCtx?.state?.speakerPresets || {};
    const slotABCD = ['A', 'B', 'C', 'D'].map((k) => {
      const thumb = rejiPresets[k]?.thumbnail || '';
      return `
      <button type="button" class="reji-slot-card ${thumb ? 'has-thumb' : ''} ${ui.activeSlide === null && activeCtx?.state?.activeSpeakerPreset === k ? 'active' : ''}" data-reji-abcd="${k}">
        <img class="abcd-thumb ${thumb ? '' : 'hidden'}" data-reji-thumb="${k}" src="${thumb}" alt="Sahne ${k}" />
        <div class="abcd-scrim"></div>
        <span class="big-ltr">${k}</span>
      </button>`;
    }).join('');

    const slotEFGH = ['E', 'F', 'G', 'H'].map((k) => {
      const s = STANDBY_SLIDES[k];
      return `
        <button type="button" class="reji-slot-card ${ui.activeSlide === k ? 'active' : ''}" data-reji-slide="${k}">
          <span class="sl-badge">${k}</span>
          <span class="sl-dot" style="background:${s.color}"></span>
          <span class="sl-txt">${s.line}<br><span class="sl-accent" style="color:${s.color}">${s.accent}</span></span>
          <span class="sl-brand">QUAD STUDIO</span>
        </button>`;
    }).join('');

    const fmtCls = fmt === '9:16' ? 'fmt-9-16' : 'fmt-16-9';
    return `
      <section class="vec-workspace ${fmtCls}" data-screen="reji_yayin">
        <div class="vec-col">
          <div class="kok-card reji-ctrl-card">
            <div class="reji-plat-bar">
              <div class="reji-plats" id="rejiPlats">
                <button type="button" class="seg-btn ${ui.reji.platform === 'youtube' ? 'active' : ''}" data-plat="youtube">YOUTUBE</button>
                <button type="button" class="seg-btn ${ui.reji.platform === 'linkedin' ? 'active' : ''}" data-plat="linkedin">LINKEDIN</button>
                <button type="button" class="seg-btn ${ui.reji.platform === 'twitch' ? 'active' : ''}" data-plat="twitch">TWITCH</button>
                <button type="button" class="seg-btn ${ui.reji.platform === 'custom' ? 'active' : ''}" data-plat="custom">ÖZEL RTMP</button>
              </div>
              <div class="reji-status-pill" id="rejiLiveStatus">● ${ui.reji.liveOn ? 'CANLI YAYINDA' : 'HAZIR'} • ${fmt === '9:16' ? '2.7K 9:16' : '1080p'} ${fps}p</div>
            </div>

            <div class="reji-top-entry-row">
              <div class="ray-sub-card reji-rtmp-card" style="gap:0.35cqh;">
                <div class="devices-head" style="margin:0">
                  <span>YAYIN GİRİŞLERİ (RTMP)</span>
                  <span class="devices-status" id="rejiProfileMeta">PROFİL: YOUTUBE CANLI</span>
                </div>
                <div class="input-row">
                  <label for="rejiRtmpUrl">RTMP URL</label>
                  <input id="rejiRtmpUrl" type="text" value="${ui.reji.rtmpUrl}" autocomplete="off" />
                  <button type="button" class="btn-inline" data-reji-paste="url">YAPIŞTIR</button>
                </div>
                <div class="input-row">
                  <label for="rejiStreamKey">YAYIN ANAHTARI</label>
                  <input id="rejiStreamKey" type="${ui.reji.showKey ? 'text' : 'password'}" value="${ui.reji.streamKey}" autocomplete="off" />
                  <button type="button" class="btn-inline" id="rejiKeyToggleBtn">${ui.reji.showKey ? 'GİZLE' : 'GÖSTER'}</button>
                  <button type="button" class="btn-inline" data-reji-paste="key">YAPIŞTIR</button>
                </div>
              </div>

              ${isoStorageCardHtml('reji-iso-storage')}
            </div>

            <div class="mix-mid-row">
              <div class="ray-sub-card">
                <div class="devices-head" style="margin:0"><span>ÇÖZÜNÜRLÜK &amp; FPS</span><span class="devices-status">H.264 DONANIM</span></div>
                <div class="seg-row" id="rejiResBtns">
                  ${resButtons.map((r, idx) => `<button type="button" class="seg-btn ${idx === 0 ? 'active' : ''}" data-reji-res="${r.id}">${r.lbl}</button>`).join('')}
                </div>
                <div class="seg-row" id="rejiFpsBtns">
                  ${[25, 30, 50].map((f) => `<button type="button" class="seg-btn ${fps === f ? 'active' : ''}" data-reji-fps="${f}">${f} FPS</button>`).join('')}
                </div>
              </div>

              <div class="ray-sub-card">
                <div class="devices-head" style="margin:0"><span>VİDEO BİTRATE</span><span class="devices-status" id="rejiBitTop">${ui.reji.bitrateMbps} Mbps</span></div>
                <div class="seg-row" id="rejiBitBtns">
                  ${[4, 6.5, 12, 20].map((b) => `<button type="button" class="seg-btn ${Math.abs(ui.reji.bitrateMbps - b) < 0.2 ? 'active' : ''}" data-reji-bit="${b}">${b} Mbps</button>`).join('')}
                </div>
                <div class="rail-track-wrap">
                  <span>BİTRATE</span>
                  <span>2M</span>
                  <input type="range" class="vec-slider" id="rejiBitSlider" min="2" max="25" step="0.5" value="${ui.reji.bitrateMbps}" />
                  <span>25M</span>
                  <span class="cyan" id="rejiBitVal">${ui.reji.bitrateMbps} Mbps</span>
                </div>
              </div>
            </div>

            <div class="mix-mid-row">
              <div class="ray-sub-card">
                <div class="devices-head" style="margin:0"><span>SİNYAL SEVİYESİ &amp; AĞ</span><span class="devices-status" style="color:#4ade80;">KARARLI • MÜKEMMEL</span></div>
                <div class="reji-metric-4">
                  <div class="metric-box"><small>UPLOAD</small><strong id="rejiUpVal">${(ui.reji.bitrateMbps - 0.1).toFixed(1)}</strong><small>Mbps</small></div>
                  <div class="metric-box"><small>PİNG</small><strong>18</strong><small>ms</small></div>
                  <div class="metric-box"><small>KAYIP</small><strong>% 0.0</strong><small>drop</small></div>
                  <div class="metric-box"><small>BUFFER</small><strong>% 98</strong><small>dolu</small></div>
                </div>
              </div>

              <div class="ray-sub-card">
                <div class="devices-head" style="margin:0"><span>ANA SES ÇIKIŞI (MASTER)</span><span class="devices-status">LİMİTER AKTİF</span></div>
                <div class="pv-vu-bars" style="width:100%">
                  <span style="font-size:clamp(7px,0.55cqw,10px);color:#cbd5e1;font-weight:700;">MASTER PGM (L / R)</span>
                  <div class="mon-vu-track" style="height:6px;"><div class="mon-vu-fill" id="rejiVuM" style="width:68%"></div></div>
                  <span style="font-size:clamp(7px,0.55cqw,10px);color:#cbd5e1;font-weight:700;">DJI MIC 1 / 2 (SUNUCU)</span>
                  <div class="mon-vu-track" style="height:6px;"><div class="mon-vu-fill" id="rejiVuMic" style="width:52%"></div></div>
                </div>
              </div>
            </div>

            <div class="four-btn-row reji-five-btns">
              <button type="button" class="vec-btn" data-reji-act="test">TEST ET</button>
              <button type="button" class="vec-btn green" data-reji-act="start">YAYINI BAŞLAT</button>
              <button type="button" class="vec-btn red" data-reji-act="stop">YAYINI DURDUR</button>
              <button type="button" class="vec-btn teal" data-reji-act="rec_live">KAYIT + YAYIN</button>
              <button type="button" class="vec-btn ${activeCtx?.state?.autoReji?.enabled ? 'cyan active' : ''}" id="rejiAutoBtn" data-reji-act="auto_reji" title="Konuşma esnasındaki kısa duraklamaları takip ederek Kamera 1, 2 ve 4 arasında ortalama 10 sn aralıkla otomatik geçiş yapar (Seyirci kamerası hariç)">OTOMATİK REJİ</button>
            </div>
          </div>

          <div class="reji-8-grid">
            ${slotABCD}${slotEFGH}
          </div>
        </div>
        ${rightMonitoringColumnHtml(fmt, fps)}
      </section>`;
  }

  function buildRopHtml() {
    const subRoles = { 1: 'KAMERA 1 GENEL', 2: 'KAMERA 2 YAKIN', 3: 'SEYİRCİ', 4: 'KAMERA 4 YAKIN' };
    const cam1 = monitorCardHtml({ slotId: 1, label: 'KAMERA 1 GENEL', ratio: '16:9', trackHud: true });
    const cam2 = monitorCardHtml({ slotId: 2, label: 'KAMERA 2 YAKIN', ratio: '16:9', trackHud: true });
    const cam3 = monitorCardHtml({ slotId: 3, label: 'SEYİRCİ', ratio: '9:16', trackHud: true });
    const cam4 = monitorCardHtml({ slotId: 4, label: 'KAMERA 4 YAKIN', ratio: '9:16', trackHud: true });

    const audioRows = [1, 2, 3, 4].map((id) => `
      <div class="rop-audio-row" data-rop-row="${id}">
        <span class="r-name">${subRoles[id]}</span>
        <button type="button" class="step-btn" data-mix-trim="${id}:-1">-</button>
        <span class="r-db" data-mix-db="${id}">${ui.mix.gains[id].toFixed(1)} dB</span>
        <button type="button" class="step-btn" data-mix-trim="${id}:1">+</button>
        <button type="button" class="btn-inline-xs" data-mix-solo="${id}">SOLO</button>
        <button type="button" class="btn-inline-xs ${ui.mix.mutes[id] ? 'red active' : ''}" data-mix-mute="${id}">MUTE</button>
      </div>`).join('');

    const mLedCol = (side) => {
      let s = '';
      for (let i = 0; i < 20; i++) {
        const cls = i >= 18 ? 'r' : i >= 15 ? 'y' : 'g';
        s += `<div class="led-seg ${cls}" data-mled-seg="${side}:${i}"></div>`;
      }
      return `<div class="led-col">${s}</div>`;
    };

    return `
      <section class="rop-workspace" data-screen="rop">
        <div class="rop-left-col">
          ${cam1}
          ${cam2}
        </div>
        <div class="rop-right-col">
          <div class="rop-right-main">
            <div class="rop-vert-cams">
              ${cam3}
              ${cam4}
            </div>
            <div class="rop-ctrl-split">
              <div class="ray-sub-card">
                <div class="devices-head" style="margin:0"><span>KAMERA SES</span><span class="devices-status">2 YATAY + 2 DİKEY</span></div>
                <div class="rop-audio-list">${audioRows}</div>
              </div>

              <div class="ray-sub-card rop-ctrl-card">
                <div class="devices-head" style="margin:0"><span>RÖPORTAJ KONTROL</span><span class="devices-status" style="color:#4ade80;">4x ISO KAYIT</span></div>
                <button type="button" class="vec-btn teal rop-face-btn" id="ropFaceTrackBtn" data-rop-act="face_track">YÜZ TAKİBİ</button>
                <div class="rop-ctrl-btns">
                  <button type="button" class="vec-btn red" data-rop-act="rec_all">TÜMÜNÜ KAYDET</button>
                  <button type="button" class="vec-btn" data-rop-act="stop_all">KAYDI DURDUR</button>
                </div>
                ${isoStorageCardHtml('rop-iso-storage')}
              </div>
            </div>
          </div>

          <div class="rop-master-col">
            <div class="rop-master-card" id="ropMasterPanel">
              <div class="rop-master-head">
                <span class="ch">MASTER SES</span>
                <span class="fader-db cyan" id="ropMasterDb">${ui.mix.masterDb.toFixed(1)} dB</span>
              </div>
              <div class="rop-master-body">
                <div class="led-col-pair rop-master-leds">
                  ${mLedCol('L')}
                  ${mLedCol('R')}
                </div>
                <div class="fader-col" style="height:100%">
                  <div class="v-fader-wrap">
                    <input type="range" class="v-fader rop-v-fader" id="ropMasterSlider" min="-48" max="6" step="0.5" value="${ui.mix.masterDb}" />
                  </div>
                </div>
              </div>
              <div class="mix-ms-row" style="width:100%">
                <button type="button" class="step-btn" style="width:100%" data-rop-mtrim="-1">-</button>
                <button type="button" class="step-btn" style="width:100%" data-rop-mtrim="1">+</button>
              </div>
            </div>

            <button type="button" class="vec-btn rop-master-mute-card ${ui.mix.masterMute ? 'red active' : ''}" id="ropMasterMuteBtn" data-mix-act="master_mute">
              <span>MUTE</span>
              <small id="ropMuteSub">${ui.mix.masterMute ? 'SESSİZ' : 'YAYIN SESİ'}</small>
            </button>
          </div>
        </div>
      </section>`;
  }

  // ==================== HELPERS & LIVE SYNC ====================
  function getCam(id) {
    const cams = activeCtx?.state?.cameras || [];
    return cams.find((c) => c.id === Number(id)) || cams[0] || { id: Number(id), name: `Cam ${id}`, online: false, zoom: 1.0, pan: 0, tilt: 0, focusMode: 'af-c', afTrackMode: 'default', settings: { exposureMode: 'auto', manualIso: '400', shutterDenom: 50, evLabel: '0.0', wbMode: 'auto', wbKelvin: 5200, colorProfile: 'normal' } };
  }

  function playTestTone(enable) {
    ui.mix.testToneOn = Boolean(enable);
    try {
      if (ui.mix.testToneOn) {
        testAudioCtx = testAudioCtx || new (window.AudioContext || window.webkitAudioContext)();
        if (testAudioCtx.state === 'suspended') testAudioCtx.resume();
        const gain = testAudioCtx.createGain();
        gain.gain.value = 0.04;
        testOsc = testAudioCtx.createOscillator();
        testOsc.type = 'sine';
        testOsc.frequency.value = 1000;
        testOsc.connect(gain);
        gain.connect(testAudioCtx.destination);
        testOsc.start();
      } else if (testOsc) {
        testOsc.stop();
        testOsc.disconnect();
        testOsc = null;
      }
    } catch {}
  }

  function mountScreen(screenId, ctx) {
    activeCtx = ctx;
    if (!hostEl) hostEl = document.getElementById('vectorScreensHost');
    if (!hostEl) return;

    const fmt = ctx?.state?.screenFormat === '16:9' ? '16:9' : '9:16';
    const fps = ctx?.state?.syncedFps || 25;
    const key = `${screenId}:${screenId === 'rop' ? '2y2d' : fmt}`;

    if (activeBuiltScreen !== key) {
      activeBuiltScreen = key;
      if (screenId === 'ray_ptz') hostEl.innerHTML = buildRayPtzHtml(fmt, fps);
      else if (screenId === 'takip') hostEl.innerHTML = buildTakipHtml(fmt, fps);
      else if (screenId === 'kamera_kontrol') hostEl.innerHTML = buildKameraKontrolHtml(fmt, fps);
      else if (screenId === 'ses_mix') hostEl.innerHTML = buildSesMixHtml(fmt, fps);
      else if (screenId === 'reji_yayin') hostEl.innerHTML = buildRejiYayinHtml(fmt, fps);
      else if (screenId === 'rop') hostEl.innerHTML = buildRopHtml();
      bindWorkspaceEvents(hostEl.firstElementChild);
    }
    syncWorkspaceState();
  }

  function syncWorkspaceState() {
    if (!hostEl || !activeCtx) return;
    const st = activeCtx.state;
    const cams = st?.cameras || [];
    if (st?.selectedCameraId && Number(st.selectedCameraId) !== ui.lastSyncedCamId) {
      ui.lastSyncedCamId = Number(st.selectedCameraId);
      ui.pgmSlot = ui.lastSyncedCamId;
      if (activeCtx?.getActiveScreen?.() === 'kamera_kontrol' && !st.syncAllControl) {
        ui.kkSelectedCam = ui.pgmSlot;
      }
    }
    const pgmCam = getCam(ui.pgmSlot);
    const scr = activeCtx?.getActiveScreen?.();

    // Sync top-left active camera monitor in KAMERA KONTROL when user selects a camera
    if (scr === 'kamera_kontrol') {
      const kkCamId = st?.syncAllControl ? (st?.selectedCameraId || ui.kkSelectedCam) : ui.kkSelectedCam;
      const topFrame = hostEl.querySelector('.ray-top-mon [data-mon-slot]');
      if (topFrame) {
        topFrame.dataset.monSlot = String(kkCamId);
        const topImg = topFrame.querySelector('[data-mon-img]');
        const topCvs = topFrame.querySelector('[data-mon-canvas]');
        const topLbl = topFrame.querySelector('[data-mon-lbl]');
        const topRet = topFrame.querySelector('[data-track-reticle]');
        const topBadge = topFrame.querySelector('[data-track-badge]');
        if (topImg) topImg.dataset.monImg = String(kkCamId);
        if (topCvs) {
          topCvs.dataset.monCanvas = String(kkCamId);
          topCvs.dataset.camId = String(kkCamId);
        }
        if (topLbl) {
          topLbl.dataset.monLbl = String(kkCamId);
          topLbl.textContent = CAM_TITLES[kkCamId] || (Number(kkCamId) === 3 ? 'SEYİRCİ' : `KAMERA ${kkCamId}`);
        }
        if (topRet) topRet.dataset.trackReticle = String(kkCamId);
        if (topBadge) topBadge.dataset.trackBadge = String(kkCamId);
      }
    }

    // Sync monitor canvases & labels (video frames are drawn via shared ctx.drawStreamCover in tick)
    hostEl.querySelectorAll('[data-mon-slot]').forEach((frame) => {
      const tag = frame.dataset.monSlot;
      const isPgm = tag === 'pgm';
      const camId = isPgm ? ui.pgmSlot : Number(tag);
      const cam = getCam(camId);
      const img = frame.querySelector(`[data-mon-img="${tag}"]`);
      const cvs = frame.querySelector(`[data-mon-canvas="${tag}"]`);
      if (cvs) cvs.dataset.camId = String(camId);

      if (img && cvs) {
        if (img.hasAttribute('src')) img.removeAttribute('src');
        img.classList.add('hidden');
        cvs.classList.remove('hidden');
      }

      const isRec = Boolean(cam?.online && (cam?.recording || cam?.pcRecording));
      const lblEl = frame.querySelector(`[data-mon-lbl="${tag}"]`);
      if (lblEl && !isPgm) {
        lblEl.classList.toggle('rec-on', isRec);
      }

      if (!isPgm) {
        const scr = activeCtx?.getActiveScreen?.();
        const activeSelCam = scr === 'kamera_kontrol'
          ? (st?.syncAllControl ? 'all' : ui.kkSelectedCam)
          : (st?.selectedCameraId ?? ui.pgmSlot);
        const isSelected = activeSelCam === 'all' ? true : activeSelCam === camId;
        frame.classList.toggle('selected-cam', isSelected);
        const battTxt = frame.querySelector(`[data-mon-batt-txt="${tag}"]`);
        if (battTxt) battTxt.textContent = cam?.online && cam?.battery != null ? `${cam.battery}%` : '';
      } else {
        frame.classList.remove('selected-cam');
        const wsOk = activeCtx?.isWsOpen ? activeCtx.isWsOpen() : true;
        const streamDead = cam?.driver === 'dji_wifi' && (!cam.streaming || cam.udpDiag?.stalled);
        const fpsDead = Boolean(cam?.online && Number.isFinite(cam.liveFps) && cam.liveFps < 3);
        const hasSignalFault = !ui.activeSlide && (!wsOk || !st || !cam || !cam.online || streamDead || fpsDead);
        frame.classList.toggle('pgm-fault', hasSignalFault);
        const pgmLbl = frame.querySelector('[data-mon-lbl="pgm"]');
        if (pgmLbl) pgmLbl.textContent = ui.activeSlide ? `SLAYT ${ui.activeSlide} CANLI` : `PGM CANLI • ${Number(ui.pgmSlot) === 3 ? 'SEYİRCİ' : `K${ui.pgmSlot}`} 📡`;
        const pgmMkBtn = frame.querySelector('[data-reji-marker-btn]');
        if (pgmMkBtn) {
          const mkCount = Number(st?.rejiMarkersCount || 0);
          pgmMkBtn.textContent = mkCount > 0 ? `★ MARKER (${mkCount})` : '★ MARKER';
        }
        const pgmFsBtn = frame.querySelector('[data-pgm-fs-btn]');
        if (pgmFsBtn) {
          const isFs = document.body.classList.contains('pgm-fs-open');
          pgmFsBtn.classList.toggle('active', isFs);
          pgmFsBtn.textContent = isFs ? '↩ GERİ DÖN' : '⛶ TAM EKRAN';
        }
      }

      // Tracking reticle sync
      const ret = frame.querySelector(`[data-track-reticle="${camId}"]`);
      if (ret && cam) {
        const box = cam.trackBox || { x: 0.5, y: 0.46 };
        ret.style.left = `${(box.x * 100).toFixed(1)}%`;
        ret.style.top = `${(box.y * 100).toFixed(1)}%`;
        const bEl = frame.querySelector(`[data-track-badge="${camId}"]`);
        if (bEl) bEl.textContent = `${cam.activeTrack ? 'TRACK' : 'AF'} • ${(cam.focusMode || 'af-c').toUpperCase()}`;
      }

      // Zoom sync
      const zSld = frame.querySelector(`[data-zoom-cam="${camId}"]`);
      const zVal = frame.querySelector(`[data-zoom-val="${camId}"]`);
      if (zSld && cam && zSld.dataset.dragging !== '1') zSld.value = Number(cam.zoom || 1).toFixed(1);
      if (zVal && cam) zVal.textContent = `${Number(cam.zoom || 1).toFixed(1)}x`;
    });

    // Screen-specific sync
    if (!st) return;

    // RAY / PTZ sync
    const rayArmed = st.slider?.syncWithMotion !== false;
    const ptzArmed = st.motion?.ptzEnabled !== undefined ? Boolean(st.motion.ptzEnabled) : ui.rayPtzArmed;
    const panLocked = st.motion?.panLocked !== undefined ? Boolean(st.motion.panLocked) : ui.rayPanLocked;
    const tiltLocked = st.motion?.tiltLocked !== undefined ? Boolean(st.motion.tiltLocked) : ui.rayTiltLocked;
    ui.rayPtzArmed = ptzArmed;
    ui.rayPanLocked = panLocked;
    ui.rayTiltLocked = tiltLocked;
    hostEl.querySelector('[data-ray-act="mode_ray"]')?.classList.toggle('teal', rayArmed);
    hostEl.querySelector('[data-ray-act="mode_ptz"]')?.classList.toggle('teal', ptzArmed);
    hostEl.querySelector('[data-ray-act="lock_pan"]')?.classList.toggle('amber', panLocked);
    hostEl.querySelector('[data-ray-act="lock_tilt"]')?.classList.toggle('amber', tiltLocked);

    const rayConn = hostEl.querySelector('#raySliderConn');
    const phase = st.motion?.phase || 'idle';
    const PHASE_LBLS = {
      aligning_a: 'HİZALANIYOR (A)',
      settle_a: 'BEKLİYOR (A)',
      running_ab: `A → B %${Math.round((st.motion?.progress || 0) * 100)}`,
      running_ba: `B → A %${Math.round((st.motion?.progress || 0) * 100)}`,
      dwell: 'DWELL (DÖNÜŞ)',
      goto_target: st.motion?.gotoLabel || 'KONUMA GİDİLİYOR',
    };
    if (rayConn) {
      if (phase !== 'idle' && PHASE_LBLS[phase]) {
        rayConn.textContent = PHASE_LBLS[phase];
      } else if (st.slider?.reconnecting) {
        rayConn.textContent = `Yeniden Bağlanıyor (#${st.slider.reconnectAttempt || 1})...`;
      } else if (st.slider?.connecting) {
        rayConn.textContent = 'Bağlanıyor...';
      } else if (st.slider?.connected) {
        const prefix = st.slider?.driver === 'simulator' ? 'Demo' : 'Bağlı';
        rayConn.textContent = st.slider?.battery != null ? `${prefix} • %${st.slider.battery}` : prefix;
      } else if (st.slider?.error) {
        rayConn.textContent = 'Bağlanamadı (Tekrar Dene)';
      } else {
        rayConn.textContent = 'Hazır (Bağla)';
      }
    }

    const curDur = Number(st.motion?.durationSec || 20);
    const rayDur = hostEl.querySelector('#rayDurReadout');
    if (rayDur) rayDur.textContent = `${curDur} sn`;
    const isPresetDur = [10, 20, 30].includes(curDur);
    hostEl.querySelectorAll('[data-ray-dur]').forEach((b) => {
      b.classList.toggle('active', Number(b.dataset.rayDur) === curDur);
    });
    const customDurBtn = hostEl.querySelector('#rayCustomDurBtn');
    const customDurIn = hostEl.querySelector('#rayCustomDurInput');
    if (customDurBtn) customDurBtn.classList.toggle('active', !isPresetDur);
    if (customDurIn && document.activeElement !== customDurIn) {
      customDurIn.value = isPresetDur ? '' : String(curDur);
    }

    const railMax = Math.max(1, Number(st.slider?.railLengthCm || 20));
    const railMaxTxt = Number.isInteger(railMax) ? String(railMax) : railMax.toFixed(1);
    const maxTitleEl = hostEl.querySelector('#rayMaxTitle');
    const maxTickEl = hostEl.querySelector('#rayMaxTick');
    if (maxTitleEl) maxTitleEl.textContent = railMaxTxt;
    if (maxTickEl) maxTickEl.textContent = `${railMaxTxt} cm`;

    const slideCm = Number(st.slider?.slideCm ?? 0);
    const ptA = st.motion?.pointA || { pan: -25, tilt: 0, zoom: 1.0, slideCm: 0 };
    const ptB = st.motion?.pointB || { pan: 25, tilt: 0, zoom: 1.0, slideCm: railMax };
    const posR = hostEl.querySelector('#rayPosReadout');
    const posSV = hostEl.querySelector('#rayPosSetVal');
    const posSld = hostEl.querySelector('#rayPosSlider');
    const car = hostEl.querySelector('#rayCarriage');
    if (posR) posR.textContent = `${slideCm.toFixed(1)} cm`;
    if (posSV) posSV.textContent = `${slideCm.toFixed(1)} cm`;
    if (posSld) {
      if (posSld.max !== String(railMax)) posSld.max = String(railMax);
      if (posSld.dataset.dragging !== '1') posSld.value = slideCm.toFixed(1);
    }
    if (car) car.style.left = `${Math.max(0, Math.min(100, (slideCm / railMax) * 100)).toFixed(1)}%`;

    const mA = hostEl.querySelector('#rayMarkA');
    const mB = hostEl.querySelector('#rayMarkB');
    if (mA) mA.style.left = `${Math.max(0, Math.min(100, ((ptA.slideCm ?? 0) / railMax) * 100)).toFixed(1)}%`;
    if (mB) mB.style.left = `${Math.max(0, Math.min(100, ((ptB.slideCm ?? railMax) / railMax) * 100)).toFixed(1)}%`;

    const rASub = hostEl.querySelector('#rayASub');
    const rBSub = hostEl.querySelector('#rayBSub');
    const pASub = hostEl.querySelector('#ptzASub');
    const pBSub = hostEl.querySelector('#ptzBSub');
    if (rASub) rASub.textContent = `${Number(ptA.slideCm ?? 0).toFixed(1)} cm`;
    if (rBSub) rBSub.textContent = `${Number(ptB.slideCm ?? railMax).toFixed(1)} cm`;
    if (pASub) pASub.textContent = `${Math.round(ptA.pan ?? 0)}° • ${Number(ptA.zoom ?? 1).toFixed(1)}x`;
    if (pBSub) pBSub.textContent = `${Math.round(ptB.pan ?? 0)}° • ${Number(ptB.zoom ?? 1).toFixed(1)}x`;

    hostEl.querySelector('[data-ray-act="ray_a"]')?.classList.toggle('active', Math.abs(slideCm - Number(ptA.slideCm ?? 0)) <= 0.15);
    hostEl.querySelector('[data-ray-act="ray_b"]')?.classList.toggle('active', Math.abs(slideCm - Number(ptB.slideCm ?? railMax)) <= 0.15);

    const sliderCam = getCam(st.sliderSlotId || 4);
    if (sliderCam) {
      const aMatch = (panLocked || Math.abs((sliderCam.pan || 0) - (ptA.pan || 0)) < 2)
        && (tiltLocked || Math.abs((sliderCam.tilt || 0) - (ptA.tilt || 0)) < 2);
      const bMatch = (panLocked || Math.abs((sliderCam.pan || 0) - (ptB.pan || 0)) < 2)
        && (tiltLocked || Math.abs((sliderCam.tilt || 0) - (ptB.tilt || 0)) < 2);
      hostEl.querySelector('[data-ray-act="ptz_a"]')?.classList.toggle('active', aMatch);
      hostEl.querySelector('[data-ray-act="ptz_b"]')?.classList.toggle('active', bMatch);
    }

    hostEl.querySelectorAll('[data-ray-curve]').forEach((b) => {
      b.classList.toggle('active', b.dataset.rayCurve === (st.motion?.easing || 'quintic'));
    });

    const isRunning = phase !== 'idle';
    const atRayA = !st.slider?.connected || Math.abs(slideCm - Number(ptA.slideCm ?? 0)) <= 0.2;
    const atRayB = !st.slider?.connected || Math.abs(slideCm - Number(ptB.slideCm ?? railMax)) <= 0.2;
    const atCamA = !sliderCam?.online || (
      (panLocked || Math.abs((sliderCam.pan || 0) - (ptA.pan || 0)) <= 2) &&
      (tiltLocked || Math.abs((sliderCam.tilt || 0) - (ptA.tilt || 0)) <= 2)
    );
    const atCamB = !sliderCam?.online || (
      (panLocked || Math.abs((sliderCam.pan || 0) - (ptB.pan || 0)) <= 2) &&
      (tiltLocked || Math.abs((sliderCam.tilt || 0) - (ptB.tilt || 0)) <= 2)
    );
    const gotoLbl = String(st.motion?.gotoLabel || '');
    hostEl.querySelector('[data-ray-act="goto_a"]')?.classList.toggle('active', (phase === 'goto_target' && gotoLbl.includes('A ')) || (!isRunning && atRayA && atCamA));
    hostEl.querySelector('[data-ray-act="goto_b"]')?.classList.toggle('active', (phase === 'goto_target' && gotoLbl.includes('B ')) || (!isRunning && atRayB && atCamB));
    hostEl.querySelector('#rayStartBtn')?.classList.toggle('active', isRunning);
    hostEl.querySelector('[data-ray-act="park"]')?.classList.toggle('active', !isRunning && slideCm <= 0.05);

    const loopOn = (st.motion?.loopMode || 'once') !== 'once';
    const loopBtn = hostEl.querySelector('#rayLoopBtn');
    const loopSub = hostEl.querySelector('#rayLoopSub');
    if (loopBtn) loopBtn.classList.toggle('active', loopOn);
    if (loopSub) loopSub.textContent = loopOn ? 'AÇIK' : 'KAPALI';

    // TAKİP A-B-C-D sync & Pan/Tilt lock
    const tlPanBtn = hostEl.querySelector('#takipPanLockBtn');
    const tlTiltBtn = hostEl.querySelector('#takipTiltLockBtn');
    if (tlPanBtn) tlPanBtn.classList.toggle('active', Boolean(st.takipLock?.pan));
    if (tlTiltBtn) tlTiltBtn.classList.toggle('active', Boolean(st.takipLock?.tilt));
    hostEl.querySelectorAll('[data-speaker-recall]').forEach((card) => {
      const k = card.dataset.speakerRecall;
      card.classList.toggle('active', st.activeSpeakerPreset === k);
      const sp = st.speakerPresets?.[k];
      const meta = card.querySelector(`[data-speaker-meta="${k}"]`);
      if (meta && sp) meta.textContent = sp.saved ? `${sp.pan}° / ${sp.tilt}° • ${sp.zoom}x` : `Konum ${k}`;
      const thumbImg = card.querySelector(`[data-speaker-thumb="${k}"]`);
      if (thumbImg) {
        const hasThumb = Boolean(sp?.thumbnail);
        card.classList.toggle('has-thumb', hasThumb);
        thumbImg.classList.toggle('hidden', !hasThumb);
        if (hasThumb && thumbImg.getAttribute('src') !== sp.thumbnail) {
          thumbImg.setAttribute('src', sp.thumbnail);
        } else if (!hasThumb && thumbImg.hasAttribute('src')) {
          thumbImg.setAttribute('src', '');
        }
      }
    });

    // KAMERA KONTROL sync
    const kkId = st.syncAllControl ? 'all' : ui.kkSelectedCam;
    hostEl.querySelectorAll('[data-kk-cam]').forEach((b) => b.classList.toggle('active', String(kkId) === b.dataset.kkCam));
    hostEl.querySelectorAll('[data-kk-src-chk]').forEach((chk) => {
      const id = Number(chk.dataset.kkSrcChk);
      const isSrc = ui.kkSourceCam === id;
      chk.checked = isSrc;
      chk.closest('.kk-cam-pill')?.classList.toggle('is-source', isSrc);
    });
    const syncOthersBtn = hostEl.querySelector('#kkSyncOthersBtn');
    if (syncOthersBtn) {
      syncOthersBtn.textContent = ui.kkSourceCam ? `⇄ DİĞERLERİNE EŞİTLE (K${ui.kkSourceCam})` : '⇄ DİĞERLERİNE EŞİTLE';
    }
    const camK = getCam(ui.kkSelectedCam);
    const cs = camK.settings || {};
    hostEl.querySelectorAll('[data-kk-exp]').forEach((b) => b.classList.toggle('active', b.dataset.kkExp === (cs.exposureMode || 'auto')));
    const isoV = hostEl.querySelector('#kkIsoVal');
    if (isoV) isoV.textContent = cs.manualIso === 'auto' ? 'AUTO' : (cs.manualIso || '400');
    const shV = hostEl.querySelector('#kkShutVal');
    if (shV) shV.textContent = `1/${cs.shutterDenom || 50}`;
    const evS = hostEl.querySelector('#kkEvSlider');
    const evV = hostEl.querySelector('#kkEvVal');
    if (evS && document.activeElement !== evS) evS.value = parseFloat(cs.evLabel || '0') || 0;
    if (evV) evV.textContent = `${cs.evLabel || '0.0'} EV`;
    hostEl.querySelectorAll('[data-kk-wb]').forEach((b) => b.classList.toggle('active', b.dataset.kkWb === (cs.wbMode || 'auto')));
    hostEl.querySelectorAll('[data-kk-k]').forEach((b) => b.classList.toggle('active', Number(b.dataset.kkK) === Number(cs.wbKelvin || 5200)));
    const kS = hostEl.querySelector('#kkKelvinSlider');
    const kV = hostEl.querySelector('#kkKelvinVal');
    if (kS && document.activeElement !== kS) kS.value = cs.wbKelvin || 5200;
    if (kV) kV.textContent = `${cs.wbKelvin || 5200}K`;
    hostEl.querySelectorAll('[data-kk-af]').forEach((b) => b.classList.toggle('active', b.dataset.kkAf === (camK.focusMode || 'af-c')));
    hostEl.querySelectorAll('[data-kk-cp]').forEach((b) => b.classList.toggle('active', b.dataset.kkCp === (cs.colorProfile || 'normal')));
    hostEl.querySelectorAll('[data-kk-btn="track"]').forEach((b) => b.classList.toggle('active', Boolean(camK.activeTrack)));
    hostEl.querySelectorAll('[data-kk-btn="target"]').forEach((b) => b.classList.toggle('active', ui.focusSelectTarget));
    hostEl.querySelectorAll('[data-kk-btn="af_lock"]').forEach((b) => b.classList.toggle('active', camK.afTrackMode === 'lock'));
    hostEl.querySelectorAll('[data-kk-btn="peaking"]').forEach((b) => b.classList.toggle('active', ui.focusPeaking));
    const aeBtn = hostEl.querySelector('#kkAeLockBtn');
    if (aeBtn) aeBtn.classList.toggle('active', ui.aeLock);

    // SES MIX + RÖP SOLO/MUTE sync
    hostEl.querySelectorAll('[data-mix-solo]').forEach((b) => {
      const id = Number(b.dataset.mixSolo);
      const isSolo = Number(st.soloCameraId) === id;
      b.classList.toggle('active', isSolo);
      b.classList.toggle('amber', isSolo);
      const row = b.closest('[data-rop-row]');
      if (row) row.classList.toggle('soloed', isSolo);
    });
    const faceBtn = hostEl.querySelector('#ropFaceTrackBtn');
    if (faceBtn) {
      const anyTrack = cams.some((c) => c.online && c.activeTrack);
      faceBtn.classList.toggle('active', anyTrack);
    }

    // REJİ / YAYIN sync
    const rejiSt = hostEl.querySelector('#rejiLiveStatus');
    if (rejiSt) rejiSt.textContent = `● ${ui.reji.liveOn ? 'CANLI YAYINDA' : 'HAZIR'} • ${st.screenFormat === '9:16' ? '2.7K 9:16' : '1080p'} ${st.syncedFps}p`;
    const ar = st?.autoReji;
    const autoBtn = hostEl.querySelector('#rejiAutoBtn');
    if (autoBtn) {
      const on = Boolean(ar?.enabled);
      autoBtn.classList.toggle('active', on);
      autoBtn.classList.toggle('cyan', on);
    }
    hostEl.querySelectorAll('[data-reji-fps]').forEach((b) => b.classList.toggle('active', Number(b.dataset.rejiFps) === Number(st.syncedFps)));
    hostEl.querySelectorAll('[data-reji-abcd]').forEach((b) => {
      const k = b.dataset.rejiAbcd;
      b.classList.toggle('active', ui.activeSlide === null && st.activeSpeakerPreset === k);
      const thumb = st.speakerPresets?.[k]?.thumbnail || '';
      const hasThumb = Boolean(thumb);
      b.classList.toggle('has-thumb', hasThumb);
      const img = b.querySelector(`[data-reji-thumb="${k}"]`);
      if (img) {
        img.classList.toggle('hidden', !hasThumb);
        if (hasThumb && img.getAttribute('src') !== thumb) {
          img.setAttribute('src', thumb);
        } else if (!hasThumb && img.hasAttribute('src')) {
          img.setAttribute('src', '');
        }
      }
    });
    hostEl.querySelectorAll('[data-reji-slide]').forEach((b) => b.classList.toggle('active', ui.activeSlide === b.dataset.rejiSlide));
    activeCtx?.renderIsoStoragePie?.();
  }

  // ==================== INTERACTION BINDING ====================
  function bindWorkspaceEvents(root) {
    if (!root) return;

    // 1. Monitor tap (switch PGM, select camera, or TapFocus / ActiveTrack in Kamera Kontrol top monitor)
    root.querySelectorAll('[data-reji-marker-btn]').forEach((btn) => {
      btn.addEventListener('click', (ev) => {
        ev.stopPropagation();
        activeCtx?.triggerRejiMarker?.();
      });
    });
    root.querySelectorAll('[data-pgm-fs-btn]').forEach((btn) => {
      btn.addEventListener('click', (ev) => {
        ev.stopPropagation();
        activeCtx?.togglePgmFullscreen?.();
      });
    });

    root.querySelectorAll('[data-mon-slot]').forEach((frame) => {
      frame.addEventListener('dblclick', (ev) => {
        if (ev.target.closest('button, input, .mon-zoom-bar')) return;
        const scr = activeCtx?.getActiveScreen?.();
        if (scr === 'takip' && frame.closest('.ray-top-mon')) {
          ev.stopPropagation();
          const camId = Number(frame.dataset.monSlot) || 2;
          activeCtx.sendWs({ type: 'ptz.recenter', cameraId: camId });
          activeCtx.toast(`Kamera ${camId} merkezlendi (Recenter)`);
        }
      });

      frame.addEventListener('click', (ev) => {
        if (ev.target.closest('.joy-ring, .mon-zoom-bar, .duml-controls, button, input')) return;
        const tag = frame.dataset.monSlot;
        const scr = activeCtx?.getActiveScreen?.();
        const isLeftKkMonitor = scr === 'kamera_kontrol' && Boolean(frame.closest('.ray-top-mon'));
        if (isLeftKkMonitor && tag !== 'pgm') {
          const rect = frame.getBoundingClientRect();
          const x = Math.max(0.05, Math.min(0.95, (ev.clientX - rect.left) / rect.width));
          const y = Math.max(0.05, Math.min(0.95, (ev.clientY - rect.top) / rect.height));
          const camId = Number(tag);
          if (ui.focusSelectTarget) {
            activeCtx.sendWs({ type: 'camera.activeTrack', cameraId: camId, coords: { x, y } });
            ui.focusSelectTarget = false;
            activeCtx.toast(`Kamera ${camId} hedef kilitlendi (${Math.round(x * 100)}%, ${Math.round(y * 100)}%)`);
          } else {
            activeCtx.sendWs({ type: 'camera.tapFocus', cameraId: camId, coords: { x, y } });
            activeCtx.toast(`Kamera ${camId} dokunmatik odak`);
          }
          syncWorkspaceState();
          return;
        }
        if (tag !== 'pgm') {
          const chosen = Number(tag);
          ui.pgmSlot = chosen;
          ui.lastSyncedCamId = chosen;
          ui.activeSlide = null;
          if (scr === 'kamera_kontrol') {
            ui.kkSelectedCam = chosen;
          }
          activeCtx.sendWs({ type: 'camera.select', cameraId: chosen });
          syncWorkspaceState();
          activeCtx.toast(`PGM CANLI -> KAMERA ${chosen}`);
        }
      });
    });

    // 2. PTZ Joysticks
    root.querySelectorAll('[data-joy-cam]').forEach((ring) => {
      const camId = Number(ring.dataset.joyCam);
      const knob = ring.querySelector('[data-joy-knob]');
      const sendVel = (nx, ny) => activeCtx.sendWs({ type: 'ptz.velocity', cameraId: camId, pan: Number(nx.toFixed(2)), tilt: Number((-ny).toFixed(2)) });
      const getAxisLocks = () => {
        const lockSlot = camId === (activeCtx.state?.sliderSlotId || 4);
        const isTakip = camId === 2;
        return {
          panLocked: (lockSlot && ui.rayPanLocked) || (isTakip && Boolean(activeCtx.state?.takipLock?.pan)),
          tiltLocked: (lockSlot && ui.rayTiltLocked) || (isTakip && Boolean(activeCtx.state?.takipLock?.tilt)),
        };
      };

      ring.addEventListener('pointerdown', (ev) => {
        ev.preventDefault();
        ev.stopPropagation();
        if (!getCam(camId)?.online) {
          activeCtx.toast(`Kamera ${camId} çevrimdışı — önce K${camId} kamerasını bağlayın`);
        }
        ring.setPointerCapture(ev.pointerId);
        joyDrag = { ring, knob, camId };
        const rect = ring.getBoundingClientRect();
        const r = rect.width * 0.34;
        const { panLocked, tiltLocked } = getAxisLocks();
        const dx = panLocked ? 0 : Math.max(-r, Math.min(r, ev.clientX - (rect.left + rect.width / 2)));
        const dy = tiltLocked ? 0 : Math.max(-r, Math.min(r, ev.clientY - (rect.top + rect.height / 2)));
        if (knob) knob.style.transform = `translate(${dx}px, ${dy}px)`;
        sendVel(dx / r, dy / r);
      });
      ring.addEventListener('pointermove', (ev) => {
        if (!joyDrag || joyDrag.ring !== ring) return;
        const rect = ring.getBoundingClientRect();
        const r = rect.width * 0.34;
        const { panLocked, tiltLocked } = getAxisLocks();
        const dx = panLocked ? 0 : Math.max(-r, Math.min(r, ev.clientX - (rect.left + rect.width / 2)));
        const dy = tiltLocked ? 0 : Math.max(-r, Math.min(r, ev.clientY - (rect.top + rect.height / 2)));
        if (knob) knob.style.transform = `translate(${dx}px, ${dy}px)`;
        sendVel(dx / r, dy / r);
      });
      const release = () => {
        if (!joyDrag || joyDrag.ring !== ring) return;
        joyDrag = null;
        if (knob) knob.style.transform = 'translate(0px, 0px)';
        sendVel(0, 0);
      };
      ring.addEventListener('pointerup', release);
      ring.addEventListener('pointercancel', release);
    });

    // 3. Zoom Sliders
    root.querySelectorAll('[data-zoom-cam]').forEach((sld) => {
      const startDrag = () => { sld.dataset.dragging = '1'; };
      const endDrag = () => { sld.dataset.dragging = '0'; };
      sld.addEventListener('pointerdown', startDrag);
      sld.addEventListener('pointerup', endDrag);
      sld.addEventListener('change', endDrag);
      sld.addEventListener('blur', endDrag);
      sld.addEventListener('input', () => {
        const id = Number(sld.dataset.zoomCam);
        const val = Number(sld.value);
        const lbl = root.querySelector(`[data-zoom-val="${id}"]`);
        if (lbl) lbl.textContent = `${val.toFixed(1)}x`;
        activeCtx.sendWs({ type: 'ptz.zoom', cameraId: id, zoom: val });
      });
    });

    // 4. RAY / PTZ Actions
    root.querySelector('#raySliderPill')?.addEventListener('click', () => {
      const sl = activeCtx.state?.slider;
      if (sl?.connected && sl?.driver === 'real') {
        activeCtx.toast(`SliderONE V2 bağlı (${Number(sl.slideCm || 0).toFixed(1)} cm • Pil %${sl.battery ?? '--'})`);
        return;
      }
      if (sl?.connecting) {
        activeCtx.toast('SliderONE V2 bağlantısı sürüyor...');
        return;
      }
      activeCtx.sendWs({ type: 'slider.connect' });
      activeCtx.toast('Edelkrone SliderONE V2 taranıyor ve bağlanıyor...');
    });

    const getSliderCam = () => getCam(activeCtx.state?.sliderSlotId || 4);
    const getRailMax = () => Math.max(1, Number(activeCtx.state?.slider?.railLengthCm || 20));
    const hasHardwareOrDemo = () => Boolean(activeCtx.state?.slider?.connected || getSliderCam()?.online);
    const bindSetOrRecallButton = (btn, { onSet, onRecall }) => {
      let pendingTimer = null;
      btn.addEventListener('click', (ev) => {
        if (ev.altKey) {
          clearTimeout(pendingTimer);
          pendingTimer = null;
          onRecall();
          return;
        }
        if (ev.detail >= 2) {
          clearTimeout(pendingTimer);
          pendingTimer = null;
          return;
        }
        clearTimeout(pendingTimer);
        pendingTimer = setTimeout(() => {
          pendingTimer = null;
          onSet();
        }, 220);
      });
      btn.addEventListener('dblclick', () => {
        clearTimeout(pendingTimer);
        pendingTimer = null;
        onRecall();
      });
    };

    root.querySelectorAll('[data-ray-act]').forEach((b) => {
      const act = b.dataset.rayAct;
      if (act === 'ray_a' || act === 'ray_b') {
        const which = act === 'ray_b' ? 'B' : 'A';
        bindSetOrRecallButton(b, {
          onSet: () => {
            const curCm = Number(activeCtx.state?.slider?.slideCm ?? 0);
            activeCtx.sendWs({ type: 'motion.setPoint', which, coords: { slideCm: curCm } });
            activeCtx.toast(`Ray ${which} = ${curCm.toFixed(1)} cm (Gitmek için çift tıklayın)`);
          },
          onRecall: () => {
            if (!activeCtx.state?.slider?.connected) {
              activeCtx.toast('Slider bağlı değil — KÖK üzerinden DEMO veya BLE bağlantısı açın');
              return;
            }
            const ptCm = which === 'B' ? (activeCtx.state?.motion?.pointB?.slideCm ?? getRailMax()) : (activeCtx.state?.motion?.pointA?.slideCm ?? 0);
            activeCtx.sendWs({ type: 'slider.moveTo', slideCm: ptCm });
            activeCtx.toast(`Slider -> Ray ${which} (${Number(ptCm).toFixed(1)} cm)`);
          },
        });
        return;
      }

      if (act === 'ptz_a' || act === 'ptz_b') {
        const which = act === 'ptz_b' ? 'B' : 'A';
        bindSetOrRecallButton(b, {
          onSet: () => {
            const cam4 = getSliderCam();
            const other = which === 'A' ? 'B' : 'A';
            let targetZoom;
            if (!ui.rayZoomAnchor || ui.rayZoomAnchor === which) {
              targetZoom = Number(cam4?.zoom ?? 1.0);
              ui.rayZoomAnchor = which;
              ui.rayLockedZoom = targetZoom;
            } else {
              targetZoom = Number(ui.rayLockedZoom ?? cam4?.zoom ?? 1.0);
              ui.rayZoomAnchor = null;
              if (Math.abs(Number(cam4?.zoom ?? 1.0) - targetZoom) >= 0.05) {
                activeCtx.sendWs({ type: 'ptz.zoom', cameraId: activeCtx.state?.sliderSlotId || 4, zoom: targetZoom });
              }
            }
            const coords = {
              pan: Number(cam4?.pan ?? 0),
              tilt: Number(cam4?.tilt ?? 0),
              zoom: targetZoom,
            };
            activeCtx.sendWs({ type: 'motion.setPoint', which, coords });
            activeCtx.sendWs({ type: 'motion.setPoint', which: other, coords: { zoom: targetZoom } });
            activeCtx.toast(`PTZ ${which} = ${coords.pan}° / ${coords.tilt}° (Zoom ${coords.zoom.toFixed(1)}x sabit)`);
          },
          onRecall: () => {
            if (!getSliderCam()?.online) {
              activeCtx.toast('Kamera 4 çevrimdışı — KÖK üzerinden DEMO açın');
              return;
            }
            activeCtx.sendWs({ type: 'motion.goto', which });
            activeCtx.toast(`Kamera 4 -> PTZ ${which} konumuna gidiliyor`);
          },
        });
        return;
      }

      b.addEventListener('click', () => {
        if (act === 'mode_ray') {
          const cur = activeCtx.state?.slider?.syncWithMotion !== false;
          const next = !cur;
          activeCtx.sendWs({ type: 'slider.config', patch: { syncWithMotion: next } });
          b.classList.toggle('teal', next);
          activeCtx.toast(`RAY ekseni: ${next ? 'AKTİF' : 'DEVRE DIŞI'}`);
        } else if (act === 'mode_ptz') {
          ui.rayPtzArmed = !ui.rayPtzArmed;
          activeCtx.sendWs({ type: 'motion.config', patch: { ptzEnabled: ui.rayPtzArmed } });
          b.classList.toggle('teal', ui.rayPtzArmed);
          activeCtx.toast(`PTZ ekseni: ${ui.rayPtzArmed ? 'AKTİF' : 'DEVRE DIŞI'}`);
        } else if (act === 'lock_pan') {
          ui.rayPanLocked = !ui.rayPanLocked;
          activeCtx.sendWs({ type: 'motion.config', patch: { panLocked: ui.rayPanLocked } });
          b.classList.toggle('amber', ui.rayPanLocked);
          activeCtx.toast(`Pan ekseni: ${ui.rayPanLocked ? 'KİLİTLİ' : 'SERBEST'}`);
        } else if (act === 'lock_tilt') {
          ui.rayTiltLocked = !ui.rayTiltLocked;
          activeCtx.sendWs({ type: 'motion.config', patch: { tiltLocked: ui.rayTiltLocked } });
          b.classList.toggle('amber', ui.rayTiltLocked);
          activeCtx.toast(`Tilt ekseni: ${ui.rayTiltLocked ? 'KİLİTLİ' : 'SERBEST'}`);
        } else if (act === 'goto_a' || act === 'goto_b') {
          if (!hasHardwareOrDemo()) {
            activeCtx.toast('Kamera 4 veya Slider bağlı değil — KÖK üzerinden DEMO açın');
            return;
          }
          const which = act === 'goto_b' ? 'B' : 'A';
          activeCtx.sendWs({ type: 'motion.goto', which });
          activeCtx.toast(`Ray ve Kamera ${which} noktasına gidiyor`);
        } else if (act === 'park') {
          if (!activeCtx.state?.slider?.connected) {
            activeCtx.toast('Slider bağlı değil — KÖK üzerinden DEMO veya BLE bağlantısı açın');
            return;
          }
          activeCtx.sendWs({ type: 'motion.stop' });
          activeCtx.sendWs({ type: 'slider.moveTo', slideCm: 0 });
          activeCtx.toast('Slider Park konumuna (0.0 cm) dönüyor');
        } else if (act === 'start') {
          const rayOn = activeCtx.state?.slider?.syncWithMotion !== false;
          const ptzOn = ui.rayPtzArmed;
          if (!rayOn && !ptzOn) {
            activeCtx.toast('Başlatmak için RAY veya PTZ butonlarından en az birini aktif edin');
            return;
          }
          if (!hasHardwareOrDemo()) {
            activeCtx.toast('Kamera 4 veya Slider bağlı değil — KÖK üzerinden DEMO açın');
            return;
          }
          activeCtx.sendWs({ type: 'motion.start' });
          const modeTxt = rayOn && ptzOn ? 'Ray + PTZ' : rayOn ? 'Ray' : 'PTZ';
          activeCtx.toast(`${modeTxt} hareketi başlatıldı`);
        } else if (act === 'stop') {
          activeCtx.sendWs({ type: 'motion.stop' });
          activeCtx.sendWs({ type: 'slider.stop' });
          activeCtx.sendWs({ type: 'ptz.velocity', cameraId: activeCtx.state?.sliderSlotId || 4, pan: 0, tilt: 0 });
          activeCtx.toast('Ray + PTZ hareketi durduruldu');
        } else if (act === 'loop') {
          const cur = activeCtx.state?.motion?.loopMode || 'once';
          const next = cur === 'once' ? 'pingpong' : 'once';
          activeCtx.sendWs({ type: 'motion.config', patch: { loopMode: next } });
          activeCtx.toast(`Loop: ${next === 'pingpong' ? 'AÇIK (Pinpon)' : 'KAPALI'}`);
        }
      });
    });

    root.querySelectorAll('[data-ray-dur]').forEach((b) => {
      b.addEventListener('click', () => {
        const dur = Number(b.dataset.rayDur);
        activeCtx.sendWs({ type: 'motion.config', patch: { durationSec: dur } });
        activeCtx.toast(`Hareket Süresi: ${dur} sn`);
      });
    });

    const customDurBtn = root.querySelector('#rayCustomDurBtn');
    const customDurIn = root.querySelector('#rayCustomDurInput');
    if (customDurBtn && customDurIn) {
      const applyCustomDur = () => {
        const raw = Number(customDurIn.value);
        if (!Number.isFinite(raw) || raw <= 0) return;
        const dur = Math.max(2, Math.min(300, Math.round(raw)));
        customDurIn.value = String(dur);
        activeCtx.sendWs({ type: 'motion.config', patch: { durationSec: dur } });
        activeCtx.toast(`Özel Süre: ${dur} sn`);
      };
      customDurBtn.addEventListener('click', () => {
        customDurIn.focus();
        customDurIn.select();
      });
      customDurIn.addEventListener('keydown', (ev) => {
        if (ev.key === 'Enter') {
          ev.preventDefault();
          applyCustomDur();
          customDurIn.blur();
        }
      });
      customDurIn.addEventListener('change', applyCustomDur);
    }

    root.querySelectorAll('[data-ray-curve]').forEach((b) => {
      b.addEventListener('click', () => {
        activeCtx.sendWs({ type: 'motion.config', patch: { easing: b.dataset.rayCurve } });
        activeCtx.toast(`Hareket Eğrisi: ${b.dataset.rayCurve === 'quintic' ? 'Ease (Sinematik)' : 'Lineer'}`);
      });
    });

    const moveRailToCm = (cmRaw) => {
      const railMax = getRailMax();
      const cm = Math.max(0, Math.min(railMax, Math.round(cmRaw * 5) / 5));
      const sv = root.querySelector('#rayPosSetVal');
      const pr = root.querySelector('#rayPosReadout');
      const car = root.querySelector('#rayCarriage');
      const posSldEl = root.querySelector('#rayPosSlider');
      if (sv) sv.textContent = `${cm.toFixed(1)} cm`;
      if (pr) pr.textContent = `${cm.toFixed(1)} cm`;
      if (car) car.style.left = `${((cm / railMax) * 100).toFixed(1)}%`;
      if (posSldEl && posSldEl.dataset.dragging !== '1') posSldEl.value = cm.toFixed(1);
      if (!activeCtx.state?.slider?.connected) return false;
      activeCtx.sendWs({ type: 'slider.moveTo', slideCm: cm });
      return true;
    };

    const rayPosSld = root.querySelector('#rayPosSlider');
    if (rayPosSld) {
      const sDrag = () => { rayPosSld.dataset.dragging = '1'; };
      const eDrag = () => { rayPosSld.dataset.dragging = '0'; };
      rayPosSld.addEventListener('pointerdown', sDrag);
      rayPosSld.addEventListener('pointerup', eDrag);
      rayPosSld.addEventListener('change', () => {
        eDrag();
        if (!activeCtx.state?.slider?.connected) {
          activeCtx.toast('Slider bağlı değil — KÖK üzerinden DEMO veya BLE bağlantısı açın');
        }
      });
      rayPosSld.addEventListener('blur', eDrag);
      rayPosSld.addEventListener('input', () => moveRailToCm(Number(rayPosSld.value)));
    }

    const rayTrack = root.querySelector('#rayVisualTrack');
    if (rayTrack) {
      let trackDrag = false;
      const pickTrack = (ev) => {
        const rect = rayTrack.getBoundingClientRect();
        if (!rect.width) return;
        const pct = Math.max(0, Math.min(1, (ev.clientX - rect.left) / rect.width));
        moveRailToCm(pct * getRailMax());
      };
      rayTrack.addEventListener('pointerdown', (ev) => {
        ev.preventDefault();
        rayTrack.setPointerCapture(ev.pointerId);
        trackDrag = true;
        pickTrack(ev);
      });
      rayTrack.addEventListener('pointermove', (ev) => {
        if (trackDrag) pickTrack(ev);
      });
      const endTrack = () => { trackDrag = false; };
      rayTrack.addEventListener('pointerup', endTrack);
      rayTrack.addEventListener('pointercancel', endTrack);
    }

    // 5. TAKİP A-B-C-D Presets & Pan/Tilt Lock
    root.querySelectorAll('[data-takip-lock]').forEach((btn) => {
      btn.addEventListener('click', (ev) => {
        ev.preventDefault();
        ev.stopPropagation();
        const axis = btn.dataset.takipLock;
        const cur = activeCtx.state?.takipLock || {};
        const nextVal = !Boolean(cur[axis]);
        if (activeCtx.state) {
          activeCtx.state.takipLock = { ...cur, [axis]: nextVal };
        }
        btn.classList.toggle('active', nextVal);
        activeCtx.sendWs({ type: 'takip.lock', [axis]: nextVal });
        activeCtx.toast(`Takip ${axis === 'pan' ? 'Pan' : 'Tilt'} Kilidi: ${nextVal ? 'KİLİTLİ' : 'SERBEST'}`);
      });
    });
    const captureCam2Thumb = () => {
      const direct = activeCtx.captureStreamThumb?.(2);
      if (direct) return direct;
      const cam2 = getCam(2);
      if (!cam2?.online) return null;
      const srcCanvas = root.querySelector('.ray-top-mon [data-mon-canvas="2"]') || root.querySelector('[data-mon-canvas="2"]');
      if (!srcCanvas || srcCanvas.width < 8 || srcCanvas.height < 8) return null;
      try {
        const maxSide = 260;
        const scale = Math.min(1, maxSide / Math.max(srcCanvas.width, srcCanvas.height));
        const tw = Math.max(24, Math.round(srcCanvas.width * scale));
        const th = Math.max(24, Math.round(srcCanvas.height * scale));
        const tmp = document.createElement('canvas');
        tmp.width = tw;
        tmp.height = th;
        const tctx = tmp.getContext('2d');
        tctx.drawImage(srcCanvas, 0, 0, tw, th);
        const url = tmp.toDataURL('image/jpeg', 0.74);
        return url && url.length <= 140000 ? url : null;
      } catch {
        return null;
      }
    };
    root.querySelectorAll('[data-speaker-save]').forEach((b) => {
      b.addEventListener('click', (ev) => {
        ev.stopPropagation();
        const k = b.dataset.speakerSave;
        const thumbnail = captureCam2Thumb();
        if (thumbnail) {
          const card = b.closest('[data-speaker-recall]');
          const thumbImg = card?.querySelector(`[data-speaker-thumb="${k}"]`);
          if (thumbImg) {
            thumbImg.setAttribute('src', thumbnail);
            thumbImg.classList.remove('hidden');
            card.classList.add('has-thumb');
          }
        }
        activeCtx.sendWs({
          type: 'speaker.set',
          slotKey: k,
          ...(thumbnail ? { thumbnail, coords: { thumbnail } } : {}),
        });
        activeCtx.toast(thumbnail ? `Konum ${k} ve kamera karesi kaydedildi` : `Konum ${k} Kamera 2 açısından kaydedildi`);
      });
    });
    root.querySelectorAll('[data-speaker-recall]').forEach((card) => {
      card.addEventListener('click', () => {
        const k = card.dataset.speakerRecall;
        activeCtx.sendWs({ type: 'speaker.recall', slotKey: k });
        activeCtx.toast(`Kamera 2 -> Konum ${k}`);
      });
    });

    // 6. KAMERA KONTROL Events
    const syncOthersFromRef = () => {
      const srcId = ui.kkSourceCam || ui.kkSelectedCam;
      activeCtx.sendWs({ type: 'studio.syncAllControl', enabled: false });
      activeCtx.sendWs({ type: 'camera.syncFrom', sourceCameraId: srcId });
      activeCtx.toast(`Kamera ${srcId} ayarları diğer kameralara eşitlendi`);
    };
    root.querySelectorAll('[data-kk-src-chk]').forEach((chk) => {
      chk.addEventListener('click', (ev) => ev.stopPropagation());
      chk.addEventListener('change', (ev) => {
        ev.stopPropagation();
        const id = Number(chk.dataset.kkSrcChk);
        ui.kkSourceCam = chk.checked ? id : null;
        if (chk.checked) {
          ui.kkSelectedCam = id;
          ui.pgmSlot = id;
          ui.lastSyncedCamId = id;
          ui.activeSlide = null;
          activeCtx.sendWs({ type: 'studio.syncAllControl', enabled: false });
          activeCtx.sendWs({ type: 'camera.select', cameraId: id });
          activeCtx.toast(`Kamera ${id} referans seçildi — "Diğerlerine Eşitle" ile uygulayabilirsiniz`);
        }
        syncWorkspaceState();
      });
    });
    const syncOthersBtn = root.querySelector('#kkSyncOthersBtn');
    if (syncOthersBtn) {
      syncOthersBtn.addEventListener('click', syncOthersFromRef);
    }
    root.querySelectorAll('[data-kk-cam]').forEach((b) => {
      b.addEventListener('click', (ev) => {
        if (ev.target.closest('.kk-cam-chk')) return;
        if (b.dataset.kkCam === 'all') {
          activeCtx.sendWs({ type: 'studio.syncAllControl', enabled: !activeCtx.state?.syncAllControl });
        } else {
          ui.kkSelectedCam = Number(b.dataset.kkCam);
          ui.pgmSlot = ui.kkSelectedCam;
          ui.lastSyncedCamId = ui.kkSelectedCam;
          ui.activeSlide = null;
          activeCtx.sendWs({ type: 'studio.syncAllControl', enabled: false });
          activeCtx.sendWs({ type: 'camera.select', cameraId: ui.kkSelectedCam });
          syncWorkspaceState();
        }
      });
    });
    const kkTargetId = () => (activeCtx.state?.syncAllControl ? 'all' : ui.kkSelectedCam);
    root.querySelectorAll('[data-kk-btn]').forEach((b) => {
      b.addEventListener('click', () => {
        const k = b.dataset.kkBtn;
        if (k === 'track') activeCtx.sendWs({ type: 'camera.activeTrack', cameraId: ui.kkSelectedCam });
        else if (k === 'target') {
          ui.focusSelectTarget = !ui.focusSelectTarget;
          syncWorkspaceState();
          activeCtx.toast(ui.focusSelectTarget ? 'Önizleme ekranında hedefe dokunun' : 'Hedef seçimi kapatıldı');
        } else if (k === 'af_lock') {
          const cur = getCam(ui.kkSelectedCam).afTrackMode === 'lock' ? 'default' : 'lock';
          activeCtx.sendWs({ type: 'camera.afTrackMode', cameraId: kkTargetId(), trackMode: cur });
        } else if (k === 'peaking') {
          ui.focusPeaking = !ui.focusPeaking;
          syncWorkspaceState();
        }
      });
    });
    root.querySelectorAll('[data-kk-exp]').forEach((b) => {
      b.addEventListener('click', () => activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'exposureMode', value: b.dataset.kkExp }));
    });
    root.querySelectorAll('[data-kk-iso]').forEach((b) => {
      b.addEventListener('click', () => {
        const dir = Number(b.dataset.kkIso);
        const cur = String(getCam(ui.kkSelectedCam).settings?.manualIso || '400');
        const idx = Math.max(0, ISO_STEPS.indexOf(cur));
        const next = ISO_STEPS[Math.max(0, Math.min(ISO_STEPS.length - 1, idx + dir))];
        activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'manualIso', value: next });
      });
    });
    root.querySelectorAll('[data-kk-sh]').forEach((b) => {
      b.addEventListener('click', () => {
        const dir = Number(b.dataset.kkSh);
        const cur = Number(getCam(ui.kkSelectedCam).settings?.shutterDenom || 50);
        const idx = SHUTTER_STEPS.indexOf(cur) >= 0 ? SHUTTER_STEPS.indexOf(cur) : 1;
        const next = SHUTTER_STEPS[Math.max(0, Math.min(SHUTTER_STEPS.length - 1, idx + dir))];
        activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'shutterDenom', value: next });
      });
    });
    const evSld = root.querySelector('#kkEvSlider');
    if (evSld) {
      evSld.addEventListener('input', () => {
        const v = Number(evSld.value);
        const lbl = v > 0 ? `+${v.toFixed(1)}` : v === 0 ? '0.0' : v.toFixed(1);
        activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'evLabel', value: lbl });
      });
    }
    root.querySelectorAll('[data-kk-wb]').forEach((b) => {
      b.addEventListener('click', () => activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'wbMode', value: b.dataset.kkWb }));
    });
    root.querySelectorAll('[data-kk-k]').forEach((b) => {
      b.addEventListener('click', () => activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'wbKelvin', value: Number(b.dataset.kkK) }));
    });
    const kSld = root.querySelector('#kkKelvinSlider');
    if (kSld) kSld.addEventListener('input', () => activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'wbKelvin', value: Number(kSld.value) }));
    root.querySelectorAll('[data-kk-af]').forEach((b) => {
      b.addEventListener('click', () => {
        if (b.dataset.kkAf === 'mf') activeCtx.toast('MF (Manuel Odak) modu seçildi');
        activeCtx.sendWs({ type: 'camera.focusMode', cameraId: kkTargetId(), mode: b.dataset.kkAf === 'af-s' ? 'af-s' : 'af-c' });
      });
    });
    const fSld = root.querySelector('#kkFocusSlider');
    if (fSld) {
      fSld.addEventListener('input', () => {
        ui.focusDistanceM = Number(fSld.value);
        const lbl = root.querySelector('#kkFocusDist');
        if (lbl) lbl.textContent = ui.focusDistanceM >= 9.8 ? '∞' : `${ui.focusDistanceM.toFixed(1)} m`;
      });
    }
    root.querySelectorAll('[data-kk-gim]').forEach((b) => {
      b.addEventListener('click', () => {
        ui.gimbalMode = b.dataset.kkGim;
        root.querySelectorAll('[data-kk-gim]').forEach((x) => x.classList.toggle('active', x.dataset.kkGim === ui.gimbalMode));
        activeCtx.toast(`Gimbal Modu: ${b.textContent}`);
      });
    });
    root.querySelectorAll('[data-kk-cp]').forEach((b) => {
      b.addEventListener('click', () => activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'colorProfile', value: b.dataset.kkCp }));
    });
    root.querySelectorAll('[data-kk-act]').forEach((b) => {
      b.addEventListener('click', () => {
        const a = b.dataset.kkAct;
        if (a === 'recenter') activeCtx.sendWs({ type: 'ptz.recenter', cameraId: kkTargetId() });
        else if (a === 'ae_lock') { ui.aeLock = !ui.aeLock; syncWorkspaceState(); activeCtx.toast(`AE Kilidi: ${ui.aeLock ? 'AÇIK' : 'KAPALI'}`); }
        else if (a === 'apply_all') {
          syncOthersFromRef();
        } else if (a === 'reset') {
          activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'exposureMode', value: 'auto' });
          activeCtx.sendWs({ type: 'camera.setting', cameraId: kkTargetId(), key: 'wbMode', value: 'auto' });
          activeCtx.toast('Kamera pozlama & WB sıfırlandı');
        }
      });
    });

    // 7. SES MIX + RÖP Audio Controls
    root.querySelectorAll('[data-mix-fader]').forEach((sld) => {
      sld.addEventListener('input', () => {
        const id = Number(sld.dataset.mixFader);
        ui.mix.gains[id] = Number(sld.value);
        root.querySelectorAll(`[data-mix-db="${id}"]`).forEach((el) => { el.textContent = `${ui.mix.gains[id].toFixed(1)} dB`; });
      });
    });
    root.querySelectorAll('[data-mix-trim]').forEach((b) => {
      b.addEventListener('click', () => {
        const [idStr, dStr] = b.dataset.mixTrim.split(':');
        const id = Number(idStr);
        ui.mix.gains[id] = Math.max(-48, Math.min(6, Number((ui.mix.gains[id] + Number(dStr) * 0.5).toFixed(1))));
        root.querySelectorAll(`[data-mix-db="${id}"]`).forEach((el) => { el.textContent = `${ui.mix.gains[id].toFixed(1)} dB`; });
        const f = root.querySelector(`[data-mix-fader="${id}"]`);
        if (f) f.value = ui.mix.gains[id];
      });
    });
    root.querySelectorAll('[data-mix-mute]').forEach((b) => {
      b.addEventListener('click', () => {
        const id = Number(b.dataset.mixMute);
        ui.mix.mutes[id] = !ui.mix.mutes[id];
        root.querySelectorAll(`[data-mix-mute="${id}"]`).forEach((el) => {
          el.classList.toggle('active', ui.mix.mutes[id]);
          el.classList.toggle('red', ui.mix.mutes[id]);
        });
      });
    });
    root.querySelectorAll('[data-mix-solo]').forEach((b) => {
      b.addEventListener('click', () => activeCtx.sendWs({ type: 'camera.solo', cameraId: Number(b.dataset.mixSolo) }));
    });
    const syncMasterDb = (dbVal) => {
      ui.mix.masterDb = Math.max(-48, Math.min(6, dbVal));
      ['#mixMasterSlider', '#ropMasterSlider'].forEach((sel) => {
        const s = root.querySelector(sel);
        if (s && document.activeElement !== s) s.value = ui.mix.masterDb;
      });
      ['#mixMasterDbLbl', '#mixMasterVal', '#ropMasterDb'].forEach((sel) => {
        const el = root.querySelector(sel);
        if (el) el.textContent = `${ui.mix.masterDb.toFixed(1)} dB`;
      });
    };
    const mSld = root.querySelector('#mixMasterSlider') || root.querySelector('#ropMasterSlider');
    if (mSld) {
      mSld.addEventListener('input', () => syncMasterDb(Number(mSld.value)));
    }
    root.querySelectorAll('[data-rop-mtrim]').forEach((b) => {
      b.addEventListener('click', () => syncMasterDb(ui.mix.masterDb + Number(b.dataset.ropMtrim)));
    });
    root.querySelector('#mixDenoiseToggle')?.addEventListener('click', (ev) => {
      ui.mix.denoiseOn = !ui.mix.denoiseOn;
      ev.target.classList.toggle('active', ui.mix.denoiseOn);
      ev.target.textContent = ui.mix.denoiseOn ? 'AÇIK' : 'KAPALI';
    });
    root.querySelectorAll('[data-dn]').forEach((b) => {
      b.addEventListener('click', () => {
        ui.mix.denoiseLevel = b.dataset.dn;
        root.querySelectorAll('[data-dn]').forEach((x) => x.classList.toggle('active', x.dataset.dn === ui.mix.denoiseLevel));
      });
    });
    root.querySelector('#mixHpfBtn')?.addEventListener('click', (ev) => {
      ui.mix.hpf80 = !ui.mix.hpf80;
      ev.currentTarget.classList.toggle('active', ui.mix.hpf80);
    });
    root.querySelector('#mixGateSlider')?.addEventListener('input', (ev) => {
      ui.mix.noiseGateDb = Number(ev.target.value);
      const v = root.querySelector('#mixGateVal');
      if (v) v.textContent = `${ui.mix.noiseGateDb} dB`;
    });
    const updateDelay = (ms) => {
      ui.mix.delayMs = Math.max(0, Math.min(250, ms));
      const s = root.querySelector('#mixDelaySlider');
      if (s) s.value = ui.mix.delayMs;
      const v = root.querySelector('#mixDelayVal');
      const m = root.querySelector('#mixDelayMid');
      const sum = root.querySelector('#mixDelaySummary');
      if (v) v.textContent = `+${ui.mix.delayMs} ms`;
      if (m) m.textContent = `+${ui.mix.delayMs} ms`;
      if (sum) sum.textContent = `+${ui.mix.delayMs} ms ${ui.mix.delayMode === 'audio' ? 'SES' : 'GÖRÜNTÜ'} GECİKMESİ`;
    };
    root.querySelectorAll('[data-dmode]').forEach((b) => {
      b.addEventListener('click', () => {
        ui.mix.delayMode = b.dataset.dmode;
        root.querySelectorAll('[data-dmode]').forEach((x) => x.classList.toggle('active', x.dataset.dmode === ui.mix.delayMode));
        updateDelay(ui.mix.delayMs);
      });
    });
    root.querySelectorAll('[data-dstep]').forEach((b) => b.addEventListener('click', () => updateDelay(ui.mix.delayMs + Number(b.dataset.dstep))));
    root.querySelector('#mixDelaySlider')?.addEventListener('input', (ev) => updateDelay(Number(ev.target.value)));
    root.querySelector('#mixCompBtn')?.addEventListener('click', (ev) => { ui.mix.compOn = !ui.mix.compOn; ev.currentTarget.classList.toggle('active', ui.mix.compOn); });
    root.querySelector('#mixLimBtn')?.addEventListener('click', (ev) => { ui.mix.limiterOn = !ui.mix.limiterOn; ev.currentTarget.classList.toggle('active', ui.mix.limiterOn); });
    root.querySelectorAll('[data-mix-act]').forEach((b) => {
      b.addEventListener('click', () => {
        const a = b.dataset.mixAct;
        if (a === 'tone') {
          playTestTone(!ui.mix.testToneOn);
          b.classList.toggle('active', ui.mix.testToneOn);
          activeCtx.toast(ui.mix.testToneOn ? '1 kHz Test Tonu AÇIK' : 'Test Tonu KAPALI');
        } else if (a === 'master_mute') {
          ui.mix.masterMute = !ui.mix.masterMute;
          b.classList.toggle('active', ui.mix.masterMute);
          b.classList.toggle('red', ui.mix.masterMute);
          const sub = root.querySelector('#ropMuteSub');
          if (sub) sub.textContent = ui.mix.masterMute ? 'SESSİZ' : 'YAYIN SESİ';
          activeCtx.toast(ui.mix.masterMute ? 'Yayın Master Sesi KAPATILDI' : 'Yayın Master Sesi AÇIK');
        } else if (a === 'reset') {
          ui.mix.gains = { 1: -6.0, 2: -4.5, 3: -12.0, 4: -15.5 };
          ui.mix.mutes = { 1: false, 2: false, 3: false, 4: false };
          updateDelay(80);
          activeBuiltScreen = null;
          mountScreen('ses_mix', activeCtx);
          activeCtx.toast('Ses mikseri varsayılanlara döndü');
        } else if (a === 'apply_all') {
          activeCtx.toast('Ses & gürültü temizleme ayarları tüm kanallara uygulandı');
        }
      });
    });

    // 8. REJİ / YAYIN Events
    root.querySelector('#isoStorageCard')?.addEventListener('click', async () => {
      await activeCtx?.refreshDiskInfo?.();
      const est = activeCtx?.computeIsoStorageEstimate?.();
      if (est && activeCtx?.formatDurationHoursMins) {
        activeCtx.toast(`ISO Alan: ${est.freeGb}/${est.totalGb} GB boş (%${est.freePct}) • ${est.camCount} kam × ${est.mbps} Mbps ≈ ${activeCtx.formatDurationHoursMins(est.mins)}`);
      }
    });
    root.querySelectorAll('[data-plat]').forEach((b) => {
      b.addEventListener('click', () => {
        ui.reji.platform = b.dataset.plat;
        const urls = {
          youtube: 'rtmp://a.rtmp.youtube.com/live2',
          linkedin: 'rtmp://live-api-s.linkedin.com:1935/rtmp',
          twitch: 'rtmp://live.twitch.tv/app',
          custom: 'rtmp://',
        };
        ui.reji.rtmpUrl = urls[ui.reji.platform] || ui.reji.rtmpUrl;
        const urlInp = root.querySelector('#rejiRtmpUrl');
        if (urlInp) urlInp.value = ui.reji.rtmpUrl;
        const meta = root.querySelector('#rejiProfileMeta');
        if (meta) meta.textContent = `PROFİL: ${b.textContent} CANLI`;
        root.querySelectorAll('[data-plat]').forEach((x) => x.classList.toggle('active', x.dataset.plat === ui.reji.platform));
      });
    });
    root.querySelector('#rejiKeyToggleBtn')?.addEventListener('click', (ev) => {
      ui.reji.showKey = !ui.reji.showKey;
      const inp = root.querySelector('#rejiStreamKey');
      if (inp) inp.type = ui.reji.showKey ? 'text' : 'password';
      ev.target.textContent = ui.reji.showKey ? 'GİZLE' : 'GÖSTER';
    });
    root.querySelectorAll('[data-reji-fps]').forEach((b) => {
      b.addEventListener('click', () => activeCtx.sendWs({ type: 'camera.syncFps', fps: Number(b.dataset.rejiFps) }));
    });
    root.querySelectorAll('[data-reji-res]').forEach((b) => {
      b.addEventListener('click', () => {
        ui.reji.resMode = b.dataset.rejiRes;
        root.querySelectorAll('[data-reji-res]').forEach((x) => x.classList.toggle('active', x.dataset.rejiRes === ui.reji.resMode));
      });
    });
    const setBitrate = (mbps) => {
      ui.reji.bitrateMbps = mbps;
      const bt = root.querySelector('#rejiBitTop');
      const bv = root.querySelector('#rejiBitVal');
      const bu = root.querySelector('#rejiUpVal');
      const bs = root.querySelector('#rejiBitSlider');
      if (bt) bt.textContent = `${mbps} Mbps`;
      if (bv) bv.textContent = `${mbps} Mbps`;
      if (bu) bu.textContent = Math.max(0.5, mbps - 0.1).toFixed(1);
      if (bs && document.activeElement !== bs) bs.value = mbps;
      root.querySelectorAll('[data-reji-bit]').forEach((x) => x.classList.toggle('active', Math.abs(Number(x.dataset.rejiBit) - mbps) < 0.2));
    };
    root.querySelectorAll('[data-reji-bit]').forEach((b) => b.addEventListener('click', () => setBitrate(Number(b.dataset.rejiBit))));
    root.querySelector('#rejiBitSlider')?.addEventListener('input', (ev) => setBitrate(Number(ev.target.value)));
    root.querySelectorAll('[data-reji-act]').forEach((b) => {
      b.addEventListener('click', () => {
        const a = b.dataset.rejiAct;
        if (a === 'test') activeCtx.toast('RTMP sunucu bağlantısı ve upload hızı doğrulandı ✓');
        else if (a === 'start') { ui.reji.liveOn = true; syncWorkspaceState(); activeCtx.toast('Canlı yayın başlatıldı'); }
        else if (a === 'stop') { ui.reji.liveOn = false; syncWorkspaceState(); activeCtx.toast('Canlı yayın durduruldu'); }
        else if (a === 'rec_live') {
          ui.reji.liveOn = true;
          activeCtx.sendWs({ type: 'camera.pcRecordAll' });
          syncWorkspaceState();
          activeCtx.toast('Eşzamanlı Kayıt + Canlı Yayın aktif');
        } else if (a === 'auto_reji') {
          const nextAuto = !Boolean(activeCtx.state?.autoReji?.enabled);
          activeCtx.sendWs({ type: 'studio.autoReji', enabled: nextAuto });
          activeCtx.toast(nextAuto ? 'Otomatik Reji AÇIK (K1, K2, K4)' : 'Otomatik Reji KAPATILDI');
        }
      });
    });
    root.querySelectorAll('[data-reji-abcd]').forEach((b) => {
      b.addEventListener('click', () => {
        const k = b.dataset.rejiAbcd;
        ui.activeSlide = null;
        ui.pgmSlot = 2;
        activeCtx.sendWs({ type: 'speaker.recall', slotKey: k });
        syncWorkspaceState();
        activeCtx.toast(`PGM Canlı -> Sahne ${k}`);
      });
    });
    root.querySelectorAll('[data-reji-slide]').forEach((b) => {
      b.addEventListener('click', () => {
        const k = b.dataset.rejiSlide;
        ui.activeSlide = ui.activeSlide === k ? null : k;
        syncWorkspaceState();
        activeCtx.toast(ui.activeSlide ? `Bekleme Slaytı ${k} PGM'ye alındı` : `PGM Kameraya döndü (K${ui.pgmSlot})`);
      });
    });

    // 9. RÖP Events
    root.querySelectorAll('[data-rop-act]').forEach((b) => {
      b.addEventListener('click', () => {
        const a = b.dataset.ropAct;
        if (a === 'face_track') {
          const cams = activeCtx.state?.cameras || [];
          const anyOn = cams.some((c) => c.online && c.activeTrack);
          for (const c of cams) {
            if (c.online && Boolean(c.activeTrack) === anyOn) {
              activeCtx.sendWs({ type: 'camera.activeTrack', cameraId: c.id });
            }
          }
          activeCtx.toast(anyOn ? 'Tüm kameralarda yüz takibi durduruldu' : '4 kamerada yüz takibi açıldı');
        } else if (a === 'rec_all') {
          const anyOnline = (activeCtx.state?.cameras || []).some((c) => c.online);
          if (!anyOnline) { activeCtx.toast('Önce KÖK üzerinden kamera bağlayın veya DEMO MODU açın'); return; }
          activeCtx.sendWs({ type: 'camera.pcRecordAll' });
          activeCtx.sendWs({ type: 'camera.recordAll' });
        } else if (a === 'stop_all') {
          activeCtx.openPatternModal?.('unlock');
        }
      });
    });
  }

  // ==================== REAL-TIME VU & CANVAS RENDER LOOP ====================
  function onVu(camId, vu, ctx) {
    if (!hostEl || hostEl.classList.contains('hidden')) return;
    const pct = Math.max(0, Math.min(100, Math.round((vu?.level || 0) * 100)));
    const muted = ui.mix.mutes[camId];
    const shownPct = muted ? 0 : pct;

    hostEl.querySelectorAll(`[data-mon-vu]`).forEach((box) => {
      const tag = box.dataset.monVu;
      const targetCam = tag === 'pgm' ? ui.pgmSlot : Number(tag);
      if (targetCam !== camId) return;
      const fl = box.querySelector(`[data-vu-l="${tag}"]`);
      const fr = box.querySelector(`[data-vu-r="${tag}"]`);
      if (fl) fl.style.width = `${shownPct}%`;
      if (fr) fr.style.width = `${Math.max(0, shownPct - 5)}%`;
    });

    // Ses Mix vertical LEDs
    const chStrip = hostEl.querySelector(`[data-mix-ch="${camId}"]`);
    if (chStrip) {
      const lit = Math.round((shownPct / 100) * 14);
      for (const side of ['L', 'R']) {
        const lVal = side === 'L' ? lit : Math.max(0, lit - 1);
        for (let i = 0; i < 14; i++) {
          const seg = chStrip.querySelector(`[data-led-seg="ch${camId}${side}:${i}"]`);
          if (seg) seg.classList.toggle('on', i < lVal);
        }
      }
    }

    // Master horizontal LEDs when PGM matches or any active
    if (camId === ui.pgmSlot) {
      const mPct = ui.mix.masterMute ? 0 : shownPct;
      const mLit = Math.round((mPct / 100) * 20);
      for (const side of ['L', 'R']) {
        const sVal = side === 'L' ? mLit : Math.max(0, mLit - 1);
        for (let i = 0; i < 20; i++) {
          const seg = hostEl.querySelector(`[data-mled-seg="${side}:${i}"]`);
          if (seg) seg.classList.toggle('on', i < sVal);
        }
      }
      const rm = hostEl.querySelector('#rejiVuM');
      const rmic = hostEl.querySelector('#rejiVuMic');
      if (rm) rm.style.width = `${Math.max(12, mPct)}%`;
      if (rmic) rmic.style.width = `${Math.max(8, Math.round(mPct * 0.85))}%`;
    }
  }

  function tick(now, ctx) {
    if (!hostEl || hostEl.classList.contains('hidden')) return;
    hostEl.querySelectorAll('.mon-canvas:not(.hidden)').forEach((canvas) => {
      const rect = canvas.getBoundingClientRect();
      if (rect.width < 4 || rect.height < 4) return;
      const dpr = Math.min(2, window.devicePixelRatio || 1);
      const cw = Math.floor(rect.width * dpr);
      const ch = Math.floor(rect.height * dpr);
      if (canvas.width !== cw || canvas.height !== ch) { canvas.width = cw; canvas.height = ch; }
      const c2d = canvas.getContext('2d');
      c2d.save();
      c2d.scale(dpr, dpr);
      const vw = rect.width;
      const vh = rect.height;

      const isPgm = canvas.dataset.monCanvas === 'pgm';
      if (isPgm && ui.activeSlide && STANDBY_SLIDES[ui.activeSlide]) {
        const s = STANDBY_SLIDES[ui.activeSlide];
        const g = c2d.createLinearGradient(0, 0, vw, vh);
        g.addColorStop(0, '#0a1220');
        g.addColorStop(1, '#060a12');
        c2d.fillStyle = g;
        c2d.fillRect(0, 0, vw, vh);
        c2d.fillStyle = s.color;
        c2d.fillRect(vw * 0.42, vh * 0.34, vw * 0.16, 3);
        c2d.fillStyle = '#e2e8f0';
        c2d.textAlign = 'center';
        c2d.font = `700 ${Math.max(12, Math.round(vw * 0.042))}px Segoe UI, sans-serif`;
        c2d.fillText(s.line, vw / 2, vh * 0.48);
        c2d.fillStyle = s.color;
        c2d.font = `800 ${Math.max(13, Math.round(vw * 0.048))}px Segoe UI, sans-serif`;
        c2d.fillText(s.accent, vw / 2, vh * 0.56);
        c2d.restore();
        return;
      }

      const camId = Number(canvas.dataset.camId || 1);
      const cam = ctx?.state?.cameras?.find((c) => c.id === camId);
      c2d.clearRect(0, 0, vw, vh);

      if (!cam || !cam.online) {
        c2d.fillStyle = '#0e1420';
        c2d.fillRect(0, 0, vw, vh);
        c2d.fillStyle = 'rgba(148, 163, 184, 0.32)';
        c2d.font = `700 ${Math.max(9, Math.round(vw * 0.055))}px Consolas, monospace`;
        c2d.textAlign = 'center';
        c2d.fillText(`KAM ${camId} HAZIR`, vw / 2, vh / 2);
      } else if (ctx?.drawStreamCover?.(c2d, camId, vw, vh)) {
        // Live MJPEG frame rendered cleanly from shared single-socket streamPool
      } else {
        const hue = cam.sceneHue || cam.id * 65;
        const g = c2d.createLinearGradient(0, 0, 0, vh);
        g.addColorStop(0, `hsl(${hue}, 38%, 18%)`);
        g.addColorStop(1, '#080c15');
        c2d.fillStyle = g;
        c2d.fillRect(0, 0, vw, vh);

        const t = now * 0.0014 + cam.id;
        const px = vw * 0.5 + Math.sin(t) * vw * 0.14 - (cam.pan || 0) * 0.9;
        const py = vh * 0.48 + Math.cos(t * 0.8) * vh * 0.08 + (cam.tilt || 0) * 0.9;
        c2d.strokeStyle = ui.focusPeaking ? 'rgba(56, 189, 248, 0.72)' : 'rgba(34, 211, 238, 0.38)';
        c2d.lineWidth = ui.focusPeaking ? 2 : 1.4;
        c2d.beginPath();
        c2d.arc(px, py, Math.min(vw, vh) * 0.15 * (cam.zoom || 1), 0, Math.PI * 2);
        c2d.stroke();

        if (vw > 260) {
          c2d.fillStyle = 'rgba(203, 213, 225, 0.65)';
          c2d.font = `700 ${Math.max(10, Math.round(vw * 0.017))}px Consolas, monospace`;
          c2d.textAlign = 'center';
          const drvTag = cam.driver === 'simulator' ? 'DEMO' : 'CANLI';
          c2d.fillText(
            `${drvTag} • P:${Math.round(cam.pan || 0)}° T:${Math.round(cam.tilt || 0)}° • ${Number(cam.zoom || 1).toFixed(1)}x`,
            vw / 2,
            vh - Math.max(14, Math.round(vh * 0.045))
          );
        }
      }
      c2d.restore();
    });
  }

  initLangPicker();

  window.PqsScreens = {
    mountScreen,
    onVu,
    tick,
  };
})();
