import { registerPlugin, Capacitor } from '@capacitor/core';
import './styles.css';

const Monitoring = registerPlugin('Monitoring');
const MERAPI = { lat: -7.5407, lon: 110.4457 };
const RADIUS_KM = 150;
const REFRESH_MS = 5 * 60 * 1000;
const BMKG_URL = 'https://www.bmkg.go.id/publik/gempa';
const USGS_URL = 'https://earthquake.usgs.gov/fdsnws/event/1/query?format=geojson&latitude=-7.5407&longitude=110.4457&maxradiuskm=150&starttime=' + encodeURIComponent(new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString()) + '&orderby=time&limit=100';

const $ = (id) => document.getElementById(id);
let map;
let quakeLayer;
let lastRefresh = null;
let nextRefreshTimer = null;
let serviceActive = false;
let toastTimer;

function showToast(message) {
  const el = $('toast');
  el.textContent = message;
  el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.remove('show'), 4200);
}

function distanceKm(lat1, lon1, lat2, lon2) {
  const rad = (v) => v * Math.PI / 180;
  const dLat = rad(lat2 - lat1);
  const dLon = rad(lon2 - lon1);
  const a = Math.sin(dLat / 2) ** 2 + Math.cos(rad(lat1)) * Math.cos(rad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

function parseCoordinate(value, axis) {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (value === null || value === undefined) return null;
  const text = String(value).trim().toUpperCase().replace(',', '.');
  const match = text.match(/-?\d+(?:\.\d+)?/);
  if (!match) return null;
  let n = Number(match[0]);
  if (/LS|\bS\b|\bSELATAN\b|\bBB\b|\bBARAT\b/.test(text)) n = -Math.abs(n);
  if (/LU|\bN\b|\bUTARA\b|\bBT\b|\bTIMUR\b/.test(text)) n = Math.abs(n);
  if (axis === 'lat' && /BT|BB|TIMUR|BARAT/.test(text)) return null;
  if (axis === 'lon' && /LS|LU|SELATAN|UTARA/.test(text)) return null;
  return n;
}

function findBMKGEvent(value, depth = 0) {
  if (!value || depth > 8) return null;
  if (Array.isArray(value)) {
    for (const item of value) {
      const found = findBMKGEvent(item, depth + 1);
      if (found) return found;
    }
    return null;
  }
  if (typeof value === 'object') {
    const keys = Object.keys(value);
    const hasMagnitude = keys.some((k) => k.toLowerCase() === 'magnitude');
    const hasLocation = keys.some((k) => ['lintang', 'coordinates', 'bujur'].includes(k.toLowerCase()));
    if (hasMagnitude && hasLocation) return value;
    for (const item of Object.values(value)) {
      const found = findBMKGEvent(item, depth + 1);
      if (found) return found;
    }
  }
  return null;
}

function objectValue(obj, key) {
  const match = Object.keys(obj || {}).find((k) => k.toLowerCase() === key.toLowerCase());
  return match ? obj[match] : undefined;
}

function normalizeBMKG(payload) {
  const raw = findBMKGEvent(payload);
  if (!raw) return null;
  let lat = parseCoordinate(objectValue(raw, 'Lintang'), 'lat');
  let lon = parseCoordinate(objectValue(raw, 'Bujur'), 'lon');
  const coords = objectValue(raw, 'Coordinates') ?? objectValue(raw, 'Coordinate');
  if ((lat === null || lon === null) && typeof coords === 'string') {
    const parts = coords.split(',').map((x) => x.trim());
    if (parts.length >= 2) {
      lat = parseCoordinate(parts[0], 'lat');
      lon = parseCoordinate(parts[1], 'lon');
    }
  }
  const mag = Number(objectValue(raw, 'Magnitude'));
  if (!Number.isFinite(mag) || lat === null || lon === null) return null;
  const dateText = objectValue(raw, 'DateTime') || objectValue(raw, 'Tanggal') || new Date().toISOString();
  const time = Date.parse(dateText) || Date.now();
  const distance = distanceKm(MERAPI.lat, MERAPI.lon, lat, lon);
  return {
    id: `BMKG-${time}-${mag}-${lat}-${lon}`,
    source: 'BMKG',
    mag,
    lat,
    lon,
    depth: Number.parseFloat(objectValue(raw, 'Kedalaman')) || null,
    place: objectValue(raw, 'Wilayah') || 'Gempa terdeteksi BMKG',
    time,
    url: 'https://www.bmkg.go.id/data/gempabumi',
    distance,
  };
}

function normalizeUSGS(payload) {
  const features = Array.isArray(payload?.features) ? payload.features : [];
  return features.map((feature) => {
    const p = feature.properties || {};
    const c = feature.geometry?.coordinates || [];
    const lon = Number(c[0]);
    const lat = Number(c[1]);
    const depth = Number(c[2]);
    if (!Number.isFinite(lat) || !Number.isFinite(lon)) return null;
    return {
      id: `USGS-${feature.id}`,
      source: 'USGS',
      mag: Number(p.mag) || 0,
      lat,
      lon,
      depth: Number.isFinite(depth) ? depth : null,
      place: p.place || 'Lokasi tidak tersedia',
      time: Number(p.time) || Date.now(),
      url: p.url || 'https://earthquake.usgs.gov/earthquakes/map/',
      distance: distanceKm(MERAPI.lat, MERAPI.lon, lat, lon),
    };
  }).filter(Boolean);
}

async function fetchJSON(url, timeoutMs = 14000) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetch(url, { signal: controller.signal, cache: 'no-store', headers: { Accept: 'application/json' } });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    return await response.json();
  } finally {
    clearTimeout(timeout);
  }
}

function initMap() {
  if (!window.L || map) return;
  map = L.map('map', { scrollWheelZoom: false }).setView([MERAPI.lat, MERAPI.lon], 8);
  L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 18,
    attribution: '&copy; OpenStreetMap contributors',
  }).addTo(map);
  L.circle([MERAPI.lat, MERAPI.lon], { radius: RADIUS_KM * 1000, color: '#d58a3d', weight: 1.5, dashArray: '6 7', fillColor: '#d58a3d', fillOpacity: 0.04 }).addTo(map)
    .bindPopup('Radius pencarian katalog 150 km. Bukan zona bahaya atau rekomendasi evakuasi.');
  L.marker([MERAPI.lat, MERAPI.lon]).addTo(map).bindPopup('<b>Gunung Merapi</b><br>7.5407° LS · 110.4457° BT');
  quakeLayer = L.layerGroup().addTo(map);
}

function magnitudeClass(mag) {
  if (mag >= 5) return 'legend-large';
  if (mag >= 3) return 'legend-medium';
  return 'legend-small';
}

function renderMap(events) {
  initMap();
  if (!map || !quakeLayer) return;
  quakeLayer.clearLayers();
  events.forEach((event) => {
    const cls = magnitudeClass(event.mag);
    const color = cls === 'legend-large' ? '#d65d4b' : cls === 'legend-medium' ? '#e2a04d' : '#67a6a1';
    const marker = L.circleMarker([event.lat, event.lon], {
      radius: Math.max(5, Math.min(13, 4 + event.mag * 1.5)),
      color,
      weight: 1.5,
      fillColor: color,
      fillOpacity: 0.78,
    });
    marker.bindPopup(`<b>${event.source} · M ${event.mag.toFixed(1)}</b><br>${escapeHTML(event.place)}<br>Jarak: ${event.distance.toFixed(1)} km<br>${new Date(event.time).toLocaleString('id-ID')}`);
    marker.addTo(quakeLayer);
  });
}

function escapeHTML(value) {
  return String(value).replace(/[&<>'"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', "'": '&#39;', '"': '&quot;' })[c]);
}

function renderEvents(events) {
  const list = $('eventList');
  if (!events.length) {
    list.innerHTML = '<div class="empty-state">Belum ada kejadian dalam radius dan periode pencarian berdasarkan katalog yang berhasil diakses.</div>';
    return;
  }
  list.innerHTML = events.slice(0, 12).map((event) => {
    const timeText = new Date(event.time).toLocaleString('id-ID', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' });
    return `<a class="event-row" href="${escapeHTML(event.url)}" target="_blank" rel="noopener">
      <div class="event-mag ${magnitudeClass(event.mag)}">${event.mag.toFixed(1)}</div>
      <div class="event-main"><strong>${escapeHTML(event.place)}</strong><span>${timeText} WIB · ${event.source}</span></div>
      <div class="event-distance">${event.distance.toFixed(0)}<small>km</small></div>
    </a>`;
  }).join('');
}

function updateMetrics(events, sourceResults) {
  $('eventCount').textContent = String(events.filter((e) => e.source === 'USGS').length);
  if (events.length) {
    const max = [...events].sort((a, b) => b.mag - a.mag)[0];
    const nearest = [...events].sort((a, b) => a.distance - b.distance)[0];
    $('maxMagnitude').textContent = `M ${max.mag.toFixed(1)}`;
    $('maxMagnitudeCaption').textContent = `${max.source} · ${max.place}`;
    $('nearestDistance').textContent = `${nearest.distance.toFixed(1)} km`;
    $('nearestCaption').textContent = `${nearest.source} · M ${nearest.mag.toFixed(1)}`;
  } else {
    $('maxMagnitude').textContent = '—';
    $('maxMagnitudeCaption').textContent = 'Belum ada kejadian pada hasil pencarian';
    $('nearestDistance').textContent = '—';
    $('nearestCaption').textContent = 'Belum ada episenter terdeteksi';
  }
  const good = sourceResults.filter((r) => r.status === 'fulfilled').length;
  $('sourceHealth').textContent = `${good}/2 aktif`;
  $('sourceCaption').textContent = good === 2 ? 'BMKG dan USGS berhasil diakses' : good === 1 ? 'Satu sumber berhasil diakses; periksa koneksi' : 'Sumber data tidak dapat diakses';
  $('connectionLabel').textContent = good > 0 ? 'Koneksi sumber data tersedia' : 'Koneksi sumber data terganggu';
  $('connectionLabel').parentElement.classList.toggle('offline', good === 0);
}

async function refreshData({ silent = false } = {}) {
  $('refreshButton').disabled = true;
  $('refreshButton').textContent = 'Memuat…';
  const [bmkgResult, usgsResult] = await Promise.allSettled([fetchJSON(BMKG_URL), fetchJSON(USGS_URL)]);
  const events = [];
  if (bmkgResult.status === 'fulfilled') {
    const bmkgEvent = normalizeBMKG(bmkgResult.value);
    if (bmkgEvent && bmkgEvent.distance <= RADIUS_KM) events.push(bmkgEvent);
  }
  if (usgsResult.status === 'fulfilled') events.push(...normalizeUSGS(usgsResult.value).filter((e) => e.distance <= RADIUS_KM));
  const unique = [...new Map(events.map((e) => [e.id, e])).values()].sort((a, b) => b.time - a.time);
  renderMap(unique);
  renderEvents(unique);
  updateMetrics(unique, [bmkgResult, usgsResult]);
  lastRefresh = new Date();
  $('lastUpdated').textContent = lastRefresh.toLocaleTimeString('id-ID', { hour: '2-digit', minute: '2-digit', second: '2-digit' }) + ' WIB';
  $('refreshButton').disabled = false;
  $('refreshButton').textContent = '⟳ Perbarui data';
  localStorage.setItem('merapi-watch-last', JSON.stringify({ savedAt: Date.now(), events: unique }));
  scheduleCountdown();
  if (!silent && events.length) showToast(`Pembaruan selesai. ${unique.length} kejadian masuk hasil pantauan.`);
  if (!silent && !events.length && bmkgResult.status === 'rejected' && usgsResult.status === 'rejected') {
    showToast('Kedua sumber gagal diakses. Periksa koneksi internet atau coba lagi.');
  }
}

function restoreCache() {
  try {
    const saved = JSON.parse(localStorage.getItem('merapi-watch-last') || 'null');
    if (saved?.events) {
      renderMap(saved.events);
      renderEvents(saved.events);
      $('lastUpdated').textContent = `${new Date(saved.savedAt).toLocaleTimeString('id-ID')} WIB (cache)`;
    }
  } catch { /* abaikan cache rusak */ }
}

function scheduleCountdown() {
  clearInterval(nextRefreshTimer);
  const nextAt = Date.now() + REFRESH_MS;
  nextRefreshTimer = setInterval(() => {
    const seconds = Math.max(0, Math.ceil((nextAt - Date.now()) / 1000));
    $('refreshCountdown').textContent = `· pemeriksaan berikutnya sekitar ${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
    if (seconds <= 0) clearInterval(nextRefreshTimer);
  }, 1000);
}

async function setBackgroundMonitoring() {
  const isNative = Capacitor.isNativePlatform();
  if (!isNative) {
    showToast('Layanan latar belakang permanen memerlukan aplikasi Android. Browser hanya memperbarui saat halaman aktif.');
    return;
  }
  try {
    if (!serviceActive) {
      if (Monitoring.requestNotifications) await Monitoring.requestNotifications();
      await Monitoring.start({ radiusKm: RADIUS_KM, minMagnitude: 2.0, intervalMinutes: 5 });
      serviceActive = true;
      $('backgroundButton').textContent = '■ Hentikan pemantauan latar belakang';
      $('backgroundButton').classList.add('is-active');
      showToast('Pemantauan latar belakang dimulai. Notifikasi permanen akan tampil di Android.');
    } else {
      await Monitoring.stop();
      serviceActive = false;
      $('backgroundButton').textContent = '▶ Aktifkan pemantauan latar belakang';
      $('backgroundButton').classList.remove('is-active');
      showToast('Pemantauan latar belakang dihentikan.');
    }
  } catch (error) {
    showToast(`Layanan Android gagal dijalankan: ${error?.message || 'kesalahan tidak diketahui'}`);
  }
}

async function restoreServiceState() {
  if (!Capacitor.isNativePlatform()) return;
  try {
    const state = await Monitoring.getStatus();
    serviceActive = Boolean(state?.running);
    if (serviceActive) {
      $('backgroundButton').textContent = '■ Hentikan pemantauan latar belakang';
      $('backgroundButton').classList.add('is-active');
    }
  } catch { /* plugin Android belum dipasang */ }
}

$('refreshButton').addEventListener('click', () => refreshData());
$('backgroundButton').addEventListener('click', setBackgroundMonitoring);

document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible') refreshData({ silent: true });
});

if ('serviceWorker' in navigator && !Capacitor.isNativePlatform()) {
  window.addEventListener('load', () => navigator.serviceWorker.register('/sw.js').catch(() => {}));
}

restoreCache();
initMap();
restoreServiceState();
refreshData({ silent: true });
setInterval(() => {
  if (document.visibilityState === 'visible') refreshData({ silent: true });
}, REFRESH_MS);
