import { Fragment, useCallback, useEffect, useState, type ReactNode } from 'react'
import { BookOpen, CalendarDays } from 'lucide-react'
import { Link } from 'react-router'
import { fetchAgenda, fetchQuestionStats, type AgendaItem, type QuestionStat } from '@/api/discussion'
import { toApiError } from '@/api/errors'
import { fetchCurrentMeeting, fetchMeetingProgress, type Meeting, type MeetingProgress } from '@/api/meetings'
import type { StudyDetail } from '@/api/studies'
import { ChatIllustration } from '@/components/ChatIllustration'
import { RefreshControl } from '@/components/RefreshControl'
import { StatusText } from '@/components/StatusText'
import { Empty, ErrorState, Loading } from '@/components/StatusView'
import { Button } from '@/components/ui/button'
import { Progress } from '@/components/ui/progress'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { formatDay, todayInSeoul } from '@/lib/date'
import { useMeetingEvents } from '@/lib/useMeetingEvents'
import { useLoad } from '@/lib/useLoad'
import { cn } from '@/lib/utils'

interface MeetingSectionProps {
  studyId: number
  isLeader: boolean
  members: StudyMember[]
}

/**
 * 스터디 화면의 이번 모임 구역. 모임이 학습 → 안건 → 토론 → 완료로 이어지는 것을 단계로 보여 주고, 단계마다 할 일로 가는 버튼을 둡니다.
 * 모임이 없으면 구성원과 역할을 보여 줍니다. 모임 만들기·수정과 안건 고르기는 스터디장에게만 보입니다
 * (docs/DOMAIN_RULES.md "모임과 학습 범위"). 권한은 서버가 다시 확인합니다.
 */
export function MeetingSection({ studyId, isLeader, members }: MeetingSectionProps) {
  const load = useCallback(() => fetchCurrentMeeting(studyId), [studyId])
  const { state, retry } = useLoad(load)
  useMeetingEvents(studyId, () => {
    retry()
  })

  if (state.kind === 'loading') {
    return <Loading />
  }
  if (state.kind === 'error') {
    return <ErrorState error={state.error} onRetry={retry} />
  }
  const meeting = state.data
  if (meeting) {
    return <MeetingBody key={meeting.id} meeting={meeting} isLeader={isLeader} />
  }
  return (
    <div className="flex flex-col gap-10">
      <Empty
        illustrated
        title="진행 중인 모임이 없어요"
        description={
          isLeader
            ? '모임을 만들고 학습 범위를 정하면 구성원 모두가 오늘의 학습에서 문제를 풀 수 있어요.'
            : '스터디장이 모임을 만들면 여기에 보여요.'
        }
        action={
          isLeader ? (
            <Button asChild size="lg">
              <Link to="/meeting/new">모임 만들기</Link>
            </Button>
          ) : undefined
        }
      />
      <MemberRoles members={members} />
    </div>
  )
}

interface Overview {
  progress: MeetingProgress
  agenda: AgendaItem[]
  /** 안건에는 문제 글이 없어 범위 통계의 `question`으로 잇습니다. */
  questionText: Map<number, string>
}

type OverviewState = { data: Overview; loadedAt: Date } | null

async function loadOverview(meetingId: number): Promise<Overview> {
  const [progress, agenda, stats] = await Promise.all([
    fetchMeetingProgress(meetingId),
    fetchAgenda(meetingId),
    fetchQuestionStats(meetingId),
  ])
  return { progress, agenda, questionText: new Map(stats.map((stat: QuestionStat) => [stat.questionId, stat.question])) }
}

/**
 * 모임 본문. 진행 현황과 안건은 다른 사람이 바꾸므로 새로고침할 수 있고, 새로고침하는 동안에도 이전 값을 둡니다.
 * 새로고침이 실패하면 이전 값 위에 실패 문구만 보여 줍니다.
 */
function MeetingBody({ meeting, isLeader }: { meeting: Meeting; isLeader: boolean }) {
  const [loaded, setLoaded] = useState<OverviewState>(null)
  const [error, setError] = useState<unknown>(null)
  const [refreshing, setRefreshing] = useState(false)
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    let cancelled = false
    loadOverview(meeting.id).then(
      (data) => {
        if (!cancelled) {
          setLoaded({ data, loadedAt: new Date() })
          setError(null)
          setRefreshing(false)
        }
      },
      (loadError: unknown) => {
        if (!cancelled) {
          setError(loadError)
          setRefreshing(false)
        }
      },
    )
    return () => {
      cancelled = true
    }
  }, [meeting.id, attempt])

  const refresh = () => {
    setRefreshing(true)
    setAttempt((count) => count + 1)
  }

  return (
    <div className="page-content flex flex-col gap-10 md:gap-12">
      <section className="overflow-hidden rounded-2xl border border-mint-border bg-card shadow-summary">
        <header className="flex flex-wrap items-center gap-2 bg-mint-soft px-4 py-3 sm:px-5">
          <p className="text-xl font-extrabold text-mint">이번 모임</p>
          <div className="ml-auto flex flex-wrap items-center justify-end gap-2 sm:gap-3">
            {loaded && <RefreshControl loadedAt={loaded.loadedAt} refreshing={refreshing} onRefresh={refresh} />}
            {isLeader && (
              <Button asChild variant="outline" size="sm">
                <Link to="/meeting/edit">모임 수정</Link>
              </Button>
            )}
          </div>
        </header>
        <div className="grid grid-cols-[minmax(0,1fr)_auto] items-center gap-x-2 gap-y-2.5 p-4 wrap-anywhere break-keep sm:gap-x-5 sm:p-5">
          <h2 className="text-2xl font-extrabold">{meeting.title}</h2>
          <ChatIllustration className="col-start-2 row-start-1 w-[min(24vw,112px)] min-[360px]:row-span-2 sm:row-span-3 sm:w-[min(24vw,184px)]" />
          <p className="flex flex-wrap items-center gap-2 text-sm font-bold max-[360px]:col-span-full">
            <CalendarDays aria-hidden="true" className="size-4 text-mint" />
            {formatDay(meeting.meetingDate)}
            {loaded && (
              <span className={cn(
                'rounded-lg px-2 py-1 text-[13px] tabular-nums',
                loaded.data.progress.daysLeft < 0 ? 'bg-wrong-soft text-wrong' : 'bg-mint-soft text-mint',
              )}>
                {daysLeftText(loaded.data.progress.daysLeft)}
              </span>
            )}
          </p>
          <p className="flex items-start gap-2 text-sm text-muted-foreground max-sm:col-span-full">
            <BookOpen aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-mint" />
            <span>
              <strong className="text-foreground">학습 범위</strong>{' '}
              {/* 범위에 든 문제를 문제집 상세에서 볼 수 있게 문제집 이름을 링크로 둡니다. */}
              {meeting.problemSets.map((problemSet, index) => (
                <Fragment key={problemSet.id}>
                  {index > 0 && ', '}
                  <Link to={`/problem-sets/${problemSet.id}`} className="underline-offset-4 hover:text-primary hover:underline">
                    {problemSet.title}
                  </Link>{' '}
                  {problemSet.questionCount}문제
                </Fragment>
              ))}
            </span>
          </p>
        </div>
      </section>
      {loaded && error !== null && (
        <p role="alert" className="text-right text-sm font-semibold text-wrong">
          새로 불러오지 못했어요. {toApiError(error).message}
        </p>
      )}
      {loaded ? (
        <>
          <section aria-labelledby="meeting-stages">
            <h2 id="meeting-stages" className="mb-4 text-xl font-extrabold">모임 진행</h2>
            <Stages meeting={meeting} overview={loaded.data} isLeader={isLeader} />
          </section>
          <MemberProgress progress={loaded.data.progress} />
        </>
      ) : error !== null ? (
        <ErrorState error={error} onRetry={refresh} />
      ) : (
        <Loading />
      )}
    </div>
  )
}

/**
 * 모임의 네 단계. 열 수 있는 단계는 테두리로 표시하고, 다음 행동 하나만 채움 버튼으로 강조합니다.
 * 토론은 모임 날짜 당일부터 열립니다. 모임에는 시작 시각이 없어 당일 0시부터로 봅니다.
 * 안건은 모임 전에도 확정할 수 있으므로(docs/DOMAIN_RULES.md "토론과 모임 완료") 구성원도 미리 보고 생각해 올 수 있게 목록을 펼쳐 둡니다.
 * 안건·토론·완료 버튼은 모두 토론 화면으로 가므로, 같은 곳으로 가는 버튼이 겹치지 않게 지금 단계의 입구 하나만 둡니다.
 * 안건이 정해진 뒤 모임 당일이 되면 안건 버튼을 뺍니다(다시 고르기는 토론 화면 아래 표에서). 토론 버튼은 결과가 다 모여도
 * 결과를 고칠 수 있게 남겨 두고, 강조는 완료하러 가기로 넘깁니다.
 * 스터디장의 안건 버튼은 토론 화면의 안건 고르기 표(`#select`)로 바로 내려가고, 완료하러 가기는 모임 완료 확인 창(`#complete`)을 바로 엽니다.
 */
function Stages({ meeting, overview, isLeader }: { meeting: Meeting; overview: Overview; isLeader: boolean }) {
  const { progress, agenda, questionText } = overview
  const meetingDay = todayInSeoul() >= meeting.meetingDate
  const resultCount = agenda.filter((item) => item.result !== null).length
  const { me, members, totalQuestions } = progress
  const average = members.length === 0 ? 0 : members.reduce((sum, member) => sum + member.rate, 0) / members.length
  const hasAgenda = agenda.length > 0
  const allDiscussed = hasAgenda && resultCount === agenda.length
  // 모임 완료는 모임 당일부터 됩니다. 결과를 미리 다 남겨도 그 전에는 완료 단계를 열지 않습니다.
  const completable = meetingDay && allDiscussed
  const learned = me.remainingNew === 0

  // 다른 단계로 가는 링크는 그대로 두고, 지금 할 일 하나만 강조합니다.
  function primaryAction() {
    if (meetingDay && hasAgenda) {
      return isLeader && allDiscussed ? 'complete' : 'discuss'
    }
    if (isLeader && !hasAgenda && (learned || meetingDay)) {
      return 'agenda'
    }
    if (!isLeader && learned && hasAgenda) {
      return 'agenda'
    }
    return 'learn'
  }
  const primary = primaryAction()

  return (
    <ol>
      <Stage
        step={1}
        title="학습"
        action={
          <Button asChild size="lg" variant={primary === 'learn' ? 'default' : 'outline'}>
            <Link to="/">학습하러 가기</Link>
          </Button>
        }
      >
        <div className="mt-4 px-2.5 sm:px-4">
          <div className="flex flex-wrap items-baseline justify-between gap-2 text-[13px] font-medium text-muted-foreground tabular-nums sm:text-sm">
            <span>
              내 진행 <strong className="text-sm font-extrabold text-foreground sm:text-base">{me.completed} / {totalQuestions}</strong>
            </span>
            <span className="sr-only"> · </span>
            <span className="ml-auto">
              구성원 평균 <strong className="text-sm font-extrabold text-foreground sm:text-base">{Math.round(average * 100)}%</strong>
            </span>
          </div>
          <Progress value={rateOf(me.completed, totalQuestions) * 100} tone="personal" className="mt-4.5 h-3.5" aria-label="내 진행률" />
        </div>
        <p className="mt-3 text-center text-[13px] leading-5 text-muted-foreground sm:text-sm">
          {learned
            ? '이번 학습 범위를 모두 풀었어요.'
            : meetingDay
              ? `남은 새 학습 ${me.remainingNew}개`
              : `새 학습 ${me.remainingNew}문제를 모임 전날까지 나눠 풀어요.`}
        </p>
      </Stage>
      <Stage
        step={2}
        title="안건"
        // 모임 당일에는 안건 버튼을 빼지만, 정해진 안건은 계속 보여 주므로 열린 단계로 둡니다.
        active={isLeader || hasAgenda}
        status={hasAgenda ? `${agenda.length}문제` : '아직 정하지 않았어요'}
        action={
          (isLeader || hasAgenda) && !(meetingDay && hasAgenda) ? (
            <Button asChild size="lg" variant={primary === 'agenda' ? 'default' : 'outline'}>
              <Link to={isLeader ? '/meeting/discussion#select' : '/meeting/discussion'}>
                {!isLeader ? '안건 자세히 보기' : hasAgenda ? '안건 다시 고르기' : '안건 고르기'}
              </Link>
            </Button>
          ) : undefined
        }
      >
        {!hasAgenda ? (
          <p className="mt-3 text-center text-[13px] leading-5 text-muted-foreground sm:text-sm">
            {isLeader
              ? '구성원의 첫 풀이로 만든 토론 후보에서 모임 전에 미리 골라 둘 수 있어요.'
              : '스터디장이 안건을 정하면 여기에 보여요. 미리 보고 생각해 오면 좋아요.'}
          </p>
        ) : (
          <ul className="mt-3 flex flex-col gap-1.5">
            {agenda.map((item) => (
              // 토론 완료는 말풍선 바로 오른쪽 아래에 붙여, 어느 안건의 상태인지 한눈에 보이게 합니다.
              <li key={item.questionId} className="flex items-end gap-1.5">
                {/* 풀기 화면으로 잇지 않습니다. 예정일 전에 다시 풀어 O를 받으면 복습 단계가 올라가기 때문입니다. */}
                <span className="rounded-lg bg-mint-soft px-3 py-2 font-semibold break-keep text-mint">
                  {questionText.get(item.questionId) ?? `문제 ${item.questionId}`}
                </span>
                {item.result && <span className="shrink-0 pb-0.5 text-xs font-bold text-muted-foreground">토론 완료</span>}
              </li>
            ))}
          </ul>
        )}
      </Stage>
      <Stage
        step={3}
        title="토론"
        status={meetingDay ? `결과 ${resultCount} / ${agenda.length}` : `${formatDay(meeting.meetingDate)}부터`}
        action={
          meetingDay ? (
            <Button asChild size="lg" variant={primary === 'discuss' ? 'default' : 'outline'}>
              <Link to="/meeting/discussion">토론</Link>
            </Button>
          ) : undefined
        }
      >
        <p className="mt-3 text-center text-[13px] leading-5 text-muted-foreground sm:text-sm">
          모임에서 안건마다 다른 사람의 첫 답변을 함께 보고 결론을 남겨요. O 기준을 고치면 그 뒤 풀이부터 적용돼요.
        </p>
      </Stage>
      <Stage
        step={4}
        title="완료"
        status={completable ? (isLeader ? '완료할 수 있어요' : '결과가 다 모였어요') : undefined}
        action={
          isLeader && completable ? (
            <Button asChild size="lg" variant={primary === 'complete' ? 'default' : 'outline'}>
              <Link to="/meeting/discussion#complete">완료하러 가기</Link>
            </Button>
          ) : undefined
        }
      >
        <p className="mt-3 text-center text-[13px] leading-5 text-muted-foreground sm:text-sm">
          {isLeader
            ? '모든 안건에 결과를 남기면 모임을 완료할 수 있어요. 안건 문제는 공동 복습일이 앞당겨져요.'
            : '스터디장이 모임을 완료하면 끝나요. 안건 문제는 공동 복습일이 앞당겨져요.'}
        </p>
      </Stage>
    </ol>
  )
}

interface StageProps {
  step: number
  title: string
  status?: string
  action?: ReactNode
  /** 버튼 없이도 열린 단계로 보일지. 기본은 버튼이 있을 때입니다. */
  active?: boolean
  children?: ReactNode
}

function Stage({ step, title, status, action, active = Boolean(action), children }: StageProps) {
  return (
    <li className="relative flex gap-2.5 pb-4 last:pb-0 before:absolute before:top-7 before:left-3.5 before:h-full before:w-0.5 before:-translate-x-1/2 before:bg-indigo-light last:before:hidden sm:gap-4 sm:before:top-10.5">
      <span className={cn(
        'step-number relative mt-3.5 sm:mt-7',
        active ? 'bg-primary text-primary-foreground' : 'border border-indigo-light bg-card text-muted-foreground',
      )}>
        {step}
      </span>
      <div className={cn(
        'card-surface grid min-w-0 flex-1 grid-cols-1 items-center gap-x-3 border p-3.5 sm:grid-cols-[1fr_auto] sm:p-5',
        active ? 'border-indigo-light' : 'border-transparent',
      )}>
        <div className="flex min-h-7 flex-wrap items-center gap-x-2.5 gap-y-1 sm:min-h-11">
          <h3 className={cn('text-lg font-extrabold', active && 'text-primary')}>{title}</h3>
          {status && <span className="text-[13px] font-medium text-muted-foreground tabular-nums sm:text-sm">{status}</span>}
        </div>
        {action && <div className="grid max-sm:order-last max-sm:mt-3">{action}</div>}
        <div className="col-span-full min-w-0">{children}</div>
      </div>
    </li>
  )
}

function MemberProgress({ progress }: { progress: MeetingProgress }) {
  const { totalQuestions, members } = progress
  return (
    <section>
      <Table aria-label="구성원 진행" containerClassName="border-border" className="table-fixed text-sm sm:text-base">
        <TableHeader className="[&_tr]:bg-muted [&_tr:hover]:bg-muted [&_th]:text-muted-foreground">
          <TableRow>
            <TableHead className="pl-4 sm:pl-6">구성원 진행</TableHead>
            <TableHead className="w-23 text-center sm:w-32">완료 문제</TableHead>
            <TableHead className="w-20 pr-4 text-center sm:w-2/5 sm:pr-6">진행률</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {members.map((member, index) => (
            <TableRow key={`${member.nickname}-${index}`} className="h-16">
              <TableCell className="pl-4 font-semibold wrap-anywhere whitespace-normal sm:pl-6">{member.nickname}</TableCell>
              <TableCell className="text-center tabular-nums">
                {member.completed} / {totalQuestions}
              </TableCell>
              <TableCell className="pr-4 sm:pr-6">
                <div className="flex flex-col-reverse items-center gap-1 sm:flex-row sm:gap-3">
                  <Progress
                    value={member.rate * 100}
                    aria-label={`${member.nickname} 진행률`}
                    className="h-1.5 min-w-0 sm:h-2.5"
                  />
                  <span className="tabular-nums sm:w-12 sm:shrink-0 sm:text-right">{Math.round(member.rate * 100)}%</span>
                </div>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </section>
  )
}

type StudyMember = StudyDetail['members'][number]

/** 모임이 없을 때의 구성원 목록. 모임 중에는 구성원 진행 표가 대신합니다. */
function MemberRoles({ members }: { members: StudyMember[] }) {
  return (
    <section>
      <Table aria-label="구성원과 역할" className="table-fixed text-sm sm:text-base">
        <TableHeader>
          <TableRow>
            <TableHead className="pl-4 sm:pl-6">
              구성원 <span className="ml-1 text-sm tabular-nums">{members.length}명</span>
            </TableHead>
            <TableHead className="w-24 text-center sm:w-32">역할</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {members.map((member, index) => (
            <TableRow key={`${member.nickname}-${index}`} className="h-16">
              <TableCell className="pl-4 font-semibold wrap-anywhere whitespace-normal sm:pl-6">{member.nickname}</TableCell>
              <TableCell className="text-center">
                {member.role === 'LEADER' ? <StatusText tone="brand">스터디장</StatusText> : <StatusText tone="muted">스터디원</StatusText>}
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </section>
  )
}

/** `daysLeft`는 오늘을 넣고 모임 당일을 뺀 수라 0이면 당일, 음수면 지난 것입니다(docs/DOMAIN_RULES.md). */
function daysLeftText(daysLeft: number) {
  if (daysLeft > 0) {
    return `${daysLeft}일 남음`
  }
  return daysLeft === 0 ? '오늘 모임' : '모임일 지남'
}

function rateOf(completed: number, total: number) {
  return total === 0 ? 0 : completed / total
}
