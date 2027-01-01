package com.inloe.poc.pricematch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 百度智能云表格文字识别 V2（看板#59，ALLAN 批准试用）。
 * 密钥只经服务器 env 注入（BAIDU_OCR_API_KEY/SECRET_KEY），不入代码/git/日志；
 * access_token 服务端缓存。扫描 PDF 逐页 pdf_file+pdf_file_num 调用，
 * 只传页面内容不传文件名。OCR 结果只进差异预览，人工确认前不发布。
 */
@Component
public class BaiduOcrClient {
    private final String apiKey;
    private final String secretKey;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();
    private volatile String token;
    private volatile long tokenExpiresAtMs;

    public BaiduOcrClient(@Value("${BAIDU_OCR_API_KEY:}") String apiKey,
                          @Value("${BAIDU_OCR_SECRET_KEY:}") String secretKey) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.secretKey = secretKey == null ? "" : secretKey.trim();
    }

    public boolean configured() { return !apiKey.isEmpty() && !secretKey.isEmpty(); }

    /** 验证 token 可换取（不返回 token 本身）。 */
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", "baidu-table-v2");
        out.put("configured", configured());
        if (!configured()) { out.put("tokenOk", false); return out; }
        try {
            accessToken();
            out.put("tokenOk", true);
            out.put("tokenExpiresInSec",
                    Math.max(0, (tokenExpiresAtMs - System.currentTimeMillis()) / 1000));
        } catch (Exception e) {
            out.put("tokenOk", false);
            out.put("error", safeMsg(e));
        }
        return out;
    }

    synchronized String accessToken() throws Exception {
        if (token != null && System.currentTimeMillis() < tokenExpiresAtMs - 3600_000L)
            return token;
        String url = "https://aip.baidubce.com/oauth/2.0/token?grant_type=client_credentials"
                + "&client_id=" + enc(apiKey) + "&client_secret=" + enc(secretKey);
        HttpResponse<String> resp = http.send(HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode j = mapper.readTree(resp.body());
        if (!j.hasNonNull("access_token"))
            throw new IllegalStateException("百度OCR token换取失败: "
                    + j.path("error_description").asText(j.path("error").asText("unknown")));
        token = j.get("access_token").asText();
        long expiresIn = j.path("expires_in").asLong(2592000L);
        tokenExpiresAtMs = System.currentTimeMillis() + expiresIn * 1000L;
        return token;
    }

    public record PageResult(int page, List<ContractExtractor.ExtractRow> rows,
                             int tableCount, int cellCount, long elapsedMs, String error) {}

    /** 逐页识别扫描 PDF；单页失败标 OCR_PENDING 行，不静默丢页。 */
    public List<PageResult> recognizePdf(byte[] pdfBytes, int pages) {
        List<PageResult> out = new ArrayList<>();
        int[] lastCols = null; // 续页常无表头，沿用上一页列映射
        String b64 = Base64.getEncoder().encodeToString(pdfBytes);
        for (int p = 1; p <= pages; p++) {
            long t0 = System.currentTimeMillis();
            try {
                JsonNode j = callTable(b64, p);
                if (j.has("error_code"))
                    throw new IllegalStateException("百度OCR错误 " + j.path("error_code").asText()
                            + ": " + j.path("error_msg").asText());
                List<List<String>> grid = grid(j);
                int cells = grid.stream().mapToInt(List::size).sum();
                int[] found = headerCols(grid);
                if (found != null) lastCols = found;
                out.add(new PageResult(p, rowsFromGrid(grid, p, lastCols),
                        j.path("tables_result").size(), cells,
                        System.currentTimeMillis() - t0, null));
            } catch (Exception e) {
                out.add(new PageResult(p, List.of(new ContractExtractor.ExtractRow(0, "", "", "",
                        "", null, null, new BigDecimal("0.13"), null, "",
                        "扫描件第" + p + "页云OCR失败，待人工预览录入：" + safeMsg(e),
                        "baidu-ocr-page-" + p)), 0, 0,
                        System.currentTimeMillis() - t0, safeMsg(e)));
            }
        }
        return out;
    }

    JsonNode callTable(String pdfBase64, int page) throws Exception {
        String body = "pdf_file=" + enc(pdfBase64) + "&pdf_file_num=" + page;
        HttpResponse<String> resp = http.send(HttpRequest.newBuilder(URI.create(
                "https://aip.baidubce.com/rest/2.0/ocr/v1/table?access_token=" + enc(accessToken())))
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        return mapper.readTree(resp.body());
    }

    /** tables_result[].body[] 单元格 row_start/col_start 还原网格（合并格只填左上）。 */
    static List<List<String>> grid(JsonNode j) {
        Map<Long, String> cellMap = new LinkedHashMap<>();
        int maxRow = -1, maxCol = -1;
        for (JsonNode table : j.path("tables_result")) {
            int rowOff = maxRow + 1;
            for (JsonNode c : table.path("body")) {
                int r = rowOff + c.path("row_start").asInt(0);
                int col = c.path("col_start").asInt(0);
                String words = c.path("words").asText("").trim();
                cellMap.put(((long) r << 32) | col, words);
                maxRow = Math.max(maxRow, r);
                maxCol = Math.max(maxCol, col);
            }
        }
        List<List<String>> grid = new ArrayList<>();
        for (int r = 0; r <= maxRow; r++) {
            List<String> row = new ArrayList<>();
            for (int c = 0; c <= maxCol; c++)
                row.add(cellMap.getOrDefault(((long) r << 32) | c, ""));
            grid.add(row);
        }
        return grid;
    }

    /** 表头列映射：单价列为锚；名称列常为合并标题无"品名"字样，按计量单位列前一列推断。 */
    static int[] headerCols(List<List<String>> grid) {
        for (List<String> row : grid) {
            int cPrice = col(row, "不含税进场单价", "不含税单价", "单价");
            if (cPrice < 0) continue;
            int cUnit = col(row, "计量单位", "单位");
            int cName = col(row, "材料名称", "品名", "项目名称", "名称");
            if (cName < 0 && cUnit > 0) cName = cUnit - 1;
            if (cName < 0) continue;
            int cAmount = col(row, "不含税报价总价", "不含税总价", "金额", "合价", "总价");
            return new int[]{cName, col(row, "规格", "型号", "特征"), col(row, "品牌", "商标"),
                    cUnit, col(row, "数量"), cPrice, cAmount, col(row, "税率", "税")};
        }
        return null;
    }
    static int headerRow(List<List<String>> grid) {
        for (int r = 0; r < grid.size(); r++)
            if (col(grid.get(r), "单价") >= 0) return r;
        return -1;
    }

    /** 网格按表头定位抽行：品名/规格/品牌/单位/数量/单价/金额，金额勾稽不过标异常。
     *  续页无表头时用 fallbackCols（上一页映射）整页按数据行处理。 */
    static List<ContractExtractor.ExtractRow> rowsFromGrid(List<List<String>> grid, int page) {
        return rowsFromGrid(grid, page, headerCols(grid));
    }
    static List<ContractExtractor.ExtractRow> rowsFromGrid(List<List<String>> grid, int page,
                                                          int[] cols) {
        List<ContractExtractor.ExtractRow> out = new ArrayList<>();
        if (cols == null) return out;
        int start = headerRow(grid) + 1;
        for (int r = start; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            String name = get(row, cols[0]).replaceAll("\\s+", "");
            if (name.isEmpty() || name.contains("合计") || name.contains("总计")
                    || name.contains("单价") || name.contains("附件")) continue;
            BigDecimal price = ExcelImporter.num(cleanNum(get(row, cols[5])));
            if (price == null && start == 0) continue; // 续页碎行（规格续行等）无单价跳过
            BigDecimal qty = cols[4] >= 0 ? ExcelImporter.num(cleanNum(get(row, cols[4]))) : null;
            BigDecimal amount = cols[6] >= 0 ? ExcelImporter.num(cleanNum(get(row, cols[6]))) : null;
            BigDecimal tax = cols[7] >= 0 ? ExcelImporter.num(cleanNum(get(row, cols[7]))) : null;
            if (tax != null && tax.compareTo(BigDecimal.ONE) > 0) tax = tax.movePointLeft(2);
            if (tax == null) tax = new BigDecimal("0.13");
            String check = price == null ? "单价缺失或非数字"
                    : ContractExtractor.amountCheck(qty, price, tax, amount);
            String anomaly = check == null
                    ? "云OCR识别（第" + page + "页），发布前人工核对"
                    : check + "（云OCR第" + page + "页）";
            out.add(new ContractExtractor.ExtractRow(page * 1000 + r, name, get(row, cols[1]),
                    get(row, cols[2]), get(row, cols[3]), qty, price, tax, amount, "",
                    anomaly, "baidu-ocr-page-" + page));
        }
        return out;
    }

    static int col(List<String> head, String... keys) {
        for (String k : keys)
            for (int i = 0; i < head.size(); i++)
                if (head.get(i).replaceAll("\\s+", "").contains(k)) return i;
        return -1;
    }
    static String get(List<String> row, int i) {
        return i < 0 || i >= row.size() ? "" : row.get(i).trim();
    }
    static String cleanNum(String s) {
        return s == null ? "" : s.replaceAll("[,，¥￥元\\s]", "");
    }
    static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
    static String safeMsg(Exception e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return m.length() > 200 ? m.substring(0, 200) : m;
    }
}
