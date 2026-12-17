package com.recall.experiment;

import com.recall.TestcontainersConfiguration;
import com.recall.learning.application.AttemptService;
import com.recall.learning.application.dto.GradeRequest;
import com.recall.learning.application.dto.SubmitAttemptRequest;
import com.recall.learning.domain.Confidence;
import com.recall.learning.domain.GradeResult;
import com.recall.meeting.application.DiscussionService;
import com.recall.meeting.application.dto.AgendaRequest;
import com.recall.meeting.application.dto.AgendaResultRequest;
import com.recall.meeting.domain.MeetingRepository;
import com.recall.meeting.domain.MeetingQuestionRepository;
import com.recall.meeting.infrastructure.MeetingTestData;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Import(TestcontainersConfiguration.class)
abstract class ExperimentFixture {
    @Autowired JdbcTemplate jdbc;
    @Autowired MeetingRepository meetings;
    @Autowired MeetingQuestionRepository ranges;
    @Autowired DiscussionService discussion;
    @Autowired AttemptService attempts;
    MeetingTestData data;
    long study, leader, meeting;
    List<Long> users;
    List<Long> questions;

    void prepare(int members, int count, LocalDate date) {
        data = new MeetingTestData(jdbc, meetings, ranges);
        study = data.insertStudy();
        users = new ArrayList<>();
        for (int i = 0; i < members; i++) {
            long id = data.insertUser("참가자" + i);
            users.add(id);
            data.insertMember(study, id, i == 0 ? "LEADER" : "MEMBER");
        }
        leader = users.getFirst();
        questions = data.insertQuestions(study, count);
        var saved = data.saveMeeting(study, "실험 모임", date);
        data.saveRange(saved, questions);
        meeting = saved.getId();
    }

    long submit(int member, int index) {
        return attempts.submit(users.get(member), questions.get(index),
                new SubmitAttemptRequest("가상 답변 " + member, Confidence.CONFIDENT)).attemptId();
    }

    void grade(int member, long id) {
        attempts.grade(users.get(member), id, new GradeRequest(GradeResult.O));
    }

    void confirm() {
        discussion.confirmAgenda(leader, meeting, new AgendaRequest(questions));
    }

    void result(int question, String criterion) {
        discussion.saveResult(leader, meeting, questions.get(question), new AgendaResultRequest("합의", criterion));
    }

    static void save(String name, StringBuilder rows) throws Exception {
        Path dir = Files.createDirectories(Path.of("build", "experiment"));
        Files.writeString(dir.resolve(name + ".csv"), rows);
    }
}
