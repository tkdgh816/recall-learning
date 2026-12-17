package com.recall.experiment;

import com.recall.TestcontainersConfiguration;
import com.recall.study.application.StudyJoinRateLimiter;
import com.recall.study.application.StudyJoinRateLimiter.Policy;
import com.recall.study.application.StudyService;
import com.recall.study.domain.StudyMemberRepository;
import com.recall.study.domain.StudyRepository;
import com.recall.study.infrastructure.StudyTestData;
import com.recall.user.infrastructure.jwt.JwtProvider;
import io.github.bucket4j.TimeMeter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@DirtiesContext
@Transactional
class JoinExperimentTest implements TimeMeter {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtProvider jwt;
    @Autowired StudyRepository studies;
    @Autowired StudyMemberRepository members;
    @MockitoBean StudyJoinRateLimiter gate;
    @MockitoSpyBean StudyService service;
    long second;
    public long currentTimeNanos() { return TimeUnit.SECONDS.toNanos(second); }
    public boolean isWallClockBased() { return false; }
    StringBuilder rows = new StringBuilder("mode,round,scenario,t,status,retryAfter,us\n");
    int calls;

    @Test
    void replay() throws Exception {
        var data = new StudyTestData(jdbc, studies, members);
        var study = data.saveStudy("가입 실험");
        data.saveLeader(study, data.insertUser());
        var counts = new StringBuilder("policy,created,after119s,after120s\n");
        var dir = Files.createDirectories(Path.of("build","experiment"));
        for (var mode : Policy.values()) {
            var limiter = new StudyJoinRateLimiter(mode,5,this);
            doAnswer(i -> limiter.retryAfterSeconds(i.getArgument(0))).when(gate).retryAfterSeconds(anyLong());
            for (int round = -1; round < 10; round++) {
                String normal = jwt.createAccessToken(data.insertUser());
                String repeat = jwt.createAccessToken(data.insertUser());
                clearInvocations(service);
                calls = 0;
                second = 59;
                request(mode,round,"blank",normal," ",400);
                for (int i=0;i<5;i++) request(mode,round,"initial",repeat,"ZZZZZZ",404);
                for (int i=0;i<5;i++) request(mode,round,"excess",repeat,"ZZZZZZ",mode==Policy.NONE?404:429);
                second = 61;
                boolean greedy = mode == Policy.GREEDY || mode == Policy.EXPIRING;
                for (int i=0;i<5;i++) request(mode,round,"boundary",repeat,"ZZZZZZ",greedy?429:404);
                for (int i=0;i<2;i++) request(mode,round,"typo",normal,"ZZZZZZ",404);
                request(mode,round,"success",normal,study.getInviteCode(),200);
                second = 71;
                request(mode,round,"refill",repeat,"ZZZZZZ",mode==Policy.FIXED?429:404);
                second = 131;
                for (int i=0;i<5;i++) request(mode,round,"restored",repeat,"ZZZZZZ",404);
                verify(service,times(calls)).join(anyLong(),any());
                second = 251;
                limiter.sweep();
            }
            var memory = new StudyJoinRateLimiter(mode,5,this);
            second = 0;
            for (int i=1; i<=10000; i++) memory.retryAfterSeconds(i);
            int initial = memory.retained();
            second = 119;
            memory.sweep();
            int before = memory.retained();
            second = 120;
            memory.sweep();
            assertThat(before).isEqualTo(initial);
            assertThat(memory.retained()).isEqualTo(mode==Policy.EXPIRING?0:initial);
            counts.append(mode+","+initial+","+before+","+memory.retained()+"\n");
        }
        Files.writeString(dir.resolve("requests.csv"),rows);
        Files.writeString(dir.resolve("retained.csv"),counts);
    }

    void request(Policy mode, int round, String scenario, String token, String code, int expected) throws Exception {
        var req = post("/api/studies/join").header("Authorization","Bearer "+token)
                .contentType("application/json").content("{\"inviteCode\":\""+code+"\"}");
        long start = System.nanoTime();
        var response = mvc.perform(req).andReturn().getResponse();
        long us = (System.nanoTime()-start)/1000;
        assertThat(response.getStatus()).isEqualTo(expected);
        var wait = response.getHeader("Retry-After");
        if (expected==429) {
            assertThat(response.getContentAsString()).contains("JOIN_RATE_LIMITED");
            assertThat(wait).isEqualTo(mode==Policy.FIXED ? (second==59?"1":"49") : (second==59?"12":"10"));
        } else if (expected!=400) calls++;
        if (round>=0) rows.append(mode+","+round+","+scenario+","+second+","+expected+","+(wait==null?"":wait)+","+us+"\n");
    }
}
