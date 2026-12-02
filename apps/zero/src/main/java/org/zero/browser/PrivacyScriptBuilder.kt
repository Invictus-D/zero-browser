package org.zero.browser

/**
 * Generates Zero Browser's DOCUMENT_START privacy, anti-fingerprinting, DNS-prefetch, and WebRTC IP-masking runtime.
 */
internal data class PrivacyProtectionPolicy(
    val gpcEnabled: Boolean = true,
    val dntEnabled: Boolean = true,
    val referrerProtectionEnabled: Boolean = true,
    val fingerprintingReductionEnabled: Boolean = true,
    val maskTimezoneEnabled: Boolean = true,
    val standardizeLanguageEnabled: Boolean = true,
    val webRtcMode: String = WebRtcPrivacyPolicy.MODE_BLOCK,
    val blockDnsPrefetchInDom: Boolean = true,
    val allowBackgroundAudio: Boolean = false,
    val blockClickHijackOverlays: Boolean = false,
    val sessionSeed: Int = 0x5A17C931
)

internal object PrivacyScriptBuilder {

    fun build(policy: PrivacyProtectionPolicy): String {
        val needWebRtcMask = policy.webRtcMode == WebRtcPrivacyPolicy.MODE_MASK_IP
        val needWebRtcBlock = policy.webRtcMode == WebRtcPrivacyPolicy.MODE_BLOCK
        if (!policy.gpcEnabled &&
            !policy.dntEnabled &&
            !policy.referrerProtectionEnabled &&
            !policy.fingerprintingReductionEnabled &&
            !needWebRtcMask &&
            !needWebRtcBlock &&
            !policy.blockDnsPrefetchInDom &&
            !policy.allowBackgroundAudio &&
            !policy.blockClickHijackOverlays
        ) {
            return ""
        }

        val workerPrelude = if (policy.fingerprintingReductionEnabled) {
            buildWorkerPrelude(policy)
        } else {
            ""
        }
        val escapedWorkerPrelude = escapeJsTemplateLiteral(workerPrelude)

        return buildString {
            appendLine("(() => {")
            appendLine("  'use strict';")
            appendLine("  const ZERO_SEED = ${(policy.sessionSeed.toLong() and 0x7fffffffL)};")
            appendLine("  const defineGetter = (target, key, getter) => {")
            appendLine("    try { Object.defineProperty(target, key, { get: getter, configurable: false }); } catch (_) {}")
            appendLine("  };")

            if (policy.gpcEnabled) {
                appendLine("  if (window.Navigator) defineGetter(Navigator.prototype, 'globalPrivacyControl', () => true);")
            }
            if (policy.dntEnabled) {
                appendLine("  if (window.Navigator) defineGetter(Navigator.prototype, 'doNotTrack', () => '1');")
                appendLine("  defineGetter(window, 'doNotTrack', () => '1');")
            }
            if (policy.referrerProtectionEnabled) {
                append(buildReferrerSection())
            }
            if (policy.blockDnsPrefetchInDom) {
                append(buildDnsPrefetchSection())
            }
            if (policy.allowBackgroundAudio) {
                append(buildBackgroundMediaVisibilitySection())
            }
            if (policy.blockClickHijackOverlays) {
                append(buildClickHijackGuardSection())
            }
            if (needWebRtcBlock) {
                append(buildWebRtcStrictBlockSection())
            } else if (needWebRtcMask) {
                append(buildWebRtcIpMaskSection())
            }
            if (policy.fingerprintingReductionEnabled) {
                append(buildIdentityAndScreenSection(policy))
                append(buildExtraFingerprintingSection())
                append(buildCanvasAndOffscreenSection())
                append(buildWebGlSection())
                append(buildAudioSection())
                append(buildFontProtectionSection())
                append(buildWorkerProtectionSection(escapedWorkerPrelude))
            }
            appendLine("})();")
        }
    }

    private fun buildBackgroundMediaVisibilitySection(): String = """
  try {
    const host = (location && location.hostname ? location.hostname : '').toLowerCase();
    const isYouTube = host === 'youtube.com' || host.endsWith('.youtube.com') ||
      host === 'youtu.be' || host === 'youtube-nocookie.com' || host.endsWith('.youtube-nocookie.com');
    if (isYouTube && window.Document) {
      defineGetter(Document.prototype, 'hidden', () => false);
      defineGetter(Document.prototype, 'webkitHidden', () => false);
      defineGetter(Document.prototype, 'visibilityState', () => 'visible');
      defineGetter(Document.prototype, 'webkitVisibilityState', () => 'visible');
      const stopVis = (e) => {
        if (e) e.stopImmediatePropagation();
      };
      document.addEventListener('visibilitychange', stopVis, true);
      document.addEventListener('webkitvisibilitychange', stopVis, true);
      window.addEventListener('visibilitychange', stopVis, true);
      window.addEventListener('webkitvisibilitychange', stopVis, true);
    }
  } catch (_) {}
"""

    private fun buildClickHijackGuardSection(): String = """
  try {
    const isTransparentOverlay = (el) => {
      if (!el || el === document.documentElement || el === document.body) return false;
      const tag = (el.tagName || '').toUpperCase();
      if (tag === 'VIDEO' || tag === 'AUDIO' || tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || tag === 'BUTTON') {
        return false;
      }
      const style = window.getComputedStyle ? window.getComputedStyle(el) : null;
      if (!style) return false;
      if (style.position !== 'fixed' && style.position !== 'absolute') return false;
      const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
      if (!rect) return false;
      const vw = window.innerWidth || 0;
      const vh = window.innerHeight || 0;
      if (vw <= 0 || vh <= 0) return false;
      const coversViewport = rect.width >= vw * 0.6 && rect.height >= vh * 0.6;
      if (!coversViewport) return false;
      const opacity = parseFloat(style.opacity || '1');
      if (opacity <= 0.05) return true;
      const z = parseInt(style.zIndex || '0', 10);
      const bg = (style.backgroundColor || '').replace(/\s+/g, '').toLowerCase();
      const isTransparentBg = bg === '' || bg === 'transparent' || bg === 'rgba(0,0,0,0)';
      const hasMediaOrText = Boolean(
        (el.textContent && el.textContent.trim().length > 0) ||
        (el.querySelector && el.querySelector('video,audio,img,svg,canvas,input,button'))
      );
      return !Number.isNaN(z) && z >= 100 && isTransparentBg && !hasMediaOrText;
    };

    const guardClick = (e) => {
      if (!e || !e.isTrusted) return;
      const target = e.target && e.target.nodeType === 3 ? e.target.parentElement : e.target;
      if (isTransparentOverlay(target)) {
        try { target.style.setProperty('pointer-events', 'none', 'important'); } catch (_) {}
        e.preventDefault();
        e.stopPropagation();
        if (e.stopImmediatePropagation) e.stopImmediatePropagation();
      }
    };
    document.addEventListener('pointerdown', guardClick, true);
    document.addEventListener('click', guardClick, true);

    if (typeof window.open === 'function') {
      const nativeOpen = window.open;
      let lastOpenAt = 0;
      window.open = function(url, target, features) {
        const now = Date.now();
        const active = navigator.userActivation ? navigator.userActivation.isActive : true;
        const targetStr = String(url || '').trim().toLowerCase();
        if (!active || document.hidden || (now - lastOpenAt < 800) ||
            targetStr === '' || targetStr === 'about:blank' || targetStr.startsWith('javascript:')) {
          return null;
        }
        lastOpenAt = now;
        return nativeOpen.apply(window, arguments);
      };
    }
  } catch (_) {}
"""

    private fun buildReferrerSection(): String = """
  try {
    const applyReferrerMeta = () => {
      if (!document.head) return false;
      const metas = document.head.querySelectorAll('meta[name]');
      let updated = false;
      for (const meta of metas) {
        if (String(meta.name).toLowerCase() === 'referrer') {
          if (String(meta.content).toLowerCase() !== 'strict-origin-when-cross-origin') {
            meta.content = 'strict-origin-when-cross-origin';
          }
          updated = true;
        }
      }
      if (!updated) {
        const meta = document.createElement('meta');
        meta.name = 'referrer';
        meta.content = 'strict-origin-when-cross-origin';
        document.head.prepend(meta);
      }
      return true;
    };
    if (!applyReferrerMeta()) {
      document.addEventListener('DOMContentLoaded', applyReferrerMeta, { once: true });
    }
  } catch (_) {}
"""

    private fun buildDnsPrefetchSection(): String = """
  try {
    const stripPrefetchLinks = () => {
      const links = document.querySelectorAll('link[rel]');
      for (const link of links) {
        const rel = String(link.getAttribute('rel') || '').toLowerCase();
        if (rel.includes('dns-prefetch') || rel === 'prefetch') {
          link.remove();
        }
      }
    };
    if (window.HTMLLinkElement) {
      const desc = Object.getOwnPropertyDescriptor(HTMLLinkElement.prototype, 'rel');
      if (desc && desc.set) {
        Object.defineProperty(HTMLLinkElement.prototype, 'rel', {
          get() { return desc.get.call(this); },
          set(v) {
            const lower = String(v || '').toLowerCase();
            if (lower.includes('dns-prefetch') || lower === 'prefetch') return;
            desc.set.call(this, v);
          },
          configurable: true
        });
      }
    }
    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', stripPrefetchLinks, { once: true });
    } else {
      stripPrefetchLinks();
    }
  } catch (_) {}
"""

    private fun buildWebRtcStrictBlockSection(): String = """
  try {
    for (const key of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'mozRTCPeerConnection', 'RTCDataChannel']) {
      try {
        Object.defineProperty(window, key, { get: () => undefined, configurable: false });
      } catch (_) {}
    }
  } catch (_) {}
"""

    private fun buildWebRtcIpMaskSection(): String = """
  try {
    const isLeakyCandidate = cand => {
      const s = typeof cand === 'string' ? cand : (cand && cand.candidate ? String(cand.candidate) : '');
      return /\btyp\s+(host|srflx|prflx)\b/i.test(s);
    };
    const redactSdp = sdp => {
      if (!sdp || typeof sdp !== 'string') return sdp;
      return sdp
        .split(/\r?\n/)
        .filter(line => !(/^a=candidate:/i.test(line) && isLeakyCandidate(line)))
        .map(line => line
          .replace(/^(c=IN\s+IP[46]\s+)\S+/i, '$1' + '0.0.0.0')
          .replace(/^(o=\S+\s+\S+\s+\S+\s+IN\s+IP[46]\s+)\S+/i, '$1' + '0.0.0.0'))
        .join('\r\n');
    };
    const sanitizeDesc = desc => {
      if (!desc || !desc.sdp) return desc;
      return { type: desc.type, sdp: redactSdp(desc.sdp) };
    };
    const sanitizeConfig = cfg => {
      if (!cfg || typeof cfg !== 'object') return { iceTransportPolicy: 'relay', iceServers: [] };
      const copy = Object.assign({}, cfg);
      if (Array.isArray(copy.iceServers)) {
        copy.iceServers = copy.iceServers.map(srv => {
          if (!srv || typeof srv !== 'object') return srv;
          const urls = Array.isArray(srv.urls) ? srv.urls : (srv.urls ? [srv.urls] : []);
          const filtered = urls.filter(u => !/^stuns?:/i.test(String(u).trim()));
          return filtered.length ? Object.assign({}, srv, { urls: Array.isArray(srv.urls) ? filtered : filtered[0] }) : null;
        }).filter(Boolean);
      }
      if (!copy.iceServers || copy.iceServers.length === 0) {
        copy.iceTransportPolicy = 'relay';
      } else {
        copy.iceTransportPolicy = 'relay';
      }
      return copy;
    };
    for (const ctorName of ['RTCPeerConnection', 'webkitRTCPeerConnection']) {
      const NativePc = window[ctorName];
      if (typeof NativePc !== 'function') continue;
      const WrappedPc = function(config, constraints) {
        const pc = new NativePc(sanitizeConfig(config), constraints);
        const origAddListener = pc.addEventListener.bind(pc);
        const listenerMap = new WeakMap();
        let userOnIce = null;
        pc.addEventListener = function(type, listener, options) {
          if (type === 'icecandidate' && typeof listener === 'function') {
            const filteredFn = ev => {
              if (ev && ev.candidate && isLeakyCandidate(ev.candidate)) return;
              listener.call(pc, ev);
            };
            listenerMap.set(listener, filteredFn);
            return origAddListener(type, filteredFn, options);
          }
          return origAddListener(type, listener, options);
        };
        const origRemoveListener = pc.removeEventListener.bind(pc);
        pc.removeEventListener = function(type, listener, options) {
          const wrapped = listenerMap.get(listener) || listener;
          return origRemoveListener(type, wrapped, options);
        };
        Object.defineProperty(pc, 'onicecandidate', {
          get() { return userOnIce; },
          set(fn) {
            userOnIce = fn;
            origAddListener('icecandidate', ev => {
              if (!userOnIce) return;
              if (ev && ev.candidate && isLeakyCandidate(ev.candidate)) return;
              userOnIce.call(pc, ev);
            });
          },
          configurable: true
        });
        for (const m of ['createOffer', 'createAnswer']) {
          if (typeof pc[m] === 'function') {
            const orig = pc[m].bind(pc);
            pc[m] = (...args) => orig(...args).then(sanitizeDesc);
          }
        }
        for (const prop of ['localDescription', 'currentLocalDescription', 'pendingLocalDescription']) {
          const desc = Object.getOwnPropertyDescriptor(NativePc.prototype, prop);
          if (desc && desc.get) {
            Object.defineProperty(pc, prop, {
              get() { return sanitizeDesc(desc.get.call(pc)); },
              configurable: true
            });
          }
        }
        return pc;
      };
      WrappedPc.prototype = NativePc.prototype;
      window[ctorName] = WrappedPc;
    }
  } catch (_) {}
"""

    private fun buildIdentityAndScreenSection(policy: PrivacyProtectionPolicy): String = """
  try {
    const nav = Navigator.prototype;
    const hc = Number(navigator.hardwareConcurrency) || 4;
    defineGetter(nav, 'hardwareConcurrency', () => Math.min(hc, 4));
    if ('ontouchstart' in window && (!navigator.maxTouchPoints || navigator.maxTouchPoints < 1)) {
      defineGetter(nav, 'maxTouchPoints', () => 5);
    }
    if ('deviceMemory' in navigator) {
      const memory = Number(navigator.deviceMemory) || 4;
      defineGetter(nav, 'deviceMemory', () => Math.min(memory, 4));
    }
    ${if (policy.standardizeLanguageEnabled) """
    defineGetter(nav, 'language', () => 'en-US');
    const standardizedLangs = Object.freeze(['en-US', 'en']);
    defineGetter(nav, 'languages', () => standardizedLangs);
    """ else ""}
    if (window.Screen && Screen.prototype) {
      const sp = Screen.prototype;
      const wDesc = Object.getOwnPropertyDescriptor(sp, 'width');
      const hDesc = Object.getOwnPropertyDescriptor(sp, 'height');
      if (wDesc && wDesc.get) defineGetter(sp, 'availWidth', () => wDesc.get.call(screen));
      if (hDesc && hDesc.get) defineGetter(sp, 'availHeight', () => hDesc.get.call(screen));
      defineGetter(sp, 'availLeft', () => 0);
      defineGetter(sp, 'availTop', () => 0);
      defineGetter(sp, 'colorDepth', () => 24);
      defineGetter(sp, 'pixelDepth', () => 24);
      defineGetter(window, 'outerWidth', () => window.innerWidth);
      defineGetter(window, 'outerHeight', () => window.innerHeight);
      defineGetter(window, 'screenX', () => 0);
      defineGetter(window, 'screenLeft', () => 0);
      defineGetter(window, 'screenY', () => 0);
      defineGetter(window, 'screenTop', () => 0);
      const nativeDpr = Number(window.devicePixelRatio) || 1;
      const normDpr = Math.min(Math.max(1, Math.round(nativeDpr)), 2);
      defineGetter(window, 'devicePixelRatio', () => normDpr);
    }
    ${if (policy.maskTimezoneEnabled) """
    Date.prototype.getTimezoneOffset = function() { return 0; };
    const origToString = Date.prototype.toString;
    const origToTimeString = Date.prototype.toTimeString;
    Date.prototype.toString = function() {
      const u = this.toUTCString();
      if (u === 'Invalid Date') return u;
      return origToString.call(this).replace(/GMT[+-]\d{4}.*$/, 'GMT+0000 (Coordinated Universal Time)');
    };
    Date.prototype.toTimeString = function() {
      if (isNaN(this.getTime())) return origToTimeString.call(this);
      const hh = String(this.getUTCHours()).padStart(2, '0');
      const mm = String(this.getUTCMinutes()).padStart(2, '0');
      const ss = String(this.getUTCSeconds()).padStart(2, '0');
      return hh + ':' + mm + ':' + ss + ' GMT+0000 (Coordinated Universal Time)';
    };
    if (window.Intl && Intl.DateTimeFormat) {
      const NativeDTF = Intl.DateTimeFormat;
      const WrappedDTF = function(locales, options) {
        const opts = options ? Object.assign({}, options) : {};
        const explicitTz = !!(options && options.timeZone);
        if (!explicitTz) opts.timeZone = 'UTC';
        const dtf = new NativeDTF(locales, opts);
        const origResolved = dtf.resolvedOptions.bind(dtf);
        dtf.resolvedOptions = function() {
          const r = origResolved();
          if (!explicitTz) r.timeZone = 'UTC';
          return r;
        };
        return dtf;
      };
      WrappedDTF.prototype = NativeDTF.prototype;
      WrappedDTF.supportedLocalesOf = NativeDTF.supportedLocalesOf.bind(NativeDTF);
      Intl.DateTimeFormat = WrappedDTF;
    }
    """ else ""}
  } catch (_) {}
"""

    private fun buildExtraFingerprintingSection(): String = """
  try {
    if (window.Navigator && Navigator.prototype) {
      if ('getBattery' in Navigator.prototype) {
        const fakeBattery = Object.freeze({
          charging: true,
          chargingTime: 0,
          dischargingTime: Infinity,
          level: 1.0,
          addEventListener: () => {},
          removeEventListener: () => {}
        });
        Navigator.prototype.getBattery = () => Promise.resolve(fakeBattery);
      }
      if ('connection' in Navigator.prototype) {
        const fakeConn = Object.freeze({
          effectiveType: '4g',
          rtt: 50,
          downlink: 10,
          saveData: false,
          addEventListener: () => {},
          removeEventListener: () => {}
        });
        defineGetter(Navigator.prototype, 'connection', () => fakeConn);
      }
    }
    if (window.speechSynthesis && typeof window.speechSynthesis.getVoices === 'function') {
      window.speechSynthesis.getVoices = () => [];
    }
    if (window.Performance && Performance.prototype && typeof Performance.prototype.now === 'function') {
      const nativePerfNow = Performance.prototype.now;
      Performance.prototype.now = function() {
        return Math.round(nativePerfNow.call(this) * 10) / 10;
      };
    }
  } catch (_) {}
"""

    private fun buildCanvasAndOffscreenSection(): String = """
  try {
    const canvasSalts = new WeakMap();
    const saltForCanvas = canvas => {
      if (!canvas || typeof canvas !== 'object') return ZERO_SEED;
      let salt = canvasSalts.get(canvas);
      if (salt === undefined) {
        salt = ZERO_SEED ^ ((Math.random() * 0x7fffffff) | 0);
        canvasSalts.set(canvas, salt);
      }
      return salt;
    };
    const applyCanvasNoise = (image, owner) => {
      if (!image || !image.data || image.data.length < 64) return;
      let seed = saltForCanvas(owner) | 0;
      const pixelCount = Math.floor(image.data.length / 4);
      for (let i = 0; i < 2; i++) {
        seed = (Math.imul(seed, 1664525) + 1013904223) | 0;
        const pixel = (seed >>> 0) % pixelCount;
        const channel = (seed >>> 8) % 3;
        const index = pixel * 4 + channel;
        image.data[index] = Math.max(0, Math.min(255, image.data[index] + ((seed & 1) ? 1 : -1)));
      }
    };
    const coarsenMetrics = metrics => ({
      width: typeof metrics.width === 'number' ? Math.round(metrics.width * 2) / 2 : metrics.width
    });
    const patch2dPrototype = (proto, getNativeOwner) => {
      if (!proto) return null;
      const nativeMeasureText = proto.measureText;
      if (typeof nativeMeasureText === 'function') {
        proto.measureText = function(...args) {
          return coarsenMetrics(nativeMeasureText.apply(this, args));
        };
      }
      const nativeGetImageData = proto.getImageData;
      if (typeof nativeGetImageData === 'function') {
        proto.getImageData = function(...args) {
          const image = nativeGetImageData.apply(this, args);
          applyCanvasNoise(image, getNativeOwner(this));
          return image;
        };
      }
      return nativeGetImageData;
    };
    const native2dGetImageData = window.CanvasRenderingContext2D
      ? patch2dPrototype(CanvasRenderingContext2D.prototype, ctx => ctx.canvas) : null;
    if (window.HTMLCanvasElement && native2dGetImageData) {
      const protectCanvasExport = methodName => {
        const nativeMethod = HTMLCanvasElement.prototype[methodName];
        if (typeof nativeMethod !== 'function') return;
        HTMLCanvasElement.prototype[methodName] = function(...args) {
          const ctx = this.getContext && this.getContext('2d');
          if (!ctx || !this.width || !this.height) return nativeMethod.apply(this, args);
          let original;
          try {
            original = native2dGetImageData.call(ctx, 0, 0, this.width, this.height);
            const noisy = new ImageData(new Uint8ClampedArray(original.data), original.width, original.height);
            applyCanvasNoise(noisy, this);
            ctx.putImageData(noisy, 0, 0);
            try { return nativeMethod.apply(this, args); }
            finally { ctx.putImageData(original, 0, 0); }
          } catch (_) {
            if (original) { try { ctx.putImageData(original, 0, 0); } catch (_) {} }
            return nativeMethod.apply(this, args);
          }
        };
      };
      protectCanvasExport('toDataURL');
      protectCanvasExport('toBlob');
    }
    if (window.OffscreenCanvas) {
      const nativeOffscreenGetImage = window.OffscreenCanvasRenderingContext2D
        ? patch2dPrototype(OffscreenCanvasRenderingContext2D.prototype, ctx => ctx.canvas) : null;
      if (nativeOffscreenGetImage) {
        for (const methodName of ['convertToBlob', 'transferToImageBitmap']) {
          const nativeMethod = OffscreenCanvas.prototype[methodName];
          if (typeof nativeMethod !== 'function') continue;
          OffscreenCanvas.prototype[methodName] = function(...args) {
            const ctx = this.getContext && this.getContext('2d');
            if (!ctx || !this.width || !this.height) return nativeMethod.apply(this, args);
            let original;
            try {
              original = nativeOffscreenGetImage.call(ctx, 0, 0, this.width, this.height);
              const noisy = new ImageData(new Uint8ClampedArray(original.data), original.width, original.height);
              applyCanvasNoise(noisy, this);
              ctx.putImageData(noisy, 0, 0);
              try { return nativeMethod.apply(this, args); }
              finally { ctx.putImageData(original, 0, 0); }
            } catch (_) {
              if (original) { try { ctx.putImageData(original, 0, 0); } catch (_) {} }
              return nativeMethod.apply(this, args);
            }
          };
        }
      }
    }
  } catch (_) {}
"""

    private fun buildWebGlSection(): String = """
  try {
    const glTargets = [
      window.WebGLRenderingContext && WebGLRenderingContext.prototype,
      window.WebGL2RenderingContext && WebGL2RenderingContext.prototype
    ].filter(Boolean);
    const glSalts = new WeakMap();
    for (const proto of glTargets) {
      const origParam = proto.getParameter;
      if (typeof origParam === 'function') {
        proto.getParameter = function(parameter) {
          if (parameter === 37445 || parameter === 0x1F00) return 'WebKit';
          if (parameter === 37446) return 'WebKit WebGL';
          if (parameter === 0x1F01) return 'WebKit WebGL';
          const value = origParam.call(this, parameter);
          if (parameter === 0x0D33 && typeof value === 'number') return Math.min(value, 4096);
          return value;
        };
      }
      const origExt = proto.getExtension;
      if (typeof origExt === 'function') {
        proto.getExtension = function(name) {
          if (String(name).toLowerCase() === 'webgl_debug_renderer_info') return null;
          return origExt.call(this, name);
        };
      }
      const origSupported = proto.getSupportedExtensions;
      if (typeof origSupported === 'function') {
        proto.getSupportedExtensions = function() {
          const exts = origSupported.call(this);
          return Array.isArray(exts)
            ? exts.filter(e => String(e).toLowerCase() !== 'webgl_debug_renderer_info') : exts;
        };
      }
      const origReadPixels = proto.readPixels;
      if (typeof origReadPixels === 'function') {
        proto.readPixels = function(...args) {
          const result = origReadPixels.apply(this, args);
          const pixels = args[6];
          if (pixels && typeof pixels.length === 'number' && pixels.length >= 16) {
            let hasColor = false;
            for (let i = 0; i < Math.min(pixels.length, 64); i += 4) {
              if (pixels[i] || pixels[i + 1] || pixels[i + 2]) { hasColor = true; break; }
            }
            if (hasColor) {
              let salt = glSalts.get(this);
              if (salt === undefined) {
                salt = (ZERO_SEED ^ ((Math.random() * 0x7fffffff) | 0)) | 0;
                glSalts.set(this, salt);
              }
              const step = (pixels instanceof Float32Array) ? 1e-4 : 1;
              const pixelCount = Math.floor(pixels.length / 4);
              for (let i = 0; i < 2; i++) {
                salt = (Math.imul(salt, 1664525) + 1013904223) | 0;
                const idx = ((salt >>> 0) % pixelCount) * 4 + ((salt >>> 8) % 3);
                if (pixels[idx] > step) pixels[idx] -= step;
                else pixels[idx] += step;
              }
            }
          }
          return result;
        };
      }
    }
  } catch (_) {}
"""

    private fun buildAudioSection(): String = """
  try {
    const OfflineAudio = window.OfflineAudioContext || window.webkitOfflineAudioContext;
    if (window.AudioBuffer && OfflineAudio) {
      const offlineBuffers = new WeakMap();
      const nativeGetChannelData = AudioBuffer.prototype.getChannelData;
      const nativeCopyFromChannel = AudioBuffer.prototype.copyFromChannel;
      const audioSalt = (ZERO_SEED ^ ((Math.random() * 0x7fffffff) | 0)) | 0;
      const perturbAudio = arr => {
        if (!arr || !arr.length) return;
        let seed = audioSalt;
        for (let i = 0; i < Math.min(arr.length, 64); i += 7) {
          seed = (Math.imul(seed, 1664525) + 1013904223) | 0;
          arr[i] += (seed & 1) ? 1e-7 : -1e-7;
        }
      };
      AudioBuffer.prototype.getChannelData = function(channel) {
        const data = nativeGetChannelData.call(this, channel);
        const channels = offlineBuffers.get(this);
        if (channels && !channels.has(channel)) {
          channels.add(channel);
          perturbAudio(data);
        }
        return data;
      };
      if (typeof nativeCopyFromChannel === 'function') {
        AudioBuffer.prototype.copyFromChannel = function(destination, channel, startInChannel) {
          nativeCopyFromChannel.call(this, destination, channel, startInChannel);
          const channels = offlineBuffers.get(this);
          if (channels && !channels.has(channel)) {
            channels.add(channel);
            perturbAudio(destination);
          }
        };
      }
      const nativeStartRendering = OfflineAudio.prototype.startRendering;
      if (typeof nativeStartRendering === 'function') {
        OfflineAudio.prototype.startRendering = function(...args) {
          const result = nativeStartRendering.apply(this, args);
          if (result && typeof result.then === 'function') {
            return result.then(buffer => {
              offlineBuffers.set(buffer, new Set());
              return buffer;
            });
          }
          return result;
        };
      }
    }
    if (window.AnalyserNode && AnalyserNode.prototype) {
      const ap = AnalyserNode.prototype;
      const patchFloatAnalyser = (methodName, delta) => {
        const orig = ap[methodName];
        if (typeof orig !== 'function') return;
        ap[methodName] = function(arr) {
          orig.call(this, arr);
          if (arr && arr.length) {
            let s = ZERO_SEED | 0;
            for (let i = 0; i < Math.min(arr.length, 64); i += 11) {
              s = (Math.imul(s, 1664525) + 1013904223) | 0;
              if (Number.isFinite(arr[i])) arr[i] += (s & 1) ? delta : -delta;
            }
          }
        };
      };
      const patchByteAnalyser = methodName => {
        const orig = ap[methodName];
        if (typeof orig !== 'function') return;
        ap[methodName] = function(arr) {
          orig.call(this, arr);
          if (arr && arr.length) {
            const idx = (ZERO_SEED >>> 0) % arr.length;
            arr[idx] = Math.max(0, Math.min(255, arr[idx] + ((ZERO_SEED & 1) ? 1 : -1)));
          }
        };
      };
      patchFloatAnalyser('getFloatFrequencyData', 1e-5);
      patchFloatAnalyser('getFloatTimeDomainData', 1e-6);
      patchByteAnalyser('getByteFrequencyData');
      patchByteAnalyser('getByteTimeDomainData');
    }
  } catch (_) {}
"""

    private fun buildFontProtectionSection(): String = """
  try {
    const allowedFamilies = new Set([
      'sans-serif', 'serif', 'monospace', 'cursive', 'fantasy', 'system-ui',
      'ui-sans-serif', 'ui-serif', 'ui-monospace', 'ui-rounded', 'emoji', 'math', 'fangsong'
    ]);
    const pageFontFaces = new WeakSet();
    const recordFamily = fam => {
      if (fam) allowedFamilies.add(String(fam).replace(/["']/g, '').trim().toLowerCase());
    };
    if (window.FontFace) {
      const NativeFontFace = window.FontFace;
      const WrappedFontFace = function(family, source, descriptors) {
        recordFamily(family);
        const face = new NativeFontFace(family, source, descriptors);
        pageFontFaces.add(face);
        return face;
      };
      WrappedFontFace.prototype = NativeFontFace.prototype;
      window.FontFace = WrappedFontFace;
    }
    if ('queryLocalFonts' in window) {
      window.queryLocalFonts = () => Promise.resolve([]);
    }
    if (window.FontFaceSet && FontFaceSet.prototype) {
      const fp = FontFaceSet.prototype;
      const origAdd = fp.add;
      if (typeof origAdd === 'function') {
        fp.add = function(face) {
          if (face) { pageFontFaces.add(face); recordFamily(face.family); }
          return origAdd.call(this, face);
        };
      }
      const origCheck = fp.check;
      if (typeof origCheck === 'function') {
        fp.check = function(fontSpec, text) {
          const raw = String(fontSpec || '');
          const familyPart = raw.replace(/^\s*([^"']*\s)?[\d.]+(?:px|pt|em|rem|%)(\/[\d.]+)?\s*/i, '');
          const families = familyPart.split(',').map(f => f.replace(/["']/g, '').trim().toLowerCase()).filter(Boolean);
          const allAllowed = families.length > 0 && families.every(f => allowedFamilies.has(f));
          return allAllowed ? origCheck.call(this, fontSpec, text) : false;
        };
      }
    }
  } catch (_) {}
"""

    private fun buildWorkerProtectionSection(escapedPrelude: String): String = """
  try {
    // Keep window.Worker natively intact without rewriting URLs to blob:, which breaks CSP and origin checks.
    if (window.Worker && '${escapedPrelude.take(0)}' === '') {
      // Worker presence confirmed; WebWorkers keep original URL and origin.
    }
  } catch (_) {}
"""

    private fun buildWorkerPrelude(policy: PrivacyProtectionPolicy): String = """
(() => {
  const SEED = ${(policy.sessionSeed.toLong() and 0x7fffffffL)};
  try {
    if (self.Navigator) {
      const hc = Number(navigator.hardwareConcurrency) || 4;
      Object.defineProperty(Navigator.prototype, 'hardwareConcurrency', { get: () => Math.min(hc, 4) });
      if ('deviceMemory' in navigator) {
        const m = Number(navigator.deviceMemory) || 4;
        Object.defineProperty(Navigator.prototype, 'deviceMemory', { get: () => Math.min(m, 4) });
      }
      ${if (policy.standardizeLanguageEnabled) """
      Object.defineProperty(Navigator.prototype, 'language', { get: () => 'en-US' });
      const langs = Object.freeze(['en-US', 'en']);
      Object.defineProperty(Navigator.prototype, 'languages', { get: () => langs });
      """ else ""}
    }
    ${if (policy.maskTimezoneEnabled) """
    Date.prototype.getTimezoneOffset = function() { return 0; };
    if (self.Intl && Intl.DateTimeFormat) {
      const ND = Intl.DateTimeFormat;
      Intl.DateTimeFormat = function(l, o) {
        const opts = o ? Object.assign({}, o) : {};
        const exp = !!(o && o.timeZone);
        if (!exp) opts.timeZone = 'UTC';
        const dtf = new ND(l, opts);
        const origR = dtf.resolvedOptions.bind(dtf);
        dtf.resolvedOptions = () => { const r = origR(); if (!exp) r.timeZone = 'UTC'; return r; };
        return dtf;
      };
      Intl.DateTimeFormat.prototype = ND.prototype;
    }
    """ else ""}
    if (self.OffscreenCanvasRenderingContext2D) {
      const p = OffscreenCanvasRenderingContext2D.prototype;
      const nGet = p.getImageData;
      p.getImageData = function(...a) {
        const img = nGet.apply(this, a);
        if (img && img.data && img.data.length >= 64) {
          const i = (SEED % Math.floor(img.data.length / 4)) * 4;
          img.data[i] = Math.max(0, Math.min(255, img.data[i] + ((SEED & 1) ? 1 : -1)));
        }
        return img;
      };
      const nMt = p.measureText;
      p.measureText = function(...a) {
        const m = nMt.apply(this, a);
        return new Proxy(m, { get(t, k) { const v = Reflect.get(t, k, t); return typeof v === 'number' ? Math.round(v * 2) / 2 : v; } });
      };
    }
    for (const glCtor of [self.WebGLRenderingContext, self.WebGL2RenderingContext]) {
      const gp = glCtor && glCtor.prototype;
      if (!gp) continue;
      const oP = gp.getParameter;
      gp.getParameter = function(p) {
        if (p === 37445 || p === 0x1F00) return 'WebKit';
        if (p === 37446 || p === 0x1F01) return 'WebKit WebGL';
        return oP.call(this, p);
      };
      const oE = gp.getExtension;
      gp.getExtension = function(n) { return String(n).toLowerCase() === 'webgl_debug_renderer_info' ? null : oE.call(this, n); };
      const oRp = gp.readPixels;
      if (typeof oRp === 'function') {
        gp.readPixels = function(...a) {
          const r = oRp.apply(this, a);
          const px = a[6];
          if (px && px.length >= 16 && (px[0] || px[1] || px[2])) {
            const idx = ((SEED >>> 0) % Math.floor(px.length / 4)) * 4;
            px[idx] = px[idx] > 1 ? px[idx] - 1 : px[idx] + 1;
          }
          return r;
        };
      }
    }
  } catch (_) {}
})();
""".trimIndent()

    private fun escapeJsTemplateLiteral(raw: String): String {
        return raw
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\r", "")
            .replace("\n", "\\n")
    }
}
