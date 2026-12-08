package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidArtifactStore;
import com.inloe.poc.bid.BidClauseService;
import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidReviewService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 项目全景（T1）：基础信息 + 文档清单 + 十类归口计数 + 五档结论汇总 + 产物。 */
@Component
public class BidProjectDetailTool implements BidTool {

    private static final int DOC_LIMIT = 100;
    private static final int ARTIFACT_LIMIT = 20;

    private final BidProjectRepository projects;
    private final BidDocumentRepository documents;
    private final BidClauseService clauses;
    private final BidReviewService reviews;
    private final BidArtifactStore artifacts;
    private final BidToolSpec spec;

    public BidProjectDetailTool(BidProjectRepository projects, BidDocumentRepository documents,
            BidClauseService clauses, BidReviewService reviews, BidArtifactStore artifacts) {
        this.projects = projects;
        this.documents = documents;
        this.clauses = clauses;
        this.reviews = reviews;
        this.artifacts = artifacts;
        this.spec = new BidToolSpec("inloe_bid_project_detail", "项目详情", BidToolLevel.T1,
                "项目全景：基础信息、文档清单、十类要求归口计数、五档结论汇总与产物清单。"
                        + "缺省取令牌绑定项目。",
                List.of(BidToolParam.string("projectId", false, "项目 id，缺省取令牌绑定项目")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String requested = BidDocumentListTool.str(params.get("projectId"));
        String projectId = requested == null ? BidDocumentListTool.requireProject(context) : requested;
        BidProject project = projects.find(context.tenantId(), projectId)
                .orElseThrow(() -> BidToolException.projectNotFound(projectId));
        if (context.orgId() != null && project.orgId() != null
                && !context.orgId().equals(project.orgId())) {
            throw BidToolException.projectNotFound(projectId);
        }

        List<BidDocumentView> docs = documents.list(context.tenantId(), projectId, null, null, DOC_LIMIT);
        Map<String, Object> matrix = clauses.indexMatrix(context.tenantId(), projectId, false);
        Map<String, Object> findingSummary = reviews.listFindings(context.tenantId(), projectId,
                null, null, null, null, null, null, null, 1).get("summary") instanceof Map<?, ?> m
                        ? cast(m)
                        : Map.of();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("project", project.toMap());
        result.put("documents", docs.stream().map(BidDocumentView::toMap).toList());
        result.put("categories", matrix.get("categories"));
        result.put("clauseSummary", matrix.get("clauseSummary"));
        result.put("grandTotal", matrix.get("grandTotal"));
        result.put("findingSummary", findingSummary);
        result.put("bidders", documents.listBidders(context.tenantId(), projectId));
        result.put("artifacts", artifacts.list(context.tenantId(), projectId, null, ARTIFACT_LIMIT));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }
}
