// 하루의 기준이 한국 시간이므로 브라우저 시간대와 상관없이 한국 날짜로 보여 줍니다.
const dayFormat = new Intl.DateTimeFormat('ko-KR', {
  month: 'long',
  day: 'numeric',
  weekday: 'short',
  timeZone: 'Asia/Seoul',
})

/** `2026-12-16` → `12월 16일 (수)` */
export function formatDay(date: string): string {
  return dayFormat.format(new Date(`${date}T00:00:00+09:00`))
}

const isoDayFormat = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' })

// 시연용 날짜 오프셋(일). 개발 서버에서 백엔드 `/dev/clock`과 맞춥니다 (main.tsx, DemoClockPanel).
let clockOffsetDays = 0

export function setClockOffsetDays(days: number) {
  clockOffsetDays = days
}

export function getClockOffsetDays(): number {
  return clockOffsetDays
}

/** 시연용 오프셋을 반영한 지금 시각. 오늘 날짜를 구할 때만 씁니다. */
export function nowInSeoul(): Date {
  return new Date(Date.now() + clockOffsetDays * 24 * 60 * 60 * 1000)
}

/** 한국 시간 기준 오늘 날짜(`2026-12-16`). API의 날짜와 문자열로 비교할 수 있습니다. */
export function todayInSeoul(): string {
  return isoDayFormat.format(nowInSeoul())
}

/** 오프셋 없는 실제 오늘 날짜. 시연 패널이 오프셋을 계산할 때 씁니다. */
export function realTodayInSeoul(): string {
  return isoDayFormat.format(new Date())
}
