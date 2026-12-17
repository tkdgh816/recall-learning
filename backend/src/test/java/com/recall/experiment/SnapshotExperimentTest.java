package com.recall.experiment;

import static org.assertj.core.api.Assertions.*;

import com.recall.global.error.BusinessException;
import com.recall.learning.application.FirstAnswerService;
import com.recall.learning.application.dto.FirstAnswersResponse.Answer;
import com.recall.meeting.application.dto.AgendaRequest;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@DirtiesContext
class SnapshotExperimentTest extends ExperimentFixture {
    @Autowired FirstAnswerService answers;
    @Autowired JsonMapper json;

    @Test
    void compareLiveAndStoredAcrossEditsAndRestore() throws Exception {
        prepare(5, 2, LocalDate.of(2030, 1, 1));
        confirm();
        assertThat(discussion.agenda(leader, meeting).getFirst().snapshot().firstAttempts()).isZero();
        String[] expected = {"기준", "보완 B", "보완 C"};
        long[] ids = new long[3];
        var csv = new StringBuilder("stage,attempts,liveMatches,snapshotMatches,storedUtf8Bytes\n");
        for (int i = 0; i < 4; i++) {
            if (i > 0) result(0, i == 3 ? null : expected[i]);
            if (i < 3) ids[i] = submit(i, 0);
            if (i == 1) {
                assertThatThrownBy(() -> discussion.confirmAgenda(leader, meeting,
                        new AgendaRequest(List.of(questions.get(1))))).isInstanceOf(BusinessException.class)
                        .hasMessageContaining("기준");
            }
            String current = data.criterionOf(questions.getFirst());
            assertThat(current).isEqualTo(expected[i % 3]);
            int n = Math.min(i + 1, 3), live = 0, stored = 0, bytes = 0;
            for (int j = 0; j < n; j++) {
                var old = attempts.getAttempt(users.get(j), ids[j]);
                assertThat(old.criterion()).isEqualTo(expected[j]);
                if (current.equals(expected[j])) live++;
                if (old.criterion().equals(expected[j])) stored++;
                bytes += old.criterion().getBytes(StandardCharsets.UTF_8).length;
            }
            csv.append(List.of("A","B","C","restore").get(i)).append("," + n + "," + live + "," + stored + "," + bytes + "\n");
        }
        for (int i = 0; i < 3; i++) grade(i, ids[i]);
        var first = answers.firstAnswers(leader, questions.getFirst());
        assertThat(first.currentCriterion()).isEqualTo("기준");
        assertThat(first.answers().stream().collect(Collectors.toMap(Answer::answer, Answer::criterionAtThatTime)))
                .isEqualTo(Map.of("가상 답변 0", "기준", "가상 답변 1", "보완 B", "가상 답변 2", "보완 C"));
        assertThat(first.answers().stream().filter(Answer::mine)).hasSize(1);
        assertThat(json.writeValueAsString(discussion.agenda(users.getLast(), meeting)))
                .doesNotContain("\"criterion\":", "보완 B", "보완 C");
        save("criteria", csv);
    }

    @Test
    void reconfirmOnlyRefreshesUndiscussedQuestions() throws Exception {
        prepare(5, 2, LocalDate.of(2030, 1, 1));
        var csv = new StringBuilder("step,live,discussed,undiscussed\n");
        for (int i = 0; i < 5; i++) {
            for (int q = 0; q < 2; q++) grade(i, submit(i, q));
            if (i == 1) confirm();
            if (i >= 1) record(csv, i + 1, "graded", i == 4 ? 4 : 2, i == 4 ? 4 : 2);
            if (i == 3 || i == 4) {
                confirm();
                record(csv, i + 1, "reconfirm", 4, i + 1);
                if (i == 3) result(0, "새 기준");
            }
        }
        assertThat(discussion.agenda(leader, meeting).getFirst().result().conclusion()).isEqualTo("합의");
        save("agenda", csv);
    }

    private void record(StringBuilder csv, int live, String action, int a, int b) {
        var agenda = discussion.agenda(leader, meeting);
        assertThat(discussion.questionStats(leader, meeting)).allMatch(q -> q.firstAttempts() == live);
        assertThat(agenda.getFirst().snapshot().firstAttempts()).isEqualTo(a);
        assertThat(agenda.getLast().snapshot().firstAttempts()).isEqualTo(b);
        csv.append(action + "," + live + "," + a + "," + b + "\n");
    }

    @Test
    void measureLogicalCopyCost() throws Exception {
        var csv = new StringBuilder("attempts,criterionBytes,totalBytes\n");
        for (int size : List.of(100, 300, 1000)) {
            String sample = "학".repeat(size / 3) + ".".repeat(size % 3);
            int bytes = sample.getBytes(StandardCharsets.UTF_8).length;
            assertThat(bytes).isEqualTo(size);
            for (int n : List.of(1000, 10000, 100000)) csv.append(n + "," + bytes + "," + n * bytes + "\n");
        }
        save("size", csv);
    }
}
