const C = 'vetel-321b35b1d2', FILES = ['./', 'app.js', 'jel.html', 'jel.js', 'manifest.webmanifest', 'icon.png']
self.addEventListener('install', e => e.waitUntil(caches.open(C).then(c => c.addAll(FILES)).then(() => self.skipWaiting())))
self.addEventListener('activate', e => e.waitUntil(caches.keys().then(k => Promise.all(k.filter(x => x.startsWith('vetel-') && x !== C).map(x => caches.delete(x)))).then(() => self.clients.claim())))
self.addEventListener('fetch', e => {
  if (e.request.method !== 'GET' || new URL(e.request.url).origin !== location.origin) return
  if (e.request.mode === 'navigate' || /\.js$/.test(new URL(e.request.url).pathname)) return e.respondWith( // friss valtozat, ha van net
    Promise.race([fetch(e.request, { cache: 'no-cache' }).then(r => { if (!r.ok) throw 0; const k = r.clone(); caches.open(C).then(c => c.put(e.request, k)); return r }), new Promise((_, n) => setTimeout(n, 3000))])
      .catch(() => caches.open(C).then(c => c.match(e.request, { ignoreSearch: true })).then(r => r || fetch(e.request))))
  e.respondWith(caches.open(C).then(c => c.match(e.request, { ignoreSearch: true })).then(r => r || fetch(e.request)))
})
