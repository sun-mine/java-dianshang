package cn.lili.modules.knowledge;

import cn.lili.common.exception.ServiceException;
import cn.lili.common.utils.JsonUtil;
import cn.lili.modules.knowledge.mapper.PromiseMapper;
import cn.lili.modules.knowledge.mapper.PromiseMapper.Item;
import cn.lili.modules.knowledge.mapper.PromiseMapper.Promise;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import tools.jackson.core.JacksonException;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.*;

/** 只核对服务承诺，不执行补寄。次数及订单归属每次查询数据库。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PromiseService {
    private final PromiseMapper mapper;
    private final StringRedisTemplate redis;

    private final java.util.concurrent.atomic.LongAdder lookups =
            new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder hits =
            new java.util.concurrent.atomic.LongAdder();

    public long cacheLookups() {
        return lookups.sum();
    }

    public long cacheHits() {
        return hits.sum();
    }

    public enum Decision {
        FREE,
        PAID,
        EXHAUSTED,
        MANUAL
    }

    public record Advice(Decision decision, String revision, String evidence, Integer remaining) {}

    public Optional<Advice> check(String storeId, String itemSn) {
        Item item = mapper.findItem(storeId, itemSn);
        if (item == null) {
            return Optional.empty();
        }
        if (item.revision() == null || item.usedCount() == null || item.usedCount() < 0) {
            return manual();
        }
        Promise promise = resolve(storeId, item);
        if (promise == null) {
            return manual();
        }
        int remaining = Math.max(0, promise.freeLimit() - item.usedCount());
        Decision decision =
                promise.freeLimit() == 0
                        ? Decision.PAID
                        : remaining > 0 ? Decision.FREE : Decision.EXHAUSTED;
        return Optional.of(new Advice(decision, promise.revision(), promise.evidence(), remaining));
    }

    private Optional<Advice> manual() {
        return Optional.of(new Advice(Decision.MANUAL, null, null, null));
    }

    private final ConcurrentMap<String, CompletableFuture<Promise>> loading =
            new ConcurrentHashMap<>();
    private final Semaphore permits = new Semaphore(12);

    private Promise sharedLoad(String key, String storeId, Item item, boolean cacheAvailable) {
        var mine = new CompletableFuture<Promise>();
        var running = loading.putIfAbsent(key, mine);
        if (running != null) {
            try {
                return running.get(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ServiceException("承诺查询中断");
            } catch (ExecutionException | TimeoutException e) {
                throw new ServiceException("承诺暂不可用，请重试");
            }
        }
        try {
            // 冷启动时短暂排队。限制回源并发，避免瞬时突发被直接拒绝。
            try {
                if (!permits.tryAcquire(250, TimeUnit.MILLISECONDS)) {
                    throw new ServiceException("承诺查询繁忙");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ServiceException("承诺查询中断");
            }
            Promise current;
            try {
                current = load(storeId, item);
            } finally {
                permits.release();
            }
            if (current != null && cacheAvailable) {
                try {
                    redis.opsForValue()
                            .set(
                                    key,
                                    JsonUtil.toJson(current),
                                    Duration.ofSeconds(
                                            1800 + ThreadLocalRandom.current().nextInt(180)));
                } catch (DataAccessException e) {
                    log.warn("承诺缓存回填失败");
                }
            }
            mine.complete(current);
            return current;
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            loading.remove(key, mine);
        }
    }

    private Promise resolve(String storeId, Item item) {
        String key =
                "lili:kb:lid:v1:"
                        + JsonUtil.toJson(
                                java.util.List.of(storeId, item.skuId(), item.revision()));
        try {
            lookups.increment();
            Promise cached = JsonUtil.fromJson(redis.opsForValue().get(key), Promise.class);
            if (matches(cached, storeId, item)) {
                hits.increment();
                return cached;
            }
        } catch (DataAccessException e) {
            log.warn("服务承诺缓存不可读，回源数据库", e);
            return sharedLoad(key, storeId, item, false);
        } catch (JacksonException e) {
            log.warn("服务承诺缓存格式错误，重新加载");
        }
        return sharedLoad(key, storeId, item, true);
    }

    private Promise load(String storeId, Item item) {
        Promise row = mapper.findPromise(storeId, item.skuId(), item.revision());
        return matches(row, storeId, item) ? row : null;
    }

    private boolean matches(Promise p, String storeId, Item item) {
        return p != null
                && storeId.equals(p.storeId())
                && item.skuId().equals(p.skuId())
                && item.revision().equals(p.revision())
                && p.freeLimit() != null
                && p.freeLimit() >= 0
                && p.evidence() != null
                && !p.evidence().isBlank();
    }
}
