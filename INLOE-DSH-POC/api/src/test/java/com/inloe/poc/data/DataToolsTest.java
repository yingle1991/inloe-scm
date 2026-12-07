package com.inloe.poc.data;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DataToolsTest {

    private final BidToolContext context = new BidToolContext("t1", "p1", "task_1", "analyst");

    private static DataMcpClient stubClient(AtomicReference<String> calledName,
            AtomicReference<Map<String, Object>> calledArgs) {
        ObjectMapper mapper = new ObjectMapper();
        String payloadText;
        String body;
        try {
            payloadText = mapper.writeValueAsString(Map.of(
                    "meta", Map.of("trace_id", "tr_1"), "rows", List.of()));
            body = mapper.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 1,
                    "result", Map.of("content", List.of(Map.of("text", payloadText)), "isError", false)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return new DataMcpClient(new DataMcpProperties("http://gw/mcp", "tok", 5, null), mapper,
                (url, token, request) -> {
                    if (calledName != null) {
                        int at = request.indexOf("\"name\":\"");
                        calledName.set(request.substring(at + 8, request.indexOf('"', at + 8)));
                    }
                    if (calledArgs != null) {
                        calledArgs.set(Map.of("raw", request));
                    }
                    return new DataMcpClient.Raw(200, body);
                });
    }

    private List<BidTool> tools() {
        DataMcpClient client = stubClient(null, null);
        return List.of(
                new DataSupplierSearchTool(client),
                new DataSupplierProfileTool(client),
                new DataDealQueryTool(client),
                new DataQuoteQueryTool(client),
                new DataProcurementSummaryTool(client));
    }

    @Test
    void registersFiveReadOnlyTools() {
        BidToolRegistry registry = new BidToolRegistry(new ArrayList<>(tools()));

        Map<String, Object> schema = registry.schema();
        assertThat(schema.get("toolCount")).isEqualTo(5);
        assertThat(tools()).allSatisfy(tool -> {
            assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T1);
            assertThat(tool.spec().level().minRole()).isEqualTo("viewer");
        });
    }

    @Test
    void mapsToolNamesToMcpNames() {
        AtomicReference<String> name = new AtomicReference<>();
        DataMcpClient client = stubClient(name, null);
        new DataSupplierSearchTool(client).execute(context, Map.of("keyword", "盾石"));
        assertThat(name.get()).isEqualTo("supplier_search");

        new DataDealQueryTool(client).execute(context, Map.of("project_name", "污水处理"));
        assertThat(name.get()).isEqualTo("deal_query");

        new DataProcurementSummaryTool(client).execute(context, Map.of("months", 12));
        assertThat(name.get()).isEqualTo("procurement_summary");
    }

    @Test
    void returnsPayloadWithSource() {
        AtomicReference<Map<String, Object>> args = new AtomicReference<>();
        DataMcpClient client = stubClient(null, args);

        Map<String, Object> result = new DataQuoteQueryTool(client).execute(context,
                Map.of("supplier_name", "唐山市盾石信息技术有限公司", "is_quote", true, "limit", 20));

        assertThat(result).containsEntry("source", "zc-mcp-gateway");
        assertThat(((Map<?, ?>) result.get("meta")).get("trace_id")).isEqualTo("tr_1");
        assertThat(args.get().get("raw").toString())
                .contains("\"supplier_name\":\"唐山市盾石信息技术有限公司\"")
                .contains("\"is_quote\":true");
    }
}
