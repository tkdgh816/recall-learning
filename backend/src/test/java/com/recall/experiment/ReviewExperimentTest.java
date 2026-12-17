package com.recall.experiment;

import com.recall.learning.application.ReviewScheduleWriter;
import java.lang.management.ManagementFactory;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@DirtiesContext
@Import(JdbcCounter.class)
class ReviewExperimentTest extends ExperimentFixture {
    @Autowired ReviewScheduleWriter writer;
    final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    final com.sun.management.ThreadMXBean bean =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    final StringBuilder csv = new StringBuilder(
            "members,questions,percent,mode,rep,elapsedMs,selects,updates,batchExecutions,batchRows,allocatedKiB,affected\n");

    @Test
    void benchmark() throws Exception {
        boolean full = "full".equals(System.getenv("REVIEW_RUN"));
        for (int[] shape : full ? new int[][]{{5,5,5},{20,30,30},{50,100,3},{100,200,1}}
                : new int[][]{{5,5,1}}) {
            int m = shape[0], q = shape[1];
            prepare(m, q, today);
            jdbc.update("""
                    insert into agenda_item(meeting_id,question_id,snapshot_first_attempts,snapshot_correct_rate,
                        snapshot_confident_wrong,snapshot_reasons,conclusion,created_at,updated_at)
                    select meeting_id,question_id,?,0,?,'CONFIDENT_WRONG','합의',now(6),now(6)
                    from meeting_question where meeting_id=?
                    """, m, m, meeting);
            jdbc.update("""
                    insert into review_state(user_id,question_id,step,next_review_date,last_confident_wrong,version,created_at,updated_at)
                    select sm.user_id,mq.question_id,2,?,false,0,now(6),now(6)
                    from study_member sm cross join meeting_question mq where sm.study_id=? and mq.meeting_id=?
                    """,today,study,meeting);
            for (int pct : m == 20 ? new int[]{50,0,25,100} : new int[]{50}) {
                int reps = pct == 50 ? shape[2] : 3;
                for (int i = m <= 20 ? -1 : 0; i < reps; i++) {
                    var modes = new ArrayList<>(List.of("V0","V1","V2","B30","C10"));
                    if (m == 20 && pct == 50 || m == 50) modes.addAll(List.of("B10","B50","B100","C25","C50"));
                    Collections.shuffle(modes, new Random(4321 + i));
                    for (String mode : modes) run(mode,m,q,pct,i);
                    save("review",csv);
                }
            }
        }
    }

    void run(String mode, int m, int q, int pct, int rep) {
        int changed = m*pct/100;
        jdbc.update("update meeting set status='IN_PROGRESS',completed_at=null,in_progress_flag=1,version=0 where id=?",meeting);
        jdbc.update("""
                update review_state r join meeting_question mq on r.question_id=mq.question_id
                set r.next_review_date=if(r.user_id<=?,?,?),r.version=0 where mq.meeting_id=?
                """,changed == 0 ? 0 : users.get(changed-1),today.plusDays(10),today.plusDays(1),meeting);
        ReflectionTestUtils.setField(discussion,"originalLoop",mode.equals("V0"));
        ReflectionTestUtils.setField(writer,"reuseOnly",mode.equals("V1"));
        ReflectionTestUtils.setField(writer,"chunkSize",mode.startsWith("C") ? Integer.parseInt(mode.substring(1))
                : mode.equals("V1") ? 1 : Integer.MAX_VALUE);
        ReflectionTestUtils.setField(writer,"batchSize",mode.startsWith("B") ? Integer.parseInt(mode.substring(1))
                : mode.startsWith("C") ? 30 : 0);
        var counter = new JdbcCounter();
        JdbcCounter.CURRENT.set(counter);
        long allocated = bean.getCurrentThreadAllocatedBytes();
        long start = System.nanoTime();
        var result = discussion.complete(leader,meeting);
        long us = (System.nanoTime()-start)/1000;
        long kib = (bean.getCurrentThreadAllocatedBytes()-allocated)/1024;
        JdbcCounter.CURRENT.remove();
        assertThat(counter.reads).isPositive();
        assertThat(result.rescheduled()).hasSize(q);
        for (int j = 0; j < q; j++) {
            assertThat(result.rescheduled().get(j).affectedMembers()).isEqualTo(changed);
            assertThat(result.rescheduled().get(j).questionId()).isEqualTo(questions.get(j));
        }
        assertThat(jdbc.queryForObject("""
                select count(*) from review_state r join meeting_question mq on mq.question_id=r.question_id
                where mq.meeting_id=? and r.step=2 and
                if(r.user_id<=?,r.version=1 and r.next_review_date=?,r.version=0 and r.next_review_date=?)
                """,Long.class,meeting,changed==0 ? 0 : users.get(changed-1),today.plusDays(3),today.plusDays(1)))
                .isEqualTo((long)m*q);
        if (rep >= 0) csv.append(m+","+q+","+pct+","+mode+","+rep+","+us/1000.0+","+counter.reads+","
                +counter.writes+","+counter.batches+","+counter.adds+","+kib+","+q*changed+"\n");
    }
}
