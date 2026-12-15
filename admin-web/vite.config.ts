import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  // 127.0.0.1로 고정: 폰은 USB(adb reverse)로 127.0.0.1에만 붙는다
  server: { host: '127.0.0.1', port: 5173, strictPort: true },
});
