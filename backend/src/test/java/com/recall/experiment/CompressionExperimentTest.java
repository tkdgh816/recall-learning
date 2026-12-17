package com.recall.experiment;

import com.recall.user.infrastructure.jwt.JwtProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        properties = {"server.port=8082", "server.address=127.0.0.1"})
@DirtiesContext
@EnabledIfEnvironmentVariable(named="RUN_HTTP",matches="true")
class CompressionExperimentTest extends ExperimentFixture {
    @Autowired JwtProvider jwt;

    @Test
    void capture() throws Exception {
        var dir = Files.createDirectories(Path.of("build","experiment","json"));
        var input = new StringBuilder();
        Random random = new Random(803);
        for (int[] size : new int[][]{{5,10,100},{20,50,300},{50,100,500},{100,200,1000}}) {
            prepare(size[0], size[1], LocalDate.now());
            long set = data.problemSetIdOf(questions.getFirst());
            for (long q : questions) {
                jdbc.update("update question set content=?,model_answer=?,criterion=? where id=?",
                        sentence(random,80),sentence(random,140),sentence(random,60),q);
            }
            // 첫 답변 API는 한 문제만 받는다. 각 참여자별 원문을 만들고 나머지 문제에는 통계용으로 복제한다.
            for (long user : users) {
                jdbc.update("""
                        insert into attempt(user_id,question_id,answer,confidence,criterion_snapshot,status,result,
                        graded_at,first_flag,open_flag,created_at,updated_at)
                        select ?,id,?,'CONFIDENT',criterion,'GRADED',if(mod(id+?,2)=0,'O','X'),now(6),1,null,now(6),now(6)
                        from question where problem_set_id=?
                        """,user,sentence(random,size[2]),user,set);
            }
            input.append(size[0]+" "+meeting+" "+questions.getFirst()+" "+set+" "+jwt.createAccessToken(leader)+"\n");
        }
        var process = new ProcessBuilder("node","../experiments/08-compression/scripts/capture.mjs")
                .redirectErrorStream(true).redirectOutput(dir.getParent().resolve("capture.log").toFile()).start();
        try (var out = process.getOutputStream()) { out.write(input.toString().getBytes()); }
        assertThat(process.waitFor()).isZero();
    }

    private String sentence(Random random, int length) {
        var words = ("캐시 학습 기록 응답 조건 분기 처리 비교 시간 복습 요청 결과 검증 문제 경계 데이터 저장 "
                + "인덱스 서버 일관성 네트워크 비용 지연 HTTP JVM Java Spring 메모리 전달 조회 실패 "
                + "시각 인증 자원 할당 도메인 정책 분리 회복 단계 상태 서비스").split(" ");
        StringBuilder text = new StringBuilder();
        while (text.length()<length) {
            text.append(words[random.nextInt(words.length)]).append(" ")
                    .append(words[random.nextInt(words.length)]).append("의 ")
                    .append(words[random.nextInt(words.length)]).append(" 조건을 ")
                    .append(random.nextInt(1000)).append("회 확인합니다. ");
        }
        return text.substring(0,length);
    }
}
