package com.fa.org.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fa.infra.config.SysConfigReader;
import com.fa.org.infra.VectorCrypto;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

class InternalVectorControllerTest {

    @Test
    @DisplayName("返回 thresholds + ETag，If-None-Match 命中直接 304")
    @SuppressWarnings("unchecked")
    void snapshotSupportsEtagAnd304AndThresholds() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SysConfigReader cfg = mock(SysConfigReader.class);
        when(cfg.decimal("PASS_THRESHOLD", InternalVectorController.DEFAULT_PASS))
                .thenReturn(new BigDecimal("0.47"));
        when(cfg.decimal("MARGIN_THRESHOLD", InternalVectorController.DEFAULT_MARGIN))
                .thenReturn(new BigDecimal("0.07"));
        when(cfg.integer("MULTI_FACE_MIN_PX", InternalVectorController.DEFAULT_MULTI_FACE_MIN_PX))
                .thenReturn(95);

        // 第一次 fingerprint 查询返回指纹，第二次 loadVectors 返回空列表
        when(jdbc.query(anyString(), any(ResultSetExtractor.class)))
                .thenReturn("2:10:15:2", List.of(), "2:10:15:2");

        InternalVectorController ctrl = new InternalVectorController(
                jdbc, new VectorCrypto(""), cfg);

        ResponseEntity<Map<String, Object>> first = ctrl.snapshot(null);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        String etag = first.getHeaders().getETag();
        assertThat(etag).isNotBlank();
        Map<String, Object> thresholds = (Map<String, Object>) first.getBody().get("thresholds");
        assertThat(thresholds.get("passThreshold")).isEqualTo(0.47);
        assertThat(thresholds.get("marginThreshold")).isEqualTo(0.07);
        assertThat(thresholds.get("multiFaceMinPx")).isEqualTo(95);

        ResponseEntity<Map<String, Object>> notModified = ctrl.snapshot(etag);
        assertThat(notModified.getStatusCode()).isEqualTo(HttpStatus.NOT_MODIFIED);
        assertThat(notModified.getBody()).isNull();
    }
}
