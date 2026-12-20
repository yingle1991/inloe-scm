package com.inloe.poc.hr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class HrBridgeToolsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final BidToolContext CONTEXT = new BidToolContext("tenant_001", "project_001", "task_hr_1", "viewer");

    private static HrBridgeClient client(HrBridgeClient.Transport transport) {
        return new HrBridgeClient(new HrBridgeProperties("http://127.0.0.1:18710", "tok", 25), JSON, transport);
    }

    private static List<BidTool> tools(HrBridgeClient client) {
        return List.of(
                new HrOntologyBrowseTool(client),
                new HrOntologyResolveTool(client),
                new HrTalentProfileTool(client),
                new HrTalentRecommendTool(client),
                new HrTalentReserveTool(client),
                new HrDbTablesTool(client),
                new HrDbDescribeTool(client),
                new HrDbQueryTool(client));
    }

    @Test
    void registersEightReadOnlyHrTools() {
        HrBridgeClient client = client((url, token, body) -> new HrBridgeClient.Raw(200, "{\"ok\":true}"));
        List<BidTool> tools = tools(client);
        BidToolRegistry registry = new BidToolRegistry(new ArrayList<>(tools));

        assertThat(registry.schema().get("toolCount")).isEqualTo(8);
        assertThat(tools).extracting(tool -> tool.spec().name()).containsExactly(
                "inloe_hr_ontology_browse",
                "inloe_hr_ontology_resolve",
                "inloe_hr_talent_profile",
                "inloe_hr_talent_recommend",
                "inloe_hr_talent_reserve",
                "inloe_hr_db_tables",
                "inloe_hr_db_describe",
                "inloe_hr_db_query");
        assertThat(tools).allSatisfy(tool -> {
            assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T1);
            assertThat(tool.spec().level().minRole()).isEqualTo("viewer");
            assertThat(tool.spec().description()).isNotBlank();
        });
    }

    @Test
    void postsExpectedPathsAndBodies() throws Exception {
        AtomicReference<String> lastUrl = new AtomicReference<>();
        AtomicReference<String> lastBody = new AtomicReference<>();
        HrBridgeClient client = client((url, token, body) -> {
            assertThat(token).isEqualTo("tok");
            lastUrl.set(url);
            lastBody.set(body);
            return new HrBridgeClient.Raw(200, "{\"status\":\"ok\",\"ok\":true}");
        });

        new HrOntologyBrowseTool(client).execute(CONTEXT,
                Map.of("query", "财务核算专员", "kind", "all", "limit", 3L));
        assertThat(lastUrl.get()).isEqualTo("http://127.0.0.1:18710/hr/ontology/browse");
        assertThat(lastBody.get()).contains("\"query\":\"财务核算专员\"", "\"kind\":\"all\"", "\"limit\":3");

        new HrOntologyResolveTool(client).execute(CONTEXT,
                Map.of("mentions", "财务核算专员，在职、岗位说明书", "context", "人才推荐"));
        assertThat(lastUrl.get()).isEqualTo("http://127.0.0.1:18710/hr/ontology/resolve");
        assertThat(lastBody.get())
                .contains("\"mentions\":[\"财务核算专员\",\"在职\",\"岗位说明书\"]", "\"context\":\"人才推荐\"");

        new HrTalentProfileTool(client).execute(CONTEXT, Map.of("key", "张三", "kind", "tech"));
        assertThat(lastUrl.get()).isEqualTo("http://127.0.0.1:18710/hr/talent/profile");
        assertThat(lastBody.get()).contains("\"key\":\"张三\"", "\"kind\":\"tech\"");

        new HrTalentRecommendTool(client).execute(CONTEXT,
                Map.of("keyword", "财务核算专员", "top", 5L, "minWorkYears", 3.5, "pool", 200L));
        assertThat(lastUrl.get()).isEqualTo("http://127.0.0.1:18710/hr/talent/recommend");
        assertThat(lastBody.get()).contains("\"keyword\":\"财务核算专员\"", "\"top\":5", "\"pool\":200");

        new HrTalentReserveTool(client).execute(CONTEXT, Map.of("keyword", "财务管理部门正职", "top", 3L));
        assertThat(lastUrl.get()).isEqualTo("http://127.0.0.1:18710/hr/talent/reserve");
        assertThat(lastBody.get()).contains("\"keyword\":\"财务管理部门正职\"", "\"top\":3");

        new HrDbTablesTool(client).execute(CONTEXT, Map.of("pattern", "PS_DC_INT_AI%"));
        assertThat(lastUrl.get()).isEqualTo("http://127.0.0.1:18710/hr/db/tables");
        assertThat(lastBody.get()).contains("\"pattern\":\"PS_DC_INT_AI%\"");

        new HrDbDescribeTool(client).execute(CONTEXT, Map.of("table", "ps_dc_int_ai_per_z"));
        assertThat(lastUrl.get()).isEqualTo("http://127.0.0.1:18710/hr/db/describe");
        assertThat(lastBody.get()).contains("\"table\":\"PS_DC_INT_AI_PER_Z\"");

        new HrDbQueryTool(client).execute(CONTEXT,
                Map.of("sql", "SELECT COUNT(*) AS CNT FROM PS_DC_INT_AI_PER_Z", "maxRows", 10L));
        assertThat(lastUrl.get()).isEqualTo("http://127.0.0.1:18710/hr/db/query");
        assertThat(lastBody.get()).contains("SELECT COUNT(*) AS CNT", "\"maxRows\":10");
    }

    @Test
    void validatesParametersBeforeCallingBridge() {
        AtomicInteger calls = new AtomicInteger();
        HrBridgeClient client = client((url, token, body) -> {
            calls.incrementAndGet();
            return new HrBridgeClient.Raw(200, "{\"ok\":true}");
        });

        assertThatThrownBy(() -> new HrOntologyBrowseTool(client).execute(CONTEXT,
                Map.of("query", "x", "limit", 9L)))
                .isInstanceOf(BidToolException.class)
                .hasMessageContaining("1..6");
        assertThatThrownBy(() -> new HrOntologyResolveTool(client).execute(CONTEXT,
                Map.of("mentions", "，、")))
                .isInstanceOf(BidToolException.class);
        assertThatThrownBy(() -> new HrTalentProfileTool(client).execute(CONTEXT, Map.of("key", "-abc")))
                .isInstanceOf(BidToolException.class);
        assertThatThrownBy(() -> new HrTalentRecommendTool(client).execute(CONTEXT,
                Map.of("keyword", "财务", "minWorkYears", 10, "maxWorkYears", 2)))
                .isInstanceOf(BidToolException.class);
        assertThatThrownBy(() -> new HrTalentReserveTool(client).execute(CONTEXT,
                Map.of("keyword", "财务", "top", 50L)))
                .isInstanceOf(BidToolException.class);
        assertThatThrownBy(() -> new HrDbTablesTool(client).execute(CONTEXT, Map.of("pattern", "PS%'")))
                .isInstanceOf(BidToolException.class);
        assertThatThrownBy(() -> new HrDbDescribeTool(client).execute(CONTEXT,
                Map.of("table", "PER_Z; DROP TABLE X")))
                .isInstanceOf(BidToolException.class);
        assertThatThrownBy(() -> new HrDbQueryTool(client).execute(CONTEXT,
                Map.of("sql", "SELECT 1 FROM dual", "maxRows", 500L)))
                .isInstanceOf(BidToolException.class);
        assertThat(calls.get()).isZero();
    }

    @Test
    void mapsBridgeErrorsToToolExceptions() {
        HrBridgeClient unauthorized = client((url, token, body) -> new HrBridgeClient.Raw(401, "{}"));
        assertThatThrownBy(() -> new HrDbTablesTool(unauthorized).execute(CONTEXT, Map.of()))
                .isInstanceOf(BidToolException.class)
                .extracting(e -> ((BidToolException) e).code())
                .isEqualTo(HrBridgeClient.UNAUTHORIZED);

        HrBridgeClient rejected = client((url, token, body) ->
                new HrBridgeClient.Raw(400, "{\"error\":{\"code\":\"HR_SQL_FORBIDDEN\",\"message\":\"安全拦截\"}}"));
        assertThatThrownBy(() -> new HrDbQueryTool(rejected).execute(CONTEXT,
                Map.of("sql", "DELETE FROM PS_DC_INT_AI_PER_Z")))
                .isInstanceOf(BidToolException.class)
                .satisfies(e -> {
                    BidToolException ex = (BidToolException) e;
                    assertThat(ex.status()).isEqualTo(400);
                    assertThat(ex.code()).isEqualTo("HR_SQL_FORBIDDEN");
                });

        HrBridgeClient timeout = client((url, token, body) -> new HrBridgeClient.Raw(504,
                "{\"error\":{\"code\":\"HR_BRIDGE_TIMEOUT\",\"message\":\"HR 技能执行超时\"}}"));
        assertThatThrownBy(() -> new HrTalentReserveTool(timeout).execute(CONTEXT, Map.of("keyword", "财务")))
                .isInstanceOf(BidToolException.class)
                .extracting(e -> ((BidToolException) e).code())
                .isEqualTo(HrBridgeClient.TIMEOUT);

        HrBridgeClient badJson = client((url, token, body) -> new HrBridgeClient.Raw(200, "not-json"));
        assertThatThrownBy(() -> new HrDbTablesTool(badJson).execute(CONTEXT, Map.of()))
                .isInstanceOf(BidToolException.class)
                .extracting(e -> ((BidToolException) e).code())
                .isEqualTo(HrBridgeClient.ERROR);

        HrBridgeClient unconfigured = new HrBridgeClient(new HrBridgeProperties("", "", 25), JSON,
                (url, token, body) -> new HrBridgeClient.Raw(200, "{}"));
        assertThatThrownBy(() -> new HrDbTablesTool(unconfigured).execute(CONTEXT, Map.of()))
                .isInstanceOf(BidToolException.class)
                .extracting(e -> ((BidToolException) e).code())
                .isEqualTo(HrBridgeClient.UNAVAILABLE);
    }
}
