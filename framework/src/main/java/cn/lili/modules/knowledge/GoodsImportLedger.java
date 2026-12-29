package cn.lili.modules.knowledge;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.function.Supplier;

@Service
@ConditionalOnProperty(name = "lili.knowledge.enabled", havingValue = "true")
@RequiredArgsConstructor
public class GoodsImportLedger {
    private final JdbcTemplate db;

    public String digest(MultipartFile file) {
        try (var in =
                new DigestInputStream(
                        file.getInputStream(), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(in.getMessageDigest().digest());
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("读取商品批次失败", e);
        }
    }

    /** One transaction per validated group. Competing uploads wait for the same unique key. */
    @Transactional(rollbackFor = Exception.class)
    public String saveOnce(String store, String hash, int group, Supplier<String> create) {
        db.update(
                "insert into li_kb_goods_import(store_id,file_hash,group_no) values(?,?,?) on"
                    + " duplicate key update group_no=group_no",
                store,
                hash,
                group);
        String existing =
                db.queryForObject(
                        "select goods_id from li_kb_goods_import where store_id=? and file_hash=?"
                            + " and group_no=? for update",
                        String.class,
                        store,
                        hash,
                        group);
        if (existing != null) return existing;
        String id = java.util.Objects.requireNonNull(create.get());
        db.update(
                "update li_kb_goods_import set goods_id=? where store_id=? and file_hash=? and"
                    + " group_no=?",
                id,
                store,
                hash,
                group);
        return id;
    }
}
