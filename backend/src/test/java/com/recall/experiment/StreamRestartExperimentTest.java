package com.recall.experiment;

import com.recall.RecallLearningApplication;
import com.recall.meeting.application.MeetingService;
import com.recall.meeting.application.StudyEventRegistry;
import com.recall.meeting.application.dto.UpdateMeetingRequest;
import com.recall.meeting.domain.MeetingQuestionRepository;
import com.recall.meeting.domain.MeetingRepository;
import com.recall.meeting.infrastructure.MeetingTestData;
import com.recall.user.infrastructure.jwt.JwtProvider;
import com.zaxxer.hikari.HikariDataSource;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import static org.assertj.core.api.Assertions.assertThat;

/** 별도의 컨테이너 하나를 유지한 상태에서 애플리케이션 컨텍스트와 HTTP 서버를 교체한다. */
@EnabledIfEnvironmentVariable(named="RUN_HTTP",matches="true")
class StreamRestartExperimentTest {
    private ConfigurableApplicationContext boot(MySQLContainer db, boolean osiv) {
        return new SpringApplicationBuilder(RecallLearningApplication.class)
                .initializers(ctx -> TestPropertyValues.of(
                        "spring.datasource.url="+db.getJdbcUrl(),
                        "spring.datasource.username="+db.getUsername(),
                        "spring.datasource.password="+db.getPassword(),
                        "spring.jpa.open-in-view="+osiv,
                        "server.address=127.0.0.1","server.port=8082",
                        "spring.lifecycle.timeout-per-shutdown-phase=2s",
                        "server.shutdown=immediate").applyTo(ctx))
                .run();
    }

    @Test
    void afterRestart() throws Exception {
        var csv = new StringBuilder("osiv,subscribers,activeConnections,loadedAfterRestart\n");
        try (var db = new MySQLContainer(DockerImageName.parse("mysql:8.4")).withEnv("TZ","Asia/Seoul");
             var client = HttpClient.newHttpClient()) {
            db.start();
            long study, user, meeting;
            String access;
            try (var app=boot(db,true)) {
                var data=new MeetingTestData(app.getBean(JdbcTemplate.class),app.getBean(MeetingRepository.class),
                        app.getBean(MeetingQuestionRepository.class));
                study=data.insertStudy();
                user=data.insertUser("재연결");
                data.insertMember(study,user,"LEADER");
                var saved=data.saveMeeting(study,"재시작 전",LocalDate.now(app.getBean(Clock.class)));
                meeting=saved.getId();
                data.saveRange(saved,data.insertQuestions(study,2));
                access=app.getBean(JwtProvider.class).createAccessToken(user);
                int held=probe(app,client,study,access);
                csv.append("true,5,"+held+",\n");
                assertThat(held).isEqualTo(5);
            }
            try (var app=boot(db,false)) {
                assertThat(app.getBean(StudyEventRegistry.class).connected()).isZero();
                app.getBean(MeetingService.class).update(user,meeting,new UpdateMeetingRequest("afterRestart",null,null));
                int held=probe(app,client,study,access);
                assertThat(held).isZero();
                var response=client.send(request(study,"meetings/current",access),HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.body()).contains("afterRestart");
                csv.append("false,5,"+held+",true\n");
            }
            ExperimentFixture.save("restart",csv);
        }
    }

    private int probe(ConfigurableApplicationContext app,HttpClient client,long study,String access) throws Exception {
        var inputs=new ArrayList<InputStream>();
        try {
            for(int i=0;i<5;i++) {
                var response=client.send(request(study,"events",access),HttpResponse.BodyHandlers.ofInputStream());
                inputs.add(response.body());
                assertThat(response.statusCode()).isEqualTo(200);
                var reader=new BufferedReader(new InputStreamReader(response.body()));
                assertThat(reader.readLine()).contains("ready");
            }
            assertThat(app.getBean(StudyEventRegistry.class).connected()).isEqualTo(5);
            return app.getBean(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections();
        } finally {
            app.getBean(StudyEventRegistry.class).disconnect(study);
            for(var input:inputs) input.close();
        }
    }

    private HttpRequest request(long study,String path,String access) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:8082/api/studies/"+study+"/"+path))
                .header("Authorization","Bearer "+access).timeout(Duration.ofSeconds(8)).GET().build();
    }
}
