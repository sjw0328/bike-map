/* 앱(APK) 전용 연결 코드: 웹뷰에 없는 기능을 안드로이드 기능으로 바꿔 끼움 */
(function () {
  const N = window.Native;
  if (!N) return;

  /* ---------- 위치: 안드로이드 GPS를 직접 사용 (화면 꺼져도 주행 중엔 계속 받음) ---------- */
  const cbs = {};
  let seq = 1;
  const mk = o => ({
    coords: { latitude: o.lat, longitude: o.lng, altitude: o.alt, accuracy: o.acc,
      altitudeAccuracy: o.altAcc, heading: o.head, speed: o.spd },
    timestamp: o.t
  });
  const errObj = (code, msg) => ({ code, message: msg || '', PERMISSION_DENIED: 1, POSITION_UNAVAILABLE: 2, TIMEOUT: 3 });
  function arm(id) {
    const c = cbs[id];
    if (!c || !(c.timeout > 0) || !isFinite(c.timeout)) return;
    clearTimeout(c.tm);
    c.tm = setTimeout(() => {
      if (!cbs[id]) return;
      if (c.once) { delete cbs[id]; N.geoStop(id); } else arm(id);
      if (c.no) try { c.no(errObj(3, 'timeout')); } catch (e) {}
    }, c.timeout);
  }
  function deliver(id, p) {
    const c = cbs[id];
    if (!c) return;
    if (c.once) { clearTimeout(c.tm); delete cbs[id]; N.geoStop(id); } else arm(id);
    try { c.ok(p); } catch (e) { setTimeout(() => { throw e; }); }
  }
  window.__geo = {
    fix(o, only) {
      const p = mk(o);
      if (only) deliver(only, p);
      else Object.keys(cbs).forEach(id => deliver(+id, p));
    },
    denied() {
      Object.keys(cbs).forEach(id => {
        const c = cbs[id]; clearTimeout(c.tm); delete cbs[id]; N.geoStop(+id);
        if (c.no) try { c.no(errObj(1, 'denied')); } catch (e) {}
      });
    }
  };
  const geo = {
    getCurrentPosition(ok, no, opt) {
      opt = opt || {};
      const id = seq++;
      cbs[id] = { ok, no, once: true, timeout: opt.timeout };
      arm(id);
      N.geoStart(id, false, opt.maximumAge > 0 ? Math.min(opt.maximumAge, 2e9) : 0);
    },
    watchPosition(ok, no, opt) {
      opt = opt || {};
      const id = seq++;
      cbs[id] = { ok, no, once: false, timeout: opt.timeout };
      arm(id);
      N.geoStart(id, true, 0);
      return id;
    },
    clearWatch(id) {
      const c = cbs[id];
      if (!c) return;
      clearTimeout(c.tm); delete cbs[id]; N.geoStop(id);
    }
  };
  Object.defineProperty(navigator, 'geolocation', { value: geo, configurable: true });
  if (navigator.permissions && navigator.permissions.query) {
    const q = navigator.permissions.query.bind(navigator.permissions);
    navigator.permissions.query = d =>
      d && d.name === 'geolocation' ? Promise.resolve({ state: N.geoPerm(), onchange: null }) : q(d);
  }

  /* ---------- 음성 안내: 안드로이드 TTS ---------- */
  function Utter(t) { this.text = t || ''; this.lang = 'ko-KR'; this.voice = null; this.rate = 1; this.pitch = 1; this.volume = 1; }
  const voices = [{ lang: 'ko-KR', name: 'Android', voiceURI: 'android', default: true, localService: true }];
  const synth = {
    speak(u) { N.speak(String(u && u.text || ''), +(u && u.rate) || 1); },
    cancel() { N.stopSpeak(); },
    pause() {}, resume() {},
    getVoices() { return voices; },
    speaking: false, pending: false, paused: false, onvoiceschanged: null,
    addEventListener() {}, removeEventListener() {}
  };
  Object.defineProperty(window, 'SpeechSynthesisUtterance', { value: Utter, configurable: true, writable: true });
  Object.defineProperty(window, 'speechSynthesis', { value: synth, configurable: true, writable: true });

  /* ---------- 화면 켜 둠 ---------- */
  Object.defineProperty(navigator, 'wakeLock', {
    configurable: true,
    value: {
      request: async () => {
        N.keepScreen(true);
        let rel = false;
        return {
          type: 'screen', onrelease: null,
          get released() { return rel; },
          release: async () => { if (!rel) { rel = true; N.keepScreen(false); } },
          addEventListener() {}, removeEventListener() {}
        };
      }
    }
  });

  /* ---------- 진동 ---------- */
  Object.defineProperty(navigator, 'vibrate', {
    configurable: true,
    value: p => { try { N.vibrate(JSON.stringify(p == null ? 0 : p)); } catch (e) {} return true; }
  });

  /* ---------- GPX 저장: 폰의 다운로드 폴더로 ---------- */
  const click = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    if (this.hasAttribute('download') && /^(blob|data):/.test(this.href)) {
      const name = this.download || 'file';
      fetch(this.href).then(r => r.blob())
        .then(b => b.text().then(t => N.save(name, b.type || 'application/octet-stream', t)))
        .catch(() => {});
      return;
    }
    return click.call(this);
  };

  /* ---------- 상태바 색을 화면 테마에 맞춤 ---------- */
  document.addEventListener('DOMContentLoaded', () => {
    const m = document.querySelector('meta[name=theme-color]');
    const bar = () => { if (m) N.setBar(m.content); };
    bar();
    if (m) new MutationObserver(bar).observe(m, { attributes: true });
  });
})();
