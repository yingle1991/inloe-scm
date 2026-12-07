package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidExportService;
import com.inloe.poc.bid.tools.BidToolException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class BidArtifactControllerTest {

    private final BidExportService exports = mock(BidExportService.class);
    private final BidArtifactController controller = new BidArtifactController(exports);

    @Test
    void downloadsOwnProjectArtifactWithAttachmentName() {
        when(exports.download("t1", "p1", "art_1"))
                .thenReturn(new BidExportService.Download(new byte[] {1, 2}, "滨江-分派清单.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

        ResponseEntity<byte[]> response = controller.download("art_1", null, user("SUBMITTER", "p1"));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).containsExactly(1, 2);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        assertThat(response.getHeaders().getFirst("Content-Disposition"))
                .contains("attachment").contains("filename*=UTF-8''");
    }

    @Test
    void adminMaySpecifyAnotherProject() {
        when(exports.download("t1", "p2", "art_1"))
                .thenReturn(new BidExportService.Download(new byte[0], "r.docx",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"));

        ResponseEntity<byte[]> response = controller.download("art_1", "p2", user("ADMIN", null));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void nonAdminCannotCrossProjectAndMissingProjectIsRejected() {
        assertThatThrownBy(() -> controller.download("art_1", "p2", user("SUBMITTER", "p1")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.status()).isEqualTo(403));
        assertThatThrownBy(() -> controller.download("art_1", null, user("ADMIN", null)))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    private static PilotUserPrincipal user(String role, String projectId) {
        return new PilotUserPrincipal("u1", "user", "hash", "用户", "t1", projectId, role, true, null);
    }
}
