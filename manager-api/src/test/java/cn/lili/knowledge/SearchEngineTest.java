package cn.lili.knowledge;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

class SearchEngineTest {
    @Test
    void exactCitationAndTimeout() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var latch = new CountDownLatch(1);
        server.createContext(
                "/api/generate",
                x -> {
                    try {
                        latch.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        x.close();
                    }
                });
        server.start();
        try {
            var engine = new SearchEngine();
            ReflectionTestUtils.setField(
                    engine, "ai", "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(engine, "chat", "test");
            ReflectionTestUtils.setField(engine, "chatTimeout", 1);
            assertThat(engine.select("可以放进洗碗机吗", List.of("不可放入洗碗机", "收纳说明"))).isEqualTo(1);
            assertThatThrownBy(() -> engine.select("该如何清洗", List.of("请手洗")))
                    .hasCauseInstanceOf(HttpTimeoutException.class);
        } finally {
            latch.countDown();
            server.stop(0);
        }
    }
}
