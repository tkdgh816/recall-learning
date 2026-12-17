import { useEffect, useRef } from 'react'
import { refreshAccessToken } from '@/api/client'
import { tokenStore } from '@/auth/tokenStore'

/** SSE도 기존 인증 헤더와 토큰 갱신 요청을 공유한다. 재연결 때는 현재 상태를 다시 읽는다. */
export function useMeetingEvents(studyId: number, changed: () => void) {
  const callback = useRef(changed)
  useEffect(() => { callback.current = changed }, [changed])
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    let timer: ReturnType<typeof setTimeout>
    let failures = 0
    async function connect() {
      const token = tokenStore.get()
      if (!token || signal.aborted) return
      try {
        const res = await fetch(`/api/studies/${studyId}/events`, {
          headers: { Authorization: `Bearer ${token}`, Accept: 'text/event-stream' }, signal,
        })
        if (res.status === 403) return
        if (res.status === 401) {
          const error = await res.json()
          if (error.code !== 'TOKEN_EXPIRED') return
          if (token === tokenStore.get()) await refreshAccessToken()
        } else if (res.ok && res.body) {
          const reader = res.body.pipeThrough(new TextDecoderStream()).getReader()
          let pending = ''
          while (!signal.aborted) {
            const { done, value } = await reader.read()
            if (done) break
            pending = (pending + value).replaceAll('\r\n', '\n')
            const frames = pending.split('\n\n')
            pending = frames.pop() ?? ''
            for (const frame of frames) {
              if (/^event: *(ready|meeting)$/m.test(frame)) {
                failures = 0
                callback.current()
              }
            }
          }
        }
      } catch {
        if (signal.aborted) return
      }
      if (!signal.aborted) timer = setTimeout(connect, Math.min(15000, 1000 * 2 ** failures++))
    }
    void connect()
    return () => { controller.abort(); clearTimeout(timer) }
  }, [studyId])
}
