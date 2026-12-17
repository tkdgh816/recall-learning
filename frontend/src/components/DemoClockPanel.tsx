import { useState } from 'react'
import axios from 'axios'
import { CalendarClock } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { formatDay, getClockOffsetDays, realTodayInSeoul, setClockOffsetDays, todayInSeoul } from '@/lib/date'

const CLOCK_URL = '/dev/clock'
const DAY_MS = 24 * 60 * 60 * 1000

/** 개발 서버에서 백엔드의 시연 날짜 오프셋을 읽어 둡니다. 백엔드가 없으면 실제 날짜를 씁니다. */
export async function loadDemoClock() {
  try {
    const response = await axios.get<{ offsetDays: number }>(CLOCK_URL, { timeout: 3000 })
    setClockOffsetDays(response.data.offsetDays)
  } catch {
    setClockOffsetDays(0)
  }
}

function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / DAY_MS)
}

/**
 * 시연용 날짜 조정 패널(개발 서버 전용). 날짜를 바꾸면 모든 화면이 새 날짜로 다시 불러오도록 새로고침합니다.
 * 시계는 앞으로만 옮기는 것을 권합니다. 미래 날짜로 만든 기록이 있는 상태에서 되돌리면 순서가 꼬일 수 있습니다.
 */
export function DemoClockPanel() {
  const [open, setOpen] = useState(false)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const today = todayInSeoul()
  const offset = getClockOffsetDays()

  async function apply(offsetDays: number) {
    setSaving(true)
    setError(null)
    try {
      await axios.put(CLOCK_URL, { offsetDays }, { timeout: 3000 })
      window.location.reload()
    } catch {
      setError('날짜를 바꾸지 못했어요. 백엔드가 local 프로필로 떠 있는지 확인하세요.')
      setSaving(false)
    }
  }

  return (
    <div className="fixed bottom-4 left-4 z-50 max-sm:bottom-24">
      {open ? (
        <div className="flex w-64 flex-col gap-3 rounded-xl border bg-card p-3 text-sm shadow-lg">
          <div className="flex items-center justify-between">
            <span className="font-bold">시연 날짜</span>
            <button type="button" className="text-muted-foreground hover:text-foreground" onClick={() => setOpen(false)}>
              닫기
            </button>
          </div>
          <p>
            {formatDay(today)}
            <span className="ml-1 text-muted-foreground">({offset === 0 ? '실제 날짜' : `${offset > 0 ? '+' : ''}${offset}일`})</span>
          </p>
          <div className="flex gap-2">
            <Button size="sm" variant="outline" disabled={saving} onClick={() => void apply(offset - 1)}>
              −1일
            </Button>
            <Button size="sm" disabled={saving} onClick={() => void apply(offset + 1)}>
              +1일
            </Button>
            <Button size="sm" variant="ghost" disabled={saving || offset === 0} onClick={() => void apply(0)}>
              실제 날짜로
            </Button>
          </div>
          <Input
            type="date"
            aria-label="시연 날짜 고르기"
            value={today}
            disabled={saving}
            onChange={(event) => {
              if (event.target.value) void apply(daysBetween(realTodayInSeoul(), event.target.value))
            }}
          />
          {error && <p className="text-destructive">{error}</p>}
        </div>
      ) : (
        <button
          type="button"
          onClick={() => setOpen(true)}
          className="flex items-center gap-1.5 rounded-full border bg-card px-3 py-1.5 text-xs font-semibold shadow-md hover:text-primary"
        >
          <CalendarClock aria-hidden="true" className="size-4" />
          {formatDay(today)}
          {offset !== 0 && <span className="text-muted-foreground">({offset > 0 ? '+' : ''}{offset}일)</span>}
        </button>
      )}
    </div>
  )
}
