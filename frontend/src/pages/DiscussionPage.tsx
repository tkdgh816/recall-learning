import { useCallback, useEffect, useRef, useState } from 'react'
import { ArrowLeft, Clock, MessagesSquare, UsersRound } from 'lucide-react'
import { Link, useLocation, useNavigate } from 'react-router'
import {
  completeMeeting,
  confirmAgenda,
  fetchAgenda,
  fetchCandidates,
  fetchQuestionStats,
  saveAgendaResult,
  type AgendaItem,
  type AgendaResult,
  type Candidate,
  type CandidateReason,
  type MeetingCompletion,
  type QuestionStat,
} from '@/api/discussion'
import { toApiError } from '@/api/errors'
import { fetchFirstAnswers } from '@/api/learning'
import { fetchCurrentMeeting, type Meeting } from '@/api/meetings'
import { useAuth } from '@/auth/authContext'
import { ChatIllustration } from '@/components/ChatIllustration'
import { FirstAnswersDialog } from '@/components/FirstAnswersDialog'
import { PageHeader } from '@/components/PageHeader'
import { RefreshControl } from '@/components/RefreshControl'
import { StatusText } from '@/components/StatusText'
import { Empty, ErrorState, Loading } from '@/components/StatusView'
import { TextBlock } from '@/components/TextBlock'
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
  AlertDialogTrigger,
} from '@/components/ui/alert-dialog'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import { Label } from '@/components/ui/label'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Textarea } from '@/components/ui/textarea'
import { formatDay, todayInSeoul } from '@/lib/date'
import { useMeetingEvents } from '@/lib/useMeetingEvents'
import { useLoad } from '@/lib/useLoad'
import { cn } from '@/lib/utils'

const REASONS: Record<CandidateReason, { label: string; tone: 'caution' | 'wrong' }> = {
  CONFIDENT_WRONG: { label: '확신 오답', tone: 'caution' },
  SPLIT: { label: '갈림', tone: 'caution' },
  LOW_CORRECT_RATE: { label: '정답률 낮음', tone: 'wrong' },
}

/** 프론트에서 동작을 바꾸는 코드만 적습니다. 정본은 백엔드 `LearningErrorCode`입니다. */
const OWN_GRADING_REQUIRED = 'OWN_GRADING_REQUIRED'

// 하루의 기준이 한국 시간이므로 완료 시각도 한국 시간으로 보여 줍니다.
const dateTimeFormat = new Intl.DateTimeFormat('ko-KR', {
  month: 'long',
  day: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
  timeZone: 'Asia/Seoul',
})

/**
 * 토론 화면: 첫 풀이 통계, 토론 후보, 안건, 토론 결과, 모임 완료 (docs/DOMAIN_RULES.md "토론과 모임 완료").
 * 통계·후보·안건·결과는 구성원 모두 보고, 안건 확정·결과 저장·모임 완료는 스터디장에게만 보입니다. 권한은 서버가 다시 확인합니다.
 */
export function DiscussionPage() {
  const { me } = useAuth()

  if (!me?.study) {
    return (
      <section>
        <PageHeader title="토론" />
        <Empty illustrated title="아직 스터디가 없어요" description="스터디를 만들거나 초대 코드로 가입하면 토론을 볼 수 있어요." />
      </section>
    )
  }
  return <CurrentDiscussion key={me.study.id} studyId={me.study.id} isLeader={me.study.role === 'LEADER'} />
}

type Completed = { meeting: Meeting; completion: MeetingCompletion }

/**
 * 진행 중인 모임을 찾아 토론을 보여 줍니다. 완료하면 진행 중인 모임 조회가 비므로, 완료한 모임과 완료 결과를 화면 상태로 들고
 * 읽기 전용으로 계속 보여 줍니다. 화면을 다시 열면 진행 중인 모임이 없는 상태가 됩니다.
 */
function CurrentDiscussion({ studyId, isLeader }: { studyId: number; isLeader: boolean }) {
  const load = useCallback(() => fetchCurrentMeeting(studyId), [studyId])
  const { state, retry } = useLoad(load)
  useMeetingEvents(studyId, () => {
    // 작성 중인 토론 내용을 자동 새로고침으로 지우지 않는다.
    if (document.querySelector('form textarea, [role="dialog"]')) {
      setPendingUpdate(true)
      return
    }
    setPendingUpdate(false)
    retry()
  })
  const [pendingUpdate, setPendingUpdate] = useState(false)
  const [completed, setCompleted] = useState<Completed | null>(null)

  if (completed) {
    return (
      <Discussion
        studyId={studyId}
        meeting={completed.meeting}
        isLeader={isLeader}
        completion={completed.completion}
      />
    )
  }
  if (state.kind !== 'loaded' || state.data === null) {
    return (
      <section>
        <PageHeader title="토론" />
        {state.kind === 'loading' && <Loading />}
        {state.kind === 'error' && <ErrorState error={state.error} onRetry={retry} />}
        {state.kind === 'loaded' && (
          <Empty
            illustrated
            title="진행 중인 모임이 없어요"
            description="모임이 진행 중일 때 안건을 정하고 토론 결과를 남길 수 있어요."
            action={
              <Button asChild variant="outline">
                <Link to="/study">모임으로</Link>
              </Button>
            }
          />
        )}
      </section>
    )
  }
  const meeting = state.data
  return (
    <>
    {pendingUpdate && <Button variant="outline" onClick={() => { setPendingUpdate(false); retry() }}>모임 변경 사항 불러오기</Button>}
    <Discussion
      key={meeting.id}
      studyId={studyId}
      meeting={meeting}
      isLeader={isLeader}
      onCompleted={(completion) => setCompleted({ meeting, completion })}
    />
    </>
  )
}

interface DiscussionData {
  stats: QuestionStat[]
  candidates: Candidate[]
  agenda: AgendaItem[]
}

interface DiscussionProps {
  studyId: number
  meeting: Meeting
  isLeader: boolean
  /** 있으면 완료한 모임이라 바꾸는 기능을 감춥니다. */
  completion?: MeetingCompletion
  onCompleted?: (completion: MeetingCompletion) => void
}

interface Loaded {
  /** 마지막으로 받은 이 모임의 정보(제목, 날짜). */
  meeting: Meeting
  /** 새로고침 때 진행 중인 모임이 없거나 다른 모임이었으면 true. 다른 곳에서 완료됐거나 바뀐 것입니다. */
  gone: boolean
  data: DiscussionData
  loadedAt: Date
}

/**
 * 통계·후보·안건을 함께 불러옵니다. 새로고침하는 동안에도 이전 값을 두고, 새로고침이 실패하면 이전 값 위에 실패 문구만 보여 줍니다.
 * 처음 상태가 불러오는 중이라 effect에서는 응답이 오면 결과만 넣습니다.
 *
 * 새로고침할 때는 진행 중인 모임도 다시 불러옵니다. 다른 곳에서 모임 날짜를 바꾸면 완료 버튼 조건이 달라지기 때문입니다.
 * 처음에는 넘겨받은 모임을 쓰고, 완료한 뒤에는 진행 중인 모임이 없는 것이 정상이라 부르지 않습니다.
 */
function Discussion({ studyId, meeting, isLeader, completion, onCompleted }: DiscussionProps) {
  const [loaded, setLoaded] = useState<Loaded | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [refreshing, setRefreshing] = useState(false)
  const [attempt, setAttempt] = useState(0)
  const meetingId = meeting.id
  const { hash } = useLocation()
  const navigate = useNavigate()
  const scrolledToHash = useRef(false)

  // 스터디 화면의 안건 고르기 버튼은 `#select`로 들어옵니다. 표는 불러온 뒤에 그려지므로 처음 불러왔을 때 한 번만 그 자리로 내립니다.
  useEffect(() => {
    if (loaded && !scrolledToHash.current && hash === '#select') {
      scrolledToHash.current = true
      document.getElementById('select')?.scrollIntoView({ block: 'start' })
    }
  }, [loaded, hash])

  useEffect(() => {
    let cancelled = false
    const currentRequest: Promise<Meeting | null> =
      attempt === 0 || completion ? Promise.resolve(meeting) : fetchCurrentMeeting(studyId)
    Promise.all([currentRequest, fetchQuestionStats(meetingId), fetchCandidates(meetingId), fetchAgenda(meetingId)]).then(
      ([current, stats, candidates, agenda]) => {
        if (!cancelled) {
          const same = current?.id === meetingId
          setLoaded((previous) => ({
            meeting: same && current ? current : (previous?.meeting ?? meeting),
            gone: !same,
            data: { stats, candidates, agenda },
            loadedAt: new Date(),
          }))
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
  }, [studyId, meeting, meetingId, completion, attempt])

  const refresh = () => {
    setRefreshing(true)
    setAttempt((count) => count + 1)
  }
  const retry = () => {
    setError(null)
    refresh()
  }

  // 바꾸는 요청의 응답이 곧 최신 상태라 바로 넣습니다. 다시 불러오기를 기다리는 동안 이전 값으로 다시 저장되지 않게 하려는 것입니다.
  // 그리고 시도 번호를 올려, 요청 전에 시작해 이전 상태를 들고 올 조회는 버리고(effect의 cancelled) 새로 불러옵니다.
  const invalidate = () => setAttempt((count) => count + 1)
  const applyAgenda = (agenda: AgendaItem[]) => {
    setLoaded((previous) => previous && { ...previous, data: { ...previous.data, agenda } })
    invalidate()
  }
  const applyResult = (saved: AgendaResult) => {
    setLoaded(
      (previous) =>
        previous && {
          ...previous,
          data: {
            ...previous.data,
            agenda: previous.data.agenda.map((item) =>
              item.questionId === saved.questionId
                ? { ...item, result: { conclusion: saved.conclusion, criterionChanged: saved.criterionChanged } }
                : item,
            ),
          },
        },
    )
    invalidate()
  }

  const shown = loaded?.meeting ?? meeting
  const gone = loaded?.gone ?? false
  const editable = isLeader && !completion && !gone
  const blocker = editable && loaded && onCompleted ? completeBlocker(shown, loaded.data.agenda) : null
  const questionText = (questionId: number) =>
    loaded?.data.stats.find((stat) => stat.questionId === questionId)?.question ?? `문제 ${questionId}`

  return (
    <section>
      <PageHeader
        // 문제집 상세처럼 머리 위에 돌아가는 링크를 둡니다. 스터디 화면에서 들어오는 화면이라 그곳으로 돌아갑니다.
        eyebrow={
          <div className="flex flex-wrap items-center gap-x-3">
            <Link to="/study" className="inline-flex shrink-0 items-center gap-1 text-primary hover:underline">
              <ArrowLeft aria-hidden="true" className="size-4" />스터디
            </Link>
            <span className="font-medium text-muted-foreground">
              {shown.title}
              <span className="ml-3">{formatDay(shown.meetingDate)}</span>
            </span>
          </div>
        }
        title="토론"
        action={
          editable && loaded && onCompleted ? (
            <CompleteButton
              meeting={shown}
              agendaCount={loaded.data.agenda.length}
              blocker={blocker}
              onCompleted={onCompleted}
              // 스터디 화면의 완료하러 가기는 `#complete`로 들어와 확인 창을 바로 엽니다. 새로고침이나 뒤로 가기로 다시 열리지 않게 주소에서 지웁니다.
              openOnArrival={hash === '#complete'}
              onArrivalHandled={() => void navigate({ hash: '' }, { replace: true })}
            />
          ) : undefined
        }
      />
      {loaded && (
        <div className="page-content flex flex-col items-end gap-1">
          {blocker && <p id="complete-blocker" className="text-sm text-muted-foreground">{blocker}</p>}
          <RefreshControl loadedAt={loaded.loadedAt} refreshing={refreshing} onRefresh={refresh} />
          {error !== null && (
            <p role="alert" className="text-sm font-semibold text-wrong">
              새로 불러오지 못했어요. {toApiError(error).message}
            </p>
          )}
        </div>
      )}
      {gone ? (
        <Empty
          title="이 모임은 더 이상 진행 중이 아니에요"
          description="다른 곳에서 모임을 완료했거나 새 모임이 시작됐어요."
          action={
            <Button asChild variant="outline">
              <Link to="/study">모임으로</Link>
            </Button>
          }
        />
      ) : loaded ? (
        <div className="flex flex-col gap-10 pt-4 md:gap-12">
          {completion && <CompletionSummary completion={completion} questionText={questionText} />}
          <AgendaSection
            meetingId={meetingId}
            agenda={loaded.data.agenda}
            questionText={questionText}
            editable={editable}
            onResultSaved={applyResult}
            onAgendaChanged={applyAgenda}
          />
          <SelectSection
            meetingId={meetingId}
            data={loaded.data}
            editable={editable}
            onConfirmed={applyAgenda}
          />
        </div>
      ) : error !== null ? (
        <ErrorState error={error} onRetry={retry} />
      ) : (
        <Loading />
      )}
    </section>
  )
}

/** 완료할 수 없는 이유. 서버가 다시 확인하므로 여기서는 버튼을 누르기 전에 알려 주기만 합니다. */
function completeBlocker(meeting: Meeting, agenda: AgendaItem[]): string | null {
  if (todayInSeoul() < meeting.meetingDate) {
    return `${formatDay(meeting.meetingDate)}부터 완료할 수 있어요`
  }
  if (agenda.length === 0) {
    return '안건을 확정해야 완료할 수 있어요'
  }
  const missing = agenda.filter((item) => item.result === null).length
  return missing > 0 ? `결과가 없는 안건이 ${missing}개 있어요` : null
}

function CompleteButton({
  meeting,
  agendaCount,
  blocker,
  onCompleted,
  openOnArrival = false,
  onArrivalHandled,
}: {
  meeting: Meeting
  agendaCount: number
  blocker: string | null
  onCompleted: (completion: MeetingCompletion) => void
  /** 처음 그릴 때 확인 창을 엽니다. 완료할 수 없으면(blocker) 열지 않습니다. */
  openOnArrival?: boolean
  onArrivalHandled?: () => void
}) {
  const [completing, setCompleting] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [open, setOpen] = useState(openOnArrival && blocker === null)

  useEffect(() => {
    if (openOnArrival) {
      onArrivalHandled?.()
    }
    // 처음 그릴 때 한 번만 처리합니다.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const complete = async () => {
    setCompleting(true)
    setError(null)
    try {
      onCompleted(await completeMeeting(meeting.id))
    } catch (completeError) {
      setError(toApiError(completeError).message)
      setCompleting(false)
    }
  }

  return (
    <div className="flex flex-row-reverse flex-wrap items-center gap-2 sm:shrink-0 sm:flex-col sm:items-end">
      <AlertDialog open={open} onOpenChange={setOpen}>
        <AlertDialogTrigger asChild>
          <Button size="sm" className="px-3 text-sm" aria-describedby={blocker ? 'complete-blocker' : undefined} disabled={blocker !== null || completing}>
            {completing ? '완료하는 중...' : '모임 완료'}
          </Button>
        </AlertDialogTrigger>
        <AlertDialogContent>
          <AlertDialogHeader>
            <AlertDialogTitle>모임을 완료할까요?</AlertDialogTitle>
            <AlertDialogDescription>
              안건 {agendaCount}개의 결과로 모임을 마쳐요. 완료하면 안건과 결과를 바꿀 수 없고, 안건 문제의 공동 복습일이
              당겨져요. 완료한 뒤에는 이 결과를 다시 볼 수 없으니, 필요하면 완료 전에 따로 남겨 두세요.
            </AlertDialogDescription>
          </AlertDialogHeader>
          <AlertDialogFooter>
            <AlertDialogCancel>취소</AlertDialogCancel>
            <AlertDialogAction onClick={() => void complete()}>완료</AlertDialogAction>
          </AlertDialogFooter>
        </AlertDialogContent>
      </AlertDialog>
      {error && (
        <p role="alert" className="max-w-xs text-right text-sm font-semibold text-wrong">
          {error}
        </p>
      )}
    </div>
  )
}

function CompletionSummary({
  completion,
  questionText,
}: {
  completion: MeetingCompletion
  questionText: (questionId: number) => string
}) {
  return (
    <section className="overflow-hidden card-surface">
      <div className="flex flex-col items-center justify-between gap-3 bg-mint-soft px-5 py-6 text-center sm:flex-row-reverse sm:text-left">
        <ChatIllustration complete className="w-56 max-w-full sm:mr-6" />
        <div>
          <h2 className="text-[21px] font-extrabold motion-safe:animate-rise sm:text-[28px]">모임을 완료했어요</h2>
          <p className="mt-1 flex items-center justify-center gap-1.5 text-sm text-muted-foreground motion-safe:animate-rise motion-safe:[animation-delay:60ms] sm:justify-start">
            <Clock aria-hidden="true" className="size-3.5" />
            {dateTimeFormat.format(new Date(completion.completedAt))} 완료
          </p>
          {/* 완료한 모임을 다시 불러오는 API가 없어, 이 요약은 완료 응답으로만 보여 줍니다. */}
          <p className="mt-2 text-sm font-semibold text-caution motion-safe:animate-rise motion-safe:[animation-delay:90ms]">
            이 화면을 떠나면 다시 볼 수 없어요.
          </p>
        </div>
      </div>
      <h3 className="mx-5 mt-5 text-lg font-extrabold motion-safe:animate-rise motion-safe:[animation-delay:120ms] sm:mx-9">공동 복습이 당겨진 인원</h3>
      <ul className="mx-5 mt-2 divide-y border-t pb-4 motion-safe:animate-rise motion-safe:[animation-delay:180ms] sm:mx-9">
        {completion.rescheduled.map((item) => (
          <li key={item.questionId} className="flex items-start justify-between gap-4 py-3">
            <span className="font-semibold">{questionText(item.questionId)}</span>
            <span className="number-highlight shrink-0">
              <UsersRound aria-hidden="true" className="mr-1 inline size-4" />{item.affectedMembers}
              <span className="ml-0.5">명</span>
            </span>
          </li>
        ))}
      </ul>
    </section>
  )
}

function AgendaSection({
  meetingId,
  agenda,
  questionText,
  editable,
  onResultSaved,
  onAgendaChanged,
}: {
  meetingId: number
  agenda: AgendaItem[]
  questionText: (questionId: number) => string
  editable: boolean
  onResultSaved: (saved: AgendaResult) => void
  onAgendaChanged: (agenda: AgendaItem[]) => void
}) {
  return (
    <section>
      <div className="flex items-baseline justify-between gap-4">
        <h2 className="text-xl font-extrabold">안건</h2>
        <p className="number-highlight">
          {agenda.length}
          <span className="ml-0.5">개</span>
        </p>
      </div>
      {agenda.length === 0 ? (
        <Empty
          title="아직 안건이 없어요"
          description={editable ? '아래 안건 고르기에서 체크해 확정해 주세요.' : '스터디장이 안건을 확정하면 여기에 보여요.'}
        />
      ) : (
        <ol className="mt-3 space-y-3">
          {agenda.map((item) => (
            <AgendaRow
              key={item.questionId}
              meetingId={meetingId}
              item={item}
              question={questionText(item.questionId)}
              editable={editable}
              onSaved={onResultSaved}
              // 마지막 안건은 빼지 않습니다. 빼면 안건이 없어 완료할 수 없고, 다시 고르는 건 아래 안건 고르기에서 합니다.
              onSkip={
                agenda.length > 1
                  ? () =>
                      confirmAgenda(
                        meetingId,
                        agenda.map((other) => other.questionId).filter((id) => id !== item.questionId),
                      ).then(onAgendaChanged)
                  : undefined
              }
            />
          ))}
        </ol>
      )}
    </section>
  )
}

/**
 * 결론 없이 토론한 안건에 남기는 결론. 서버는 빈 결론을 받지 않으므로(docs/API_SPEC.md) 뜻이 있는 문구를 넣어 저장합니다.
 * 결과가 있으므로 완료할 때 공동 복습이 당겨집니다.
 */
const NO_CONCLUSION = '별도 결론 없이 토론함'

/** 되돌릴 수 없는 일을 하기 전에 확인을 한 번 받는 작은 버튼. */
function ConfirmButton({
  label,
  disabled,
  title,
  description,
  action,
  onConfirm,
}: {
  label: string
  disabled: boolean
  title: string
  description: string
  action: string
  onConfirm: () => void
}) {
  return (
    <AlertDialog>
      <AlertDialogTrigger asChild>
        <Button variant="outline" size="sm" className="border-border text-muted-foreground" disabled={disabled}>
          {label}
        </Button>
      </AlertDialogTrigger>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>{title}</AlertDialogTitle>
          <AlertDialogDescription>{description}</AlertDialogDescription>
        </AlertDialogHeader>
        <AlertDialogFooter>
          <AlertDialogCancel>취소</AlertDialogCancel>
          <AlertDialogAction onClick={onConfirm}>{action}</AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  )
}

/**
 * 안건 한 줄. 결과가 없는 안건은 결과를 적거나, 시간이 없어 다루지 못했으면 토론 못 함으로 이 문제만 빼고 안건을 다시 확정합니다
 * (docs/DOMAIN_RULES.md "토론과 모임 완료"). 결론이 없을 때는 결과 적기 안에서 정해 둔 결론을 채워 저장합니다.
 * 결과를 남긴 뒤에도 O 기준을 바꾸지 않았으면 안건에서 뺄 수 있습니다. 기준을 바꾼 안건은 서버가 빼기를 막으므로
 * (바뀐 근거가 기록에서 사라짐) 버튼을 두지 않습니다.
 */
function AgendaRow({
  meetingId,
  item,
  question,
  editable,
  onSaved,
  onSkip,
}: {
  meetingId: number
  item: AgendaItem
  question: string
  editable: boolean
  onSaved: (saved: AgendaResult) => void
  /** 이 안건을 빼고 다시 확정합니다. 마지막 안건이면 없습니다. */
  onSkip?: () => Promise<void>
}) {
  const [editing, setEditing] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const { snapshot, result } = item

  const run = async (action: () => Promise<void>) => {
    setBusy(true)
    setError(null)
    try {
      await action()
    } catch (actionError) {
      setError(toApiError(actionError).message)
      setBusy(false)
    }
  }

  return (
    <li className="flex flex-col gap-3 card-surface p-4 sm:p-5">
      {/* 좁은 화면에서는 버튼 묶음을 문제 아래로 내려 문제 글이 좁아지지 않게 합니다. */}
      <div className="flex items-start justify-between gap-4 max-sm:flex-col max-sm:items-stretch max-sm:gap-2">
        <div className="min-w-0 flex-1">
          <p className="flex items-center gap-3 text-lg font-extrabold">
            <MessagesSquare aria-hidden="true" className="mt-1 size-5 shrink-0 self-start text-primary" />
            <span className="min-w-0 break-words whitespace-pre-wrap">{question}</span>
          </p>
          <p className="mt-3 flex flex-wrap items-center gap-x-3 gap-y-2 text-[13px] leading-6 text-muted-foreground tabular-nums sm:text-sm">
            <span>
              확정 때 첫 풀이 <strong className="text-base text-primary">{snapshot.firstAttempts}명</strong>
              <span className="ml-3">정답률</span>{' '}
              <strong className={cn('whitespace-nowrap text-base', snapshot.firstAttempts > 0 && 'text-mint')}>
                {snapshot.firstAttempts > 0 && (
                  <span
                    aria-hidden="true"
                    className="mr-1 inline-block size-4 rounded-full align-[-2px]"
                    style={{ background: `conic-gradient(var(--mint-medium) ${snapshot.correctRate * 100}%, var(--border) 0)` }}
                  />
                )}
                {rateText(snapshot.firstAttempts, snapshot.correctRate)}
              </strong>
              <span className="ml-3">확신 오답</span> <strong className="text-base text-primary">{snapshot.confidentWrong}명</strong>
            </span>
            <Reasons reasons={snapshot.reasons} />
          </p>
          <FirstAnswersDialog source="discussion" questionId={item.questionId} question={question} />
        </div>
        {editable && !editing && (
          // 결과를 남기는 세 가지 방법을 한자리에 둡니다. 결과 적기가 기본이고, 나머지 둘은 결론이 없거나 다루지 못했을 때 씁니다.
          // 넓은 화면에서는 버튼을 세로로 쌓고 같은 너비로 늘립니다. 최소 너비는 가장 긴 버튼(안건에서 빼기)에 맞춰 카드끼리도 같게 합니다.
          <div className="flex shrink-0 flex-col items-stretch gap-2 sm:min-w-24 max-sm:flex-row max-sm:flex-wrap max-sm:justify-end">
            <Button variant="outline" size="sm" onClick={() => setEditing(true)}>
              {result ? '결과 수정' : '결과 적기'}
            </Button>
            {!result ? (
              onSkip && (
                <ConfirmButton
                  label="토론 못 함"
                  disabled={busy}
                  title="이 문제를 안건에서 뺄까요?"
                  description="토론하지 못한 문제는 안건에서 빼고 완료해요. 빼면 이 문제는 공동 복습일이 당겨지지 않아요. 남은 안건 중 결과가 없는 것은 통계를 지금 숫자로 새로 저장해요."
                  action="안건에서 빼기"
                  onConfirm={() => void run(onSkip)}
                />
              )
            ) : (
              onSkip &&
              !result.criterionChanged && (
                <ConfirmButton
                  label="안건에서 빼기"
                  disabled={busy}
                  title="이 문제를 안건에서 뺄까요?"
                  description="남긴 결론도 함께 지워져요. 빼면 이 문제는 공동 복습일이 당겨지지 않아요. 남은 안건 중 결과가 없는 것은 통계를 지금 숫자로 새로 저장해요."
                  action="안건에서 빼기"
                  onConfirm={() => void run(onSkip)}
                />
              )
            )}
          </div>
        )}
      </div>
      {error && (
        <p role="alert" className="text-sm font-semibold text-wrong">
          {error}
        </p>
      )}
      {editing ? (
        <ResultForm
          meetingId={meetingId}
          item={item}
          onCancel={() => setEditing(false)}
          onSaved={(saved) => {
            setEditing(false)
            onSaved(saved)
          }}
        />
      ) : result ? (
        <div className="flex flex-col gap-2 border-t px-4 py-3">
          <TextBlock label="결론">{result.conclusion}</TextBlock>
          {result.criterionChanged && (
            <div>
              <StatusText tone="caution">O 기준 바뀜</StatusText>
            </div>
          )}
        </div>
      ) : (
        <div className="border-t pt-3"><StatusText tone="muted">토론 결과 없음</StatusText></div>
      )}
    </li>
  )
}

type CriterionState = { kind: 'loading' } | { kind: 'loaded'; value: string } | { kind: 'unavailable'; message: string }

/**
 * 토론 결과 입력. O 기준 칸은 지금 기준(first-answers의 `currentCriterion`)으로 채우고, 고치지 않으면 그 값을 그대로 보내
 * 기준이 바뀌지 않게 합니다. 서버는 새 기준이 없으면 이 안건에서 바꿨던 기준을 처음 기준으로 되돌리기 때문입니다.
 * 스터디장이 그 문제 첫 풀이를 채점하지 않았으면 지금 기준을 받을 수 없어 빈칸으로 둡니다.
 */
function ResultForm({
  meetingId,
  item,
  onCancel,
  onSaved,
}: {
  meetingId: number
  item: AgendaItem
  onCancel: () => void
  onSaved: (saved: AgendaResult) => void
}) {
  const questionId = item.questionId
  const criterionChanged = item.result?.criterionChanged ?? false
  const [conclusion, setConclusion] = useState(item.result?.conclusion ?? '')
  const [current, setCurrent] = useState<CriterionState>({ kind: 'loading' })
  const [criterionInput, setCriterionInput] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchFirstAnswers(questionId).then(
      (firstAnswers) => !cancelled && setCurrent({ kind: 'loaded', value: firstAnswers.currentCriterion }),
      (loadError: unknown) => {
        if (cancelled) {
          return
        }
        const apiError = toApiError(loadError)
        setCurrent({
          kind: 'unavailable',
          message:
            apiError.code === OWN_GRADING_REQUIRED
              ? '내 첫 풀이를 채점하지 않아 지금 O 기준을 불러오지 못했어요. 기준을 바꿀 때만 새 기준을 적어 주세요.'
              : `지금 O 기준을 불러오지 못했어요. ${apiError.message} 기준을 바꿀 때만 새 기준을 적어 주세요.`,
        })
      },
    )
    return () => {
      cancelled = true
    }
  }, [questionId])

  const criterion = criterionInput ?? (current.kind === 'loaded' ? current.value : '')
  const criterionBlank = criterion.trim() === ''
  const conclusionBlank = conclusion.trim() === ''

  const save = async (newCriterion: string | undefined) => {
    setSaving(true)
    setError(null)
    try {
      onSaved(await saveAgendaResult(meetingId, questionId, { conclusion, newCriterion }))
    } catch (saveError) {
      setError(toApiError(saveError).message)
      setSaving(false)
    }
  }

  const conclusionId = `conclusion-${questionId}`
  const criterionId = `criterion-${questionId}`
  return (
    <form
      className="flex flex-col gap-4 rounded-lg bg-muted p-4"
      onSubmit={(event) => {
        event.preventDefault()
        void save(criterionBlank ? undefined : criterion)
      }}
    >
      <div className="flex flex-col gap-2">
        <div className="flex items-center justify-between gap-2">
          <Label className="text-base font-bold" htmlFor={conclusionId}>결론</Label>
          {/* 토론은 했지만 정리할 결론이 없을 때 정해 둔 결론을 채웁니다. 저장은 다른 결과와 같이 저장 버튼으로 합니다. */}
          <Button
            type="button"
            variant="outline"
            size="sm"
            className="border-border text-muted-foreground"
            disabled={saving || conclusion === NO_CONCLUSION}
            onClick={() => setConclusion(NO_CONCLUSION)}
          >
            결론 없음
          </Button>
        </div>
        <Textarea id={conclusionId} value={conclusion} onChange={(event) => setConclusion(event.target.value)} />
      </div>
      <div className="flex flex-col gap-2">
        <Label className="text-base font-bold" htmlFor={criterionId}>O 기준</Label>
        <p className="text-sm text-muted-foreground">
          고치면 저장할 때 이 문제의 O 기준이 바로 바뀌고, 그 뒤에 내는 풀이부터 새 기준을 써요.
        </p>
        <Textarea
          id={criterionId}
          value={criterion}
          disabled={current.kind === 'loading'}
          placeholder={current.kind === 'loading' ? '지금 기준을 불러오는 중...' : undefined}
          onChange={(event) => setCriterionInput(event.target.value)}
        />
        {current.kind === 'unavailable' && <p className="text-sm text-muted-foreground">{current.message}</p>}
        {criterionChanged && criterionBlank && (
          <p className="text-sm font-semibold text-caution">
            새 기준을 비워 두고 저장하면 이 안건에서 바꿨던 O 기준이 처음 기준으로 돌아가요.
          </p>
        )}
      </div>
      {error && (
        <p role="alert" className="text-sm font-semibold text-wrong">
          {error}
        </p>
      )}
      <div className="flex flex-wrap justify-end gap-2">
        <Button type="button" variant="outline" size="lg" onClick={onCancel} disabled={saving}>
          취소
        </Button>
        {criterionChanged && (
          <Button type="button" variant="outline" size="lg" disabled={saving || conclusionBlank} onClick={() => void save(undefined)}>
            처음 기준으로 되돌리기
          </Button>
        )}
        <Button type="submit" size="lg" disabled={saving || conclusionBlank || current.kind === 'loading'}>
          {saving ? '저장하는 중...' : '저장'}
        </Button>
      </div>
    </form>
  )
}

/**
 * 범위 문제의 첫 풀이 통계를 표 하나로 보여 줍니다. 토론 후보를 사유와 함께 위에 두고, 후보가 아닌 문제는 접어 둡니다.
 * 스터디장은 여기서 체크해 안건을 확정합니다. 후보가 아니어도 범위 문제면 안건이 될 수 있습니다. O 기준을 바꾼 안건은 서버가 빼지 못하게 하므로
 * 화면에서도 체크 해제를 막습니다.
 */
function SelectSection({
  meetingId,
  data,
  editable,
  onConfirmed,
}: {
  meetingId: number
  data: DiscussionData
  editable: boolean
  onConfirmed: (agenda: AgendaItem[]) => void
}) {
  const { stats, candidates, agenda } = data
  const [edited, setEdited] = useState<Set<number> | null>(null)
  const [showAll, setShowAll] = useState(false)
  const [touched, setTouched] = useState<Set<number>>(() => new Set())
  const [confirming, setConfirming] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [seenAgenda, setSeenAgenda] = useState(agenda)

  // 안건이 이 표 밖에서 바뀌면(위 안건의 `토론 못 함`) 빠진 문제를 고르던 선택에서도 뺍니다.
  // 그대로 두면 다시 확정할 때 뺀 문제가 되살아납니다. 결과만 바뀐 경우에는 선택을 건드리지 않습니다.
  if (seenAgenda !== agenda) {
    setSeenAgenda(agenda)
    const now = new Set(agenda.map((item) => item.questionId))
    const removed = seenAgenda.map((item) => item.questionId).filter((id) => !now.has(id))
    if (edited && removed.length > 0) {
      setEdited(new Set([...edited].filter((id) => !removed.includes(id))))
    }
  }

  const locked = new Set(agenda.filter((item) => item.result?.criterionChanged).map((item) => item.questionId))
  const selected = new Set([...(edited ?? agenda.map((item) => item.questionId)), ...locked])
  const hasAgenda = agenda.length > 0
  // 같은 선택으로 다시 확정해도 결과가 없는 안건의 통계를 새로 저장하므로 버튼은 끄지 않습니다(docs/DOMAIN_RULES.md "토론과 모임 완료").
  const unchanged = hasAgenda && selected.size === agenda.length && agenda.every((item) => selected.has(item.questionId))

  const toggle = (questionId: number, checked: boolean) => {
    if (locked.has(questionId)) {
      return
    }
    const next = new Set(selected)
    if (checked) {
      next.add(questionId)
    } else {
      next.delete(questionId)
    }
    setEdited(next)
    setTouched((prev) => new Set(prev).add(questionId))
  }

  const confirm = async () => {
    setConfirming(true)
    setError(null)
    try {
      // 서버는 안건을 범위 순서로 돌려주므로 보낼 때도 범위 순서로 맞춥니다.
      const agenda = await confirmAgenda(
        meetingId,
        stats.map((stat) => stat.questionId).filter((questionId) => selected.has(questionId)),
      )
      setEdited(null)
      onConfirmed(agenda)
    } catch (confirmError) {
      setError(toApiError(confirmError).message)
    } finally {
      setConfirming(false)
    }
  }

  const selection = editable ? { selected, locked, onToggle: toggle } : undefined
  // 후보(후보 순서)를 위에, 나머지 범위 문제(범위 순서)를 아래에 둡니다.
  const candidateIds = new Set(candidates.map((candidate) => candidate.questionId))
  const others = stats.filter((stat) => !candidateIds.has(stat.questionId))
  // 후보가 아닌 문제는 접어 두되, 확정된 안건과 한 번이라도 체크를 바꾼 문제는 접어도 보이게 합니다.
  // 체크를 풀자마자 줄이 사라지지 않게 하려는 것입니다. 후보가 없으면 처음부터 모두 보여 줍니다.
  const expanded = showAll || candidates.length === 0
  const keptIds = new Set([...agenda.map((item) => item.questionId), ...touched])
  const visibleOthers = expanded ? others : others.filter((stat) => keptIds.has(stat.questionId))
  const hiddenCount = others.length - visibleOthers.length
  const rows = [...candidates, ...visibleOthers]

  return (
    <section id="select" className="flex scroll-mt-4 flex-col gap-4">
      <div>
        <h2 className="text-xl font-extrabold">{editable ? '안건 고르기' : '학습 범위 첫 풀이 통계'}</h2>
        <p className="mt-1 text-sm text-muted-foreground">
          {editable ? '체크한 문제로 안건을 확정해요. ' : ''}
          토론 후보(첫 풀이 인원이 참여자의 절반 이상이면서 2명 이상인 문제)를 사유와 함께 위에 두었어요.
          {editable ? ' 후보가 아닌 문제도 고를 수 있어요.' : ''}
        </p>
        {candidates.length === 0 && (
          <p className="mt-2 text-sm font-semibold text-muted-foreground">아직 토론 후보가 없어요. 구성원이 첫 풀이를 채점하면 생겨요.</p>
        )}
        <QuestionTable rows={rows} selection={selection} />
        {candidates.length > 0 && (showAll ? others.length > 0 : hiddenCount > 0) && (
          <div className="mt-2 flex justify-center">
            <Button variant="ghost" size="sm" onClick={() => setShowAll((open) => !open)} aria-expanded={showAll}>
              {showAll ? '후보가 아닌 문제 접기' : `후보가 아닌 범위 문제 ${hiddenCount}개 더 보기`}
            </Button>
          </div>
        )}
      </div>
      {editable && (
        <div className="flex flex-col items-end gap-2 border-t pt-4">
          <div className="flex items-center gap-3">
            <span className="text-sm font-bold text-muted-foreground tabular-nums">{selected.size}개 선택</span>
            <Button
              size="lg"
              variant={unchanged ? 'outline' : 'default'}
              onClick={() => void confirm()}
              disabled={selected.size === 0 || confirming}
            >
              {confirming ? '확정하는 중...' : hasAgenda ? '안건 다시 확정' : '안건 확정'}
            </Button>
          </div>
          {unchanged && (
            <p className="text-right text-sm text-muted-foreground">
              선택을 그대로 다시 확정하면 결과가 없는 안건의 통계를 지금 숫자로 새로 저장해요.
            </p>
          )}
          {error && (
            <p role="alert" className="text-sm font-semibold text-wrong">
              {error}
            </p>
          )}
        </div>
      )}
    </section>
  )
}

interface Selection {
  selected: Set<number>
  locked: Set<number>
  onToggle: (questionId: number, checked: boolean) => void
}

function QuestionTable({ rows, selection }: { rows: (QuestionStat & { reasons?: CandidateReason[] })[]; selection?: Selection }) {
  return (
    <Table containerClassName="mt-4" className="table-fixed text-base">
      <TableHeader>
        <TableRow>
          {selection && <TableHead className="w-12" aria-label="안건 선택" />}
          <TableHead className={selection ? undefined : 'pl-4 sm:pl-5'}>문제</TableHead>
          <TableHead className="hidden w-20 text-right md:table-cell">첫 풀이</TableHead>
          <TableHead className="hidden w-20 text-right md:table-cell">O / X</TableHead>
          <TableHead className="hidden w-20 text-right md:table-cell">정답률</TableHead>
          <TableHead className="hidden w-20 text-right md:table-cell">확신 오답</TableHead>
          <TableHead className="hidden w-32 pr-5 text-right md:table-cell">후보 사유</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {rows.map((row) => {
          const checkboxId = `select-${row.questionId}`
          const locked = selection?.locked.has(row.questionId) ?? false
          return (
            <TableRow
              key={row.questionId}
              className={cn('h-16', selection?.selected.has(row.questionId) && 'row-selected bg-accent text-primary hover:bg-accent')}
              data-selected={selection?.selected.has(row.questionId) || undefined}
            >
              {selection && (
                <TableCell className="pl-4 sm:pl-5">
                  <Checkbox
                    id={checkboxId}
                    checked={selection.selected.has(row.questionId)}
                    disabled={locked}
                    onCheckedChange={(checked) => selection.onToggle(row.questionId, checked === true)}
                    className="align-middle"
                  />
                </TableCell>
              )}
              {/* 좁은 화면에서는 뒤의 통계 칸이 숨어 이 칸이 줄의 오른쪽 끝입니다(`row-selected` 참고). */}
              <TableCell data-row-end-narrow className={cn('py-4 pr-4 wrap-anywhere whitespace-normal', !selection && 'pl-4 sm:pl-5')}>
                {selection ? (
                  <label htmlFor={checkboxId} className="font-semibold break-words">
                    {row.question}
                  </label>
                ) : (
                  <span className="font-semibold break-words">{row.question}</span>
                )}
                <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1 text-sm text-muted-foreground tabular-nums md:hidden">
                  <span>첫 풀이 {row.firstAttempts}명</span>
                  <span>정답률 {rateText(row.firstAttempts, row.correctRate)}</span>
                  {row.reasons && <Reasons reasons={row.reasons} candidate />}
                </div>
                {locked && (
                  <p className="mt-1 text-sm text-muted-foreground">
                    O 기준을 바꾼 안건이라 뺄 수 없어요. 결과에서 처음 기준으로 되돌리면 뺄 수 있어요.
                  </p>
                )}
              </TableCell>
              <TableCell className="hidden text-right tabular-nums md:table-cell">{row.firstAttempts}명</TableCell>
              <TableCell className="hidden text-right tabular-nums md:table-cell">
                <span className="text-correct">{row.oCount}</span> / <span className="text-wrong">{row.xCount}</span>
              </TableCell>
              <TableCell className={cn('hidden text-right tabular-nums md:table-cell', row.firstAttempts > 0 && 'font-bold text-mint')}>
                {rateText(row.firstAttempts, row.correctRate)}
              </TableCell>
              <TableCell className="hidden text-right tabular-nums md:table-cell">{row.confidentWrong}명</TableCell>
              <TableCell className="hidden pr-5 text-right md:table-cell">
                {row.reasons && <Reasons reasons={row.reasons} candidate />}
              </TableCell>
            </TableRow>
          )
        })}
      </TableBody>
    </Table>
  )
}

/**
 * 후보 사유. `candidate`이면 후보 목록의 줄이라, 사유 없이 첫 풀이 인원만 채운 후보를 "후보"로 표시해 후보가 아닌 문제와 구분합니다.
 * 안건의 저장된 통계는 후보가 아니었던 문제도 사유가 비어 있으므로 이 표시를 쓰지 않습니다.
 */
function Reasons({ reasons, candidate = false }: { reasons: CandidateReason[]; candidate?: boolean }) {
  return (
    <span className="inline-flex flex-wrap justify-end gap-x-2">
      {candidate && reasons.length === 0 && <StatusText tone="muted">후보</StatusText>}
      {reasons.map((reason) => (
        <StatusText key={reason} tone={REASONS[reason].tone}>
          {REASONS[reason].label}
        </StatusText>
      ))}
    </span>
  )
}

/** 첫 풀이가 없으면 정답률이 0으로 오므로 0%와 구분해 "-"로 보여 줍니다. */
function rateText(firstAttempts: number, correctRate: number) {
  return firstAttempts === 0 ? '-' : `${Math.round(correctRate * 100)}%`
}
