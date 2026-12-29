package cn.lili.modules.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import cn.lili.common.utils.JsonUtil;
import cn.lili.modules.knowledge.mapper.PromiseMapper;
import cn.lili.modules.knowledge.mapper.PromiseMapper.Item;
import cn.lili.modules.knowledge.mapper.PromiseMapper.Promise;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class PromiseServiceTest {
    private final PromiseMapper mapper = mock(PromiseMapper.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final PromiseService service = new PromiseService(mapper, redis);

    @Test
    void neverReadsCacheForInvisibleOrder() {
        assertThat(service.check("A", "L5")).isEmpty();
        verifyNoInteractions(redis);
    }

    @Test
    void recoversFromUnavailableRedis() {
        when(mapper.findItem("A", "L1")).thenReturn(new Item("sku", "A1", 0));
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("test"));
        when(mapper.findPromise("A", "sku", "A1"))
                .thenReturn(new Promise("A", "sku", "A1", 1, "一次"));
        assertThat(service.check("A", "L1").orElseThrow().remaining()).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void wrongStoreAndInvalidJsonAreNeverEvidence() {
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(mapper.findItem("A", "L1")).thenReturn(new Item("sku", "A1", 0));
        when(values.get(anyString()))
                .thenReturn(JsonUtil.toJson(new Promise("B", "sku", "A1", 1, "其他店")), "{");
        for (int i = 0; i < 2; i++) {
            assertThat(service.check("A", "L1").orElseThrow().decision())
                    .isEqualTo(PromiseService.Decision.MANUAL);
        }
    }
}
