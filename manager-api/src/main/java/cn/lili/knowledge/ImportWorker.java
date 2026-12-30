package cn.lili.knowledge;

import static cn.lili.knowledge.Shop.*;

import cn.lili.common.exception.ServiceException;
import cn.lili.knowledge.Shop.Staff;
import cn.lili.message.LiliMessageTemplate;

import lombok.RequiredArgsConstructor;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "lili.knowledge.enabled", havingValue = "true")
public class ImportWorker {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final LiliMessageTemplate queue;
    private final KnowledgeLibrary library;
    private final Shop shop;
    private final SearchEngine engine;

    @org.springframework.transaction.annotation.Transactional
    public long upload(Staff u, String sku, MultipartFile file) throws IOException {
        u.allow("editor");
        shop.lockWriter(u);
        shop.own(u.store(), sku);
        require(!file.isEmpty() && file.getSize() <= 4194304, "仅支持 4 MB 内文件");
        String name = text(file.getOriginalFilename(), 120);
        String ext = name.substring(name.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
        require(Set.of("XLSX", "PDF", "TXT").contains(ext), "仅支持 PDF、XLSX、TXT");
        return add(u.store(), sku, name, file.getBytes(), ext, u.id(), null, null);
    }

    private long add(
            String store,
            String sku,
            String name,
            byte[] payload,
            String kind,
            String actor,
            Long batch,
            Integer sheetRow) {
        String hash = org.springframework.util.DigestUtils.md5DigestAsHex(payload);
        String key =
                batch == null ? kind + ":" + sku + ":" + hash : "row:" + batch + ":" + sheetRow;
        db.update(
                """
                insert into li_kb_job(store_id,digest,title,payload,sku,kind,actor,batch_id,sheet_row,max_attempts) values(?,sha2(?,256),?,?,?,?,?,?,?,coalesce((select max_attempts from li_kb_settings where store_id=?),3))
                on duplicate key update digest=digest
                """,
                store,
                key,
                name,
                payload,
                sku,
                kind,
                actor,
                batch,
                sheetRow,
                store);
        return db.queryForObject(
                "select id from li_kb_job where store_id=? and digest=sha2(?,256)",
                Long.class,
                store,
                key);
    }

    @Scheduled(fixedDelay = 1500)
    public void pump() {
        db.update(
                "update li_kb_job set state='FAILED',error='处理超时' where state='RUNNING' and"
                        + " due<now(3) and attempt>=max_attempts");
        for (Long id :
                db.queryForList(
                        """
                        select id from li_kb_job where state in ('READY','QUEUED','RUNNING') and due<=now(3)
                        order by due,id limit 30
                        """,
                        Long.class)) {
            if (db.update(
                            """
                            update li_kb_job set state='QUEUED',due=timestampadd(second,45,now(3))
                            where id=? and state in ('READY','QUEUED','RUNNING') and due<=now(3)
                            """,
                            id)
                    == 1) queue.syncSend("kbJobs", id.toString());
        }
    }

    public void run(long id) {
        // 通过同一事务领取并读取代次，防止租约已失效的进程拿到新代次。
        var job =
                tx.execute(
                        status -> {
                            if (db.update(
                                            """
                                            update li_kb_job set state='RUNNING',epoch=epoch+1,attempt=attempt+1,due=timestampadd(second,120,now(3))
                                            where id=? and state='QUEUED'
                                            """,
                                            id)
                                    == 0) return null;
                            return db.queryForMap("select * from li_kb_job where id=?", id);
                        });
        if (job == null) return;
        String store = (String) job.get("store_id"),
                sku = (String) job.get("sku"),
                title = (String) job.get("title");
        String kind = (String) job.get("kind"), actor = (String) job.get("actor");
        int epoch = (int) job.get("epoch");
        try {
            List<SourceRow> rows = new ArrayList<>();
            boolean indexing = kind.equals("INDEX");
            if (indexing) {
                String[] k = title.split("_");
                var parts =
                        db.queryForList(
                                "select content from li_kb_chunk where doc_id=? and rev=? order by"
                                        + " seq",
                                String.class,
                                k[0],
                                k[1]);
                engine.index(store, title, parts);
            } else if (kind.equals("XLSX")) {
                rows = sheet((byte[]) job.get("payload"));
            } else {
                String body = extract(kind, (byte[]) job.get("payload"));
                rows.add(new SourceRow(0, title, body));
            }
            var output = rows;
            tx.executeWithoutResult(
                    status -> {
                        if (!indexing) shop.lockWriter(new Staff(store, actor, "editor", ""));
                        if (db.update(
                                        "update li_kb_job set state='DONE',error=null where id=?"
                                                + " and state='RUNNING' and epoch=?",
                                        id,
                                        epoch)
                                == 0) return;
                        if (indexing) {
                            String[] k = title.split("_");
                            library.indexed(store, Integer.parseInt(k[0]), Integer.parseInt(k[1]));
                        } else if (kind.equals("XLSX")) {
                            for (var row : output) {
                                add(
                                        store,
                                        sku,
                                        row.title(),
                                        row.body().getBytes(StandardCharsets.UTF_8),
                                        "TEXT",
                                        actor,
                                        id,
                                        row.number());
                            }
                        } else {
                            var staff = new Staff(store, actor, "editor", "");
                            // 较早上传的慢任务不能覆盖后来编辑的稿件。
                            var old =
                                    db.queryForList(
                                            """
                                            select d.version,r.created_at>coalesce(parent.created_at,j.created_at) newer from li_kb_doc d join li_kb_revision r
                                            on d.id=r.doc_id and r.rev=d.version join li_kb_job j on j.id=? left join li_kb_job parent on parent.id=j.batch_id and parent.store_id=j.store_id
                                            where d.store_id=? and d.scope='SKU' and d.sku=? and d.title=?
                                            """,
                                            id,
                                            store,
                                            sku,
                                            title);
                            require(
                                    old.isEmpty()
                                            || ((Number) old.getFirst().get("newer")).intValue()
                                                    == 0,
                                    "已有更新的稿件，需人工核对");
                            int version = old.isEmpty() ? 0 : (int) old.getFirst().get("version");
                            library.draft(
                                    staff,
                                    new KnowledgeLibrary.Draft(
                                            title,
                                            sku,
                                            "SKU",
                                            "PUBLIC",
                                            output.getFirst().body(),
                                            version));
                        }
                    });
        } catch (Exception e) {
            boolean invalid =
                    e instanceof ServiceException
                            || e instanceof IOException
                            || e instanceof IllegalArgumentException;
            String error =
                    e instanceof OcrUnavailable
                            ? "扫描页识别超时或失败，请稍后重试或人工补录"
                            : invalid && e instanceof ServiceException
                                    ? e.getMessage()
                                    : invalid ? "解析失败，请检查文件格式或重新导入" : "处理失败，请核对检索服务或任务状态";
            db.update(
                    """
                    update li_kb_job set state=if(attempt>=max_attempts or ?,'FAILED','READY'),
                        error=?,due=timestampadd(second,attempt*3,now(3)) where id=? and epoch=? and state='RUNNING'
                    """,
                    invalid,
                    error,
                    id,
                    epoch);
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("任务 {} 未完成 {}", id, e.toString());
        }
    }

    private record SourceRow(int number, String title, String body) {}

    private List<SourceRow> sheet(byte[] bytes) throws IOException {
        List<SourceRow> out = new ArrayList<>();
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var sheet = book.getSheetAt(0);
            var fmt = new DataFormatter();
            require(sheet.getLastRowNum() <= 200, "一次最多导入 200 条问答");
            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                var row = sheet.getRow(i);
                if (row == null) continue;
                String q = fmt.formatCellValue(row.getCell(0)).strip(),
                        a = fmt.formatCellValue(row.getCell(1)).strip();
                if (q.isBlank() && a.isBlank()) continue;
                out.add(
                        new SourceRow(
                                i + 1,
                                q.isBlank() || q.length() > 120 ? "第" + (i + 1) + "行标题异常" : q,
                                q.isBlank() || q.length() > 120 || a.isBlank()
                                        ? ""
                                        : "第" + (i + 1) + "行 " + q + " " + a));
            }
        }
        require(!out.isEmpty(), "表格没有有效行");
        return out;
    }

    @org.springframework.beans.factory.annotation.Value("${lili.knowledge.ocr:}")
    private String ocr;

    private static class OcrUnavailable extends RuntimeException {
        OcrUnavailable(Throwable cause) {
            super("扫描页识别超时或失败", cause);
        }
    }

    private String scan(org.apache.pdfbox.pdmodel.PDDocument pdf, int page, long end)
            throws IOException {
        if (ocr == null || ocr.isBlank() || !new File(ocr).canExecute()) return "";
        var box = pdf.getPage(page).getCropBox();
        float dimension = Math.max(box.getWidth(), box.getHeight());
        require(Float.isFinite(dimension) && dimension > 0, "扫描页尺寸异常");
        float scale = Math.min(3f, 1800f / dimension);
        var image = new org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImage(page, scale);
        var process =
                new ProcessBuilder(ocr).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        var result =
                new java.util.concurrent.FutureTask<String>(
                        () -> {
                            try (var stream = process.getOutputStream()) {
                                javax.imageio.ImageIO.write(image, "png", stream);
                            }
                            try (var input = process.getInputStream()) {
                                return new String(input.readNBytes(65536), StandardCharsets.UTF_8)
                                        .strip();
                            }
                        });
        Thread.startVirtualThread(result);
        try {
            var text =
                    result.get(
                            Math.min(8_000_000_000L, end - System.nanoTime()),
                            java.util.concurrent.TimeUnit.NANOSECONDS);
            require(
                    process.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)
                            && process.exitValue() == 0
                            && text.length() < 48000,
                    "扫描件识别失败，请人工核对");
            return text.isBlank() ? "" : "[OCR，待核对] " + text;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("识别中断", ex);
        } catch (java.util.concurrent.TimeoutException
                | java.util.concurrent.ExecutionException ex) {
            throw new OcrUnavailable(ex);
        } finally {
            process.destroyForcibly();
            result.cancel(true);
        }
    }

    private String extract(String kind, byte[] bytes) throws IOException {
        if (!kind.equals("PDF")) {
            String s = new String(bytes, StandardCharsets.UTF_8).strip();
            require(!s.contains("\uFFFD") && !s.contains("\0"), "请使用 UTF-8 文本");
            return text(s, 48000);
        }
        StringBuilder content = new StringBuilder();
        long end = System.nanoTime() + 15_000_000_000L;
        try (var pdf = Loader.loadPDF(bytes)) {
            require(pdf.getNumberOfPages() <= 60, "最多 60 页");
            var parser = new PDFTextStripper();
            for (int page = 1; page <= pdf.getNumberOfPages(); page++) {
                parser.setStartPage(page);
                parser.setEndPage(page);
                var part = parser.getText(pdf).replaceAll("\\s+", " ").strip();
                if (part.isBlank()) part = scan(pdf, page - 1, end);
                if (!part.isBlank())
                    content.append("第").append(page).append("页 ").append(part).append('\n');
                require(System.nanoTime() < end && content.length() <= 48000, "解析超时或内容过长");
            }
        }
        require(!content.isEmpty(), "扫描件需人工补录");
        return content.toString();
    }
}
