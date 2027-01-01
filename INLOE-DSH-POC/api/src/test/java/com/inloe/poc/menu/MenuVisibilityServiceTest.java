package com.inloe.poc.menu;

import static org.junit.jupiter.api.Assertions.*;

import com.inloe.poc.auth.PilotUserPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

/** 菜单显隐（#64）：默认口径、防锁死、仅管理员。无 DB 时 list 回默认。 */
class MenuVisibilityServiceTest {
    private PilotUserPrincipal user(String role) {
        return new PilotUserPrincipal("u1", "admin", "x", "管理员", "t1", null,
                role, true, null, null, null);
    }

    @Test
    void defaultsNoticeHiddenOthersVisible() {
        var items = new MenuVisibilityService(null).list(user("ADMIN"));
        assertEquals(18, items.size());
        var notice = items.stream().filter(i -> "notice-sites".equals(i.get("key")))
                .findFirst().orElseThrow();
        assertEquals(false, notice.get("visible"));
        var pricing = items.stream().filter(i -> "bid-pricing".equals(i.get("key")))
                .findFirst().orElseThrow();
        assertEquals(true, pricing.get("visible"));
    }

    @Test
    void menuAdminCannotHideAndNonAdminRejected() {
        var svc = new MenuVisibilityService(null);
        assertThrows(IllegalArgumentException.class,
                () -> svc.setVisible(user("ADMIN"), "system-settings", false));
        assertThrows(AccessDeniedException.class,
                () -> svc.setVisible(user("SUBMITTER"), "notice-sites", true));
        assertThrows(IllegalArgumentException.class,
                () -> svc.setVisible(user("ADMIN"), "no-such", true));
    }
}
