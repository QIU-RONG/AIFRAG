import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  test: {
    environment: 'jsdom',
  },
  build: {
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            {
              name: 'vendor-element-plus',
              test: /node_modules[\\/]element-plus/,
            },
            {
              name: 'vendor-markdown',
              test: /node_modules[\\/](markdown-it|highlight\.js|dompurify|linkify-it|mdurl|uc\.micro)/,
            },
            {
              name: 'vendor-vue',
              test: /node_modules[\\/](vue|@vue|pinia)/,
            },
          ],
        },
      },
    },
  },
  server: {
    host: '127.0.0.1',
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:8080',
        changeOrigin: true,
      },
    },
  },
})
