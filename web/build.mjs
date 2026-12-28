import { build } from 'esbuild'
import { createHash } from 'crypto'
import { copyFileSync, mkdirSync, readFileSync, writeFileSync } from 'fs'
mkdirSync('dist', { recursive: true })
await build({ entryPoints: ['src/app.js', 'src/jel.js'], bundle: true, minify: true, format: 'esm', target: 'es2022', outdir: 'dist', define: { global: 'globalThis' } })
copyFileSync('src/index.html', 'dist/index.html'); copyFileSync('src/jel.html', 'dist/jel.html'); copyFileSync('src/icon.png', 'dist/icon.png')
writeFileSync('dist/manifest.webmanifest', JSON.stringify({ name: 'Vétel', short_name: 'Vétel', start_url: './', scope: './', display: 'standalone', orientation: 'portrait', background_color: '#23403a', theme_color: '#23403a', icons: [{ src: 'icon.png', sizes: '512x512', type: 'image/png' }] }))
const v = createHash('sha256').update(readFileSync('dist/app.js')).update(readFileSync('dist/index.html')).update(readFileSync('dist/jel.html')).update(readFileSync('dist/jel.js')).digest('hex').slice(0, 10)
writeFileSync('dist/sw.js', readFileSync('src/sw.js', 'utf8').replace('__V__', v))
