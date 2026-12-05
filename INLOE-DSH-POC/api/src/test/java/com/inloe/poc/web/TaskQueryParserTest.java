package com.inloe.poc.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class TaskQueryParserTest {

    @Test
    void appliesDefaults() {
        TaskListRequest request = TaskQueryParser.parse(null, null, null, null, null, null, null);
        assertEquals(1, request.page());
        assertEquals(20, request.size());
        assertEquals(List.of(), request.states());
        assertNull(request.projectId());
        assertNull(request.from());
        assertNull(request.to());
        assertNull(request.taskIdPrefix());
    }

    @Test
    void mergesRepeatedAndCommaSeparatedStates() {
        TaskListRequest request = TaskQueryParser.parse(
                2, 50, List.of("completed, FAILED", "running"), null, null, null, null);
        assertEquals(List.of("COMPLETED", "FAILED", "RUNNING"), request.states());
    }

    @Test
    void rejectsUnknownState() {
        assertThrows(TaskQueryParser.InvalidQueryException.class,
                () -> TaskQueryParser.parse(null, null, List.of("DONE"), null, null, null, null));
    }

    @Test
    void rejectsBadPaging() {
        assertThrows(TaskQueryParser.InvalidQueryException.class,
                () -> TaskQueryParser.parse(0, 20, null, null, null, null, null));
        assertThrows(TaskQueryParser.InvalidQueryException.class,
                () -> TaskQueryParser.parse(1, 0, null, null, null, null, null));
        assertThrows(TaskQueryParser.InvalidQueryException.class,
                () -> TaskQueryParser.parse(1, 101, null, null, null, null, null));
    }

    @Test
    void parsesDatesAndRejectsInvertedRange() {
        TaskListRequest request = TaskQueryParser.parse(
                null, null, null, null, "2026-12-01", "2026-12-05", null);
        assertEquals(LocalDate.of(2026, 12, 1), request.from());
        assertEquals(LocalDate.of(2026, 12, 5), request.to());
        assertThrows(TaskQueryParser.InvalidQueryException.class,
                () -> TaskQueryParser.parse(null, null, null, null, "2026-12-06", "2026-12-05", null));
        assertThrows(TaskQueryParser.InvalidQueryException.class,
                () -> TaskQueryParser.parse(null, null, null, null, "2026/12/01", null, null));
    }

    @Test
    void validatesProjectAndKeyword() {
        TaskListRequest request = TaskQueryParser.parse(
                null, null, null, " project_001 ", null, null, "task_4e27");
        assertEquals("project_001", request.projectId());
        assertEquals("task_4e27", request.taskIdPrefix());
        assertThrows(TaskQueryParser.InvalidQueryException.class,
                () -> TaskQueryParser.parse(null, null, null, "project 1", null, null, null));
        assertThrows(TaskQueryParser.InvalidQueryException.class,
                () -> TaskQueryParser.parse(null, null, null, null, null, null, "task%'"));
    }
}
