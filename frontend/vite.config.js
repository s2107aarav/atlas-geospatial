import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import path from 'path'
import { fileURLToPath } from 'url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))

const target = process.env.ATLAS_API_PROXY_TARGET || 'http://127.0.0.1:8080'
const apiKey = process.env.ATLAS_PROXY_API_KEY
const proxy = {
  '/api/': {
    target,
    changeOrigin: true,
    ...(apiKey && {
      headers: { 'X-API-Key': apiKey },
      configure: serverProxy => serverProxy.on('proxyReq', request => request.removeHeader('Origin')),
    }),
  },
}

function protectLocalProxy() {
  const attach = ({ middlewares }) => {
    if (!apiKey) return
    middlewares.use((req, res, next) => {
      if (!req.url?.startsWith('/api/')) return next()
      const host = req.headers.host || ''
      const origin = req.headers.origin
      const localHost = /^(localhost|127\.0\.0\.1|\[::1\])(?::\d+)?$/.test(host)
      if (!localHost || req.headers['sec-fetch-site'] === 'cross-site' ||
          (origin && origin !== `http://${host}`)) {
        res.statusCode = 403
        return res.end('Local Atlas API proxy requires a same-origin request')
      }
      next()
    })
  }
  return { name: 'atlas-local-api', configureServer: attach, configurePreviewServer: attach }
}

export default defineConfig({
  plugins: [react(), protectLocalProxy()],
  server: { host: '127.0.0.1', proxy },
  preview: { host: '127.0.0.1', proxy },
  resolve: {
    alias: [
      { find: /^lucide-react$/, replacement: path.resolve(__dirname, './src/icons.js') }
    ]
  },
  build: {
    chunkSizeWarningLimit: 2500,
    sourcemap: false
  }
})
