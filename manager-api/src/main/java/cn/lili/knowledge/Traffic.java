package cn.lili.knowledge;

import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
@RequiredArgsConstructor
public class Traffic {
    private final StringRedisTemplate redis;
    private final org.springframework.jdbc.core.JdbcTemplate db;
    private final Map<String, Window> local = new ConcurrentHashMap<>();
    private static final DefaultRedisScript<Long> LIMIT =
            new DefaultRedisScript<>(
                    "local n=redis.call('incr',KEYS[1]); if n==1 then"
                            + " redis.call('expire',KEYS[1],60) end; return n",
                    Long.class);

    private record Window(long minute, int count) {}

    public void check(String store, String action, int max) {
        max =
                db.queryForObject(
                        """
                        select coalesce((select case ? when 'upload' then upload_rate when 'search' then search_rate
                        when 'assist' then assist_rate end from li_kb_settings where store_id=?),?)
                        """,
                        Integer.class,
                        action,
                        store,
                        max);
        String key = "lili:kb:rate:" + store + ":" + action;
        long count;
        try {
            count = redis.execute(LIMIT, List.of(key));
        } catch (DataAccessException failure) {
            long minute = System.currentTimeMillis() / 60000;
            count =
                    local.compute(
                                    key,
                                    (k, w) ->
                                            new Window(
                                                    minute,
                                                    w == null || w.minute != minute
                                                            ? 1
                                                            : w.count + 1))
                            .count;
            max = Math.max(1, max / 4);
        }
        Shop.require(count <= max, "店铺请求过于频繁，请稍后重试");
    }
}
