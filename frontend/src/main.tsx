import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './index.css'
import App from './App.tsx'
import { DemoClockPanel, loadDemoClock } from './components/DemoClockPanel.tsx'

function render() {
  createRoot(document.getElementById('root')!).render(
    <StrictMode>
      <App />
      {import.meta.env.DEV && <DemoClockPanel />}
    </StrictMode>,
  )
}

// 개발 서버에서는 화면을 그리기 전에 시연 날짜(백엔드 /dev/clock)를 맞춥니다.
if (import.meta.env.DEV) {
  void loadDemoClock().then(render)
} else {
  render()
}
