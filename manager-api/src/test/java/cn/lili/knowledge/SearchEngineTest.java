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
    void requiresAllTopicsAndOneUnambiguousSource() {
        var engine = new SearchEngine();
        var choices = List.of("请勿使用洗碗机", "净重 280 克");
        assertThat(engine.select("自重多少", choices)).isEqualTo(2);
        assertThat(engine.select("洗碗机保修多久", choices)).isZero();
        assertThat(engine.select("洗碗机品牌", choices)).isZero();
        assertThat(engine.select("重量多少", List.of("重量是 100 克", "净重 200 克"))).isZero();
    }

    @Test
    void productReferencesDifferFromPurchaseIntents() {
        var engine = new SearchEngine();
        var choices = List.of("安装时压紧密封圈", "型号为 ABC", "密封圈可以单买");
        assertThat(engine.select("该型号的密封圈能否购买", choices)).isEqualTo(3);
        assertThat(engine.select("密封圈可以单买吗", choices.subList(0, 2))).isZero();
        assertThat(engine.select("型号是什么", choices)).isEqualTo(2);
    }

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
