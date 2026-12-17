package com.recall.experiment;

import com.recall.meeting.application.MeetingService;
import com.recall.meeting.application.StudyEventRegistry;
import com.recall.meeting.application.dto.CreateMeetingRequest;
import com.recall.meeting.application.dto.UpdateMeetingRequest;
import com.recall.user.infrastructure.jwt.JwtProvider;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;
import static java.util.concurrent.TimeUnit.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.DEFINED_PORT,
        properties={"server.address=127.0.0.1","server.port=8082","events.pulse-ms=3000"})
@DirtiesContext
@EnabledIfEnvironmentVariable(named="RUN_HTTP",matches="true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class StreamExperimentTest extends ExperimentFixture {
    @Autowired JwtProvider jwt;
    @Autowired StudyEventRegistry registry;
    @Autowired MeetingService service;
    @Autowired TransactionTemplate tx;
    @Autowired Clock clock;
    @Autowired com.zaxxer.hikari.HikariDataSource pool;
    @Value("${jwt.secret}") String key;
    HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    String base="http://127.0.0.1:8082/api/studies/";
    String token;
    String current;

    @BeforeEach
    void begin() {
        prepare(3,2,LocalDate.now(clock));
        token=jwt.createAccessToken(leader);
        current=base+study+"/meetings/current";
    }
    @AfterEach
    void stop() {
        registry.disconnect(study);
        http.shutdownNow();
    }

    HttpRequest req(String path,String access) {
        return HttpRequest.newBuilder(URI.create(path)).header("Authorization","Bearer "+access)
                .timeout(Duration.ofSeconds(10)).GET().build();
    }
    byte[] read(String access) throws Exception {
        var response=http.send(req(current,access), HttpResponse.BodyHandlers.ofByteArray());
        if(response.statusCode()!=200) throw new IOException("status "+response.statusCode());
        return response.body();
    }

    class Stream implements AutoCloseable {
        BlockingQueue<String> queue=new LinkedBlockingQueue<>();
        LongAdder bytes=new LongAdder();
        volatile boolean ended;
        InputStream source;
        Stream(String url,String access) throws Exception {
            var response=http.send(req(url,access),HttpResponse.BodyHandlers.ofInputStream());
            assertThat(response.statusCode()).isEqualTo(200);
            source=response.body();
            Thread.startVirtualThread(()->{
                try(var reader=new BufferedReader(new InputStreamReader(source,StandardCharsets.UTF_8))){
                    String line;
                    while((line=reader.readLine())!=null) {
                        bytes.add(line.getBytes(StandardCharsets.UTF_8).length+1);
                        if(line.startsWith("data:")) queue.add(line);
                    }
                } catch(IOException ignored) {
                    // 강제 연결 종료도 실험 조건에 포함한다.
                } finally { ended=true; }
            });
            assertThat(queue.poll(5,SECONDS)).contains("connected");
        }
        String take(String expected) throws Exception {
            var data=queue.poll(4,SECONDS);
            assertThat(data).contains(expected).doesNotContain("criterion","answer","conclusion","nickname");
            return data;
        }
        public void close() throws IOException {source.close();}
    }

    Stream open(String access) throws Exception {return new Stream(base+study+"/events",access);}
    void rename(String name) {service.update(leader,meeting,new UpdateMeetingRequest(name,null,null));}
    void awaitCount(int expected) throws Exception {
        for(int i=0;i<100 && registry.connected()!=expected;i++) Thread.sleep(100);
        assertThat(registry.connected()).isEqualTo(expected);
    }

    @Test @Order(1)
    void contract() throws Exception {
        var rows=new StringBuilder("case,value\n");
        var outsider=jwt.createAccessToken(data.insertUser("외부"));
        assertThat(http.send(req(base+study+"/events",outsider),HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        long other=data.insertStudy(), otherId=data.insertUser("다른 스터디");
        data.insertMember(other,otherId,"LEADER");
        try(var separate=new Stream(base+other+"/events",jwt.createAccessToken(otherId));
            var s=open(token)) {
            tx.executeWithoutResult(status->{confirm();status.setRollbackOnly();});
            assertThat(s.queue.poll(400,MILLISECONDS)).isNull();
            rename("변경 확인");
            s.take("MEETING_UPDATED");
            var added=data.insertQuestions(study,2);
            service.update(leader,meeting,new UpdateMeetingRequest(null,null,List.of(questions.getFirst(),questions.getLast(),added.getFirst())));
            s.take("RANGE_CHANGED");
            grade(0,submit(0,0));
            grade(0,submit(0,1));
            confirm();
            s.take("AGENDA_CONFIRMED");
            result(0,null);
            s.take("DISCUSSION_RESULT_SAVED");
            result(1,null);
            s.take("DISCUSSION_RESULT_SAVED");
            discussion.complete(leader,meeting);
            s.take("MEETING_COMPLETED");
            meeting=service.create(leader,study,new CreateMeetingRequest("다음 모임",LocalDate.now(clock),List.of(added.getLast()))).id();
            s.take("MEETING_CREATED");
            assertThat(separate.queue.poll(300,MILLISECONDS)).isNull();
            rows.append("eventCount,7\nrollbackSignals,0\nforeignSignals,0\noutsiderStatus,403\n");
        } finally {registry.disconnect(other);}
        awaitCount(0);
        for(int i=1;i<=5;i++) {
            try(var s=open(token)) {registry.disconnect(study);}
            rename("recover"+i);
            try(var s=open(token)) {
                assertThat(new String(read(token),StandardCharsets.UTF_8)).contains("recover"+i);
                registry.disconnect(study);
            }
        }
        var shortJwt=new JwtProvider(key,Duration.ofSeconds(3),clock);
        String expiring=shortJwt.createAccessToken(leader);
        try(var s=open(expiring)) {
            awaitCount(0);
            assertThat(http.send(req(base+study+"/events",expiring),HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
        }
        try(var fresh=open(jwt.createAccessToken(leader))) {
            rename("renewed");
            fresh.take("MEETING_UPDATED");
        }
        awaitCount(0);
        rows.append("recovered,5\nexpiredStatus,401\nrenewedSignals,1\nretained,0\n");
        save("contract",rows);
    }

    @Test @Order(2)
    void proxy() throws Exception {
        var file=Files.createDirectories(Path.of("build","experiment")).resolve("sse.conf");
        Files.copy(Path.of("../experiments/02-sse/scripts/nginx.conf"),file,StandardCopyOption.REPLACE_EXISTING);
        var pb=new ProcessBuilder("docker","run","--rm","-d","-p","127.0.0.1:8182:80","-v",
                file.toAbsolutePath()+":/etc/nginx/conf.d/default.conf:ro","nginx:1.27");
        var process=pb.start();
        String id=new String(process.getInputStream().readAllBytes()).strip();
        assertThat(process.waitFor()).isZero();
        assertThat(id).matches("[a-f0-9]{64}");
        var rows=new StringBuilder("path,readyMs,signalMs\n");
        try {
            Thread.sleep(1100);
            for(String path : List.of("direct","default","stream")) {
                long start=System.nanoTime();
                String url=path.equals("direct") ? base : "http://127.0.0.1:8182/"+path+"/api/studies/";
                try(var s=new Stream(url+study+"/events",token)) {
                    double ready=(System.nanoTime()-start)/1e6;
                    for(int i=0;i<5;i++) {
                        long t=System.nanoTime();
                        rename(path+i);
                        s.take("MEETING_UPDATED");
                        rows.append(path+","+ready+","+(System.nanoTime()-t)/1e6+"\n");
                    }
                }
                registry.disconnect(study);
            }
            save("proxy",rows);
        } finally {new ProcessBuilder("docker","stop","-t","1",id).start().waitFor();}
    }

    private static void waitUntil(long start, long ms) throws InterruptedException {
        long left=start+MILLISECONDS.toNanos(ms)-System.nanoTime();
        if(left>0) NANOSECONDS.sleep(left);
    }

    @Test @Order(3)
    @EnabledIfEnvironmentVariable(named="RUN_STREAM",matches="full")
    void load() throws Exception {
        var idle=new StringBuilder("clients,mode,requests,bytes,connected,seconds,activeAtOpen\n");
        var lag=new StringBuilder("round,client,change,mode,firstMs,loadedMs\n");
        var usage=new StringBuilder("phase,run,clients,jvmCpuMs,heapBeforeMiB,heapAfterMiB\n");
        var os=(com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
        var heap=ManagementFactory.getMemoryMXBean();
        var tokens=new ArrayList<String>();
        for(int i=0;i<100;i++) {
            long user=data.insertUser("구독자"+i);
            data.insertMember(study,user,"MEMBER");
            tokens.add(jwt.createAccessToken(user));
        }
        for(int i=0;i<20;i++) read(token);
        for(int count:new int[]{10,50,100}) {
            var streams=new ArrayList<Stream>();
            for(int i=0;i<count;i++) streams.add(open(tokens.get(i)));
            awaitCount(count);
            int held=pool.getHikariPoolMXBean().getActiveConnections();
            assertThat(held).isLessThan(3);
            long cpu=os.getProcessCpuTime(), used=heap.getHeapMemoryUsage().getUsed();
            long start=System.nanoTime();
            try(var tasks=Executors.newVirtualThreadPerTaskExecutor()) {
                var jobs=new ArrayList<Future<?>>();
                Map<Integer,LongAdder> bytes=Map.of(1,new LongAdder(),5,new LongAdder());
                for(int interval:new int[]{1,5}) for(int i=0;i<count;i++) {
                    int client=i;
                    jobs.add(tasks.submit(()->{
                        for(int t=0;t<60;t+=interval) {
                            waitUntil(start,t*1000L+client*900L/count);
                            bytes.get(interval).add(read(tokens.get(client)).length);
                        }
                        return null;
                    }));
                }
                for(var job:jobs) job.get();
                waitUntil(start,60000);
                var seconds=(System.nanoTime()-start)/1e9;
                for(int interval:new int[]{1,5}) idle.append(count+",poll"+interval+","+count*60/interval+","
                        +bytes.get(interval).sum()+",0,"+seconds+",\n");
                idle.append(count+",sse,"+count+","+streams.stream().mapToLong(x->x.bytes.sum()).sum()+","
                        +registry.connected()+","+seconds+","+held+"\n");
                assertThat(registry.connected()).isEqualTo(count);
            } finally {
                for(var s:streams) s.close();
                registry.disconnect(study);
            }
            usage.append("idle,0,"+count+","+(os.getProcessCpuTime()-cpu)/1e6+","+used/1048576+","
                    +heap.getHeapMemoryUsage().getUsed()/1048576+"\n");
            save("idle",idle);
            save("usage",usage);
        }
        for(int round=1;round<=5;round++) {
            int run=round;
            var clients=new ArrayList<Stream>();
            for(int i=0;i<10;i++) clients.add(open(tokens.get(i)));
            var samples=new ConcurrentLinkedQueue<String>();
            var changes=new AtomicLongArray(9);
            long cpu=os.getProcessCpuTime(), used=heap.getHeapMemoryUsage().getUsed();
            long start=System.nanoTime();
            try(var tasks=Executors.newVirtualThreadPerTaskExecutor()) {
                var jobs=new ArrayList<Future<?>>();
                for(int j=0;j<10;j++) {
                    int id=j;
                    String access=tokens.get(id);
                    jobs.add(tasks.submit(()->{
                        for(int k=0;k<9;k++) {
                            var signal=clients.get(id).queue.poll(12,SECONDS);
                            long arrived=System.nanoTime();
                            assertThat(signal).contains("MEETING_UPDATED");
                            var body=read(access);
                            long done=System.nanoTime();
                            assertThat(new String(body,StandardCharsets.UTF_8)).contains("run"+run+"change"+k);
                            long origin=changes.get(k);
                            samples.add(run+","+id+","+k+",sse,"+(arrived-origin)/1e6+","+(done-origin)/1e6+"\n");
                        }
                        return null;
                    }));
                    for(int interval:new int[]{1,5}) jobs.add(tasks.submit(()->{
                        int k=0;
                        for(int t=0;t<60;t+=interval) {
                            waitUntil(start,1000L*t+id*80L);
                            var body=new String(read(access),StandardCharsets.UTF_8);
                            long now=System.nanoTime();
                            if(k<9 && body.contains("run"+run+"change"+k+"\"")) {
                                double ms=(now-changes.get(k))/1e6;
                                samples.add(run+","+id+","+k+",poll"+interval+","+ms+","+ms+"\n");
                                k++;
                            }
                        }
                        assertThat(k).isEqualTo(9);
                        return null;
                    }));
                }
                for(int k=0;k<9;k++) {
                    waitUntil(start,1100+k*6100L+run*97L);
                    changes.set(k,System.nanoTime());
                    rename("run"+run+"change"+k);
                }
                for(var job:jobs) job.get();
                waitUntil(start,60000);
                assertThat(samples).hasSize(270);
                samples.stream().sorted().forEach(lag::append);
                save("delay",lag);
                usage.append("active,"+run+",10,"+(os.getProcessCpuTime()-cpu)/1e6+","+used/1048576+","
                        +heap.getHeapMemoryUsage().getUsed()/1048576+"\n");
                save("usage",usage);
            } finally {
                registry.disconnect(study);
                for(var s:clients) s.close();
            }
            awaitCount(0);
        }
    }
}
